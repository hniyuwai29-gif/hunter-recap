package com.hunterrecap.core.transcript

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import com.hunterrecap.core.data.*
import com.hunterrecap.core.media.OutputFolder
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class TranscriptionWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val context = applicationContext
        val db = HunterRecapDatabase.getInstance(context)
        val jobs = db.jobs()
        val job = jobs.get(requireNotNull(inputData.getString("job"))) ?: return@withContext Result.failure()
        var active = job.copy(status = JobStatus.transcribing, currentStage = PipelineStage.transcription,
            progressPercent = if (job.currentStage == PipelineStage.transcription) job.progressPercent else 0,
            transcriptNote = null)
        try {
            jobs.update(active)
            setForeground(getForegroundInfo())
            val location = context.getSharedPreferences("extracted-folders", Context.MODE_PRIVATE)
                .getString(job.jobId, null) ?: throw TranscriptError("ထုတ်ယူထားသော ဖိုင်တွဲ ရှာမတွေ့ပါ")
            val folder = OutputFolder(context.contentResolver, Uri.parse(location))
            val outputs = db.outputs()
            val saved = outputs.transcript(job.jobId)
            val segments = saved?.let { JSONArray(it.segmentsJson) } ?: JSONArray()
            fun mirror(text: String) {
                folder.stream(folder.file("transcript.txt", "text/plain")).bufferedWriter(Charsets.UTF_8).use {
                    it.write(text)
                }
            }
            if (saved != null) mirror(saved.fullText)
            val previous = segments.optJSONObject(segments.length() - 1)
            if (previous?.optBoolean("last") != true) {
                val client = GeminiClient(GeminiKey.read(context))
                val audio = folder.find("audio.m4a") ?: folder.find("audio.mp3")
                    ?: throw TranscriptError("ထုတ်ယူထားသော အသံဖိုင် ရှာမတွေ့ပါ")
                val duration = requireNotNull(job.videoDurationMs)
                var fullText = saved?.fullText.orEmpty()
                val chunkMs = AudioChunkSettings.minutes(context) * 60_000L
                audioChunks(context, audio, previous?.getLong("endMs") ?: 0L, duration, chunkMs,
                    File(context.cacheDir, "transcribe-${job.jobId}.tmp")) { chunk ->
                    val text = client.transcribe(chunk)
                    withContext(NonCancellable) {
                        segments.put(JSONObject().put("startMs", chunk.startMs).put("endMs", chunk.endMs)
                            .put("text", text).put("last", chunk.last))
                        fullText = listOf(fullText, text).filter { it.isNotEmpty() }.joinToString("\n\n")
                        outputs.saveTranscript(Transcript(job.jobId, fullText, segments.toString()))
                        mirror(fullText)
                        active = active.copy(progressPercent = (chunk.endMs * 100 / duration).coerceIn(0, 99).toInt())
                        jobs.update(active)
                    }
                }
            }
            jobs.update(active.copy(status = JobStatus.paused, progressPercent = 100))
            Result.success()
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { jobs.update(active.copy(status = JobStatus.paused)) }
            throw cancelled
        } catch (error: Exception) {
            val message = (error as? TranscriptError)?.message
                ?: "စာသား မသိမ်းနိုင်ပါ — အင်တာနက်၊ အသံဖိုင်နှင့် ဖိုင်တွဲခွင့်ပြုချက်ကို စစ်ပြီး ပြန်လုပ်ပါ"
            jobs.update(active.copy(status = JobStatus.failed, transcriptNote = message))
            Result.failure(workDataOf("message" to message))
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val channel = "transcription"
        val context = applicationContext
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, "စာသားထုတ်ယူခြင်း", NotificationManager.IMPORTANCE_LOW))
        val note = Notification.Builder(context, channel).setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Hunter Recap").setContentText("အသံ စာသားထုတ်ယူနေသည်").setOngoing(true).build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(id.hashCode(), note, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else ForegroundInfo(id.hashCode(), note)
    }

    companion object {
        suspend fun enqueue(context: Context, jobId: String) {
            val request = OneTimeWorkRequestBuilder<TranscriptionWorker>()
                .setInputData(workDataOf("job" to jobId)).build()
            WorkManager.getInstance(context).enqueueUniqueWork("transcribe-$jobId", ExistingWorkPolicy.KEEP, request).await()
        }

        fun available(context: Context) = HunterRecapDatabase.getInstance(context).jobs().observeJobs().map { jobs ->
            jobs.filter { it.currentStage == PipelineStage.transcription ||
                (it.currentStage == PipelineStage.extraction && it.status == JobStatus.paused && it.progressPercent == 100) }
        }
    }
}
