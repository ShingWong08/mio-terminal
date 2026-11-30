package dev.shingwong08.mioterminal.binary

import dev.shingwong08.mioterminal.binary.ElfInspector.Problem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

private const val ELF_HEADER_SIZE = 64
private const val PROGRAM_HEADER_SIZE = 56
private const val PAGE_4K = 4096L
private const val PAGE_16K = 16384L
private const val EM_X86_64 = 62

class ElfInspectorTest {
    /**
     * A minimal ELF64 header followed by one PT_LOAD program header.
     *
     * Parameters:
     *     Optional:
     *         - elfClass (Int): EI_CLASS (2 = 64-bit).
     *         - data (Int): EI_DATA (1 = little-endian).
     *         - type (Int): e_type (3 = ET_DYN, a PIE).
     *         - machine (Int): e_machine.
     *         - align (Long): p_align of the segment.
     *     Default:
     *         - elfClass: 2
     *         - data: 1
     *         - type: 3
     *         - machine: EM_AARCH64
     *         - align: 0x4000
     * Returns:
     *     ByteArray: The file's first bytes.
     */
    private fun elf(
        elfClass: Int = 2,
        data: Int = 1,
        type: Int = 3,
        machine: Int = ElfInspector.EM_AARCH64,
        align: Long = 0x4000,
    ): ByteArray {
        val buffer = ByteBuffer.allocate(ELF_HEADER_SIZE + PROGRAM_HEADER_SIZE).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put(0x7F).put('E'.code.toByte()).put('L'.code.toByte()).put('F'.code.toByte())
        buffer.put(elfClass.toByte()).put(data.toByte()).put(1)
        buffer.position(16)
        buffer.putShort(type.toShort()).putShort(machine.toShort())
        buffer.position(32)
        buffer.putLong(ELF_HEADER_SIZE.toLong()) // e_phoff
        buffer.position(54)
        buffer.putShort(PROGRAM_HEADER_SIZE.toShort()).putShort(1) // e_phentsize, e_phnum
        buffer.position(ELF_HEADER_SIZE)
        buffer.putInt(1) // PT_LOAD
        buffer.position(ELF_HEADER_SIZE + 48)
        buffer.putLong(align)
        return buffer.array()
    }

    /**
     * Parameters:
     *     Mandatory:
     *         - bytes (ByteArray): The file's first bytes.
     *     Optional:
     *         - page (Long): The page size.
     *     Default:
     *         - page: 4096
     * Returns:
     *     Problem?: What ElfInspector finds wrong, or null.
     */
    private fun problem(bytes: ByteArray, page: Long = PAGE_4K): Problem? = ElfInspector.check(bytes, page).problem

    /** An AArch64 PIE with 16 KB segments works on 4 KB and 16 KB devices. */
    @Test
    fun acceptsPieArm64() {
        assertTrue(ElfInspector.check(elf(), PAGE_4K).ok)
        assertTrue(ElfInspector.check(elf(), PAGE_16K).ok)
    }

    /** Each kind of wrong file is named. */
    @Test
    fun rejectsWrongBinaries() {
        assertEquals(Problem.TOO_SMALL, problem(ByteArray(10)))
        assertEquals(Problem.NOT_ELF, problem(ByteArray(128)))
        assertEquals(Problem.NOT_64_BIT, problem(elf(elfClass = 1)))
        assertEquals(Problem.NOT_LITTLE_ENDIAN, problem(elf(data = 2)))
        assertEquals(Problem.NOT_PIE, problem(elf(type = 2)))
        assertEquals(Problem.NOT_EXECUTABLE, problem(elf(type = 1)))
        assertEquals(Problem.NOT_ARM64, problem(elf(machine = EM_X86_64)))
    }

    /** 4 KB segments cannot be loaded on a 16 KB device. */
    @Test
    fun rejectsSegmentsSmallerThanThePageSize() {
        assertTrue(ElfInspector.check(elf(align = 0x1000), PAGE_4K).ok)
        assertEquals(Problem.PAGE_ALIGNMENT, problem(elf(align = 0x1000), page = PAGE_16K))
    }

    /** Program headers past the end of what was read are reported, not read out of bounds. */
    @Test
    fun rejectsProgramHeadersOutsideTheBuffer() {
        assertEquals(Problem.HEADERS_OUT_OF_RANGE, problem(elf().copyOf(80)))
    }
}
