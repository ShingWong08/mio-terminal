package dev.shingwong08.mioterminal.adb

private const val PAIRING_CODE_LENGTH = 6
private const val MAX_PORT = 65535
private const val MAX_PORT_DIGITS = 5
private val WHITESPACE = Regex("\\s+")
private val INPUT_SEPARATORS = Regex("[\\s,;]+")

/** Parsing of adb's human-readable output. Pure Kotlin, unit-tested. */
object AdbOutput {
    enum class Connect { CONNECTED, REFUSED, FAILED }

    /**
     * Reads the answer of `adb connect HOST:PORT`.
     *
     * Parameters:
     *     Mandatory:
     *         - output (String): Everything the command printed.
     * Returns:
     *     Connect: CONNECTED, REFUSED (nothing listens on that port, e.g. an old port), or
     *     FAILED for anything else.
     */
    fun connect(output: String): Connect = when {
        output.contains("failed", ignoreCase = true) || output.contains("cannot", ignoreCase = true) ->
            if (output.contains("refused", ignoreCase = true)) Connect.REFUSED else Connect.FAILED
        output.contains("connected to") -> Connect.CONNECTED
        else -> Connect.FAILED
    }

    /**
     * Reads the answer of `adb pair HOST:PORT CODE`.
     *
     * Parameters:
     *     Mandatory:
     *         - output (String): Everything the command printed.
     * Returns:
     *     Boolean: true when the pairing worked.
     */
    fun pairSucceeded(output: String): Boolean = output.contains("Successfully paired")

    /**
     * Reads the device list of `adb devices`.
     * Example: "List of devices attached\n127.0.0.1:41213\tdevice" -> {"127.0.0.1:41213": "device"}
     *
     * Parameters:
     *     Mandatory:
     *         - output (String): Everything the command printed.
     * Returns:
     *     Map<String, String>: Serial to state ("device", "offline", "unauthorized", ...). The
     *     header line and the "* daemon started" lines are left out.
     */
    fun devices(output: String): Map<String, String> =
        output.lineSequence()
            .map { eachLine -> eachLine.trim() }
            .filter { eachLine -> eachLine.isNotEmpty() && !eachLine.startsWith("List of devices") && !eachLine.startsWith("*") }
            .mapNotNull { eachLine ->
                val parts = eachLine.split(WHITESPACE)
                if (parts.size >= 2) parts[0] to parts[1] else null
            }
            .toMap()
}

/**
 * What the user typed into the pairing notification: the 6-digit code, optionally with the
 * pairing port ("123456", "37123 123456", "127.0.0.1:37123 123456").
 */
object PairingInput {
    data class Parsed(val code: String, val port: Int?)

    /**
     * Splits the typed text into the pairing code and the optional port.
     * Example: "127.0.0.1:37123 123456" -> Parsed(code = "123456", port = 37123)
     *
     * Parameters:
     *     Mandatory:
     *         - text (String): What the user typed; spaces, commas and semicolons separate parts.
     * Returns:
     *     Parsed?: The code and port (null when no port was typed), or null when the text has
     *     no 6-digit code or holds anything that is neither a code nor a port.
     */
    fun parse(text: String): Parsed? {
        var code: String? = null
        var port: Int? = null
        for (eachToken in text.trim().split(INPUT_SEPARATORS).filter { eachPart -> eachPart.isNotEmpty() }) {
            val portText = if (':' in eachToken) eachToken.substringAfterLast(':') else eachToken
            val number = portText.toIntOrNull()
            val isCode = eachToken.length == PAIRING_CODE_LENGTH && eachToken.all(Char::isDigit) && code == null
            val isPort = number != null && number in 1..MAX_PORT &&
                portText.length <= MAX_PORT_DIGITS && portText.all(Char::isDigit)
            when {
                isCode -> code = eachToken
                isPort -> port = number
                else -> return null
            }
        }
        return code?.let { foundCode -> Parsed(foundCode, port) }
    }
}
