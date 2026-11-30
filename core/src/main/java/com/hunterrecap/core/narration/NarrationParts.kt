package com.hunterrecap.core.narration

import java.io.File
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import org.json.JSONArray
import org.json.JSONObject

internal data class Word(val text: String, val offset: Long, val duration: Long) {
    init {
        require(offset >= 0 && duration >= 0)
    }
}

internal data class AudioPart(val mp3: ByteArray, val words: List<Word>)

internal fun splitScript(script: String): List<String> {
    val chunks = mutableListOf<String>()
    var start = 0
    while (start < script.length) {
        var end = start
        var boundary = start
        var bytes = 0
        while (end < script.length) {
            val cp = script.codePointAt(end)
            val size = when (cp) {
                38 -> 5 // &amp;
                60, 62 -> 4
                in 0..0x7f -> 1
                in 0..0x7ff -> 2
                in 0..0xffff -> 3
                else -> 4
            }
            if (bytes + size > 4096) break
            bytes += size
            end += Character.charCount(cp)
            if (Character.isWhitespace(cp) || cp == 0x104B || cp == 46) boundary = end
        }
        if (end < script.length && boundary > start) end = boundary
        script.substring(start, end).trim().takeIf { it.isNotEmpty() }?.let(chunks::add)
        start = end
    }
    return chunks
}

// Count MPEG-2 Layer III frames at 24 kHz and 48 kbps, including optional padding.
private fun durationTicks(bytes: ByteArray): Long {
    var pos = 0
    var ticks = 0L
    while (pos < bytes.size) {
        require(bytes.size - pos >= 4)
        val flags = bytes[pos + 2].toInt() and 255
        require(bytes[pos].toInt() and 255 == 255 && bytes[pos + 1].toInt() and 254 == 242)
        require(flags and 252 == 100 && bytes[pos + 3].toInt() and 192 == 192)
        pos += 144 + ((flags ushr 1) and 1)
        ticks += 240_000L // 576 samples per frame in 100 ns units
    }
    require(pos == bytes.size && ticks > 0)
    return ticks
}

internal class NarrationParts(root: File, script: String, voice: String) {
    private val chunks = splitScript(script)
    private val directory: File

    init {
        require(chunks.isNotEmpty())
        val digest = MessageDigest.getInstance("SHA-256").digest("v1\u0000$voice\u0000$script".toByteArray())
        directory = File(root, digest.joinToString("") { "%02x".format(it) })
        Files.createDirectories(directory.toPath())
    }

    suspend fun prepare(synthesize: suspend (String) -> AudioPart, progress: suspend (Int) -> Unit) {
        for ((index, text) in chunks.withIndex()) {
            val part = File(directory, index.toString())
            if (!part.isDirectory) {
                val result = synthesize(text)
                durationTicks(result.mp3)
                val words = JSONArray()
                result.words.forEach { words.put(JSONObject().put("text", it.text)
                    .put("offset", it.offset).put("duration", it.duration)) }
                val temp = Files.createTempDirectory(directory.toPath(), "pending-").toFile()
                try {
                    File(temp, "part.mp3").writeBytes(result.mp3)
                    File(temp, "words.json").writeText(words.toString())
                    Files.move(temp.toPath(), part.toPath(), StandardCopyOption.ATOMIC_MOVE)
                } finally {
                    temp.deleteRecursively()
                }
            }
            progress((index + 1) * 95 / chunks.size)
        }
    }

    fun join(audio: OutputStream, metadata: OutputStream): Double {
        var elapsed = 0L
        val writer = metadata.bufferedWriter()
        writer.write("""{"unit":"100ns","words":[""")
        var first = true
        for (index in chunks.indices) {
            val part = File(directory, index.toString())
            val bytes = File(part, "part.mp3").readBytes()
            val ticks = durationTicks(bytes)
            val words = JSONArray(File(part, "words.json").readText())
            for (i in 0 until words.length()) {
                val word = words.getJSONObject(i)
                word.put("offset", Math.addExact(elapsed, word.getLong("offset")))
                if (!first) writer.write(",")
                writer.write(word.toString())
                first = false
            }
            audio.write(bytes)
            elapsed += ticks
        }
        writer.write("]}")
        writer.flush()
        return elapsed / 10_000_000.0
    }
}
