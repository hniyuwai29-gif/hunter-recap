package com.hunterrecap.core.narration

import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Sec-MS-GEC token generation for Microsoft Edge's free text-to-speech service.
 *
 * A verbatim Kotlin port of the public edge_tts library (rany2/edge-tts,
 * drm.py + constants.py) — the same code the Hunter Recap web tool already
 * runs in Python. The token is time-based, not a secret: it is computed
 * fresh from the current UTC time (rounded down to 5 minutes) and the public
 * TRUSTED_CLIENT_TOKEN constant. No API key, no account, no stored value.
 *
 * The digest is a MODIFIED SHA-256 plus a custom CS64 mixing function —
 * standard SHA-256 will NOT produce the same token. Every constant and
 * step below mirrors drm.py exactly; see the golden-value unit test
 * (EdgeTtsDrmTest) which pins the output for fixed timestamps.
 */
internal object EdgeTtsDrm {
    internal const val TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4"
    internal const val SEC_MS_GEC_VERSION = "2-143.0.3650.75"

    private const val WIN_EPOCH = 11_644_473_600.0 // seconds between 1601-01-01 and 1970-01-01

    @Volatile
    var clockSkewSeconds: Double = 0.0

    fun adjustClockSkewSeconds(skewSeconds: Double) {
        clockSkewSeconds += skewSeconds
    }

    /** Parses an RFC 2616 date (e.g. a server `Date` header) to Unix seconds, or null. */
    fun parseRfc2616Date(date: String): Double? {
        return try {
            val format = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.US)
            format.timeZone = TimeZone.getTimeZone("UTC")
            format.isLenient = false
            format.parse(date)?.time?.div(1000.0)
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Generates the Sec-MS-GEC token value, format "<16 HEX>-<64 HEX>".
     * Pass a fixed [unixTimestamp] only for testing; otherwise the current
     * UTC time (plus [clockSkewSeconds]) is used.
     */
    fun generateSecMsGec(unixTimestamp: Double? = null): String {
        var ticks = unixTimestamp ?: (System.currentTimeMillis() / 1000.0 + clockSkewSeconds)
        ticks += WIN_EPOCH
        ticks -= ticks % 300.0 // round down to the nearest 5 minutes
        ticks *= 10_000_000.0 // Windows file-time ticks (100 ns units)
        val data = "${ticks.toLong()}$TRUSTED_CLIENT_TOKEN".toByteArray(Charsets.US_ASCII)
        val (cs64, sha256) = tokenHash(data)
        return "$cs64-$sha256"
    }

    private fun tokenHash(data: ByteArray): Pair<String, String> {
        val digest = sha256Digest(data)
        val (first, second) = cs64Digest(data, digest)
        val cs64Bytes = ByteArray(8)
        writeLe32(cs64Bytes, 0, first)
        writeLe32(cs64Bytes, 4, second)
        return Pair(cs64Bytes.toHexUpper(), digest.toHexUpper())
    }

    // --- Modified SHA-256 (drm.py _sha256_*) ---

    private val sha256Initial = intArrayOf(
        0x6A09E667, 0xBB67AE85.toInt(), 0x3C6EF372, 0xA54FF53A.toInt(),
        0x510E527F, 0x9B05688C.toInt(), 0x1F83D9AB, 0x5BE0CD19
    )
    private val sha256State = intArrayOf(
        0xFD9FBEA2.toInt(), 0x91243CE7.toInt(), 0xBE499094.toInt(), 0xCD2E1E0A.toInt(),
        0x6C006F49, 0x04BD35AB, 0xFEB0A7E4.toInt(), 0x03EFFBD2
    )
    private val sha256Schedule = intArrayOf(
        0xEB24BF9E.toInt(), 0x1558691F, 0xA0C09EE2.toInt(), 0x0CFA32BA,
        0xA622EE8C.toInt(), 0xD1DD9491.toInt(), 0xC0DD25A0.toInt(), 0xF9E70AB6.toInt(),
        0xF0C31573.toInt(), 0x7058CE4E, 0x7188E606, 0x00E5AB33,
        0xD258B060.toInt(), 0x72766564
    )
    private val sha256RoundConstants = intArrayOf(
        0x428A2F98, 0x71374491, 0xB5C0FBCF.toInt(), 0xE9B5DBA5.toInt(),
        0x3956C25B, 0x59F111F1, 0x923F82A4.toInt(), 0xAB1C5ED5.toInt(),
        0xD807AA98.toInt(), 0x12835B01, 0x243185BE, 0x550C7DC3,
        0x72BE5D74, 0x80DEB1FE.toInt(), 0x9BDC06A7.toInt(), 0xC19BF174.toInt(),
        0xE49B69C1.toInt(), 0xEFBE4786.toInt(), 0x0FC19DC6, 0x240CA1CC,
        0x2DE92C6F, 0x4A7484AA, 0x5CB0A9DC, 0x76F988DA,
        0x983E5152.toInt(), 0xA831C66D.toInt(), 0xB00327C8.toInt(), 0xBF597FC7.toInt(),
        0xC6E00BF3.toInt(), 0xD5A79147.toInt(), 0x06CA6351, 0x14292967,
        0x27B70A85, 0x2E1B2138, 0x4D2C6DFC, 0x53380D13,
        0x650A7354, 0x766A0ABB, 0x81C2C92E.toInt(), 0x92722C85.toInt(),
        0xA2BFE8A1.toInt(), 0xA81A664B.toInt(), 0xC24B8B70.toInt(), 0xC76C51A3.toInt(),
        0xD192E819.toInt(), 0xD6990624.toInt(), 0xF40E3585.toInt(), 0x106AA070,
        0x19A4C116, 0x1E376C08, 0x2748774C, 0x34B0BCB5,
        0x391C0CB3, 0x4ED8AA4A, 0x5B9CCA4F, 0x682E6FF3,
        0x748F82EE, 0x78A5636F, 0x84C87814.toInt(), 0x8CC70208.toInt(),
        0x90BEFFFA.toInt(), 0xA4506CEB.toInt(), 0xBEF9A3F7.toInt(), 0xC67178F2.toInt()
    )
    private const val SHA256_ADJUSTMENT = 0xC9DC06A7.toInt()
    private val sha256BlockConstants =
        sha256RoundConstants.copyOfRange(0, 14) + SHA256_ADJUSTMENT + sha256RoundConstants.copyOfRange(15, 64)
    private const val SHA256_SIGMA0_ADJUSTMENT = 0x059C0B80
    private const val SHA256_SIGMA1_ADJUSTMENT = 0x000B92C0

    private fun rotr(value: Int, bits: Int): Int = (value ushr bits) or (value shl (32 - bits))

    private fun rol16(value: Int): Int = (value shl 16) or (value ushr 16)

    /** SHA-256 small sigma zero. */
    private fun sigma0(value: Int): Int = rotr(value, 7) xor rotr(value, 18) xor (value ushr 3)

    /** SHA-256 small sigma one. */
    private fun sigma1(value: Int): Int = rotr(value, 17) xor rotr(value, 19) xor (value ushr 10)

    private fun sha256Rounds(state: IntArray, words: IntArray, firstRound: Int = 0): IntArray {
        var a = state[0]
        var b = state[1]
        var c = state[2]
        var d = state[3]
        var e = state[4]
        var f = state[5]
        var g = state[6]
        var h = state[7]
        val constants = if (firstRound == 14) sha256BlockConstants else sha256RoundConstants
        for (index in firstRound until 64) {
            val s1 = rotr(e, 6) xor rotr(e, 11) xor rotr(e, 25)
            val ch = (e and f) xor (g and e.inv())
            val t1 = h + s1 + ch + constants[index] + words[index]
            val s0 = rotr(a, 2) xor rotr(a, 13) xor rotr(a, 22)
            val maj = (a and b) xor (a and c) xor (b and c)
            val t2 = s0 + maj
            h = g
            g = f
            f = e
            e = d + t1
            d = c
            c = b
            b = a
            a = t1 + t2
        }
        return intArrayOf(a, b, c, d, e, f, g, h)
    }

    private fun expandSha256Schedule(words: IntArray, firstWord: Int = 16) {
        for (index in firstWord until 64) {
            words[index] = sigma1(words[index - 2]) + words[index - 7] +
                sigma0(words[index - 15]) + words[index - 16]
        }
    }

    private fun sha256Init(data: ByteArray): IntArray {
        val words = IntArray(64)
        words[14] = ((data[0].toInt() and 0xFF) shl 16) or
            ((data[1].toInt() and 0xFF) shl 8) or (data[2].toInt() and 0xFF)
        words[15] = ((data[3].toInt() and 0xFF) shl 24) or
            ((data[4].toInt() and 0xFF) shl 16) or
            ((data[5].toInt() and 0xFF) shl 8) or (data[6].toInt() and 0xFF)
        for (index in 16 until 30) {
            var value = sha256Schedule[index - 16]
            if (index - 2 >= 14) {
                value += if (index == 16) sigma1(words[index - 2]) xor SHA256_SIGMA1_ADJUSTMENT
                else sigma1(words[index - 2])
            }
            if (index - 7 >= 14) {
                value += words[index - 7]
            }
            if (index - 15 >= 14) {
                value += if (index == 29) sigma0(words[index - 15]) xor SHA256_SIGMA0_ADJUSTMENT
                else sigma0(words[index - 15])
            }
            words[index] = value
        }
        words[30] = sigma1(words[28]) + words[23] + sigma0(words[15]) + words[14] +
            SHA256_ADJUSTMENT - sha256RoundConstants[14]
        expandSha256Schedule(words, 31)
        val working = sha256Rounds(sha256State, words, 14)
        return IntArray(8) { sha256Initial[it] + working[it] }
    }

    private fun sha256Digest(data: ByteArray): ByteArray {
        require(data.size >= 7) { "Token salt must contain at least seven bytes" }
        val length = 57 + data.size
        val zeros = Math.floorMod(55 - length, 64)
        val tail = ByteArray(data.size - 7 + 1 + zeros + 8)
        var pos = 0
        data.copyInto(tail, pos, 7, data.size)
        pos += data.size - 7
        tail[pos++] = 0x80.toByte()
        pos += zeros
        val bitLength = length.toLong() * 8
        for (shift in 7 downTo 0) {
            tail[pos++] = ((bitLength ushr (8 * shift)) and 0xFF).toByte()
        }
        var state = sha256Init(data.copyOfRange(0, 7))
        var offset = 0
        while (offset < tail.size) {
            val words = IntArray(64)
            for (i in 0 until 16) {
                words[i] = ((tail[offset + i * 4].toInt() and 0xFF) shl 24) or
                    ((tail[offset + i * 4 + 1].toInt() and 0xFF) shl 16) or
                    ((tail[offset + i * 4 + 2].toInt() and 0xFF) shl 8) or
                    (tail[offset + i * 4 + 3].toInt() and 0xFF)
            }
            expandSha256Schedule(words)
            val working = sha256Rounds(state, words)
            state = IntArray(8) { state[it] + working[it] }
            offset += 64
        }
        val out = ByteArray(32)
        for (i in 0 until 8) {
            out[i * 4] = ((state[i] ushr 24) and 0xFF).toByte()
            out[i * 4 + 1] = ((state[i] ushr 16) and 0xFF).toByte()
            out[i * 4 + 2] = ((state[i] ushr 8) and 0xFF).toByte()
            out[i * 4 + 3] = (state[i] and 0xFF).toByte()
        }
        return out
    }

    // --- CS64 (drm.py _cs64_*) ---

    private val cs64Coefficients = arrayOf(
        0xE82E91B1.toInt() to 0xB32700D0.toInt(),
        0x44DE24C6 to 0x88DFF51D.toInt(),
        0x3BEB65BC to 0x29514038,
        0xC89C5933.toInt() to 0xB328CBDF.toInt(),
        0x8D1EC211.toInt() to 0xD405B4D5.toInt(),
        0x314EF5D5 to 0x26E55F3C,
        0xE92491B1.toInt() to 0x607801C6,
        0xF0A5B9D5.toInt() to 0x82B2C1FB.toInt(),
        0x06064CF3 to 0xFA51A3DA.toInt(),
        0xDA79FA60.toInt() to 0x207CC464,
        0xBED20560.toInt() to 0x3C3C74F3,
        0x89F9C9F8.toInt() to 0xD2D14B61.toInt(),
        0x35FA38C6 to 0xBB04A2C1.toInt(),
        0xCB49E3C6.toInt() to 0xC5626167.toInt()
    )
    private const val CS64_FACTOR = 0x82893933.toInt()
    private const val CS64_ADJUSTMENT0 = 0xF2F90B1A.toInt()
    private const val CS64_ADJUSTMENT1 = 0x0B1A0000

    private fun wordsLe4Even(data: ByteArray): IntArray {
        val paddedSize = (data.size + 3) / 4 * 4
        val count = paddedSize / 4
        val words = IntArray(if (count % 2 == 1) count + 1 else count)
        for (i in 0 until count) {
            var word = 0
            for (b in 0 until 4) {
                val index = i * 4 + b
                val byte = if (index < data.size) data[index].toInt() and 0xFF else 0
                word = word or (byte shl (8 * b))
            }
            words[i] = word
        }
        return words
    }

    private fun cs64Digest(data: ByteArray, digest: ByteArray): Pair<Int, Int> {
        val keyA = readLe32(digest, 0) or 1
        val keyB = readLe32(digest, 4) or 1
        val factors = intArrayOf(keyA * CS64_FACTOR, keyB * CS64_FACTOR)
        val terms = ArrayList<Int>()
        val offsets = ArrayList<Int>()
        for (i in cs64Coefficients.indices) {
            terms.add(cs64Coefficients[i].first * factors[i % 2])
            offsets.add(cs64Coefficients[i].second)
        }
        for ((index, word) in wordsLe4Even(byteArrayOf(0) + data).withIndex()) {
            var term = word * (if (index % 2 == 0) keyA else keyB)
            var offset = rol16(word) * (if (index % 2 == 0) 0xEF0569FB.toInt() else 0xC31713DB.toInt())
            if (index == 0) {
                term += CS64_ADJUSTMENT0 * factors[0]
                offset += CS64_ADJUSTMENT1
            }
            terms.add(term)
            offsets.add(offset)
        }
        var swapAcc = 0
        var swapLast = 0
        var state = 0
        var acc = 0
        var index = 0
        while (index < terms.size) {
            val x = terms[index]
            val y = terms[index + 1]
            var t = rol16(offsets[index] + x)
            var q = t * 0x76F50F34
            swapAcc += rol16(q) * 0xC3EFEA97.toInt() + q
            t = rol16(offsets[index + 1] + y)
            q = t * 0x1881CE3C
            swapLast = rol16(q) * 0x35BD1EC9 + q
            swapAcc += swapLast

            state = state * keyA + x
            state = rol16(state) * 0xCF98B111.toInt()
            state = rol16(state) * 0x87085B9F.toInt()
            state = rol16(state) * 0x12CEB96D
            state = rol16(state) * 0x257E1D83
            acc += state
            t = state * keyB + y
            t = rol16(t) * 0xA27416F5.toInt()
            t = rol16(t) * 0xD38396FF.toInt()
            state = rol16(rol16(t) * 0x7C932B89) * 0xBFA49F69.toInt()
            acc += state
            index += 2
        }
        return Pair(swapLast xor state, swapAcc xor acc)
    }

    // --- helpers ---

    private fun readLe32(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and 0xFF) or
            ((bytes[offset + 1].toInt() and 0xFF) shl 8) or
            ((bytes[offset + 2].toInt() and 0xFF) shl 16) or
            ((bytes[offset + 3].toInt() and 0xFF) shl 24)

    private fun writeLe32(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value and 0xFF).toByte()
        bytes[offset + 1] = ((value ushr 8) and 0xFF).toByte()
        bytes[offset + 2] = ((value ushr 16) and 0xFF).toByte()
        bytes[offset + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    internal fun ByteArray.toHexUpper(): String {
        val hex = "0123456789ABCDEF"
        val out = StringBuilder(size * 2)
        for (byte in this) {
            val value = byte.toInt() and 0xFF
            out.append(hex[value ushr 4])
            out.append(hex[value and 0x0F])
        }
        return out.toString()
    }
}
