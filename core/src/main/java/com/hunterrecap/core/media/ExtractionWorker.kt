package com.hunterrecap.core.media

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import com.hunterrecap.core.data.HunterRecapDatabase
import com.hunterrecap.core.data.JobStatus
import com.hunterrecap.core.data.PipelineStage
import com.hunterrecap.core.data.RecapJob
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

class ExtractionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val context = applicationContext
        val jobs = HunterRecapDatabase.getInstance(context).jobs()
        val job = jobs.get(id.toString()) ?: RecapJob(
            jobId = id.toString(),
            videoName = requireNotNull(inputData.getString("name")),
            videoUri = requireNotNull(inputData.getString("video")),
            videoDurationMs = inputData.getLong("duration", 0),
            videoSizeBytes = inputData.getLong("size", -1).takeIf { it >= 0 }
        ).also { jobs.insert(it) }
        var active = job.copy(status = JobStatus.extracting, currentStage = PipelineStage.extraction, progressPercent = 0)
        var output: OutputFolder? = null
        try {
            setForeground(getForegroundInfo())
            jobs.update(active)
            val folder = OutputFolder.forJob(context.contentResolver, Uri.parse(inputData.getString("tree")), job)
            output = folder
            val video = Uri.parse(job.videoUri)
            val duration = requireNotNull(job.videoDurationMs)
            suspend fun progress(value: Int) {
                currentCoroutineContext().ensureActive()
                if (value != active.progressPercent) {
                    active = active.copy(progressPercent = value)
                    jobs.update(active)
                    setProgress(workDataOf("percent" to value))
                }
            }
            copyAudio(context, video, duration, folder, ::progress)
            extractFrames(context, video, duration, folder, ::progress)
            val saved = context.getSharedPreferences("extracted-folders", Context.MODE_PRIVATE)
                .edit().putString(job.jobId, folder.uri.toString()).commit()
            check(saved) { "ထုတ်ယူထားသော ဖိုင်တွဲ နေရာကို သိမ်း၍ မရပါ" }
            jobs.update(active.copy(status = JobStatus.paused, progressPercent = 100))
            Result.success(workDataOf("folder" to folder.uri.toString()))
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { jobs.update(active.copy(status = JobStatus.paused)) }
            throw cancelled
        } catch (error: Exception) {
            output?.let { folder ->
                runCatching { android.provider.DocumentsContract.deleteDocument(context.contentResolver, folder.uri) }
            }
            jobs.update(active.copy(status = JobStatus.failed))
            Result.failure(workDataOf("error" to (error.localizedMessage ?: "ထုတ်ယူခြင်း မအောင်မြင်ပါ").take(500)))
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val manager = applicationContext.getSystemService(NotificationManager::class.java)
        val channel = "extraction"
        manager.createNotificationChannel(NotificationChannel(channel, "ဗီဒီယို ထုတ်ယူခြင်း", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(applicationContext, channel)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Hunter Recap")
            .setContentText("အသံနှင့် keyframe ပုံများ ထုတ်ယူနေသည်")
            .setOngoing(true)
            .build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(id.hashCode(), notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else ForegroundInfo(id.hashCode(), notification)
    }

    companion object {
        suspend fun enqueue(context: Context, job: RecapJob, tree: Uri) {
            val request = OneTimeWorkRequestBuilder<ExtractionWorker>()
                .setId(UUID.fromString(job.jobId))
                .setInputData(workDataOf(
                    "name" to job.videoName, "video" to job.videoUri, "tree" to tree.toString(),
                    "duration" to job.videoDurationMs, "size" to (job.videoSizeBytes ?: -1L)
                )).build()
            WorkManager.getInstance(context).enqueue(request).await()
        }

        fun updates(context: Context, jobId: String) =
            WorkManager.getInstance(context).getWorkInfoByIdFlow(UUID.fromString(jobId)).map { info ->
                ExtractionUpdate(
                    finished = info?.state?.isFinished == true,
                    percent = info?.progress?.getInt("percent", 0) ?: 0,
                    folder = info?.outputData?.getString("folder"),
                    error = info?.outputData?.getString("error")
                )
            }
    }
}

data class ExtractionUpdate(
    val finished: Boolean = false,
    val percent: Int = 0,
    val folder: String? = null,
    val error: String? = null
)
