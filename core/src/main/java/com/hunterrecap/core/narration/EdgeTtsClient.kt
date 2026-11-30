package com.hunterrecap.core.narration

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.security.SecureRandom
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * Live Microsoft Edge text-to-speech client (free, no API key).
 *
 * A Kotlin/OkHttp port of the Hunter Recap web tool's edge_tts_client.py,
 * which itself follows the public edge_tts library (rany2/edge-tts).
 * Direct TLS connection to speech.platform.bing.com — no proxy (the Python
 * tool's hatch-egress-proxy is sandbox-only and must not be used on Android).
 *
 * Protocol, mirroring edge_tts_client.py exactly:
 * - WSS handshake with TrustedClientToken + ConnectionId + Sec-MS-GEC +
 *   Sec-MS-GEC-Version query params and the WSS_HEADERS (random muid Cookie,
 *   Edge Origin, Chrome/Edge User-Agent); expect HTTP 101.
 * - speech.config JSON (audio-24khz-48kbitrate-mono-mp3, word boundaries on),
 *   then the SSML message (my-MM, voice name, XML-escaped text).
 * - Text frames carry a `Path:` header: audio.metadata holds WordBoundary
 *   entries (text, Offset, Duration in 100 ns ticks); turn.end ends the
 *   session. Binary frames: first 2 bytes big-endian = header length, audio
 *   follows after 2 + headerLength. The MP3 bytes are returned unchanged —
 *   NarrationParts validates them as 24 kHz / 48 kbps mono MPEG-2 Layer III.
 */
internal object EdgeTtsClient {
    private const val BASE_URL = "speech.platform.bing.com/consumer/speech/synthesize/readaloud"
    private const val CHROMIUM_MAJOR_VERSION = "143"
    private const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36" +
        " (KHTML, like Gecko) Chrome/$CHROMIUM_MAJOR_VERSION.0.0.0 Safari/537.36" +
        " Edg/$CHROMIUM_MAJOR_VERSION.0.0.0"
    private const val ORIGIN = "chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold"

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(30, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    /**
     * Synthesizes one script chunk to MP3 with word boundaries.
     * Retries once after a clock-skew adjustment when the handshake fails
     * and the server supplied a `Date` header (mirrors the edge_tts DRM
     * clock-skew handling). Throws IOException with a Burmese message on
     * failure; callers record it as the job note.
     */
    suspend fun synthesize(text: String, voice: String): AudioPart {
        var lastFailure: IOException? = null
        repeat(2) { attempt ->
            try {
                val result = withTimeoutOrNull(180_000) { synthesizeOnce(text, voice) }
                if (result != null) return result
                lastFailure = IOException("Edge TTS မှ အသံပြန်မလာပါ — အင်တာနက်ကို စစ်ပြီး ပြန်ကြိုးစားပါ")
            } catch (e: HandshakeException) {
                lastFailure = IOException("Edge TTS နှင့် ချိတ်ဆက်၍ မရပါ — အင်တာနက်ကို စစ်ပြီး ပြန်ကြိုးစားပါ", e)
                val serverDate = e.serverDateSeconds
                if (attempt == 0 && serverDate != null) {
                    EdgeTtsDrm.adjustClockSkewSeconds(serverDate - System.currentTimeMillis() / 1000.0)
                    return@repeat
                }
                throw lastFailure
            }
            // withTimeoutOrNull turns a timeout into null (retried above); a
            // genuine cancellation still propagates as CancellationException.
        }
        throw lastFailure ?: IOException("Edge TTS နှင့် ချိတ်ဆက်၍ မရပါ")
    }

    private class HandshakeException(
        message: String,
        val serverDateSeconds: Double?,
        cause: Throwable?
    ) : IOException(message, cause)

    private suspend fun synthesizeOnce(text: String, voice: String): AudioPart =
        suspendCancellableCoroutine { continuation ->
            val connectionId = UUID.randomUUID().toString().replace("-", "")
            val url = "wss://$BASE_URL/edge/v1" +
                "?TrustedClientToken=${EdgeTtsDrm.TRUSTED_CLIENT_TOKEN}" +
                "&ConnectionId=$connectionId" +
                "&Sec-MS-GEC=${EdgeTtsDrm.generateSecMsGec()}" +
                "&Sec-MS-GEC-Version=${EdgeTtsDrm.SEC_MS_GEC_VERSION}"
            val request = Request.Builder().url(url)
                .header("Pragma", "no-cache")
                .header("Cache-Control", "no-cache")
                .header("Origin", ORIGIN)
                .header("User-Agent", USER_AGENT)
                .header("Accept-Encoding", "gzip, deflate, br, zstd")
                .header("Accept-Language", "en-US,en;q=0.9")
                .header("Cookie", "muid=${generateMuid()};")
                .build()
            val audio = ByteArrayOutputStream()
            val words = mutableListOf<Word>()
            var completed = false
            val listener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    val timestamp = edgeTimestamp()
                    val config = "X-Timestamp:$timestamp\r\n" +
                        "Content-Type:application/json; charset=utf-8\r\n" +
                        "Path:speech.config\r\n\r\n" +
                        "{\"context\":{\"synthesis\":{\"audio\":{\"metadataoptions\":" +
                        "{\"sentenceBoundaryEnabled\":\"false\",\"wordBoundaryEnabled\":\"true\"}," +
                        "\"outputFormat\":\"audio-24khz-48kbitrate-mono-mp3\"}}}}"
                    val requestId = UUID.randomUUID().toString().replace("-", "")
                    val ssml = "<speak version=\"1.0\" xmlns=\"http://www.w3.org/2001/10/synthesis\" " +
                        "xmlns:mstts=\"http://www.w3.org/2001/mstts\" xml:lang=\"my-MM\">" +
                        "<voice name=\"$voice\">${escapeXml(text)}</voice></speak>"
                    val message = "X-RequestId:$requestId\r\n" +
                        "Content-Type:application/ssml+xml\r\n" +
                        "X-Timestamp:$timestamp\r\n" +
                        "Path:ssml\r\n\r\n$ssml"
                    webSocket.send(config)
                    webSocket.send(message)
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    val path = text.lineSequence()
                        .firstOrNull { it.startsWith("Path:") }
                        ?.removePrefix("Path:")?.trim() ?: return
                    when (path) {
                        "audio.metadata" -> {
                            val body = text.substringAfter("\r\n\r\n", "")
                            if (body.isNotEmpty()) {
                                try {
                                    val metadata = JSONObject(body).optJSONArray("Metadata") ?: JSONArray()
                                    for (i in 0 until metadata.length()) {
                                        val entry = metadata.getJSONObject(i)
                                        if (entry.optString("Type") == "WordBoundary") {
                                            val data = entry.getJSONObject("Data")
                                            words.add(
                                                Word(
                                                    data.getString("text"),
                                                    data.getLong("Offset"),
                                                    data.getLong("Duration")
                                                )
                                            )
                                        }
                                    }
                                } catch (_: Exception) {
                                    // Ignore malformed metadata, like the Python client.
                                }
                            }
                        }
                        "turn.end" -> {
                            if (!completed) {
                                completed = true
                                webSocket.close(1000, null)
                                continuation.resume(AudioPart(audio.toByteArray(), words))
                            }
                        }
                    }
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    val payload = bytes.toByteArray()
                    if (payload.size < 2) return
                    val headerLength = ((payload[0].toInt() and 0xFF) shl 8) or
                        (payload[1].toInt() and 0xFF)
                    if (payload.size > 2 + headerLength) {
                        audio.write(payload, 2 + headerLength, payload.size - 2 - headerLength)
                    }
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    if (!completed) {
                        completed = true
                        val serverDate = response?.header("Date")
                            ?.let { EdgeTtsDrm.parseRfc2616Date(it) }
                        val cause = if (response != null) {
                            HandshakeException(
                                "handshake failed (${response.code})",
                                serverDate,
                                t
                            )
                        } else {
                            IOException(
                                "Edge TTS နှင့် ချိတ်ဆက်၍ မရပါ — အင်တာနက်ကို စစ်ပြီး ပြန်ကြိုးစားပါ",
                                t
                            )
                        }
                        continuation.resumeWithException(cause)
                    }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    if (!completed) {
                        completed = true
                        continuation.resumeWithException(
                            IOException("Edge TTS ချိတ်ဆက်မှု ပြတ်သွားပါသည် — ပြန်ကြိုးစားပါ")
                        )
                    }
                }
            }
            val socket = client.newWebSocket(request, listener)
            continuation.invokeOnCancellation { socket.cancel() }
        }

    /** Same format as edge_tts_client.py: "Sun Nov 30 2026 09:36:00 GMT+0000 (Coordinated Universal Time)". */
    private fun edgeTimestamp(): String {
        val format = SimpleDateFormat(
            "EEE MMM dd yyyy HH:mm:ss 'GMT+0000 (Coordinated Universal Time)'",
            Locale.US
        )
        format.timeZone = TimeZone.getTimeZone("UTC")
        return format.format(Date())
    }

    /** Random 32-char uppercase hex MUID, like DRM.generate_muid(). */
    private fun generateMuid(): String {
        val bytes = ByteArray(16)
        SecureRandom().nextBytes(bytes)
        return with(EdgeTtsDrm) { bytes.toHexUpper() }
    }

    /** xml.sax.saxutils.escape default: only &, < and >. */
    private fun escapeXml(text: String): String {
        val out = StringBuilder(text.length)
        for (ch in text) {
            when (ch) {
                '&' -> out.append("&amp;")
                '<' -> out.append("&lt;")
                '>' -> out.append("&gt;")
                else -> out.append(ch)
            }
        }
        return out.toString()
    }
}
