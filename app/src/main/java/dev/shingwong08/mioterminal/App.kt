package dev.shingwong08.mioterminal

import android.app.Application
import android.content.Intent
import androidx.appcompat.app.AppCompatDelegate
import dev.shingwong08.mioterminal.adb.AdbBinary
import dev.shingwong08.mioterminal.adb.AdbConnection
import dev.shingwong08.mioterminal.adb.WirelessDiscovery
import dev.shingwong08.mioterminal.core.AppPaths
import dev.shingwong08.mioterminal.core.Notifications
import dev.shingwong08.mioterminal.core.Prefs
import dev.shingwong08.mioterminal.service.PairingService
import dev.shingwong08.mioterminal.session.SessionManager
import dev.shingwong08.mioterminal.settings.ConfigStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Date

/** "Exit" waits this long for adb's server to stop before the process ends anyway. */
private const val SHUTDOWN_TIMEOUT_MS = 1500L

/**
 * The process: owns everything that outlives a screen (sessions, the adb connection, the
 * configuration) and starts the work every screen needs as early as possible.
 */
class App : Application() {
    lateinit var paths: AppPaths
        private set
    lateinit var prefs: Prefs
        private set
    lateinit var sessions: SessionManager
        private set
    lateinit var discovery: WirelessDiscovery
        private set
    lateinit var connection: AdbConnection
        private set
    lateinit var config: ConfigStore
        private set

    /** Process-wide scope for work that must not die with an activity. */
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** adb set-up (bundled copy installed, linker checked); runs once per process. */
    lateinit var adbStatus: Deferred<AdbBinary.Status>
        private set

    /**
     * Connection attempt started together with the process, so by the time the first screen is
     * laid out adb is usually connected already. Only made when auto_connect is on.
     */
    lateinit var autoConnect: Deferred<AdbConnection.State>
        private set

    /** The first screen consumed [autoConnect]; later screens start a fresh attempt. */
    var autoConnectUsed = false

    /**
     * Sets up the process before any screen exists: night mode, files, configuration,
     * notification channels, sessions and adb.
     */
    override fun onCreate() {
        super.onCreate()
        // Terminal-first: always the dark variant of the theme. Each screen's colors come from
        // the terminal theme or Material You (ui.UiTheme), so light terminal themes still work.
        AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES)
        paths = AppPaths(this)
        prefs = Prefs(this)
        recordCrashes()
        // A couple of kilobytes; read synchronously so the first frame already has the theme.
        config = ConfigStore(paths.configFile)
        Notifications.createChannels(this)
        sessions = SessionManager(this, paths) { config.config.value.scrollbackLines }
        adbStatus = scope.async(Dispatchers.IO) { AdbBinary(this@App, paths).prepare() }
        discovery = WirelessDiscovery(this)
        connection = AdbConnection(this, paths, prefs, adbStatus, discovery)
        autoConnect = if (config.config.value.autoConnect) {
            scope.async { connection.connect() }
        } else {
            CompletableDeferred(AdbConnection.State.Idle)
        }
    }

    /**
     * "Exit": ends every session, stops the pairing helper and adb's server. The caller then
     * ends the process.
     */
    suspend fun shutdown() {
        sessions.finishAll()
        stopService(Intent(this, PairingService::class.java))
        withTimeoutOrNull(SHUTDOWN_TIMEOUT_MS) { connection.shutdown() }
    }

    /**
     * Keeps the last uncaught exception in a file (shown by Diagnostics), then lets the system
     * handle the crash as usual.
     */
    private fun recordCrashes() {
        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                paths.crashLog.writeText(
                    "${Date()} on thread ${thread.name} (app ${BuildConfig.VERSION_NAME})\n" +
                        error.stackTraceToString(),
                )
            } catch (_: Throwable) {
                // Nothing more can be done while the process is crashing.
            }
            previousHandler?.uncaughtException(thread, error)
        }
    }
}
