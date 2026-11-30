package com.hunterrecap.core.media

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.hunterrecap.core.data.RecapJob
import java.nio.ByteBuffer
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private inline fun <T> withVideo(context: Context, uri: Uri, block: (MediaMetadataRetriever) -> T): T {
    val reader = MediaMetadataRetriever()
    try {
        reader.setDataSource(context, uri)
        return block(reader)
    } finally {
        reader.release()
    }
}

suspend fun inspectVideo(context: Context, uri: Uri): RecapJob = withContext(Dispatchers.IO) {
    val resolver = context.contentResolver
    var name = "ဗီဒီယို"
    var size: Long? = null
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
        ?.use { cursor ->
            if (cursor.moveToFirst()) {
                name = cursor.getString(0) ?: name
                if (!cursor.isNull(1)) size = cursor.getLong(1).takeIf { it >= 0 }
            }
        }
    if (size == null) size = resolver.openAssetFileDescriptor(uri, "r")?.use {
        it.length.takeIf { bytes -> bytes >= 0 }
    }
    val duration = withVideo(context, uri) {
        it.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
    }
    require(duration != null && duration > 0) { "ဗီဒီယိုရဲ့ ကြာချိန်ကို ဖတ်၍ မရပါ" }
    RecapJob(UUID.randomUUID().toString(), name, uri.toString(), duration, size)
}

internal suspend fun copyAudio(
    context: Context, uri: Uri, durationMs: Long, folder: OutputFolder,
    progress: suspend (Int) -> Unit
) {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(context, uri, null)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME) in
                listOf(MediaFormat.MIMETYPE_AUDIO_AAC, MediaFormat.MIMETYPE_AUDIO_MPEG)
        } ?: error("ဒီဗီဒီယိုမှာ အသံလမ်းကြောင်း (AAC/MP3) မရှိပါ")
        val format = extractor.getTrackFormat(track)
        extractor.selectTrack(track)
        val aac = format.getString(MediaFormat.KEY_MIME) == MediaFormat.MIMETYPE_AUDIO_AAC
        val maxInput = if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
            format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE)
        } else 0
        val buffer = ByteBuffer.allocateDirect(maxOf(256 * 1024, maxInput))
        val file = if (aac) folder.file("audio.m4a", "audio/mp4") else folder.file("audio.mp3", "audio/mpeg")

        suspend fun copy(write: (Int, Long) -> Unit) {
            var wroteSample = false
            while (extractor.sampleTime >= 0) {
                check(extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_ENCRYPTED == 0) { "ကုဒ်ဝှက်ထားသော အသံကို မထောက်ပံ့ပါ" }
                buffer.clear()
                val count = extractor.readSampleData(buffer, 0)
                check(count in 1..buffer.capacity()) { "အသံအပိုင်းကို ဖတ်၍ မရပါ" }
                val time = extractor.sampleTime
                buffer.position(0)
                buffer.limit(count)
                write(count, time)
                wroteSample = true
                progress((time / 1000 * 50 / durationMs).coerceIn(0, 49).toInt())
                extractor.advance()
            }
            check(wroteSample) { "အသံလမ်းကြောင်း ဗလာဖြစ်နေပါတယ်" }
        }
        if (aac) {
            folder.descriptor(file).use { descriptor ->
                val muxer = MediaMuxer(descriptor.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
                try {
                    val index = muxer.addTrack(format)
                    muxer.start()
                    val info = MediaCodec.BufferInfo()
                    copy { count, time ->
                        info.set(0, count, time, MediaCodec.BUFFER_FLAG_KEY_FRAME)
                        muxer.writeSampleData(index, buffer, info)
                    }
                    muxer.stop()
                } finally {
                    muxer.release()
                }
            }
        } else {
            val bytes = ByteArray(buffer.capacity())
            folder.stream(file).use { stream ->
                copy { count, _ ->
                    buffer.get(bytes, 0, count)
                    stream.write(bytes, 0, count)
                }
            }
        }
    } finally {
        extractor.release()
    }
}

internal suspend fun extractFrames(
    context: Context, uri: Uri, durationMs: Long, folder: OutputFolder,
    progress: suspend (Int) -> Unit
) {
    withVideo(context, uri) { reader ->
        for (ms in 0L until durationMs step 30_000L) {
            progress(50 + (ms * 49 / durationMs).toInt())
            val mode = MediaMetadataRetriever.OPTION_CLOSEST_SYNC
            val image = if (Build.VERSION.SDK_INT >= 27) {
                reader.getScaledFrameAtTime(ms * 1000, mode, 960, 960)
            } else {
                reader.getFrameAtTime(ms * 1000, mode)
            } ?: error("ဗီဒီယို ပုံကို ထုတ်၍ မရပါ (${ms / 1000} စက္ကန့်)")
            try {
                val file = folder.file("frame-${(ms / 1000).toString().padStart(6, '0')}.jpg", "image/jpeg")
                folder.stream(file).use { check(image.compress(Bitmap.CompressFormat.JPEG, 85, it)) }
            } finally {
                image.recycle()
            }
        }
    }
}
