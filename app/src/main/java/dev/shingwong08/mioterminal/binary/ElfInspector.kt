package dev.shingwong08.mioterminal.binary

/** The ELF header is 64 bytes in a 64-bit file. */
private const val ELF_HEADER_SIZE = 64
private const val ELF_CLASS_64 = 2
private const val ELF_DATA_LITTLE_ENDIAN = 1
private const val ET_EXEC = 2
private const val ET_DYN = 3
private const val PT_LOAD = 1

/** The smallest program header a 64-bit ELF can have. */
private const val MIN_PROGRAM_HEADER_SIZE = 56

// Byte offsets inside the ELF header and a program header.
private const val OFFSET_CLASS = 4
private const val OFFSET_DATA = 5
private const val OFFSET_TYPE = 16
private const val OFFSET_MACHINE = 18
private const val OFFSET_PROGRAM_HEADERS = 32
private const val OFFSET_PROGRAM_HEADER_SIZE = 54
private const val OFFSET_PROGRAM_HEADER_COUNT = 56
private const val OFFSET_SEGMENT_ALIGN = 48

private const val BYTE_MASK = 0xFF
private const val UINT32_MASK = 0xFFFFFFFFL

/**
 * Checks that a file is an adb this app can load: a 64-bit little-endian position-independent
 * AArch64 executable whose segments fit the device's page size.
 */
object ElfInspector {
    enum class Problem {
        TOO_SMALL, NOT_ELF, NOT_64_BIT, NOT_LITTLE_ENDIAN, NOT_PIE, NOT_EXECUTABLE, NOT_ARM64,
        HEADERS_OUT_OF_RANGE, PAGE_ALIGNMENT,
    }

    data class Result(val problem: Problem?, val detail: Long = 0) {
        val ok: Boolean get() = problem == null
    }

    const val EM_AARCH64 = 0xB7

    /** Number of leading bytes [check] needs to also see the program headers. */
    const val HEADER_BYTES = 64 * 1024

    /**
     * Checks the ELF header and the alignment of every loadable segment.
     *
     * Parameters:
     *     Mandatory:
     *         - head (ByteArray): The first bytes of the file, up to [HEADER_BYTES].
     *         - pageSize (Long): The device's page size (4096, or 16384 on 16 KB devices).
     * Returns:
     *     Result: problem is null when the file is usable. Otherwise it names the first problem
     *     found; detail holds the e_type, e_machine or segment alignment that was wrong.
     */
    fun check(head: ByteArray, pageSize: Long): Result {
        if (head.size < ELF_HEADER_SIZE) return Result(Problem.TOO_SMALL)
        if (head[0] != 0x7F.toByte() || head[1] != 'E'.code.toByte() ||
            head[2] != 'L'.code.toByte() || head[3] != 'F'.code.toByte()
        ) {
            return Result(Problem.NOT_ELF)
        }
        if (head[OFFSET_CLASS].toInt() != ELF_CLASS_64) return Result(Problem.NOT_64_BIT)
        if (head[OFFSET_DATA].toInt() != ELF_DATA_LITTLE_ENDIAN) return Result(Problem.NOT_LITTLE_ENDIAN)
        when (val type = readUInt16(head, OFFSET_TYPE)) {
            ET_DYN -> Unit
            ET_EXEC -> return Result(Problem.NOT_PIE)
            else -> return Result(Problem.NOT_EXECUTABLE, type.toLong())
        }
        val machine = readUInt16(head, OFFSET_MACHINE)
        if (machine != EM_AARCH64) return Result(Problem.NOT_ARM64, machine.toLong())

        val programHeadersOffset = readUInt64(head, OFFSET_PROGRAM_HEADERS)
        val programHeaderSize = readUInt16(head, OFFSET_PROGRAM_HEADER_SIZE)
        val programHeaderCount = readUInt16(head, OFFSET_PROGRAM_HEADER_COUNT)
        val programHeadersEnd = programHeadersOffset + programHeaderCount.toLong() * programHeaderSize
        if (programHeaderSize < MIN_PROGRAM_HEADER_SIZE || programHeadersOffset < 0 || programHeadersEnd > head.size) {
            return Result(Problem.HEADERS_OUT_OF_RANGE)
        }
        for (index in 0 until programHeaderCount) {
            val headerOffset = (programHeadersOffset + index.toLong() * programHeaderSize).toInt()
            if (readUInt32(head, headerOffset) != PT_LOAD) continue
            val alignment = readUInt64(head, headerOffset + OFFSET_SEGMENT_ALIGN)
            if (alignment < pageSize) return Result(Problem.PAGE_ALIGNMENT, alignment)
        }
        return Result(null)
    }

    /**
     * Reads a little-endian 16-bit unsigned number.
     *
     * Parameters:
     *     Mandatory:
     *         - bytes (ByteArray): The data.
     *         - offset (Int): Where the number starts.
     * Returns:
     *     Int: The number (0 - 65535).
     */
    private fun readUInt16(bytes: ByteArray, offset: Int): Int =
        (bytes[offset].toInt() and BYTE_MASK) or ((bytes[offset + 1].toInt() and BYTE_MASK) shl 8)

    /**
     * Reads a little-endian 32-bit number.
     *
     * Parameters:
     *     Mandatory:
     *         - bytes (ByteArray): The data.
     *         - offset (Int): Where the number starts.
     * Returns:
     *     Int: The 32 bits (values above Int.MAX_VALUE come out negative).
     */
    private fun readUInt32(bytes: ByteArray, offset: Int): Int =
        readUInt16(bytes, offset) or (readUInt16(bytes, offset + 2) shl 16)

    /**
     * Reads a little-endian 64-bit number.
     *
     * Parameters:
     *     Mandatory:
     *         - bytes (ByteArray): The data.
     *         - offset (Int): Where the number starts.
     * Returns:
     *     Long: The 64 bits.
     */
    private fun readUInt64(bytes: ByteArray, offset: Int): Long =
        (readUInt32(bytes, offset).toLong() and UINT32_MASK) or (readUInt32(bytes, offset + 4).toLong() shl 32)
}
