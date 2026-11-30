package dev.shingwong08.mioterminal.service

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.shingwong08.mioterminal.App
import dev.shingwong08.mioterminal.R
import dev.shingwong08.mioterminal.adb.AdbConnection
import dev.shingwong08.mioterminal.adb.PairingInput
import dev.shingwong08.mioterminal.core.Notifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private const val ACTION_START = "dev.shingwong08.mioterminal.pairing.START"
private const val ACTION_REPLY = "dev.shingwong08.mioterminal.pairing.REPLY"
private const val ACTION_STOP = "dev.shingwong08.mioterminal.pairing.STOP"
private const val KEY_TEXT = "pairing_input"

/** The helper gives up after ten minutes, so a forgotten notification does not stay forever. */
private const val TIMEOUT_MS = 10 * 60 * 1000L

/** Android 14: a foreground service must declare its type. */
private const val SDK_FOREGROUND_SERVICE_TYPES = 34

// Request codes keep the notification's PendingIntents apart.
private const val REQUEST_REPLY = 1
private const val REQUEST_SETTINGS = 2
private const val REQUEST_STOP = 3
private const val NO_ICON = 0

/**
 * Pairing helper. Android closes the "Pair device with pairing code" dialog when another app
 * comes to the front, so the code is typed into this notification (Direct Reply) instead.
 * Runs as a foreground service: a cached background app would be frozen and miss the mDNS
 * announcement of the pairing port.
 */
class PairingService : Service() {
    private val app get() = application as App
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watchJob: Job? = null
    private var timeoutJob: Job? = null
    private var pairingJob: Job? = null
    private var discovering = false

    /** Starts looking for the pairing port, once per service. */
    private fun startDiscovery() {
        if (!discovering) {
            discovering = true
            app.discovery.startPairing()
        }
    }

    /** Stops looking for the pairing port, if this service started it. */
    private fun stopDiscovery() {
        if (discovering) {
            discovering = false
            app.discovery.stopPairing()
        }
    }

    /** Not a bound service. */
    override fun onBind(intent: Intent?): IBinder? = null

    /**
     * Handles the start, the typed reply and the stop button of the notification.
     *
     * Parameters:
     *     Mandatory:
     *         - intent (Intent?): Carries ACTION_START, ACTION_REPLY or ACTION_STOP.
     *         - flags (Int): Unused.
     *         - startId (Int): Unused.
     * Returns:
     *     Int: START_NOT_STICKY; the helper is not restarted after the process dies.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> start()
            ACTION_REPLY -> onReply(intent)
            else -> stop()
        }
        return START_NOT_STICKY
    }

    /** Shows the notification, starts discovery and the ten-minute timeout. */
    private fun start() {
        ServiceCompat.startForeground(
            this, Notifications.ID_PAIRING, searchingNotification(),
            if (Build.VERSION.SDK_INT >= SDK_FOREGROUND_SERVICE_TYPES) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        startDiscovery()
        watchJob?.cancel()
        watchJob = scope.launch {
            app.discovery.pairing.collect { endpoint ->
                if (pairingJob?.isActive != true) {
                    notify(if (endpoint != null) foundNotification(endpoint.port) else searchingNotification())
                }
            }
        }
        timeoutJob?.cancel()
        timeoutJob = scope.launch {
            delay(TIMEOUT_MS)
            stop()
        }
    }

    /**
     * Pairs with the code the user typed into the notification, then connects.
     *
     * Parameters:
     *     Mandatory:
     *         - intent (Intent): The reply intent; it carries the typed text as RemoteInput.
     */
    private fun onReply(intent: Intent) {
        val text = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_TEXT)?.toString().orEmpty()
        val parsed = PairingInput.parse(text)
        if (parsed == null) {
            notify(problemNotification(getString(R.string.pair_bad_input)))
            return
        }
        val port = parsed.port ?: app.discovery.pairing.value?.port
        if (port == null) {
            notify(problemNotification(getString(R.string.pair_no_port)))
            return
        }
        if (pairingJob?.isActive == true) return
        pairingJob = scope.launch {
            notify(progressNotification(getString(R.string.pair_pairing, port)))
            val result = app.connection.pair(port, parsed.code)
            if (!result.ok) {
                val lastLine = result.output.lineSequence().lastOrNull().orEmpty()
                notify(problemNotification(getString(R.string.pair_failed, lastLine)))
                return@launch
            }
            stopDiscovery()
            watchJob?.cancel()
            notify(progressNotification(getString(R.string.pair_connecting)))
            val state = app.connection.connect()
            if (state is AdbConnection.State.Connected) {
                finishWith(doneNotification())
            } else {
                notify(problemNotification(getString(R.string.pair_paired_not_connected)))
            }
        }
    }

    /**
     * Ends the service but leaves a last notification behind (it can be swiped away).
     *
     * Parameters:
     *     Mandatory:
     *         - notification (Notification): The notification to leave.
     */
    private fun finishWith(notification: Notification) {
        stopDiscovery()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_DETACH)
        getSystemService(NotificationManager::class.java)?.notify(Notifications.ID_PAIRING, notification)
        stopSelf()
    }

    /** Ends the service and removes its notification. */
    private fun stop() {
        stopDiscovery()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    /** Cancels everything the service started. */
    override fun onDestroy() {
        scope.cancel()
        stopDiscovery()
        super.onDestroy()
    }

    // -----------------------------------------------------------------------------------------
    // Notifications

    /**
     * Replaces the pairing notification.
     *
     * Parameters:
     *     Mandatory:
     *         - notification (Notification): The new content.
     */
    private fun notify(notification: Notification) {
        getSystemService(NotificationManager::class.java)?.notify(Notifications.ID_PAIRING, notification)
    }

    /**
     * The part every pairing notification shares: channel, icon, title and text.
     *
     * Parameters:
     *     Mandatory:
     *         - text (String): The message, shown in full when expanded.
     * Returns:
     *     NotificationCompat.Builder: Ready for the actions of one state.
     */
    private fun baseNotification(text: String): NotificationCompat.Builder =
        NotificationCompat.Builder(this, Notifications.CHANNEL_PAIRING)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.pair_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(Notifications.openApp(this))

    /**
     * The "Enter code" action, with a text field (Direct Reply).
     *
     * Returns:
     *     NotificationCompat.Action: Sends the typed text back to this service.
     */
    private fun replyAction(): NotificationCompat.Action {
        val replyIntent = PendingIntent.getService(
            this, REQUEST_REPLY, Intent(this, PairingService::class.java).setAction(ACTION_REPLY),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
        )
        val input = RemoteInput.Builder(KEY_TEXT).setLabel(getString(R.string.pair_input_label)).build()
        return NotificationCompat.Action.Builder(R.drawable.ic_notification, getString(R.string.pair_action_enter), replyIntent)
            .addRemoteInput(input)
            .setAllowGeneratedReplies(false)
            .build()
    }

    /**
     * The "Open settings" action.
     *
     * Returns:
     *     NotificationCompat.Action: Opens Developer options.
     */
    private fun settingsAction(): NotificationCompat.Action = NotificationCompat.Action(
        NO_ICON, getString(R.string.pair_action_settings),
        PendingIntent.getActivity(this, REQUEST_SETTINGS, Notifications.developerOptionsIntent(), PendingIntent.FLAG_IMMUTABLE),
    )

    /**
     * The "Stop" action.
     *
     * Returns:
     *     NotificationCompat.Action: Ends the helper.
     */
    private fun stopAction(): NotificationCompat.Action = NotificationCompat.Action(
        NO_ICON, getString(R.string.pair_action_stop),
        PendingIntent.getService(
            this, REQUEST_STOP, Intent(this, PairingService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        ),
    )

    /**
     * Looking for the pairing port (the pairing dialog is not open yet).
     *
     * Returns:
     *     Notification: With the reply, settings and stop actions.
     */
    private fun searchingNotification(): Notification = baseNotification(getString(R.string.pair_searching))
        .addAction(replyAction()).addAction(settingsAction()).addAction(stopAction()).build()

    /**
     * The pairing port was found: the user only needs to type the code.
     *
     * Parameters:
     *     Mandatory:
     *         - port (Int): The pairing port.
     * Returns:
     *     Notification: With the reply and stop actions.
     */
    private fun foundNotification(port: Int): Notification = baseNotification(getString(R.string.pair_found, port))
        .addAction(replyAction()).addAction(stopAction()).build()

    /**
     * Pairing or connecting is in progress.
     *
     * Parameters:
     *     Mandatory:
     *         - text (String): What is happening.
     * Returns:
     *     Notification: With an indeterminate progress bar and no actions.
     */
    private fun progressNotification(text: String): Notification = baseNotification(text).setProgress(0, 0, true).build()

    /**
     * Something went wrong; the user can type again.
     *
     * Parameters:
     *     Mandatory:
     *         - text (String): What went wrong.
     * Returns:
     *     Notification: With the reply and stop actions.
     */
    private fun problemNotification(text: String): Notification = baseNotification(text)
        .addAction(replyAction()).addAction(stopAction()).build()

    /**
     * Paired and connected.
     *
     * Returns:
     *     Notification: Can be swiped away and disappears when tapped.
     */
    private fun doneNotification(): Notification = baseNotification(getString(R.string.pair_done))
        .setOngoing(false).setAutoCancel(true).build()

    companion object {
        /**
         * Starts the pairing helper (its notification appears at once).
         *
         * Parameters:
         *     Mandatory:
         *         - context (Context): Any context of the app.
         */
        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, PairingService::class.java).setAction(ACTION_START))
        }
    }
}
