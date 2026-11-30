package com.hunterrecap.core.transcript

import org.junit.Assert.assertEquals
import org.junit.Test

class AudioChunkSettingsTest {
    @Test fun defaultIsTenMinutes() {
        assertEquals(10, AudioChunkSettings.parseMinutes(null))
        assertEquals(10, AudioChunkSettings.parseMinutes(""))
        assertEquals(10, AudioChunkSettings.parseMinutes("abc"))
        assertEquals(10, AudioChunkSettings.parseMinutes("0"))
        assertEquals(10, AudioChunkSettings.parseMinutes("99"))
    }

    @Test fun validValuesPassThrough() {
        assertEquals(5, AudioChunkSettings.parseMinutes("5"))
        assertEquals(15, AudioChunkSettings.parseMinutes("15"))
        assertEquals(30, AudioChunkSettings.parseMinutes("30"))
    }
}
