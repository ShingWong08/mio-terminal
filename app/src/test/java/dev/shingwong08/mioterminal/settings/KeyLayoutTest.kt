package dev.shingwong08.mioterminal.settings

import dev.shingwong08.mioterminal.terminal.KeyEncoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyLayoutTest {
    /** The default rows parse into the expected keys. */
    @Test
    fun defaultLayout() {
        val rows = KeyLayout.parse(KeyLayout.DEFAULT_ROWS)
        assertEquals(2, rows.size)
        assertEquals(7, rows[0].size)
        assertEquals(KeyLayout.Press("↑", KeyEncoder.Key.UP, repeats = true), rows[0][4])
        assertEquals(KeyLayout.Modifier("CTRL", KeyEncoder.CTRL), rows[1][1])
        assertEquals(KeyLayout.Type("/", "/"), rows[0][1])
    }

    /** Quoted macros with escapes, literal text, and names in any case. */
    @Test
    fun macrosAndLiterals() {
        val row = KeyLayout.parse(listOf("\"ls -la\\n\" | paste f12 \"say \\\"hi\\\"\""))[0]
        assertEquals(KeyLayout.Type("ls -la", "ls -la\r"), row[0])
        assertEquals(KeyLayout.Type("|", "|"), row[1])
        assertEquals(KeyLayout.Command("PASTE", KeyLayout.Cmd.PASTE), row[2])
        assertTrue(row[3] is KeyLayout.Press)
        assertEquals("say \"hi\"", (row[4] as KeyLayout.Type).text)
    }

    /** At most 3 rows of 12 keys. */
    @Test
    fun limits() {
        val many = (1..20).joinToString(" ") { eachNumber -> "K$eachNumber" }
        val rows = KeyLayout.parse(listOf(many, "A", "B", "C", ""))
        assertEquals(3, rows.size)
        assertEquals(12, rows[0].size)
    }
}
