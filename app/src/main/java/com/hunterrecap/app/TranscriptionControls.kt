package com.hunterrecap.app

import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import com.hunterrecap.core.subtitles.SubtitleWorker
import com.hunterrecap.core.recap.RecapWorker
import com.hunterrecap.core.data.JobStatus
import com.hunterrecap.core.data.PipelineStage
import com.hunterrecap.core.data.RecapJob
import com.hunterrecap.core.transcript.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun TranscriptionControls(
    currentId: String?,
    onJobSelected: (RecapJob?) -> Unit = {},
    onOpenSettings: () -> Unit = {}
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val links = LocalUriHandler.current
    var notice by remember { mutableStateOf<String?>(null) }
    Button(onClick = onOpenSettings) { Text("ဆက်တင်") }
    notice?.let { Text(it) }
    val jobs by remember(context) { RecapWorker.selectable(context) }.collectAsState(emptyList())
    var selected by rememberSaveable(currentId) { mutableStateOf(currentId) }
    val job = jobs.find { it.jobId == selected } ?: jobs.firstOrNull() ?: return
    LaunchedEffect(job) { onJobSelected(job) }
    var menu by remember { mutableStateOf(false) }
    TextButton(onClick = { menu = true }) { Text("အသံမှတ်တမ်း · ${job.videoName}") }
    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
        jobs.forEach {
            DropdownMenuItem(text = { Text(it.videoName) }, onClick = { selected = it.jobId; menu = false })
        }
    }
    if (job.currentStage == PipelineStage.save_results) {
        Text("စာတန်းထိုးဖိုင် သိမ်းပြီးပါပြီ — narration.srt")
        return
    }
    if (job.currentStage == PipelineStage.subtitles) {
        job.transcriptNote?.let { Text(it) }
        Button(onClick = {
            scope.launch {
                try {
                    SubtitleWorker.enqueue(context, job.jobId)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    notice = "စာတန်းထိုး ဖန်တီးမှုကို စတင်၍ မရပါ"
                }
            }
        }) { Text("စာတန်းထိုး ဖန်တီးပါ") }
        return
    }
    if (RecapWorker.canScript(job)) {
        key(job.jobId) { RecapControls(job) }
        return
    }
    val transcription = job.currentStage == PipelineStage.transcription
    when {
        job.status == JobStatus.transcribing -> Text("စာသားထုတ်နေသည် — ${job.progressPercent}%")
        else -> {
            job.transcriptNote?.let {
                Text(it)
                if (it == MISSING_KEY) TextButton(onClick = { links.openUri(AI_STUDIO) }) { Text("Google AI Studio မှာ key လုပ်ရန်") }
            }
            Button(onClick = {
                scope.launch {
                    try {
                        TranscriptionWorker.enqueue(context, job.jobId)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        notice = "စာသားထုတ်ယူမှု စတင်၍ မရပါ — ပြန်လုပ်ပါ"
                    }
                }
            }) { Text(if (transcription) "စာသားထုတ်ယူမှု ဆက်လုပ်ပါ" else "Gemini ဖြင့် စာသားထုတ်ယူပါ") }
        }
    }
}
