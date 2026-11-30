package dev.shingwong08.mioterminal.terminal

private const val BYTE_MASK = 0xFF
private const val ASCII_END = 0x80
private const val CONTINUATION_MASK = 0xC0
private const val CONTINUATION_BITS = 0x80
private const val CONTINUATION_PAYLOAD = 0x3F
private const val MAX_CODE_POINT = 0x10FFFF
private const val FIRST_SURROGATE = 0xD800
private const val LAST_SURROGATE = 0xDFFF

// Lead bytes: their payload bits, how many continuation bytes follow, and the smallest code
// point that may use the length (anything smaller is an overlong encoding). The ranges are
// written out where they are used (a..b with constants), which compiles to two comparisons.
private const val TWO_BYTE_LEAD_FIRST = 0xC2
private const val TWO_BYTE_LEAD_LAST = 0xDF
private const val THREE_BYTE_LEAD_FIRST = 0xE0
private const val THREE_BYTE_LEAD_LAST = 0xEF
private const val FOUR_BYTE_LEAD_FIRST = 0xF0
private const val FOUR_BYTE_LEAD_LAST = 0xF4
private const val TWO_BYTE_PAYLOAD = 0x1F
private const val THREE_BYTE_PAYLOAD = 0x0F
private const val FOUR_BYTE_PAYLOAD = 0x07
private const val TWO_BYTE_MIN = 0x80
private const val THREE_BYTE_MIN = 0x800
private const val FOUR_BYTE_MIN = 0x10000

/**
 * Incremental UTF-8 decoder. A multi-byte sequence may be split across PTY reads, so state is
 * kept between calls. Malformed input yields U+FFFD.
 *
 * [decode] returns a code point, [NEED_MORE], or [RETRY]. [RETRY] means the previous sequence was
 * cut short by this byte: the caller emits U+FFFD for it and feeds the same byte again.
 * No allocation happens per byte.
 */
class Utf8Decoder {
    private var codePoint = 0
    private var remaining = 0
    private var minimum = 0

    /** No sequence is half-way: the next byte starts a new character. */
    val isIdle: Boolean get() = remaining == 0

    /**
     * Feeds one byte.
     * Example: 0xE4 -> NEED_MORE, 0xB8 -> NEED_MORE, 0xAD -> 0x4E2D ('中')
     *
     * Parameters:
     *     Mandatory:
     *         - byte (Int): The next byte (only its low 8 bits are used).
     * Returns:
     *     Int: A code point when one is complete (U+FFFD for a malformed one), NEED_MORE while
     *     a sequence is incomplete, or RETRY when this byte broke off the previous sequence.
     */
    fun decode(byte: Int): Int {
        val value = byte and BYTE_MASK
        if (remaining == 0) {
            return when {
                value < ASCII_END -> value
                value in TWO_BYTE_LEAD_FIRST..TWO_BYTE_LEAD_LAST -> start(value and TWO_BYTE_PAYLOAD, 1, TWO_BYTE_MIN)
                value in THREE_BYTE_LEAD_FIRST..THREE_BYTE_LEAD_LAST -> start(value and THREE_BYTE_PAYLOAD, 2, THREE_BYTE_MIN)
                value in FOUR_BYTE_LEAD_FIRST..FOUR_BYTE_LEAD_LAST -> start(value and FOUR_BYTE_PAYLOAD, 3, FOUR_BYTE_MIN)
                else -> REPLACEMENT
            }
        }
        if (value and CONTINUATION_MASK != CONTINUATION_BITS) {
            remaining = 0
            return RETRY
        }
        codePoint = (codePoint shl 6) or (value and CONTINUATION_PAYLOAD)
        remaining--
        if (remaining > 0) return NEED_MORE
        val decoded = codePoint
        val invalid = decoded < minimum || decoded > MAX_CODE_POINT || decoded in FIRST_SURROGATE..LAST_SURROGATE
        return if (invalid) REPLACEMENT else decoded
    }

    /**
     * Begins a multi-byte sequence.
     *
     * Parameters:
     *     Mandatory:
     *         - bits (Int): The payload bits of the lead byte.
     *         - count (Int): How many continuation bytes follow.
     *         - smallest (Int): The smallest code point this length may encode.
     * Returns:
     *     Int: NEED_MORE.
     */
    private fun start(bits: Int, count: Int, smallest: Int): Int {
        codePoint = bits
        remaining = count
        minimum = smallest
        return NEED_MORE
    }

    /** Forgets a half-decoded sequence (the emulator was reset). */
    fun reset() {
        remaining = 0
    }

    companion object {
        const val REPLACEMENT = 0xFFFD
        const val NEED_MORE = -1
        const val RETRY = -2
    }
}
