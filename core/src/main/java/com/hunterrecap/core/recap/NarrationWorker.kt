package com.hunterrecap.core.recap

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.*
import com.hunterrecap.core.data.*
import com.hunterrecap.core.subtitles.SubtitleWorker
import com.hunterrecap.core.narration.EdgeTtsClient
import com.hunterrecap.core.narration.exportNarration
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Narration worker: turns a finished Burmese recap script into narration
 * audio with the free Edge TTS voices (Nilar / Thiha). Mirrors RecapWorker:
 * foreground dataSync worker, Burmese failure notes, pause-not-fail on
 * error. The heavy lifting (chunking, per-chunk checkpoints, MP3 joining,
 * word boundaries, Room rows) lives in exportNarration; this worker only
 * supplies the live synthesizer and the enqueue entry point.
 */
class NarrationWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val context = applicationContext
        val db = HunterRecapDatabase.getInstance(context)
        val jobs = db.jobs()
        val id = requireNotNull(inputData.getString("job"))
        val job = jobs.get(id) ?: return@withContext Result.failure()
        if (!canNarrate(job)) return@withContext Result.success()
        val noteBefore = job.transcriptNote
        try {
            setForeground(getForegroundInfo())
            exportNarration(context, id) { text, voice -> EdgeTtsClient.synthesize(text, voice) }
            val updated = jobs.get(id)
            if (updated != null && updated.currentStage == PipelineStage.narration &&
                updated.transcriptNote != noteBefore
            ) {
                // exportNarration recorded a new failure note: still at the
                // narration stage, paused. Report the failure to WorkManager.
                return@withContext Result.failure(
                    workDataOf("message" to (updated.transcriptNote ?: "အသံထုတ်ယူ၍ မရပါ"))
                )
            }
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            Result.failure(workDataOf("message" to (error.message ?: "အသံထုတ်ယူ၍ မရပါ")))
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val context = applicationContext
        val channel = "narration"
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, "အသံထုတ်ယူခြင်း", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(context, channel).setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Hunter Recap").setContentText("အသံထုတ်နေသည်").setOngoing(true).build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(id.hashCode(), notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else ForegroundInfo(id.hashCode(), notification)
    }

    companion object {
        /**
         * Matches RecapWorker.canScript for the narration stage exactly:
         * a job at stage narration whose status is paused. Keeping the two
         * in agreement means the UI (RecapControls) and this worker offer
         * narration for the same jobs.
         */
        fun canNarrate(job: RecapJob) =
            job.currentStage == PipelineStage.narration && job.status == JobStatus.paused

        suspend fun enqueue(context: Context, jobId: String) {
            val request = OneTimeWorkRequestBuilder<NarrationWorker>()
                .setInputData(workDataOf("job" to jobId)).build()
            WorkManager.getInstance(context)
                .beginUniqueWork("narrate-$jobId", ExistingWorkPolicy.KEEP, request)
                .then(SubtitleWorker.request(jobId)).enqueue().await()
        }
    }
}
