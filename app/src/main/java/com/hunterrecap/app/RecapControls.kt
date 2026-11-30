package com.hunterrecap.app

import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.hunterrecap.core.data.*
import com.hunterrecap.core.recap.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun RecapControls(job: RecapJob) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var error by remember { mutableStateOf<String?>(null) }
    var result by remember { mutableStateOf<RecapResult?>(null) }
    val ready = job.currentStage == PipelineStage.narration
    LaunchedEffect(ready, job.status, job.progressPercent) {
        if (ready || job.progressPercent == 85 || job.status == JobStatus.failed) {
            try {
                result = RecapWorker.load(context, job.jobId)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                error = "သိမ်းထားသော ဇာတ်ကြောင်းကို ဖတ်၍ မရပါ"
            }
        }
    }
    job.transcriptConfidence?.let {
        Text(if (it == TranscriptConfidence.low) "အသံမှတ်တမ်း ယုံကြည်ရမှု — နိမ့်" else "အသံမှတ်တမ်း ယုံကြည်ရမှု — မြင့်")
        if (it == TranscriptConfidence.low) Text(LOW_WARNING)
    }
    if (job.status == JobStatus.failed) job.transcriptNote?.let { Text(it) }
    when {
        ready -> {
            Text("ဇာတ်ကြောင်း သိမ်းပြီးပါပြီ — အသံသွင်းရန် အသင့်ဖြစ်ပါပြီ")
            if (job.status == JobStatus.narrating) {
                Text("အသံထုတ်နေသည် — ${job.progressPercent}%")
            } else {
                job.transcriptNote?.let { Text(it) }
                Button(onClick = {
                    scope.launch {
                        try {
                            error = null
                            NarrationWorker.enqueue(context, job.jobId)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (e: Exception) {
                            error = "အသံထုတ်ယူမှု စတင်၍ မရပါ"
                        }
                    }
                }) {
                    Text("Narration အသံ ထုတ်ပါ")
                }
            }
        }
        job.status == JobStatus.scripting -> Text("ဇာတ်ကြောင်း ပြင်ဆင်နေသည် — ${job.progressPercent}%")
        else -> Button(onClick = {
            scope.launch {
                try {
                    error = null
                    RecapWorker.enqueue(context, job.jobId)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    error = "ဇာတ်ကြောင်းရေးသားမှု စတင်၍ မရပါ"
                }
            }
        }) {
            Text(if (job.currentStage == PipelineStage.transcription) "ဇာတ်ကြောင်း ဖန်တီးပါ" else "ဇာတ်ကြောင်းရေးသားမှု ဆက်လုပ်ပါ")
        }
    }
    error?.let { Text(it) }
    result?.let { recap ->
        Text(recap.script.scriptText, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 24.sp))
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            items(recap.scenes, key = { it.sceneId }) { scene ->
                Column {
                    Text("${scene.startSec} စက္ကန့် · ${scene.summary}")
                    Text("Flow အတွက် ဖော်ပြချက် — ${scene.flowPrompt}")
                    val image by produceState<android.graphics.Bitmap?>(null, scene.keyframePath) {
                        value = withContext(Dispatchers.IO) {
                            val uri = Uri.parse(scene.keyframePath)
                            try {
                                context.contentResolver.openInputStream(uri)?.use {
                                    BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = 4 })
                                }
                            } catch (e: java.io.IOException) { null }
                            catch (e: SecurityException) { null }
                        }
                    }
                    image?.let { Image(it.asImageBitmap(), scene.summary, Modifier.height(120.dp)) }
                        ?: Text("ကီးဖရိမ်ပုံ မပေါ်သေးပါ")
                }
            }
        }
    }
}
