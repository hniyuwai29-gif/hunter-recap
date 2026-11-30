package com.hunterrecap.core.narration

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Pins the Sec-MS-GEC token port to the public edge_tts library.
 * Expected values were produced by the installed edge_tts package
 * (venv-tts) via generate_sec_ms_gec_v2 for the same fixed timestamps;
 * see ~/workspace/movie-recap-app/step6-golden-tokens.txt. The first two
 * are the required goldens; the fractional timestamp and 0.0 cover the
 * non-integer and epoch paths.
 */
class EdgeTtsDrmTest {
    @Test
    fun goldenTokensMatchEdgeTts() {
        assertEquals(
            "9AC7B8A8567C4F94-10D7C272EBBCC6CB76992DD70ECDEF11529C02FA148A36393B95C24CC049C619",
            EdgeTtsDrm.generateSecMsGec(1764500000.0)
        )
        assertEquals(
            "2CD23A2CA0B2595A-F3C846C370E05F9CC83ACC5F995C5F5D87A4D0F14CE8936A0F902E64099E38A2",
            EdgeTtsDrm.generateSecMsGec(1700000000.0)
        )
        assertEquals(
            "BFC2D6AD01524B63-7492D77297F837B3211200489A6AEB77CA145BAAEE046D2921D0694A6482C14D",
            EdgeTtsDrm.generateSecMsGec(1764500123.456)
        )
        assertEquals(
            "52BC7A17B50DFEC9-28C4394775C8751CD2F6859C030C06DB1489ACAB3B3A7651831FC26895177ED6",
            EdgeTtsDrm.generateSecMsGec(0.0)
        )
    }
}
