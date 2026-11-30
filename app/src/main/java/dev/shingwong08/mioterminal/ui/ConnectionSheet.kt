package dev.shingwong08.mioterminal.ui

import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import dev.shingwong08.mioterminal.App
import dev.shingwong08.mioterminal.R
import dev.shingwong08.mioterminal.adb.AdbConnection
import dev.shingwong08.mioterminal.core.Notifications
import dev.shingwong08.mioterminal.databinding.SheetConnectionBinding
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

private const val PAIRING_CODE_LENGTH = 6
private const val MAX_PORT = 65535

/**
 * Wireless debugging set-up: turn it on, pair (notification or manual), connect.
 *
 * Parameters:
 *     Mandatory:
 *         - activity (MainActivity): The screen the sheet belongs to.
 *         - app (App): For the connection and the discovery.
 *         - onConnected ((String) -> Unit): Called with the serial once connected (the sheet
 *           has closed by then).
 */
class ConnectionSheet(
    private val activity: MainActivity,
    private val app: App,
    private val onConnected: (String) -> Unit,
) {
    private val binding = SheetConnectionBinding.inflate(activity.layoutInflater)
    private val dialog = BottomSheetDialog(activity)
    private var watch: Job? = null
    private var busy = false

    init {
        dialog.setContentView(binding.root)
        UiFont.apply(binding.root, activity.uiTypeface)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true

        binding.openSettings.setOnClickListener { activity.startActivity(Notifications.developerOptionsIntent()) }
        binding.pairNotification.setOnClickListener { activity.startPairingAssistant() }
        binding.pairManual.setOnClickListener { pairManually() }
        binding.connect.setOnClickListener { connect() }
        binding.autoEnable.setOnClickListener {
            val serial = (app.connection.state.value as? AdbConnection.State.Connected)?.serial ?: return@setOnClickListener
            activity.grantAutoEnable(serial)
            binding.autoEnable.isVisible = false
        }

        // While the sheet is open: look for the pairing port and follow the connection.
        dialog.setOnShowListener {
            app.discovery.startPairing()
            watch = activity.lifecycleScope.launch {
                launch {
                    app.discovery.pairing.collect { endpoint ->
                        if (endpoint != null && binding.port.text.isNullOrEmpty()) binding.port.setText(endpoint.port.toString())
                    }
                }
                app.connection.state.collect(::render)
            }
        }
        dialog.setOnDismissListener {
            watch?.cancel()
            app.discovery.stopPairing()
        }
    }

    /** Opens the sheet. */
    fun show() = dialog.show()

    /** Closes the sheet. */
    fun dismiss() = dialog.dismiss()

    /**
     * Shows the connection state and enables the buttons that make sense in it.
     *
     * Parameters:
     *     Mandatory:
     *         - state (AdbConnection.State): The connection.
     */
    private fun render(state: AdbConnection.State) {
        binding.state.text = activity.describe(state)
        val detail = (state as? AdbConnection.State.Offline)?.detail.orEmpty()
        binding.detail.text = detail
        binding.detail.isVisible = detail.isNotBlank()
        binding.autoEnable.isVisible = state is AdbConnection.State.Connected && !app.connection.canWriteSecureSettings()
        val working = state is AdbConnection.State.Working || busy
        binding.connect.isEnabled = !working
        binding.pairManual.isEnabled = !working
    }

    /** Pairs with the port and code typed into the sheet, then connects. */
    private fun pairManually() {
        val port = binding.port.text?.toString()?.toIntOrNull()
        val code = binding.code.text?.toString().orEmpty()
        binding.portLayout.error = if (port == null || port !in 1..MAX_PORT) activity.getString(R.string.sheet_bad_port) else null
        val codeValid = code.length == PAIRING_CODE_LENGTH && code.all(Char::isDigit)
        binding.codeLayout.error = if (!codeValid) activity.getString(R.string.sheet_bad_code) else null
        if (binding.portLayout.error != null || binding.codeLayout.error != null || port == null) return
        activity.lifecycleScope.launch {
            busy = true
            val result = app.connection.pair(port, code)
            if (result.ok) {
                binding.code.text = null
                connectNow()
            }
            busy = false
            render(app.connection.state.value)
        }
    }

    /** The Connect button. */
    private fun connect() {
        activity.lifecycleScope.launch { connectNow() }
    }

    /** Connects; on success the sheet closes and [onConnected] opens the adb shell. */
    private suspend fun connectNow() {
        val state = app.connection.connect()
        if (state is AdbConnection.State.Connected) {
            dialog.dismiss()
            onConnected(state.serial)
        }
    }
}
