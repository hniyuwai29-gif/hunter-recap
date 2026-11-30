package com.hunterrecap.core.subtitles

import com.hunterrecap.core.narration.Word
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NarrationSrtTest {
    @Test fun usesGlobalTicksAndBothSentenceBoundaries() {
        val start = 36_000_120_000L
        val result = narrationSrt(sequenceOf(
            Word("မင်္ဂလာပါ", start, 100_000), Word("မိတ်ဆွေ", start + 200_000, 60_000),
            Word("။", start + 260_000, 10_000), Word("Next.", start + 500_000, 30_000),
            Word("End", start + 600_000, 20_000)
        ))
        assertEquals("1\n01:00:00,012 --> 01:00:00,039\nမင်္ဂလာပါ မိတ်ဆွေ။\n\n" +
            "2\n01:00:00,062 --> 01:00:00,065\nNext.\n\n3\n01:00:00,072 --> 01:00:00,074\nEnd\n\n", result)
    }

    @Test fun splitsBeforeAnOverlongCueAndPreservesGaps() {
        val long = "a".repeat(63)
        val result = narrationSrt(sequenceOf(Word(long, 0, 10_000), Word("B", 20_000, 10_000),
            Word("C", 70_000_000, 10_000), Word("D", 71_000_000, 10_000)))
        assertTrue(result.contains("$long\n\n2\n00:00:00,002 --> 00:00:00,003\nB"))
        assertTrue(result.endsWith("3\n00:00:07,000 --> 00:00:07,101\nC D\n\n"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsEmptyMetadata() {
        narrationSrt(emptySequence())
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsBackwardsOffsets() {
        narrationSrt(sequenceOf(Word("A", 10, 1), Word("B", 0, 1)))
    }
}
