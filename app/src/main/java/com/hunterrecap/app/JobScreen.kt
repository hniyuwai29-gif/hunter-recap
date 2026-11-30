package com.hunterrecap.app

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hunterrecap.core.data.JobStatus
import com.hunterrecap.core.data.Narration
import com.hunterrecap.core.data.PipelineStage
import com.hunterrecap.core.data.RecapJob
import com.hunterrecap.core.media.ExtractionUpdate
import com.hunterrecap.core.media.ExtractionWorker
import com.hunterrecap.core.media.inspectVideo
import com.hunterrecap.core.recap.RecapResult
import com.hunterrecap.core.recap.RecapWorker
import com.hunterrecap.core.recap.deleteRecapJob
import com.hunterrecap.core.recap.totalOutputSize
import com.hunterrecap.core.transcript.GeminiKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val previewSaver = Saver<RecapJob?, Bundle>(
    save = { job ->
        job?.let {
            Bundle().apply {
                putString("id", it.jobId)
                putString("name", it.videoName)
                putString("uri", it.videoUri)
                putLong("duration", requireNotNull(it.videoDurationMs))
                putLong("size", it.videoSizeBytes ?: -1L)
            }
        }
    },
    restore = {
        RecapJob(
            jobId = requireNotNull(it.getString("id")),
            videoName = requireNotNull(it.getString("name")),
            videoUri = requireNotNull(it.getString("uri")),
            videoDurationMs = it.getLong("duration"),
            videoSizeBytes = it.getLong("size").takeIf { size -> size >= 0 }
        )
    }
)

@Composable
internal fun JobScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var video by rememberSaveable { mutableStateOf<String?>(null) }
    var workId by rememberSaveable { mutableStateOf<String?>(null) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var preview by rememberSaveable(stateSaver = previewSaver) { mutableStateOf<RecapJob?>(null) }
    var selectedJob by remember { mutableStateOf<RecapJob?>(null) }
    var showHistory by rememberSaveable { mutableStateOf(false) }
    var showSettings by rememberSaveable { mutableStateOf(false) }
    val update = workId?.let { id ->
        val updates = remember(id) { ExtractionWorker.updates(context.applicationContext, id) }
        updates.collectAsState(ExtractionUpdate()).value
    }
    val read = Intent.FLAG_GRANT_READ_URI_PERMISSION
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(uri, read)
                preview = null
                video = uri.toString()
                workId = null
                message = null
            } catch (error: SecurityException) {
                message = error.localizedMessage
            }
        }
    }
    LaunchedEffect(video, workId, preview == null) {
        val uri = video ?: return@LaunchedEffect
        if (workId == null && preview == null) {
            try {
                preview = inspectVideo(context, Uri.parse(uri))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                message = "ဗီဒီယိုကို ဖတ်၍ မရပါ — ဖိုင်ကို စစ်ပြီး ပြန်ရွေးပါ"
                video = null
            }
        }
    }
    val destination = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { tree ->
        val job = preview
        if (tree != null && job != null) {
            scope.launch {
                try {
                    context.contentResolver.takePersistableUriPermission(tree, read or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    workId = job.jobId
                    message = null
                    ExtractionWorker.enqueue(context, job, tree)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    workId = null
                    message = "ထုတ်ယူခြင်း စတင်၍ မရပါ — ပြန်လုပ်ပါ"
                }
            }
        }
    }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Hunter Recap", style = MaterialTheme.typography.headlineMedium)
        if (showSettings) {
            SettingsScreen { showSettings = false }
            return@Column
        }
        // Guidance when no Gemini key is saved yet: point at Settings instead
        // of letting the user discover it only after a failed transcription.
        KeyBanner(refreshKey = showSettings) { showSettings = true }
        TranscriptionControls(workId, onJobSelected = { selectedJob = it }, onOpenSettings = { showSettings = true })
        if (selectedJob == null && workId == null && preview == null) {
            Text("recap မရှိသေးဘူး — ဗီဒီယို ရွေးပြီး စလိုက်ပါ")
        }
        selectedJob?.let { job ->
            JobProgress(job)
            ResultsViewer(job)
        }
        Button(onClick = { showHistory = !showHistory }) {
            Text(if (showHistory) "မှတ်တမ်း ပိတ်ပါ" else "အရင်လုပ်ခဲ့တဲ့ recap တွေ")
        }
        if (showHistory) {
            JobHistorySection(onJobDeleted = { deletedId ->
                if (selectedJob?.jobId == deletedId) selectedJob = null
            })
        }
        Button(onClick = { pick.launch(arrayOf("video/*")) }, enabled = update == null || update.finished) {
            Text("ဗီဒီယို ရွေးပါ")
        }
        preview?.let { job ->
            Text(job.videoName, style = MaterialTheme.typography.titleMedium)
            Text("ကြာချိန်: " + DateUtils.formatElapsedTime(requireNotNull(job.videoDurationMs) / 1000))
            Text("ဖိုင် အရွယ်အစား: " + (job.videoSizeBytes?.let { Formatter.formatFileSize(context, it) } ?: "မသိပါ"))
            if (requireNotNull(job.videoDurationMs) >= 3_600_000L) {
                Text("ရုပ်ရှင် ရှည်သည် — လုပ်ချိန် ကြာနိုင်ပြီး ဘက်ထရီ ပိုကုန်နိုင်သည်။ နောက်အဆင့်များအတွက် Wi-Fi သုံးပါ။")
            }
            if (workId == null) {
                Text("အသံနှင့် ပုံများ သိမ်းမည့် folder ရွေးပါ (Movies သို့မဟုတ် အခြား folder)။")
                Button(onClick = { destination.launch(null) }) { Text("Folder ရွေးပြီး ထုတ်ယူပါ") }
            }
        }
        if (video != null && preview == null && workId == null) Text("ဗီဒီယို အချက်အလက် ဖတ်နေသည်…")
        update?.let {
            when {
                it.folder != null -> Text("ထုတ်ယူခြင်း ပြီးပါပြီ — အသံနှင့် keyframe ပုံများ သိမ်းပြီးပါပြီ")
                it.finished -> Text(it.error ?: "ထုတ်ယူခြင်း ရပ်သွားပါပြီ။")
                else -> Text("အသံနှင့် keyframe ထုတ်ယူနေသည် — ${it.percent}%")
            }
        }
        message?.let { Text(it) }
    }
}

@Composable
private fun JobHistorySection(onJobDeleted: (String) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val jobs by remember(context.applicationContext) {
        RecapWorker.observeAllJobs(context.applicationContext)
    }.collectAsState(emptyList())
    val totalSize by produceState<Long?>(null, jobs) {
        value = try {
            totalOutputSize(context.applicationContext)
        } catch (_: Exception) {
            null
        }
    }
    var viewing by remember { mutableStateOf<RecapJob?>(null) }
    var toDelete by remember { mutableStateOf<RecapJob?>(null) }
    var deleting by remember { mutableStateOf(false) }
    var deleteMessage by remember { mutableStateOf<String?>(null) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("အရင်လုပ်ခဲ့တဲ့ recap တွေ", style = MaterialTheme.typography.titleMedium)
        // Delegated properties do not smart-cast, so copy to a local first.
        val size = totalSize
        if (size == null) {
            Text("သိုလှောင်မှု တွက်ချက်နေသည်…")
        } else {
            Text("သိုလှောင်မှု စုစုပေါင်း — " + Formatter.formatFileSize(context, size))
        }
        if (jobs.isEmpty()) {
            Text("recap မရှိသေးဘူး")
        } else {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(jobs, key = { it.jobId }) { job ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(onClick = { viewing = job }) { Text(job.videoName) }
                        Text(
                            DateUtils.formatDateTime(
                                context, job.createdAt,
                                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME
                            ) + " · " + statusLabel(job.status)
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = { toDelete = job }, enabled = !deleting) { Text("ဖျက်မည်") }
                        }
                    }
                }
            }
        }
        // Re-find the viewed job in the live list so its progress stays current.
        val liveViewing = viewing?.let { selected -> jobs.find { it.jobId == selected.jobId } }
        liveViewing?.let { job ->
            JobProgress(job)
            ResultsViewer(job)
            Button(onClick = { viewing = null }) { Text("ပိတ်ပါ") }
        }
        deleteMessage?.let { Text(it) }
    }
    toDelete?.let { job ->
        AlertDialog(
            onDismissRequest = { if (!deleting) toDelete = null },
            title = { Text("ဖျက်မှာလား?") },
            text = { Text("“" + job.videoName + "” ကို ဖျက်လိုက်ရင် ရလဒ် ဖိုင်တွေ အကုန် ပျက်သွားမယ်။") },
            confirmButton = {
                TextButton(enabled = !deleting, onClick = {
                    deleting = true
                    scope.launch {
                        try {
                            deleteRecapJob(context.applicationContext, job.jobId)
                            if (viewing?.jobId == job.jobId) viewing = null
                            onJobDeleted(job.jobId)
                            deleteMessage = "ဖျက်ပြီးပါပြီ"
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            deleteMessage = "ဖျက်၍ မရပါ — ပြန်ကြိုးစားပါ"
                        } finally {
                            deleting = false
                            toDelete = null
                        }
                    }
                }) { Text("ဖျက်မည်") }
            },
            dismissButton = {
                TextButton(enabled = !deleting, onClick = { toDelete = null }) { Text("မဖျက်ဘူး") }
            }
        )
    }
}

@Composable
private fun KeyBanner(refreshKey: Boolean, onOpenSettings: () -> Unit) {
    val context = LocalContext.current.applicationContext
    // Re-check whenever the Settings screen closes (refreshKey flips back
    // to false) so the banner disappears right after a key is saved.
    val hasKey by produceState<Boolean?>(null, refreshKey) {
        value = withContext(Dispatchers.IO) {
            try {
                GeminiKey.hasKey(context)
            } catch (_: Exception) {
                null
            }
        }
    }
    if (hasKey == false) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Gemini API key မထည့်ထားသေးပါ — recap လုပ်ဖို့ key လိုပါတယ်။ Google AI Studio မှာ အခမဲ့ လုပ်လို့ရပါတယ်။")
            Button(onClick = onOpenSettings) { Text("Key ထည့်ရန်") }
        }
    }
}

private val progressStages = listOf(
    PipelineStage.extraction to "ဗီဒီယို ထုတ်ယူခြင်း",
    PipelineStage.transcription to "စာသားထုတ်ယူခြင်း",
    PipelineStage.script_and_scenes to "ဇာတ်ကြောင်း + မြင်ကွင်း",
    PipelineStage.narration to "အသံထုတ်ယူခြင်း",
    PipelineStage.subtitles to "စာတန်းထိုးဖန်တီးခြင်း",
    PipelineStage.save_results to "ပြီးစီးခြင်း"
)

private fun stageIndex(stage: PipelineStage?) = when (stage) {
    PipelineStage.extraction -> 0
    PipelineStage.transcription -> 1
    PipelineStage.confidence_check, PipelineStage.script_and_scenes -> 2
    PipelineStage.narration -> 3
    PipelineStage.subtitles -> 4
    PipelineStage.save_results -> 5
    null -> -1
}

private fun statusLabel(status: JobStatus) = when (status) {
    JobStatus.queued -> "စောင့်နေသည်"
    JobStatus.extracting -> "ထုတ်ယူနေသည်"
    JobStatus.transcribing -> "စာသားထုတ်နေသည်"
    JobStatus.scripting -> "ဇာတ်ကြောင်းရေးနေသည်"
    JobStatus.narrating -> "အသံထုတ်နေသည်"
    JobStatus.done -> "ပြီးစီးပါပြီ"
    JobStatus.paused -> "ခေတ္တရပ်ထားသည်"
    JobStatus.failed -> "မအောင်မြင်ပါ"
}

@Composable
private fun JobProgress(job: RecapJob) {
    val current = stageIndex(job.currentStage)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(job.videoName, style = MaterialTheme.typography.titleMedium)
        Text("အခြေအနေ — ${statusLabel(job.status)}")
        progressStages.forEachIndexed { index, (_, label) ->
            val mark = when {
                index < current || job.currentStage == PipelineStage.save_results -> "✓"
                index == current -> "▶"
                else -> "○"
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(mark)
                Column(Modifier.fillMaxWidth()) {
                    Text(label)
                    if (index == current && job.currentStage != PipelineStage.save_results) {
                        LinearProgressIndicator(progress = job.progressPercent / 100f, modifier = Modifier.fillMaxWidth())
                        Text("${job.progressPercent}%")
                    }
                }
            }
        }
        job.transcriptNote?.let { Text(it) }
    }
}

@Composable
private fun ResultsViewer(job: RecapJob) {
    if (job.currentStage != PipelineStage.subtitles && job.currentStage != PipelineStage.save_results) return
    val context = LocalContext.current.applicationContext
    val clipboard = LocalClipboardManager.current
    // Load script and narration together so the viewer can tell "still
    // loading" apart from "failed to load" instead of going blank.
    val loaded by produceState<Pair<RecapResult?, Narration?>?>(null, job.jobId, job.currentStage, job.status) {
        value = try {
            RecapWorker.load(context, job.jobId) to RecapWorker.loadNarration(context, job.jobId)
        } catch (_: Exception) {
            null to null
        }
    }
    // Delegated properties do not smart-cast, so copy to a local first.
    val pair = loaded
    if (pair == null) {
        Text("ရလဒ် ဖတ်နေသည်…")
        return
    }
    val (result, narration) = pair
    if (result == null && narration == null) {
        Text("ရလဒ် ဖတ်၍ မရပါ — ပြန်ကြိုးစားပါ")
        return
    }
    var copied by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(copied) {
        if (copied != null) {
            delay(2000)
            copied = null
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text("ရလဒ်", style = MaterialTheme.typography.titleMedium)
        result?.let { recap ->
            Text(recap.script.scriptText, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp))
            Button(onClick = {
                clipboard.setText(AnnotatedString(recap.script.scriptText))
                copied = "ဇာတ်ကြောင်း"
            }) { Text("ဇာတ်ကြောင်း ကူးယူမည်") }
            if (copied == "ဇာတ်ကြောင်း") Text("ကူးယူပြီးပါပြီ")
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                items(recap.scenes, key = { it.sceneId }) { scene ->
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("${scene.startSec} စက္ကန့် · ${scene.summary}")
                        Text("Flow အတွက် ဖော်ပြချက် — ${scene.flowPrompt}")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = {
                                clipboard.setText(AnnotatedString(scene.summary))
                                copied = scene.sceneId + "-summary"
                            }) { Text("အကျဉ်းချုပ် ကူးယူမည်") }
                            TextButton(onClick = {
                                clipboard.setText(AnnotatedString(scene.flowPrompt))
                                copied = scene.sceneId + "-prompt"
                            }) { Text("Flow prompt ကူးယူမည်") }
                        }
                        if (copied == scene.sceneId + "-summary" || copied == scene.sceneId + "-prompt") {
                            Text("ကူးယူပြီးပါပြီ")
                        }
                        val image by produceState<android.graphics.Bitmap?>(null, scene.keyframePath) {
                            value = withContext(Dispatchers.IO) {
                                val uri = Uri.parse(scene.keyframePath)
                                try {
                                    context.contentResolver.openInputStream(uri)?.use {
                                        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 4 })
                                    }
                                } catch (e: java.io.IOException) {
                                    null
                                } catch (e: SecurityException) {
                                    null
                                }
                            }
                        }
                        image?.let { Image(it.asImageBitmap(), scene.summary, Modifier.height(120.dp)) }
                            ?: Text("ကီးဖရိမ်ပုံ မပေါ်သေးပါ")
                    }
                }
            }
        }
        narration?.let {
            Text("အသံထွက် (Narration)", style = MaterialTheme.typography.titleMedium)
            NarrationPlayer(Uri.parse(it.audioPath), it.durationSec)
        }
        OutputFilesSection(job.jobId)
    }
}

@Composable
private fun NarrationPlayer(audioUri: Uri, durationSec: Double) {
    val context = LocalContext.current
    var playing by remember { mutableStateOf(false) }
    var prepared by remember { mutableStateOf(false) }
    var positionMs by remember { mutableStateOf(0) }
    var durationMs by remember { mutableStateOf((durationSec * 1000).toInt().coerceAtLeast(0)) }
    var error by remember { mutableStateOf<String?>(null) }
    val player = remember(audioUri) {
        MediaPlayer().apply {
            setOnCompletionListener {
                playing = false
                positionMs = 0
            }
            try {
                setDataSource(context, audioUri)
            } catch (e: Exception) {
                error = "အသံဖိုင် ဖွင့်၍ မရပါ"
            }
        }
    }
    LaunchedEffect(player) {
        try {
            withContext(Dispatchers.IO) { player.prepare() }
            prepared = true
            if (player.duration > 0) durationMs = player.duration
        } catch (e: Exception) {
            error = "အသံဖိုင် ဖွင့်၍ မရပါ"
        }
    }
    DisposableEffect(player) {
        onDispose {
            try {
                player.release()
            } catch (_: Exception) {
            }
        }
    }
    LaunchedEffect(playing, prepared) {
        while (playing && prepared) {
            positionMs = try {
                player.currentPosition
            } catch (_: Exception) {
                positionMs
            }
            delay(500)
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    if (!prepared) return@Button
                    try {
                        if (playing) {
                            player.pause()
                            playing = false
                        } else {
                            player.start()
                            playing = true
                        }
                    } catch (e: Exception) {
                        error = "အသံဖိုင် ဖွင့်၍ မရပါ"
                    }
                },
                enabled = prepared
            ) { Text(if (playing) "ရပ်ပါ" else "ဖွင့်နားထောင်ပါ") }
            Text(
                DateUtils.formatElapsedTime((positionMs / 1000).toLong()) + " / " +
                    DateUtils.formatElapsedTime((durationMs / 1000).toLong())
            )
        }
        Slider(
            value = positionMs.toFloat(),
            onValueChange = { positionMs = it.toInt() },
            onValueChangeFinished = {
                if (prepared) {
                    try {
                        player.seekTo(positionMs)
                    } catch (_: Exception) {
                    }
                }
            },
            valueRange = 0f..durationMs.toFloat().coerceAtLeast(1f),
            enabled = prepared
        )
        error?.let { Text(it) }
        if (!prepared && error == null) Text("အသံဖိုင် ဖွင့်နေသည်…")
    }
}

private data class OutputFile(val name: String, val uri: Uri, val sizeBytes: Long?)

private fun mimeFor(name: String) = when (name.substringAfterLast('.', "").lowercase()) {
    "mp3" -> "audio/mpeg"
    "srt" -> "application/x-subrip"
    "txt" -> "text/plain"
    "json" -> "application/json"
    "jpg", "jpeg" -> "image/jpeg"
    else -> "*/*"
}

private val fileOrder = listOf("recap_script.txt", "narration.mp3", "narration.srt", "scenes.json")

private suspend fun listOutputFiles(context: Context, jobId: String): List<OutputFile> =
    withContext(Dispatchers.IO) {
        val tree = context.getSharedPreferences("extracted-folders", Context.MODE_PRIVATE)
            .getString(jobId, null) ?: return@withContext emptyList()
        val treeUri = Uri.parse(tree)
        // The stored URI is the job folder's own document URI, so its children
        // are listed with its document ID — getTreeDocumentId would list the
        // parent tree root instead.
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            treeUri, DocumentsContract.getDocumentId(treeUri)
        )
        val cursor = context.contentResolver.query(
            childrenUri,
            arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID, Document.COLUMN_SIZE),
            null, null, null
        ) ?: return@withContext emptyList()
        cursor.use {
            val out = mutableListOf<OutputFile>()
            while (it.moveToNext()) {
                val name = it.getString(0) ?: continue
                val docId = it.getString(1) ?: continue
                val size = if (it.isNull(2)) null else it.getLong(2)
                out.add(OutputFile(name, DocumentsContract.buildDocumentUriUsingTree(treeUri, docId), size))
            }
            out.sortedWith(
                compareBy(
                    { file -> fileOrder.indexOf(file.name).takeIf { index -> index >= 0 } ?: Int.MAX_VALUE },
                    { it.name }
                )
            )
        }
    }

@Composable
private fun OutputFilesSection(jobId: String) {
    val context = LocalContext.current
    val files by produceState<List<OutputFile>>(emptyList(), jobId) {
        value = try {
            listOutputFiles(context.applicationContext, jobId)
        } catch (_: Exception) {
            emptyList()
        }
    }
    if (files.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("ဖိုင်များ", style = MaterialTheme.typography.titleMedium)
        files.forEach { file ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    file.name + (file.sizeBytes?.let { " — " + Formatter.formatFileSize(context, it) } ?: ""),
                    Modifier.weight(1f)
                )
                TextButton(onClick = {
                    val intent = Intent(Intent.ACTION_SEND).apply {
                        type = mimeFor(file.name)
                        putExtra(Intent.EXTRA_STREAM, file.uri)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    context.startActivity(Intent.createChooser(intent, "မျှဝေမည်"))
                }) { Text("မျှဝေမည်") }
            }
        }
    }
}
