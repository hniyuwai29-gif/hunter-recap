package com.hunterrecap.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.format.DateUtils
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.hunterrecap.core.data.RecapJob
import com.hunterrecap.core.media.ExtractionUpdate
import com.hunterrecap.core.media.ExtractionWorker
import com.hunterrecap.core.media.inspectVideo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { MaterialTheme { Surface { ExtractionScreen() } } }
    }
}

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
private fun ExtractionScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var video by rememberSaveable { mutableStateOf<String?>(null) }
    var workId by rememberSaveable { mutableStateOf<String?>(null) }
    var message by rememberSaveable { mutableStateOf<String?>(null) }
    var preview by rememberSaveable(stateSaver = previewSaver) { mutableStateOf<RecapJob?>(null) }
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
                message = error.localizedMessage ?: "Cannot read this video."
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
                    message = error.localizedMessage ?: "Cannot start extraction."
                }
            }
        }
    }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(stringResource(R.string.app_name), style = MaterialTheme.typography.headlineMedium)
        TranscriptionControls(workId)
        Button(onClick = { pick.launch(arrayOf("video/*")) }, enabled = update == null || update.finished) {
            Text("Choose video")
        }
        preview?.let { job ->
            Text(job.videoName, style = MaterialTheme.typography.titleMedium)
            Text("Duration: " + DateUtils.formatElapsedTime(requireNotNull(job.videoDurationMs) / 1000))
            Text("File size: " + (job.videoSizeBytes?.let { Formatter.formatFileSize(context, it) } ?: "Unknown"))
            if (requireNotNull(job.videoDurationMs) >= 3_600_000L) {
                Text("Long movie: processing can take a long time and use extra battery. Use Wi-Fi for later online steps.")
            }
            if (workId == null) {
                Text("Choose Movies or another writable folder for the audio and JPEGs.")
                Button(onClick = { destination.launch(null) }) { Text("Choose folder and extract") }
            }
        }
        if (video != null && preview == null && workId == null) Text("Reading video details…")
        update?.let {
            when {
                it.folder != null -> Text("Extraction complete. Audio and keyframes saved in " +
                    android.provider.DocumentsContract.getDocumentId(Uri.parse(it.folder)))
                it.finished -> Text(it.error ?: "Extraction stopped.")
                else -> Text("Extracting audio and keyframes: ${it.percent}%")
            }
        }
        message?.let { Text(it) }
    }
}
