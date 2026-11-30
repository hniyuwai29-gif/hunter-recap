package com.hunterrecap.app

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.hunterrecap.core.data.NarrationVoice
import com.hunterrecap.core.narration.NarrationSettings
import com.hunterrecap.core.transcript.AI_STUDIO
import com.hunterrecap.core.transcript.AudioChunkSettings
import com.hunterrecap.core.transcript.GeminiKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SettingsScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var notice by remember { mutableStateOf<String?>(null) }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        TextButton(onClick = onBack) { Text("← ပြန်သွားမည်") }
        Text("ဆက်တင်", style = MaterialTheme.typography.headlineMedium)
        KeySection { notice = it }
        VoiceSetting()
        ChunkMinutesSetting()
        AboutSection()
        notice?.let { Text(it) }
    }
}

@Composable
private fun KeySection(onNotice: (String) -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val links = LocalUriHandler.current
    var draft by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    // Re-read the key status after every save/delete so the status line and
    // the Save button label refresh immediately instead of staying stale
    // until the screen is reopened.
    var keyVersion by remember { mutableStateOf(0) }
    val hasKey by produceState<Boolean?>(null, context, keyVersion) {
        value = withContext(Dispatchers.IO) {
            try {
                GeminiKey.hasKey(context)
            } catch (_: Exception) {
                null
            }
        }
    }
    Text("Gemini API key", style = MaterialTheme.typography.titleMedium)
    Text(
        when (hasKey) {
            true -> "Key သိမ်းထားပြီး — key အပြည့်အစုံကို ဒီမှာ မပြပါ။"
            false -> "Key မထည့်ထားသေးပါ — key မရှိရင် recap လုပ်လို့ မရပါ။"
            null -> "Key အခြေအနေ စစ်နေသည်…"
        }
    )
    Text("Key ကို Google AI Studio မှာ အခမဲ့ လုပ်လို့ရပါတယ် — အောက်က link ကနေ key ယူပြီး ဒီမှာ paste လုပ်ပါ။")
    TextButton(onClick = { links.openUri(AI_STUDIO) }) { Text("Google AI Studio") }
    OutlinedTextField(value = draft, onValueChange = { draft = it }, singleLine = true,
        label = { Text("Gemini API key") }, visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
        modifier = Modifier.fillMaxWidth())
    if (failed) Text("Key ကို ဖုန်းထဲတွင် မသိမ်းနိုင်ပါ — ပြန်လုပ်ပါ")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(enabled = draft.isNotBlank() && !saving, onClick = {
            saving = true
            scope.launch {
                try {
                    GeminiKey.save(context, draft)
                    draft = ""
                    failed = false
                    keyVersion++
                    onNotice("Key သိမ်းပြီးပါပြီ")
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    failed = true
                } finally {
                    saving = false
                }
            }
        }) { Text(if (hasKey == true) "Key ပြင်မည်" else "Key သိမ်းမည်") }
        if (hasKey == true) {
            TextButton(enabled = !saving, onClick = { confirmDelete = true }) { Text("Key ဖျက်မည်") }
        }
    }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { if (!saving) confirmDelete = false },
            title = { Text("Key ဖျက်မှာလား?") },
            text = { Text("Gemini API key ကို ဖုန်းထဲက ဖျက်လိုက်ရင် recap လုပ်လို့ မရတော့ပါ — key အသစ် ပြန်ထည့်မှ ရမယ်။") },
            confirmButton = {
                TextButton(enabled = !saving, onClick = {
                    saving = true
                    scope.launch {
                        try {
                            GeminiKey.delete(context)
                            failed = false
                            keyVersion++
                            onNotice("Key ဖျက်ပြီးပါပြီ")
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Exception) {
                            failed = true
                        } finally {
                            saving = false
                            confirmDelete = false
                        }
                    }
                }) { Text("ဖျက်မည်") }
            },
            dismissButton = {
                TextButton(enabled = !saving, onClick = { confirmDelete = false }) { Text("မဖျက်ဘူး") }
            }
        )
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
    Text("ဇာတ်ကြောင်းဖတ်မည့် အသံ", style = MaterialTheme.typography.titleMedium)
    if (selected == null && error == null) Text("ဖတ်နေသည်…")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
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
    }
    error?.let { Text(it) }
}

@Composable
private fun ChunkMinutesSetting() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var selected by remember { mutableStateOf<Int?>(null) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(context) {
        try {
            selected = AudioChunkSettings.minutes(context)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            error = "သိမ်းထားသော ရွေးချယ်မှုကို ဖတ်၍ မရပါ — ပြန်ရွေးပါ"
        }
    }
    Text("အသံ အပိုင်းခွဲခြင်း", style = MaterialTheme.typography.titleMedium)
    Text("ဗီဒီယို အသံကို ဘယ်နှမိနစ် တစ်ပိုင်းစီ ခွဲပြီး Gemini ကို ပို့မလဲ — ပုံသေ ${AudioChunkSettings.DEFAULT_MINUTES} မိနစ်။ နောက် စာသားထုတ်ယူမှုမှ စပြီး အသုံးပြုမယ်။")
    if (selected == null && error == null) Text("ဖတ်နေသည်…")
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        AudioChunkSettings.CHOICES.forEach { minutes ->
            FilterChip(selected = selected == minutes, enabled = !saving && (selected != null || error != null),
                label = { Text("$minutes မိနစ်") }, onClick = {
                    saving = true
                    scope.launch {
                        try {
                            AudioChunkSettings.save(context, minutes)
                            selected = minutes
                            error = null
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (e: Exception) {
                            error = "ရွေးချယ်မှုကို သိမ်း၍ မရပါ"
                        } finally {
                            saving = false
                        }
                    }
                })
        }
    }
    error?.let { Text(it) }
}

@Composable
private fun AboutSection() {
    val context = LocalContext.current
    val links = LocalUriHandler.current
    val version = remember(context) { appVersion(context) }
    Text("App အကြောင်း", style = MaterialTheme.typography.titleMedium)
    Text("Hunter Recap — ဗီဒီယိုတစ်ခု ရွေးပြီး တစ်ချက်နှိပ်ရုံနဲ့ မြန်မာ recap အစုံ ရတဲ့ app။")
    Text("Version $version")
    TextButton(onClick = { links.openUri(AI_STUDIO) }) { Text("Google AI Studio — API key လုပ်ရန်") }
}

@Suppress("DEPRECATION")
private fun appVersion(context: Context): String = try {
    context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "မသိပါ"
} catch (_: Exception) {
    "မသိပါ"
}
