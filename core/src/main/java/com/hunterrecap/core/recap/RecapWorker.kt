package com.hunterrecap.core.recap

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
import com.hunterrecap.core.transcript.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

class RecapWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val context = applicationContext
        val db = HunterRecapDatabase.getInstance(context)
        val jobs = db.jobs()
        val outputs = db.outputs()
        val id = requireNotNull(inputData.getString("job"))
        val job = jobs.get(id) ?: return@withContext Result.failure()
        if (!canScript(job) || job.currentStage == PipelineStage.narration) return@withContext Result.success()
        var active = job.copy(status = JobStatus.scripting, currentStage = PipelineStage.confidence_check,
            progressPercent = 0, transcriptNote = null)
        var failure = "အသံမှတ်တမ်းကို စစ်ဆေး၍ မရပါ"
        try {
            jobs.update(active)
            setForeground(getForegroundInfo())
            val assessment = assess(outputs.transcript(id) ?: throw TranscriptError(NO_TRANSCRIPT))
            active = active.copy(currentStage = PipelineStage.script_and_scenes, progressPercent = 20,
                transcriptConfidence = assessment.confidence,
                transcriptNote = LOW_WARNING.takeIf { assessment.confidence == TranscriptConfidence.low })
            db.withTransaction {
                outputs.saveTranscript(assessment.transcript)
                jobs.update(active)
            }
            failure = "ဖိုင်တွဲကို ဖွင့်၍ မရပါ — ဖိုင်တွဲခွင့်ပြုချက်ကို စစ်ဆေးပါ"
            val uri = context.getSharedPreferences("extracted-folders", Context.MODE_PRIVATE).getString(id, null)
                ?: throw TranscriptError("ရလဒ်ဖိုင်တွဲ ရှာမတွေ့ပါ")
            val folder = OutputFolder(context.contentResolver, Uri.parse(uri))
            val result = load(context, id) ?: run {
                failure = "Gemini ဖြင့် ဇာတ်ကြောင်းနှင့် မြင်ကွင်းများ ဖန်တီး၍ မရပါ — ပြန်ကြိုးစားပါ"
                val generated = generateRecap(GeminiClient(GeminiKey.read(context)), context.contentResolver,
                    folder, job, assessment)
                withContext(NonCancellable) {
                    db.withTransaction {
                        outputs.saveScript(generated.script)
                        outputs.replaceScenes(id, generated.scenes)
                    }
                }
                generated
            }
            active = active.copy(progressPercent = 85)
            jobs.update(active)
            failure = "ရလဒ်ဖိုင်များ သိမ်း၍ မရပါ — ဖိုင်တွဲခွင့်ပြုချက်ကို စစ်ပြီး ဆက်လုပ်ပါ"
            fun write(name: String, mime: String, text: String) {
                folder.stream(folder.file(name, mime)).bufferedWriter(Charsets.UTF_8).use { it.write(text) }
            }
            write("recap_script.txt", "text/plain", result.script.scriptText)
            val json = JSONArray()
            for (scene in result.scenes) {
                json.put(JSONObject().put("sceneId", scene.sceneId).put("startSec", scene.startSec)
                    .put("endSec", scene.endSec).put("summary", scene.summary)
                    .put("flowPrompt", scene.flowPrompt).put("keyframePath", scene.keyframePath))
            }
            write("scenes.json", "application/json", json.toString(2))
            jobs.update(active.copy(status = JobStatus.paused, currentStage = PipelineStage.narration, progressPercent = 0))
            Result.success()
        } catch (cancelled: CancellationException) {
            withContext(NonCancellable) { jobs.update(active.copy(status = JobStatus.paused)) }
            throw cancelled
        } catch (error: Exception) {
            val message = (error as? TranscriptError)?.message ?: failure
            jobs.update(active.copy(status = JobStatus.failed, transcriptNote = message))
            Result.failure(workDataOf("message" to message))
        }
    }

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val context = applicationContext
        val channel = "scripting"
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(channel, "ဇာတ်ကြောင်းရေးသားခြင်း", NotificationManager.IMPORTANCE_LOW))
        val notification = Notification.Builder(context, channel).setSmallIcon(android.R.drawable.stat_sys_upload)
            .setContentTitle("Hunter Recap").setContentText("ဇာတ်ကြောင်း ရေးသားနေသည်").setOngoing(true).build()
        return if (Build.VERSION.SDK_INT >= 29) {
            ForegroundInfo(id.hashCode(), notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else ForegroundInfo(id.hashCode(), notification)
    }

    companion object {
        fun canScript(job: RecapJob) = when (job.currentStage) {
            PipelineStage.transcription -> job.status == JobStatus.paused && job.progressPercent == 100
            PipelineStage.confidence_check, PipelineStage.script_and_scenes -> true
            PipelineStage.narration -> job.status == JobStatus.paused
            else -> false
        }

        fun selectable(context: Context) = HunterRecapDatabase.getInstance(context).jobs().observeJobs().map { jobs ->
            jobs.filter { it.currentStage == PipelineStage.subtitles || it.currentStage == PipelineStage.save_results ||
                canScript(it) || it.currentStage == PipelineStage.transcription ||
                (it.currentStage == PipelineStage.extraction && it.status == JobStatus.paused && it.progressPercent == 100) }
        }

        /** All jobs, newest first — for the job history screen. */
        fun observeAllJobs(context: Context) = HunterRecapDatabase.getInstance(context).jobs().observeJobs()

        suspend fun load(context: Context, jobId: String): RecapResult? {
            val outputs = HunterRecapDatabase.getInstance(context).outputs()
            val script = outputs.script(jobId) ?: return null
            return RecapResult(script, outputs.scenes(jobId)).takeIf { it.scenes.isNotEmpty() }
        }

        suspend fun loadNarration(context: Context, jobId: String): Narration? =
            HunterRecapDatabase.getInstance(context).outputs().narration(jobId)

        suspend fun enqueue(context: Context, jobId: String) {
            val request = OneTimeWorkRequestBuilder<RecapWorker>().setInputData(workDataOf("job" to jobId)).build()
            WorkManager.getInstance(context).enqueueUniqueWork("script-$jobId", ExistingWorkPolicy.KEEP, request).await()
        }
    }
}
