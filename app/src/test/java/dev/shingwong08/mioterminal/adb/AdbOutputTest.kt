package dev.shingwong08.mioterminal.adb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdbOutputTest {
    /** `adb connect` answers: connected, refused (old port), and other failures. */
    @Test
    fun connectResults() {
        assertEquals(AdbOutput.Connect.CONNECTED, AdbOutput.connect("connected to 127.0.0.1:41213"))
        assertEquals(AdbOutput.Connect.CONNECTED, AdbOutput.connect("already connected to 127.0.0.1:41213"))
        assertEquals(
            AdbOutput.Connect.REFUSED,
            AdbOutput.connect("failed to connect to '127.0.0.1:41213': Connection refused"),
        )
        assertEquals(AdbOutput.Connect.FAILED, AdbOutput.connect("failed to authenticate to 127.0.0.1:41213"))
        assertEquals(AdbOutput.Connect.FAILED, AdbOutput.connect(""))
    }

    /** `adb pair` success and failure. */
    @Test
    fun pairResult() {
        assertTrue(AdbOutput.pairSucceeded("Successfully paired to 127.0.0.1:37123 [guid=adb-R5CX-abc]"))
        assertFalse(AdbOutput.pairSucceeded("Failed: Wrong password or connection was dropped."))
    }

    /** `adb devices`: the daemon and header lines are skipped. */
    @Test
    fun devicesList() {
        val output = """
            * daemon started successfully
            List of devices attached
            127.0.0.1:41213	device
            emulator-5554	offline
        """.trimIndent()
        assertEquals(mapOf("127.0.0.1:41213" to "device", "emulator-5554" to "offline"), AdbOutput.devices(output))
        assertEquals(emptyMap<String, String>(), AdbOutput.devices("List of devices attached\n"))
    }

    /** The code alone, with a port before or after it, or with host:port; junk is refused. */
    @Test
    fun pairingInput() {
        assertEquals(PairingInput.Parsed("123456", null), PairingInput.parse("123456"))
        assertEquals(PairingInput.Parsed("123456", 37123), PairingInput.parse(" 37123 123456 "))
        assertEquals(PairingInput.Parsed("123456", 37123), PairingInput.parse("123456 37123"))
        assertEquals(PairingInput.Parsed("654321", 40001), PairingInput.parse("192.168.1.20:40001 654321"))
        assertNull(PairingInput.parse(""))
        assertNull(PairingInput.parse("12345"))
        assertNull(PairingInput.parse("abc 123456"))
        assertNull(PairingInput.parse("123456 99999"))
    }
}
