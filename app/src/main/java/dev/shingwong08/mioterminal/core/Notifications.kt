package dev.shingwong08.mioterminal.core

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.provider.Settings
import dev.shingwong08.mioterminal.R
import dev.shingwong08.mioterminal.ui.MainActivity

/** Opens Developer options scrolled to (and highlighting) the Wireless debugging entry. */
private const val WIRELESS_DEBUGGING_SETTING_KEY = "toggle_adb_wireless"
private const val SETTINGS_HIGHLIGHT_EXTRA = ":settings:fragment_args_key"
private const val OPEN_APP_REQUEST_CODE = 0

/** Notification channels, notification ids and the intents notifications open. */
object Notifications {
    const val CHANNEL_SESSIONS = "sessions"
    const val CHANNEL_PAIRING = "pairing"

    const val ID_SESSIONS = 1
    const val ID_PAIRING = 2

    /**
     * Registers the app's notification channels. Registering a channel that exists already
     * only updates its name, so this is safe on every start.
     *
     * Parameters:
     *     Mandatory:
     *         - context (Context): Any context of the app.
     */
    fun createChannels(context: Context) {
        val notificationManager = context.getSystemService(NotificationManager::class.java) ?: return
        notificationManager.createNotificationChannels(
            listOf(
                NotificationChannel(
                    CHANNEL_SESSIONS,
                    context.getString(R.string.channel_sessions),
                    NotificationManager.IMPORTANCE_LOW,
                ).apply { setShowBadge(false) },
                // High importance: shown as a heads-up over the system pairing dialog, so the
                // code can be typed without even pulling the shade down.
                NotificationChannel(
                    CHANNEL_PAIRING,
                    context.getString(R.string.channel_pairing),
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply { setShowBadge(false) },
            ),
        )
    }

    /**
     * The intent a notification uses to bring the terminal to the front.
     *
     * Parameters:
     *     Mandatory:
     *         - context (Context): Any context of the app.
     * Returns:
     *     PendingIntent: Opens MainActivity, reusing it when it is already on top.
     */
    fun openApp(context: Context): PendingIntent = PendingIntent.getActivity(
        context,
        OPEN_APP_REQUEST_CODE,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    /**
     * The intent for Developer options, with the Wireless debugging entry highlighted where the
     * Settings app supports it.
     *
     * Returns:
     *     Intent: Ready for startActivity() from any context (it carries FLAG_ACTIVITY_NEW_TASK).
     */
    fun developerOptionsIntent(): Intent =
        Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
            .putExtra(SETTINGS_HIGHLIGHT_EXTRA, WIRELESS_DEBUGGING_SETTING_KEY)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}
