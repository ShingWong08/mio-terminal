package dev.shingwong08.mioterminal.core

import android.content.Context
import androidx.core.content.edit

private const val PREFERENCES_NAME = "settings"
private const val KEY_LAST_CONNECT_PORT = "last_connect_port"
private const val KEY_PAIRED = "paired"

/**
 * Small values the app remembers between launches. The user's own settings live in the config
 * file instead (settings.ConfigStore).
 *
 * Parameters:
 *     Mandatory:
 *         - context (Context): Any context of the app.
 */
class Prefs(context: Context) {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    /** Last Wireless debugging connect port that worked; tried first on the next connection. */
    var lastConnectPort: Int
        get() = preferences.getInt(KEY_LAST_CONNECT_PORT, 0)
        set(port) = preferences.edit { putInt(KEY_LAST_CONNECT_PORT, port) }

    /** adb pair succeeded at least once on this install. */
    var paired: Boolean
        get() = preferences.getBoolean(KEY_PAIRED, false)
        set(isPaired) = preferences.edit { putBoolean(KEY_PAIRED, isPaired) }
}
