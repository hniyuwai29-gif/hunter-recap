package com.hunterrecap.app

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import com.hunterrecap.core.subtitles.SubtitleWorker
import com.hunterrecap.core.recap.RecapWorker
import com.hunterrecap.core.narration.NarrationSettings
import com.hunterrecap.core.data.NarrationVoice
import com.hunterrecap.core.data.JobStatus
import com.hunterrecap.core.data.PipelineStage
import com.hunterrecap.core.data.RecapJob
import com.hunterrecap.core.transcript.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun TranscriptionControls(currentId: String?, onJobSelected: (RecapJob?) -> Unit = {}) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val links = LocalUriHandler.current
    var settings by rememberSaveable { mutableStateOf(false) }
    var notice by remember { mutableStateOf<String?>(null) }
    Button(onClick = { settings = true }) { Text("Settings") }
    if (settings) {
        var draft by remember { mutableStateOf("") }
        var saving by remember { mutableStateOf(false) }
        var failed by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { if (!saving) settings = false },
            title = { Text("Settings") },
            text = {
                Column {
                    OutlinedTextField(value = draft, onValueChange = { draft = it }, singleLine = true,
                        label = { Text("Gemini API key") }, visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                    TextButton(onClick = { links.openUri(AI_STUDIO) }) { Text("Google AI Studio") }
                    VoiceSetting()
                    if (failed) Text("Key ကို ဖုန်းထဲတွင် မသိမ်းနိုင်ပါ — ပြန်လုပ်ပါ")
                }
            },
            confirmButton = {
                TextButton(enabled = draft.isNotBlank() && !saving, onClick = {
                    saving = true
                    scope.launch {
                        try {
                            GeminiKey.save(context, draft)
                            draft = ""
                            settings = false
                            notice = "Key သိမ်းပြီးပါပြီ"
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            failed = true
                        } finally {
                            saving = false
                        }
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(enabled = !saving, onClick = { settings = false }) { Text("Cancel") } }
        )
    }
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
        job.status == JobStatus.transcribing -> Text("Transcribing: ${job.progressPercent}%")
        else -> {
            job.transcriptNote?.let {
                Text(it)
                if (it == MISSING_KEY) TextButton(onClick = { links.openUri(AI_STUDIO) }) { Text(AI_STUDIO) }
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
            }) { Text(if (transcription) "Resume transcription" else "Transcribe with Gemini") }
        }
    }
}

@Composable
private fun VoiceSetting() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf<NarrationVoice?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(context) {
        try {
            selected = NarrationSettings.voice(context)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            error = "သိမ်းထားသော အသံကို ဖတ်၍ မရပါ — အသံပြန်ရွေးပါ"
        }
    }
    Text("ဇာတ်ကြောင်းဖတ်မည့် အသံ")
    NarrationVoice.entries.forEach { voice ->
        val name = if (voice == NarrationVoice.nilar) "နီလာ" else "သီဟ"
        FilterChip(selected = selected == voice, enabled = !saving && (selected != null || error != null),
            label = { Text(name) }, onClick = {
                saving = true
                scope.launch {
                    try {
                        NarrationSettings.save(context, voice)
                        selected = voice
                        error = null
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (e: Exception) {
                        error = "အသံရွေးချယ်မှုကို သိမ်း၍ မရပါ"
                    } finally {
                        saving = false
                    }
                }
            })
    }
    error?.let { Text(it) }
}
