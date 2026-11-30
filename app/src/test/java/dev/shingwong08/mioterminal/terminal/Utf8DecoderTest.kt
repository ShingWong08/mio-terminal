package dev.shingwong08.mioterminal.terminal

import org.junit.Assert.assertEquals
import org.junit.Test

class Utf8DecoderTest {
    /**
     * Decodes bytes the way the emulator does (RETRY becomes U+FFFD, then the byte again).
     *
     * Parameters:
     *     Mandatory:
     *         - bytes (vararg Int): The input.
     * Returns:
     *     List<Int>: The decoded code points.
     */
    private fun decodeAll(vararg bytes: Int): List<Int> {
        val decoder = Utf8Decoder()
        val codePoints = ArrayList<Int>()
        for (eachByte in bytes) {
            var codePoint = decoder.decode(eachByte)
            if (codePoint == Utf8Decoder.RETRY) {
                codePoints.add(Utf8Decoder.REPLACEMENT)
                codePoint = decoder.decode(eachByte)
            }
            if (codePoint >= 0) codePoints.add(codePoint)
        }
        return codePoints
    }

    /** Two-, three- and four-byte sequences. */
    @Test
    fun decodesMultiByteSequences() {
        assertEquals(listOf(0x20AC), decodeAll(0xE2, 0x82, 0xAC))
        assertEquals(listOf(0x1F600), decodeAll(0xF0, 0x9F, 0x98, 0x80))
        assertEquals(listOf('a'.code, 0x4E2D), decodeAll('a'.code, 0xE4, 0xB8, 0xAD))
    }

    /** A sequence cut short gives U+FFFD, and the byte that cut it is still decoded. */
    @Test
    fun truncatedSequenceBecomesReplacementAndTheNextByteSurvives() {
        assertEquals(listOf(Utf8Decoder.REPLACEMENT, 'x'.code), decodeAll(0xE2, 0x82, 'x'.code))
    }

    /** Bytes that cannot start a sequence, overlong encodings and surrogates give U+FFFD. */
    @Test
    fun invalidBytesBecomeReplacement() {
        assertEquals(listOf(Utf8Decoder.REPLACEMENT), decodeAll(0xC0))
        assertEquals(listOf(Utf8Decoder.REPLACEMENT), decodeAll(0xFF))
        // Overlong encoding of '/' and an encoded surrogate.
        assertEquals(listOf(Utf8Decoder.REPLACEMENT), decodeAll(0xE0, 0x80, 0xAF))
        assertEquals(listOf(Utf8Decoder.REPLACEMENT), decodeAll(0xED, 0xA0, 0x80))
    }
}
