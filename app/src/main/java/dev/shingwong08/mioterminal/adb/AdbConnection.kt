package dev.shingwong08.mioterminal.adb

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.provider.Settings
import dev.shingwong08.mioterminal.core.AppPaths
import dev.shingwong08.mioterminal.core.Prefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** Settings.Global key of the Wireless debugging switch. */
private const val ADB_WIFI_ENABLED = "adb_wifi_enabled"
private const val LOOPBACK = "127.0.0.1"

/** How long to wait for the connect port to show up over mDNS. */
private const val SEARCH_TIMEOUT_MS = 6_000L
private const val CONNECT_TIMEOUT_MS = 6_000L
private const val WAIT_FOR_DEVICE_TIMEOUT_MS = 5_000L
private const val DISCONNECT_TIMEOUT_MS = 3_000L
private const val DEVICES_TIMEOUT_MS = 8_000L
private const val KILL_SERVER_TIMEOUT_MS = 3_000L

/** Pairing waits for the user's phone to answer, so it gets more time. */
private const val PAIR_TIMEOUT_MS = 20_000L
private const val GRANT_TIMEOUT_MS = 10_000L

/**
 * Connects the app's adb to this device's own adbd over Wireless debugging.
 *
 * connect(): reuse an existing connection, else turn Wireless debugging on (when the app holds
 * WRITE_SECURE_SETTINGS), try the last port, then the port found over mDNS.
 *
 * Parameters:
 *     Mandatory:
 *         - context (Context): For settings, permissions and the network state.
 *         - paths (AppPaths): Where the launcher and the adb files are.
 *         - prefs (Prefs): Remembers the last port that worked and whether pairing ever worked.
 *         - adbStatus (Deferred<AdbBinary.Status>): Which adb to run, once it has been set up.
 *         - discovery (WirelessDiscovery): Finds the connect and pairing ports over mDNS.
 */
class AdbConnection(
    private val context: Context,
    private val paths: AppPaths,
    private val prefs: Prefs,
    private val adbStatus: Deferred<AdbBinary.Status>,
    val discovery: WirelessDiscovery,
) {
    sealed interface State {
        data object Idle : State
        data class Working(val step: Step) : State
        data class Connected(val serial: String) : State
        data class Offline(val reason: Reason, val detail: String = "") : State
    }

    enum class Step { STARTING, ENABLING_WIRELESS, SEARCHING, CONNECTING, PAIRING }
    enum class Reason { NO_ADB, NO_WIFI, WIRELESS_OFF, NOT_PAIRED, FAILED }

    class PairResult(val ok: Boolean, val output: String)

    private val mutableState = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = mutableState.asStateFlow()

    /** One connection attempt at a time; a second caller waits and gets the fresh result. */
    private val mutex = Mutex()

    /**
     * A runner for adb commands, once adb has been set up.
     *
     * Returns:
     *     AdbRunner?: null when no adb works on this device.
     */
    suspend fun runner(): AdbRunner? {
        val status = adbStatus.await()
        return if (status.path != null) AdbRunner(paths, status) else null
    }

    /**
     * Connects adb to this device, updating [state] along the way.
     *
     * Returns:
     *     State: Connected with the serial, or Offline with the reason (never Idle or Working).
     */
    suspend fun connect(): State = mutex.withLock {
        val result = try {
            connectOnce()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            State.Offline(Reason.FAILED, error.toString())
        }
        mutableState.value = result
        result
    }

    /**
     * One connection attempt: an existing connection, then the last port, then the port found
     * over mDNS. Called with [mutex] held.
     *
     * Returns:
     *     State: Connected or Offline.
     */
    private suspend fun connectOnce(): State {
        mutableState.value = State.Working(Step.STARTING)
        val adb = runner() ?: return State.Offline(Reason.NO_ADB)

        // The server outlives activities, so a previous connection may still be up.
        connectedSerial(adb)?.let { serial -> return State.Connected(serial) }

        val onWifi = isOnWifi()
        if (onWifi && canWriteSecureSettings() && !wirelessDebuggingOn()) {
            mutableState.value = State.Working(Step.ENABLING_WIRELESS)
            enableWirelessDebugging()
        }

        discovery.startConnect()
        try {
            // The port only changes when Wireless debugging restarts, so the last one usually works.
            val lastPort = prefs.lastConnectPort
            var lastPortResult: State? = null
            if (lastPort > 0) {
                mutableState.value = State.Working(Step.CONNECTING)
                lastPortResult = tryConnect(adb, lastPort)
                if (lastPortResult is State.Connected) return lastPortResult
            }
            mutableState.value = State.Working(Step.SEARCHING)
            val endpoint = withTimeoutOrNull(SEARCH_TIMEOUT_MS) { discovery.connect.filterNotNull().first() }
                ?: return lastPortResult?.takeIf { result -> (result as? State.Offline)?.reason == Reason.NOT_PAIRED }
                    ?: State.Offline(if (onWifi) Reason.WIRELESS_OFF else Reason.NO_WIFI)
            if (endpoint.port == lastPort && lastPortResult != null) return lastPortResult
            mutableState.value = State.Working(Step.CONNECTING)
            return tryConnect(adb, endpoint.port)
        } finally {
            discovery.stopConnect()
        }
    }

    /**
     * Runs `adb connect` on one port and waits until the device is usable.
     *
     * Parameters:
     *     Mandatory:
     *         - adb (AdbRunner): Runs the commands.
     *         - port (Int): The Wireless debugging connect port to try.
     * Returns:
     *     State: Connected; Offline(NOT_PAIRED) when adbd does not accept this app's key;
     *     Offline(WIRELESS_OFF) when nothing listens on the port.
     */
    private suspend fun tryConnect(adb: AdbRunner, port: Int): State {
        val serial = "$LOOPBACK:$port"
        val connectResult = adb.run("connect", serial, timeoutMs = CONNECT_TIMEOUT_MS)
        return when (AdbOutput.connect(connectResult.output)) {
            AdbOutput.Connect.CONNECTED -> {
                val ready = adb.run("-s", serial, "wait-for-device", timeoutMs = WAIT_FOR_DEVICE_TIMEOUT_MS)
                if (ready.ok) {
                    prefs.lastConnectPort = port
                    prefs.paired = true
                    State.Connected(serial)
                } else {
                    adb.run("disconnect", serial, timeoutMs = DISCONNECT_TIMEOUT_MS)
                    State.Offline(Reason.NOT_PAIRED, connectResult.output + "\n" + ready.output)
                }
            }
            AdbOutput.Connect.REFUSED -> State.Offline(Reason.WIRELESS_OFF, connectResult.output)
            AdbOutput.Connect.FAILED -> State.Offline(Reason.NOT_PAIRED, connectResult.output)
        }
    }

    /**
     * Finds a connection to this device that adb already has.
     *
     * Parameters:
     *     Mandatory:
     *         - adb (AdbRunner): Runs `adb devices`.
     * Returns:
     *     String?: The serial ("127.0.0.1:PORT") of a usable loopback device, or null.
     */
    private suspend fun connectedSerial(adb: AdbRunner): String? {
        val result = adb.run("devices", timeoutMs = DEVICES_TIMEOUT_MS)
        return AdbOutput.devices(result.output).entries
            .firstOrNull { (eachSerial, eachState) -> eachSerial.startsWith("$LOOPBACK:") && eachState == "device" }
            ?.key
    }

    /**
     * Re-checks a connection the UI believes is up (e.g. after returning to the app) and marks
     * it Offline when it is gone. Does nothing while a connection attempt is running.
     */
    suspend fun refresh() {
        val current = mutableState.value as? State.Connected ?: return
        if (mutex.isLocked) return
        val adb = runner() ?: return
        if (connectedSerial(adb) != current.serial) {
            mutableState.compareAndSet(current, State.Offline(Reason.FAILED, "disconnected"))
        }
    }

    /** Stops the adb server (it would otherwise live as long as the app process). */
    suspend fun shutdown() {
        runner()?.run("kill-server", timeoutMs = KILL_SERVER_TIMEOUT_MS)
        mutableState.value = State.Idle
    }

    /**
     * Pairs this app's adb with the device's adbd (`adb pair`).
     *
     * Parameters:
     *     Mandatory:
     *         - port (Int): The pairing port shown in "Pair device with pairing code".
     *         - code (String): The 6-digit pairing code shown there.
     * Returns:
     *     PairResult: ok when pairing worked, and what adb printed.
     */
    suspend fun pair(port: Int, code: String): PairResult {
        val adb = runner() ?: return PairResult(false, "adb unavailable")
        mutableState.value = State.Working(Step.PAIRING)
        val result = adb.run("pair", "$LOOPBACK:$port", code, timeoutMs = PAIR_TIMEOUT_MS)
        val paired = AdbOutput.pairSucceeded(result.output)
        if (paired) prefs.paired = true
        mutableState.value = if (paired) State.Idle else State.Offline(Reason.NOT_PAIRED, result.output)
        return PairResult(paired, result.output)
    }

    /**
     * Tells whether the app may switch Wireless debugging on by itself.
     *
     * Returns:
     *     Boolean: true when WRITE_SECURE_SETTINGS has been granted (through adb).
     */
    fun canWriteSecureSettings(): Boolean =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /**
     * Lets the app turn Wireless debugging on by itself from now on, by granting itself
     * WRITE_SECURE_SETTINGS through the adb connection.
     *
     * Parameters:
     *     Mandatory:
     *         - serial (String): The connected device to run `pm grant` on.
     * Returns:
     *     Boolean: true when the permission is held afterwards.
     */
    suspend fun grantAutoEnable(serial: String): Boolean {
        val adb = runner() ?: return false
        adb.run(
            "-s", serial, "shell", "pm", "grant", context.packageName,
            Manifest.permission.WRITE_SECURE_SETTINGS,
            timeoutMs = GRANT_TIMEOUT_MS,
        )
        return canWriteSecureSettings()
    }

    /**
     * Reads the Wireless debugging switch.
     *
     * Returns:
     *     Boolean: true when it is on; false when it is off or cannot be read.
     */
    private fun wirelessDebuggingOn(): Boolean = try {
        Settings.Global.getInt(context.contentResolver, ADB_WIFI_ENABLED, 0) == 1
    } catch (_: Exception) {
        false
    }

    /** Switches Wireless debugging on. Needs WRITE_SECURE_SETTINGS; does nothing without it. */
    private fun enableWirelessDebugging() {
        try {
            Settings.Global.putInt(context.contentResolver, ADB_WIFI_ENABLED, 1)
        } catch (_: Exception) {
            // Not allowed: connecting then reports Wireless debugging as off.
        }
    }

    /**
     * Tells whether the active network is Wi-Fi (Wireless debugging only works on Wi-Fi).
     *
     * Returns:
     *     Boolean: true on Wi-Fi; false on mobile data, no network or when it cannot be read.
     */
    fun isOnWifi(): Boolean {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return false
        val capabilities = connectivity.getNetworkCapabilities(connectivity.activeNetwork) ?: return false
        return capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
    }
}
