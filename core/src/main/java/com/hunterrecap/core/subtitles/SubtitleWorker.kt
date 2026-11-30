package com.hunterrecap.core.subtitles

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.room.withTransaction
import androidx.work.*
import com.hunterrecap.core.data.*
import com.hunterrecap.core.media.OutputFolder
import com.hunterrecap.core.narration.Word
import com.hunterrecap.core.recap.LOW_WARNING
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

class SubtitleWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val context = applicationContext
        val db = HunterRecapDatabase.getInstance(context)
        val jobId = requireNotNull(inputData.getString("job"))
        val job = db.jobs().get(jobId) ?: return@withContext Result.success()
        if (job.currentStage != PipelineStage.subtitles) return@withContext Result.success()

        var note = "စာတန်းထိုး ဖန်တီး၍ မရပါ — ပြန်ကြိုးစားပါ"
        try {
            setForeground(getForegroundInfo())
            val outputs = db.outputs()
            val narration = requireNotNull(outputs.narration(jobId))
            note = "အသံဖိုင်တွဲကို ဖွင့်၍ မရပါ — ခွင့်ပြုချက်ကို စစ်ဆေးပါ"
            val path = context.getSharedPreferences("extracted-folders", Context.MODE_PRIVATE).getString(jobId, null)
            val folder = OutputFolder(context.contentResolver, Uri.parse(requireNotNull(path)))
            val existing = folder.find("narration.srt")
            val target = if (existing != null && !narration.srtPath.isNullOrBlank()) existing else {
                // A recreated document must not inherit a stale completion marker after a partial write.
                if (narration.srtPath != null) outputs.saveNarration(narration.copy(srtPath = null))
                note = "စကားလုံးအချိန်မှတ်တမ်းကို ဖတ်၍ မရပါ — narration.words.json ကို စစ်ဆေးပါ"
                val source = requireNotNull(folder.find("narration.words.json"))
                val json = requireNotNull(context.contentResolver.openInputStream(source)).bufferedReader(Charsets.UTF_8)
                    .use { JSONObject(it.readText()) }
                require(json.getString("unit") == "100ns")
                val words = json.getJSONArray("words")
                val srt = narrationSrt((0 until words.length()).asSequence().map { i ->
                    val word = words.getJSONObject(i)
                    Word(word.get("text") as String, word.getLong("offset"), word.getLong("duration"))
                })
                note = "စာတန်းထိုးဖိုင် သိမ်း၍ မရပါ — နေရာလွတ်နှင့် ဖိုင်တွဲခွင့်ပြုချက်ကို စစ်ဆေးပါ"
                folder.file("narration.srt", "application/x-subrip").also { uri ->
                    folder.stream(uri).bufferedWriter(Charsets.UTF_8).use { it.write(srt) }
                }
            }
            db.withTransaction {
                outputs.saveNarration(narration.copy(srtPath = target.toString()))
                db.jobs().update(job.copy(currentStage = PipelineStage.save_results, status = JobStatus.paused,
                    progressPercent = 0, transcriptNote = LOW_WARNING.takeIf { job.transcriptConfidence == TranscriptConfidence.low }))
            }
            Result.success()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            db.jobs().update(job.copy(status = JobStatus.paused, transcriptNote = note))
            Result.failure(workDataOf("message" to note))
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val context = applicationContext
        val channel = "subtitles"
        val label = "စာတန်းထိုး ဖန်တီးနေသည်"
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, label, NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(context, channel).setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Hunter Recap").setContentText(label).setOngoing(true).build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(id.hashCode(), notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else ForegroundInfo(id.hashCode(), notification)
    }

    companion object {
        internal fun request(jobId: String) = OneTimeWorkRequestBuilder<SubtitleWorker>()
            .setInputData(workDataOf("job" to jobId)).build()

        suspend fun enqueue(context: Context, jobId: String) {
            // Share the narration chain's unique name so a manual retry cannot race its subtitle step.
            WorkManager.getInstance(context).enqueueUniqueWork("narrate-$jobId", ExistingWorkPolicy.KEEP, request(jobId)).await()
        }
    }
}
