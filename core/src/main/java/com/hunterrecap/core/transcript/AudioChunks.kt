package com.hunterrecap.core.transcript

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import com.hunterrecap.core.data.HunterRecapDatabase
import com.hunterrecap.core.data.Setting
import com.hunterrecap.core.data.SettingKey
import java.io.File
import java.nio.ByteBuffer
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

internal data class Chunk(val file: File, val mime: String, val startMs: Long, val endMs: Long, val last: Boolean)

/** Audio chunk length for transcription, stored with the existing Room settings table. */
object AudioChunkSettings {
    const val DEFAULT_MINUTES = 10
    val CHOICES = listOf(5, 10, 15)

    internal fun parseMinutes(value: String?): Int =
        value?.toIntOrNull()?.takeIf { it in 1..30 } ?: DEFAULT_MINUTES

    suspend fun minutes(context: Context): Int {
        val value = HunterRecapDatabase.getInstance(context).settings().value(SettingKey.audio_chunk_minutes)
        return parseMinutes(value)
    }

    suspend fun save(context: Context, minutes: Int) {
        require(minutes in 1..30)
        HunterRecapDatabase.getInstance(context).settings()
            .save(Setting(SettingKey.audio_chunk_minutes, minutes.toString()))
    }
}

internal suspend fun audioChunks(
    context: Context, audio: Uri, resumeMs: Long, fallbackDuration: Long, chunkMs: Long, temp: File,
    consume: suspend (Chunk) -> Unit
) {
    val reader = MediaExtractor()
    try {
        reader.setDataSource(context, audio, null)
        val format = reader.getTrackFormat(0)
        val aac = format.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC
        require(aac || format.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_MPEG)
        reader.selectTrack(0)
        val origin = reader.sampleTime
        check(origin >= 0)
        val duration = if (format.containsKey(MediaFormat.KEY_DURATION)) {
            format.getLong(MediaFormat.KEY_DURATION) / 1000
        } else fallbackDuration
        var start = resumeMs
        if (start > 0) {
            val target = origin + start * 1000
            reader.seekTo(target, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            while (reader.sampleTime in 0 until target) reader.advance()
        }
        check(reader.sampleTime >= 0)
        val maxSample = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE) else 0
        val buffer = ByteBuffer.allocateDirect(maxOf(256 * 1024, maxSample))
        val bytes = ByteArray(buffer.capacity())
        val info = MediaCodec.BufferInfo()
        while (reader.sampleTime >= 0) {
            val end = start + chunkMs
            val first = reader.sampleTime
            val boundary = origin + end * 1000
            check(first < boundary) { "Discontinuous audio timestamps" }
            var lastTime = first
            suspend fun samples(write: (Int, Long) -> Unit) {
                while (reader.sampleTime in 0 until boundary) {
                    currentCoroutineContext().ensureActive()
                    lastTime = reader.sampleTime
                    buffer.clear()
                    val size = reader.readSampleData(buffer, 0)
                    check(size in 1..buffer.capacity())
                    buffer.position(0)
                    buffer.limit(size)
                    write(size, lastTime - first)
                    reader.advance()
                }
            }
            if (aac) {
                val muxer = MediaMuxer(temp.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                try {
                    val track = muxer.addTrack(format)
                    muxer.start()
                    samples { size, pts ->
                        info.set(0, size, pts, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                        muxer.writeSampleData(track, buffer, info)
                    }
                    muxer.stop()
                } finally {
                    muxer.release()
                }
            } else {
                temp.outputStream().buffered().use { stream ->
                    samples { size, _ ->
                        buffer.get(bytes, 0, size)
                        stream.write(bytes, 0, size)
                    }
                }
            }
            val last = reader.sampleTime < 0
            val stop = if (last) maxOf(duration, (lastTime - origin) / 1000 + 1).coerceAtMost(end) else end
            consume(Chunk(temp, if (aac) "audio/mp4" else "audio/mpeg", start, stop, last))
            start = end
        }
    } finally {
        reader.release()
        temp.delete()
    }
}
