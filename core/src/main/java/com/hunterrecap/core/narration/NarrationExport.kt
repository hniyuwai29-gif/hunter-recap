package com.hunterrecap.core.narration

import android.content.Context
import android.net.Uri
import androidx.room.withTransaction
import com.hunterrecap.core.data.*
import com.hunterrecap.core.media.OutputFolder
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

object NarrationSettings {
    suspend fun voice(context: Context): NarrationVoice {
        val value = HunterRecapDatabase.getInstance(context).settings().value(SettingKey.narration_voice)
        return if (value == null) NarrationVoice.nilar else NarrationVoice.entries.find { it.name == value }
            ?: error("အသံရွေးချယ်မှု မမှန်ပါ — Settings တွင် နီလာ သို့မဟုတ် သီဟကို ရွေးပါ")
    }

    suspend fun save(context: Context, voice: NarrationVoice) {
        HunterRecapDatabase.getInstance(context).settings().save(Setting(SettingKey.narration_voice, voice.name))
    }
}

internal suspend fun exportNarration(
    context: Context, jobId: String, synthesize: suspend (String, String) -> AudioPart
) = withContext(Dispatchers.IO) {
    val db = HunterRecapDatabase.getInstance(context)
    val job = requireNotNull(db.jobs().get(jobId))
    if (job.currentStage != PipelineStage.narration) return@withContext
    var active = job.copy(status = JobStatus.narrating, progressPercent = 0)
    var note = "ဇာတ်ကြောင်းစာသား မတွေ့ပါ — ဇာတ်ကြောင်းကို အရင်ဖန်တီးပါ"
    try {
        db.jobs().update(active)
        val script = db.outputs().script(jobId)?.scriptText
        require(!script.isNullOrBlank())
        note = "Settings တွင် နီလာ သို့မဟုတ် သီဟအသံကို ရွေးပါ"
        val voice = NarrationSettings.voice(context)
        val name = when (voice) {
            NarrationVoice.nilar -> "my-MM-NilarNeural"
            NarrationVoice.thiha -> "my-MM-ThihaNeural"
        }
        note = "အသံဖိုင် သိမ်း၍ မရပါ — ဖိုင်တွဲခွင့်ပြုချက်နှင့် နေရာလွတ်ကို စစ်ပါ"
        val uri = context.getSharedPreferences("extracted-folders", Context.MODE_PRIVATE).getString(jobId, null)
        val folder = OutputFolder(context.contentResolver, Uri.parse(requireNotNull(uri)))
        val parts = NarrationParts(File(context.noBackupFilesDir, "narration/$jobId"), script, name)
        parts.prepare({ text ->
            note = "အသံထုတ်ယူမှု ရပ်သွားပါသည် — ဆက်သွယ်မှုကို စစ်ပြီး ဆက်လုပ်ပါ"
            val part = synthesize(text, name)
            note = "အသံအပိုင်း သိမ်း၍ မရပါ — နေရာလွတ်ကို စစ်ပါ"
            part
        }) { percent ->
            active = active.copy(progressPercent = percent)
            db.jobs().update(active)
        }
        note = "အသံဖိုင်များ ပေါင်း၍ မရပါ — ဖိုင်တွဲခွင့်ပြုချက်ကို စစ်ပြီး ဆက်လုပ်ပါ"
        val audio = folder.file("narration.mp3", "audio/mpeg")
        val metadata = folder.file("narration.words.json", "application/json")
        val duration = folder.stream(audio).use { mp3 ->
            folder.stream(metadata).use { words -> parts.join(mp3, words) }
        }
        db.withTransaction {
            db.outputs().saveNarration(Narration(jobId, audio.toString(), voice, duration))
            db.jobs().update(job.copy(status = JobStatus.paused, currentStage = PipelineStage.subtitles, progressPercent = 0))
        }
    } catch (cancelled: CancellationException) {
        withContext(NonCancellable) { db.jobs().update(active.copy(status = JobStatus.paused)) }
        throw cancelled
    } catch (error: Exception) {
        db.jobs().update(active.copy(status = JobStatus.paused, transcriptNote = note))
    }
}
