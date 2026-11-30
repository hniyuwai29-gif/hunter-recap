package com.hunterrecap.core.transcript

import android.util.Base64
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject

internal class GeminiClient(private val key: String) {
    private val host = "https://generativelanguage.googleapis.com"
    private val model = "gemini-3.1-flash-lite"
    private val json = "application/json".toMediaType()

    private fun google(path: String): Request.Builder {
        if (key.any { it.code !in 33..126 }) throw TranscriptError(INVALID_KEY)
        return Request.Builder().url(host + path).header("x-goog-api-key", key)
    }

    private suspend fun <T> send(request: Request, read: (Response) -> T): T =
        suspendCancellableCoroutine { continuation ->
            val call = http.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    continuation.resumeWithException(e)
                }

                override fun onResponse(call: Call, response: Response) {
                    try {
                        val result = response.use {
                            if (!it.isSuccessful) {
                                val message = when (it.code) {
                                    401, 403 -> INVALID_KEY
                                    429 -> RATE_LIMIT
                                    400 -> if ("API_KEY_INVALID" in it.body?.string().orEmpty()) INVALID_KEY
                                           else "Gemini က တောင်းဆိုချက်ကို လက်မခံပါ (400)"
                                    else -> "Gemini သို့ ပို့၍ မရပါ (HTTP ${it.code})"
                                }
                                throw TranscriptError(message)
                            }
                            read(it)
                        }
                        continuation.resume(result)
                    } catch (error: Exception) {
                        continuation.resumeWithException(error)
                    }
                }
            })
        }

    private suspend fun uploaded(chunk: Chunk): JSONObject {
        val start = google("/upload/v1beta/files")
            .header("X-Goog-Upload-Protocol", "resumable")
            .header("X-Goog-Upload-Command", "start")
            .header("X-Goog-Upload-Header-Content-Length", chunk.file.length().toString())
            .header("X-Goog-Upload-Header-Content-Type", chunk.mime)
            .post("""{"file":{"display_name":"audio chunk"}}""".toRequestBody(json))
        val session = send(start.build()) { requireNotNull(it.header("X-Goog-Upload-URL")).toHttpUrl() }
        require(session.isHttps && (session.host == "googleapis.com" || session.host.endsWith(".googleapis.com")))
        val upload = Request.Builder().url(session)
            .header("X-Goog-Upload-Command", "upload, finalize").header("X-Goog-Upload-Offset", "0")
            .post(chunk.file.asRequestBody(chunk.mime.toMediaType()))
        var file = send(upload.build()) { JSONObject(it.body!!.string()).getJSONObject("file") }
        val name = file.getString("name")
        require(Regex("files/[A-Za-z0-9_-]+").matches(name))
        repeat(60) {
            when (file.optString("state")) {
                "ACTIVE" -> return JSONObject().put("fileData", JSONObject()
                    .put("mimeType", chunk.mime).put("fileUri", file.getString("uri")))
                "PROCESSING" -> delay(2000)
                else -> throw TranscriptError("Gemini မှ အသံဖိုင် ပြင်ဆင်၍ မရပါ")
            }
            file = send(google("/v1beta/$name").build()) { JSONObject(it.body!!.string()) }
        }
        throw TranscriptError("အသံဖိုင် ပြင်ဆင်ချိန် ကြာနေပါသည် — ပြန်လုပ်ပါ")
    }

    suspend fun transcribe(chunk: Chunk): String {
        val audio = if (chunk.file.length() <= 4L * 1024 * 1024) {
            JSONObject().put("inlineData", JSONObject().put("mimeType", chunk.mime)
                .put("data", Base64.encodeToString(chunk.file.readBytes(), Base64.NO_WRAP)))
        } else uploaded(chunk)
        val prompt = "Transcribe audible speech verbatim in its original language. Preserve Burmese script. " +
            "Return a JSON object with a single string field text. Use an empty string for no speech."
        val parts = JSONArray().put(JSONObject().put("text", prompt)).put(audio)
        return (generateJson(parts).get("text") as String).trim()
    }

    suspend fun generateJson(parts: JSONArray): JSONObject {
        val payload = JSONObject().put("contents", JSONArray().put(JSONObject().put("parts", parts)))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json"))
        val request = google("/v1beta/models/$model:generateContent").post(payload.toString().toRequestBody(json))
        return send(request.build()) {
            val candidate = JSONObject(it.body!!.string()).getJSONArray("candidates").getJSONObject(0)
            check(candidate.optString("finishReason") == "STOP")
            val output = candidate.getJSONObject("content").getJSONArray("parts")
            val text = buildString {
                for (i in 0 until output.length()) {
                    val part = output.getJSONObject(i)
                    if (!part.optBoolean("thought")) append(part.optString("text"))
                }
            }
            JSONObject(text)
        }
    }

    companion object {
        private val http = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).readTimeout(4, TimeUnit.MINUTES)
            .writeTimeout(3, TimeUnit.MINUTES).callTimeout(5, TimeUnit.MINUTES).build()
    }
}
