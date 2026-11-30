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
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dev.shingwong08.mioterminal.App
import dev.shingwong08.mioterminal.R
import dev.shingwong08.mioterminal.adb.AdbConnection
import dev.shingwong08.mioterminal.core.Notifications
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

private const val ACTION_STOP_ALL = "dev.shingwong08.mioterminal.sessions.STOP_ALL"

/** Android 14: a foreground service must declare its type. */
private const val SDK_FOREGROUND_SERVICE_TYPES = 34
private const val REQUEST_STOP_ALL = 0
private const val NO_ICON = 0

/**
 * Keeps the process (terminal sessions and the adb server it started) alive while the app is
 * in the background. Runs while at least one session exists.
 */
class SessionService : Service() {
    private val app get() = application as App
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Not a bound service. */
    override fun onBind(intent: Intent?): IBinder? = null

    /** Goes to the foreground and keeps the notification in step with the sessions and adb. */
    override fun onCreate() {
        super.onCreate()
        goForeground()
        scope.launch {
            combine(app.sessions.sessions, app.connection.state) { sessions, state -> sessions.size to state }
                .collect { (count, state) ->
                    if (count == 0) {
                        ServiceCompat.stopForeground(this@SessionService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else {
                        getSystemService(NotificationManager::class.java)?.notify(Notifications.ID_SESSIONS, buildNotification(count, state))
                    }
                }
        }
    }

    /**
     * Answers every start; the notification's "Exit" button arrives here too.
     *
     * Parameters:
     *     Mandatory:
     *         - intent (Intent?): ACTION_STOP_ALL ends every session; anything else only starts.
     *         - flags (Int): Unused.
     *         - startId (Int): Unused.
     * Returns:
     *     Int: START_NOT_STICKY; sessions do not survive the process anyway.
     */
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Every startForegroundService() call must be answered with startForeground().
        goForeground()
        if (intent?.action == ACTION_STOP_ALL) app.sessions.finishAll()
        return START_NOT_STICKY
    }

    /** Stops following the sessions. */
    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /** Shows the sessions notification as a foreground service. */
    private fun goForeground() {
        ServiceCompat.startForeground(
            this, Notifications.ID_SESSIONS, buildNotification(app.sessions.sessions.value.size, app.connection.state.value),
            if (Build.VERSION.SDK_INT >= SDK_FOREGROUND_SERVICE_TYPES) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
    }

    /**
     * The ongoing notification: how many sessions run and whether adb is connected.
     *
     * Parameters:
     *     Mandatory:
     *         - count (Int): Number of sessions.
     *         - state (AdbConnection.State): The adb connection.
     * Returns:
     *     Notification: Silent, opens the app, with an "Exit" action.
     */
    private fun buildNotification(count: Int, state: AdbConnection.State): Notification =
        NotificationCompat.Builder(this, Notifications.CHANNEL_SESSIONS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(
                resources.getQuantityString(R.plurals.sessions_running, count, count) + " · " +
                    getString(if (state is AdbConnection.State.Connected) R.string.status_connected else R.string.status_offline),
            )
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(Notifications.openApp(this))
            .addAction(
                NO_ICON, getString(R.string.action_exit_all),
                PendingIntent.getForegroundService(
                    this, REQUEST_STOP_ALL, Intent(this, SessionService::class.java).setAction(ACTION_STOP_ALL),
                    PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()

    companion object {
        /**
         * Starts the service if it is not running. From the background Android 12+ refuses
         * that; the next start in the foreground tries again.
         *
         * Parameters:
         *     Mandatory:
         *         - context (Context): Any context of the app.
         */
        fun ensureRunning(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, SessionService::class.java))
            } catch (_: Exception) {
                // Not allowed from the background (Android 12+); the next foreground start retries.
            }
        }
    }
}
