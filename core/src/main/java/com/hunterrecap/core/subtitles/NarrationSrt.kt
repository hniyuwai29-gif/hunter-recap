package com.hunterrecap.core.subtitles

import com.hunterrecap.core.narration.Word
import java.util.Locale

private const val MAX_CHARACTERS = 64
private const val MAX_TICKS = 60_000_000L
private val whitespace = Regex("\\s+")

private fun timestamp(ms: Long): String = String.format(
    Locale.ROOT, "%02d:%02d:%02d,%03d",
    ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000
)

internal fun narrationSrt(words: Sequence<Word>): String = buildString {
    val cue = StringBuilder()
    var start = 0L
    var end = 0L
    var previousOffset = -1L
    var index = 0

    fun flush() {
        if (cue.isEmpty()) return
        val firstMs = start / 10_000
        val lastMs = maxOf(end / 10_000, firstMs + 1)
        append(++index).append('\n')
        append(timestamp(firstMs)).append(" --> ").append(timestamp(lastMs)).append('\n')
        append(cue).append("\n\n")
        cue.clear()
    }

    for (word in words) {
        val text = word.text.trim().replace(whitespace, " ")
        if (text.isEmpty()) continue
        require(word.offset >= previousOffset)
        previousOffset = word.offset
        val stop = Math.addExact(word.offset, word.duration)
        val punctuation = text.first() in "။၊.,!?;:"
        if (cue.isNotEmpty() && !punctuation &&
            (cue.length + 1 + text.length > MAX_CHARACTERS || stop - start > MAX_TICKS)
        ) flush()
        if (cue.isEmpty()) start = word.offset else if (!punctuation) cue.append(' ')
        cue.append(text)
        end = stop
        val last = text.trimEnd('"', '\'', '”', '’', ')').lastOrNull()
        if (last == '။' || last == '.') flush()
    }
    flush()
    require(index > 0)
}
