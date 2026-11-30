package dev.shingwong08.mioterminal.ui

import android.Manifest
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.View
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.widget.TooltipCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.tabs.TabLayout
import dev.shingwong08.mioterminal.R
import dev.shingwong08.mioterminal.adb.AdbBinary
import dev.shingwong08.mioterminal.adb.AdbConnection
import dev.shingwong08.mioterminal.adb.AdbConnection.State
import dev.shingwong08.mioterminal.core.Notifications
import dev.shingwong08.mioterminal.databinding.ActivityMainBinding
import dev.shingwong08.mioterminal.service.PairingService
import dev.shingwong08.mioterminal.session.TerminalSession
import dev.shingwong08.mioterminal.session.TerminalSession.Kind
import dev.shingwong08.mioterminal.settings.ConfigFile
import dev.shingwong08.mioterminal.settings.Fonts
import dev.shingwong08.mioterminal.settings.KeyLayout
import dev.shingwong08.mioterminal.settings.TerminalConfig
import dev.shingwong08.mioterminal.settings.Themes
import dev.shingwong08.mioterminal.terminal.ColorScheme
import dev.shingwong08.mioterminal.terminal.TerminalEmulator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/** With auto_connect, how long the first screen waits for adb before showing a local shell. */
private const val FAST_CONNECT_MS = 2500L

/** Bells closer together than this are merged (a program printing many BELs). */
private const val BELL_INTERVAL_MS = 300L

/** "Exit" ends the process after the screen had time to close. */
private const val EXIT_DELAY_MS = 300L

// The lamp breathes (fades between these alphas) while connecting.
private const val PULSE_LOW_ALPHA = 0.3f
private const val PULSE_DURATION_MS = 650L

// Alphas of the terminal-colored chrome.
private const val RIPPLE_ALPHA = 0x22
private const val EXTRA_KEY_TEXT_ALPHA = 0xC8
private const val EXTRA_KEY_PRESSED_MIX = 0.18f
private const val EXTRA_KEY_ONCE_MIX = 0.35f

/** Above this luminance the bars are light, so the system bar icons turn dark. */
private const val LIGHT_LUMINANCE = 0.5

/** Android 13: notifications need a runtime permission. */
private const val SDK_NOTIFICATION_PERMISSION = 33

/** The terminal screen: tabs, the terminal, the extra keys, the connection lamp and the menus. */
class MainActivity : ThemedActivity(), TerminalSession.Callback {
    private lateinit var binding: ActivityMainBinding
    private val config: TerminalConfig get() = app.config.config.value
    private var adbStatus: AdbBinary.Status? = null

    /** The first tab has been opened; from then on an empty tab list opens a new one. */
    private var initialDone = false

    /** Tabs are being rebuilt: tab selection events come from the code, not the user. */
    private var syncingTabs = false

    /** A connect started by the user (new tab, restart): it opens its own tab. */
    private var userConnecting = false
    private var lastState: State? = null
    private var lastBell = 0L
    private var insetTop = 0
    private var pulse: ValueAnimator? = null
    private var menuColors: MenuPopup.Colors? = null
    private var windowColor = 0

    private val notificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted -> launchPairingAssistant(granted) }

    /**
     * Builds the screen, follows the sessions, the connection and the configuration, and opens
     * the first tab once adb is set up and the terminal has its size.
     *
     * Parameters:
     *     Mandatory:
     *         - savedInstanceState (Bundle?): Passed on (sessions live in the App, not here).
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState) // ThemedActivity: colors, interface font and text size
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applyInsets()
        setUpTerminal()
        setUpTopBar()
        applyConfig(config)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch { app.sessions.sessions.collect(::syncTabs) }
                launch { app.connection.state.collect(::renderState) }
                launch { app.config.config.collect(::applyConfig) }
            }
        }
        lifecycleScope.launch {
            adbStatus = app.adbStatus.await()
            binding.terminal.awaitLayout()
            openInitialSession()
        }
    }

    /** Receives session events while visible; the config file may have been edited from a shell. */
    override fun onStart() {
        super.onStart()
        app.sessions.listener = this
        app.config.reloadIfChanged()
        binding.terminal.requestFrame()
    }

    /** A connection the lamp shows as green may have dropped while the app was away. */
    override fun onResume() {
        super.onResume()
        lifecycleScope.launch { app.connection.refresh() }
    }

    /** Nothing animates and no session event is handled while the app is not visible. */
    override fun onStop() {
        if (app.sessions.listener === this) app.sessions.listener = null
        setPulsing(false)
        super.onStop()
    }

    /** System bars and the keyboard: the root takes their space, the bars get the top inset. */
    private fun applyInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { root, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            val ime = insets.getInsets(WindowInsetsCompat.Type.ime())
            insetTop = bars.top
            root.updatePadding(left = bars.left, right = bars.right, bottom = maxOf(bars.bottom, ime.bottom))
            applyPadding()
            WindowInsetsCompat.CONSUMED
        }
    }

    /**
     * window_padding_width (pixels) on all four sides of the text. The status bar inset goes to
     * whichever view is at the top: the tab bar or the terminal.
     */
    private fun applyPadding() {
        val padding = config.windowPadding
        val barOnTop = config.tabBarEdge == TerminalConfig.Edge.TOP
        binding.topBar.updatePadding(top = if (barOnTop) insetTop else 0)
        binding.terminal.setPadding(padding, if (barOnTop) padding else insetTop + padding, padding, padding)
    }

    /** Connects the terminal view and the extra keys row to each other and to the app. */
    private fun setUpTerminal() {
        val terminal = binding.terminal
        terminal.onTextSizeChanged = { size -> app.config.set("font_size", ConfigFile.formatNumber(size)) }
        terminal.stickyModifiers = { binding.extraKeys.consumeModifiers() }
        terminal.onRestartRequest = ::restart
        terminal.onCopied = { Toast.makeText(this, R.string.copied, Toast.LENGTH_SHORT).show() }
        binding.extraKeys.onKey = { key, mods -> terminal.sendExtraKey(key, mods) }
        binding.extraKeys.onCommand = { command ->
            when (command) {
                KeyLayout.Cmd.PASTE -> terminal.paste()
                KeyLayout.Cmd.KEYBOARD -> terminal.toggleKeyboard()
                KeyLayout.Cmd.MENU -> showMenu(binding.more)
            }
        }
    }

    /** Tabs, the lamp, the "+" and the menu buttons. */
    private fun setUpTopBar() {
        binding.tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                styleTabs() // selecting re-applies the tab text appearance, font included
                if (!syncingTabs) (tab.tag as? TerminalSession)?.let { session -> binding.terminal.attach(session) }
            }

            override fun onTabUnselected(tab: TabLayout.Tab) = Unit

            override fun onTabReselected(tab: TabLayout.Tab) = binding.terminal.showKeyboard()
        })
        binding.status.setOnClickListener { onLampTapped() }
        binding.newTab.setOnClickListener { button ->
            menu().show(
                button,
                listOf(
                    listOf(
                        MenuPopup.Item(R.id.action_new_adb_shell, R.drawable.ic_wifi, getString(R.string.menu_new_adb_shell)),
                        MenuPopup.Item(R.id.action_new_local_shell, R.drawable.ic_notification, getString(R.string.menu_new_local_shell)),
                        MenuPopup.Item(R.id.action_new_logcat, R.drawable.ic_list, getString(R.string.menu_new_logcat)),
                    ),
                ),
                ::onNewTab,
            )
        }
        binding.more.setOnClickListener { button -> showMenu(button) }
    }

    /**
     * Returns:
     *     MenuPopup: A menu in the screen's current colors and interface font.
     */
    private fun menu(): MenuPopup = MenuPopup(this, menuColors ?: materialMenuColors(), uiTypeface)

    /** The interface font on the tab titles. */
    private fun styleTabs() = UiFont.apply(binding.tabs, uiTypeface)

    /**
     * The main menu, in four groups: the tab, the connection, the app, and "Exit".
     *
     * Parameters:
     *     Mandatory:
     *         - anchor (View): The button it opens from.
     */
    private fun showMenu(anchor: View) {
        menu().show(
            anchor,
            listOf(
                listOf(
                    MenuPopup.Item(R.id.action_paste, R.drawable.ic_paste, getString(R.string.menu_paste)),
                    MenuPopup.Item(R.id.action_reset, R.drawable.ic_refresh, getString(R.string.menu_reset)),
                    MenuPopup.Item(R.id.action_close_tab, R.drawable.ic_close, getString(R.string.menu_close_tab)),
                ),
                listOf(
                    MenuPopup.Item(R.id.action_wireless, R.drawable.ic_wifi, getString(R.string.menu_wireless)),
                    MenuPopup.Item(R.id.action_adb_status, R.drawable.ic_info, getString(R.string.menu_adb_status)),
                ),
                listOf(
                    MenuPopup.Item(R.id.action_settings, R.drawable.ic_settings, getString(R.string.menu_settings)),
                    MenuPopup.Item(R.id.action_diagnostics, R.drawable.ic_bug, getString(R.string.menu_diagnostics)),
                ),
                listOf(MenuPopup.Item(R.id.action_exit, R.drawable.ic_exit, getString(R.string.menu_exit), danger = true)),
            ),
            ::onMenu,
        )
    }

    /**
     * Returns:
     *     MenuPopup.Colors: Menu colors from the Material theme (ui_colors material).
     */
    private fun materialMenuColors(): MenuPopup.Colors {
        fun attr(id: Int) = MaterialColors.getColor(binding.root, id)
        return MenuPopup.Colors(
            background = attr(com.google.android.material.R.attr.colorSurfaceContainerHigh),
            text = attr(com.google.android.material.R.attr.colorOnSurface),
            icon = attr(com.google.android.material.R.attr.colorOnSurfaceVariant),
            divider = attr(com.google.android.material.R.attr.colorOutlineVariant),
            danger = attr(androidx.appcompat.R.attr.colorError),
        )
    }

    // -----------------------------------------------------------------------------------------
    // Configuration

    /**
     * Applies the configuration to the terminal, the keys, the bars and the window.
     *
     * Parameters:
     *     Mandatory:
     *         - newConfig (TerminalConfig): The configuration now.
     */
    private fun applyConfig(newConfig: TerminalConfig) {
        if (!refreshUi(newConfig)) return // recreating for a new interface text size
        val scheme = Themes.scheme(Themes.resolve(this, newConfig.theme), newConfig)
        val terminal = binding.terminal
        terminal.colorScheme = scheme
        terminal.setFont(Fonts.typeface(this, newConfig.fontFamily), newConfig.fontSize, newConfig.lineSpacing)
        terminal.cursorShape = when (newConfig.cursorShape) {
            TerminalConfig.CursorShape.BLOCK -> TerminalEmulator.CURSOR_BLOCK
            TerminalConfig.CursorShape.BEAM -> TerminalEmulator.CURSOR_BAR
            TerminalConfig.CursorShape.UNDERLINE -> TerminalEmulator.CURSOR_UNDERLINE
        }
        terminal.cursorBlink = newConfig.cursorBlink
        terminal.boldIsBright = newConfig.boldIsBright
        terminal.copyOnSelect = newConfig.copyOnSelect

        binding.extraKeys.isVisible = newConfig.showExtraKeys
        binding.extraKeys.haptics = newConfig.hapticFeedback
        binding.extraKeys.setLayout(KeyLayout.parse(newConfig.extraKeys))

        placeTabBar(newConfig.tabBarEdge)
        applyPadding()
        applyChrome(newConfig, scheme)
        styleTabs()

        val keepOn = (window.attributes.flags and WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0
        if (newConfig.keepScreenOn != keepOn) {
            if (newConfig.keepScreenOn) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    /**
     * Moves the tab bar above the terminal or between it and the extra keys.
     *
     * Parameters:
     *     Mandatory:
     *         - edge (TerminalConfig.Edge): TOP or BOTTOM.
     */
    private fun placeTabBar(edge: TerminalConfig.Edge) {
        val root = binding.root
        val bar = binding.topBar
        val onTop = root.indexOfChild(bar) < root.indexOfChild(binding.terminal)
        if (onTop == (edge == TerminalConfig.Edge.TOP)) return
        root.removeView(bar)
        // Bottom: between the terminal and the extra keys, right above the keyboard.
        root.addView(bar, if (edge == TerminalConfig.Edge.TOP) 0 else root.indexOfChild(binding.terminal) + 1)
    }

    /**
     * Colors of the bars, keys and menus: the terminal theme's (the same roles UiTheme gives the
     * dialogs and Settings), or Material You.
     *
     * Parameters:
     *     Mandatory:
     *         - newConfig (TerminalConfig): Gives ui_colors.
     *         - scheme (ColorScheme): The terminal colors.
     */
    private fun applyChrome(newConfig: TerminalConfig, scheme: ColorScheme) {
        val lightBars: Boolean
        val chrome: Int
        if (newConfig.uiColors == TerminalConfig.UiColors.TERMINAL) {
            val palette = UiTheme.Palette(scheme)
            val background = palette.background
            val foreground = palette.foreground
            val bar = palette.surfaceContainer
            val dim = palette.onSurfaceVariant
            chrome = bar
            binding.root.setBackgroundColor(bar)
            menuColors = MenuPopup.Colors(
                background = palette.surfaceContainerHigh,
                text = foreground,
                icon = dim,
                divider = palette.outlineVariant,
                danger = palette.error,
            )
            binding.tabs.setTabTextColors(dim, foreground)
            binding.tabs.setSelectedTabIndicatorColor(palette.primary)
            binding.tabs.tabRippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(foreground, RIPPLE_ALPHA))
            binding.newTab.iconTint = ColorStateList.valueOf(dim)
            binding.more.iconTint = ColorStateList.valueOf(dim)
            binding.extraKeys.setColors(
                text = ColorUtils.setAlphaComponent(foreground, EXTRA_KEY_TEXT_ALPHA),
                pressed = ColorUtils.blendARGB(background, foreground, EXTRA_KEY_PRESSED_MIX),
                once = ColorUtils.blendARGB(background, scheme.cursor, EXTRA_KEY_ONCE_MIX),
                onOnce = foreground,
                locked = scheme.cursor,
                onLocked = background,
            )
            lightBars = ColorUtils.calculateLuminance(bar) > LIGHT_LUMINANCE
        } else {
            fun attr(id: Int) = MaterialColors.getColor(binding.root, id)
            val variant = attr(com.google.android.material.R.attr.colorOnSurfaceVariant)
            val primary = attr(androidx.appcompat.R.attr.colorPrimary)
            chrome = attr(com.google.android.material.R.attr.colorSurfaceContainer)
            binding.root.setBackgroundColor(chrome)
            menuColors = materialMenuColors()
            binding.tabs.setTabTextColors(variant, primary)
            binding.tabs.setSelectedTabIndicatorColor(primary)
            binding.tabs.tabRippleColor = ColorStateList.valueOf(ColorUtils.setAlphaComponent(variant, RIPPLE_ALPHA))
            binding.newTab.iconTint = ColorStateList.valueOf(variant)
            binding.more.iconTint = ColorStateList.valueOf(variant)
            binding.extraKeys.useThemeColors()
            lightBars = false
        }
        // An opaque window background in the app's own color: whatever the system shows before
        // the first frame (start, returning from Settings) matches, so nothing flashes.
        if (windowColor != chrome) {
            windowColor = chrome
            window.setBackgroundDrawable(ColorDrawable(chrome))
        }
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = lightBars
            isAppearanceLightNavigationBars = lightBars
        }
    }

    // -----------------------------------------------------------------------------------------
    // Sessions and tabs

    /**
     * Opens the first tab: the existing sessions after a recreation, otherwise a local shell;
     * with auto_connect, the adb shell once connected.
     */
    private suspend fun openInitialSession() {
        val existing = app.sessions.sessions.value
        if (existing.isNotEmpty()) {
            showSession(binding.terminal.session?.takeIf { shown -> shown in existing } ?: existing.last())
            initialDone = true
            return
        }
        if (!config.autoConnect) {
            newLocalShell()?.let(::showSession)
            initialDone = true
            binding.terminal.showKeyboard()
            return
        }
        val attempt = if (!app.autoConnectUsed) {
            app.autoConnectUsed = true
            app.autoConnect
        } else {
            app.scope.async { app.connection.connect() }
        }
        // Wait briefly for adb; past that, give the user a local shell and switch when connected.
        val early = withTimeoutOrNull(FAST_CONNECT_MS) { attempt.await() }
        if (early !is State.Connected) {
            newLocalShell()?.let(::showSession)
        }
        initialDone = true
        binding.terminal.showKeyboard()
        when (val result = early ?: attempt.await()) {
            is State.Connected -> ensureAdbShell(result.serial)
            is State.Offline -> handleOffline(result, userAsked = false)
            else -> Unit
        }
    }

    /**
     * Opens a local shell tab at the terminal's current size.
     *
     * Parameters:
     *     Optional:
     *         - replacing (TerminalSession?): A finished tab to replace.
     *     Default:
     *         - replacing: null
     * Returns:
     *     TerminalSession?: The session, or null before adb was set up.
     */
    private fun newLocalShell(replacing: TerminalSession? = null): TerminalSession? {
        val status = adbStatus ?: return null
        val (cols, rows) = binding.terminal.gridSize()
        return app.sessions.createLocalShell(status, cols, rows, replacing)
    }

    /**
     * Opens an adb shell or logcat tab at the terminal's current size.
     *
     * Parameters:
     *     Mandatory:
     *         - kind (Kind): ADB_SHELL or LOGCAT.
     *         - serial (String): The connected device.
     *     Optional:
     *         - replacing (TerminalSession?): A finished tab to replace.
     *     Default:
     *         - replacing: null
     * Returns:
     *     TerminalSession?: The session, or null before adb was set up.
     */
    private fun newAdbSession(kind: Kind, serial: String, replacing: TerminalSession? = null): TerminalSession? {
        val status = adbStatus ?: return null
        val (cols, rows) = binding.terminal.gridSize()
        return if (kind == Kind.LOGCAT) {
            app.sessions.createLogcat(status, serial, cols, rows, replacing)
        } else {
            app.sessions.createAdbShell(status, serial, cols, rows, replacing)
        }
    }

    /**
     * Shows the adb shell tab, creating it (or restarting a finished one) if needed.
     *
     * Parameters:
     *     Mandatory:
     *         - serial (String): The connected device.
     */
    private fun ensureAdbShell(serial: String) {
        val existing = app.sessions.sessions.value.firstOrNull { eachSession -> eachSession.kind == Kind.ADB_SHELL }
        val session = when {
            existing == null -> newAdbSession(Kind.ADB_SHELL, serial)
            existing.exitCode != null -> newAdbSession(Kind.ADB_SHELL, serial, replacing = existing)
            else -> existing
        }
        session?.let(::showSession)
    }

    /**
     * Shows a session in the terminal and selects its tab.
     *
     * Parameters:
     *     Mandatory:
     *         - session (TerminalSession): The session.
     */
    private fun showSession(session: TerminalSession) {
        binding.terminal.attach(session)
        for (index in 0 until binding.tabs.tabCount) {
            val tab = binding.tabs.getTabAt(index) ?: continue
            if (tab.tag === session && !tab.isSelected) {
                syncingTabs = true
                tab.select()
                syncingTabs = false
            }
        }
    }

    /**
     * Rebuilds the tabs from the session list (a long press on a tab offers "Close tab").
     *
     * Parameters:
     *     Mandatory:
     *         - sessions (List<TerminalSession>): The sessions, in tab order.
     */
    private fun syncTabs(sessions: List<TerminalSession>) {
        syncingTabs = true
        val current = binding.terminal.session
        binding.tabs.removeAllTabs()
        for (eachSession in sessions) {
            val tab = binding.tabs.newTab().setText(eachSession.title).setTag(eachSession)
            binding.tabs.addTab(tab, eachSession === current)
            tab.view.setOnLongClickListener { tabView ->
                menu().show(
                    tabView,
                    listOf(listOf(MenuPopup.Item(R.id.action_close_tab, R.drawable.ic_close, getString(R.string.menu_close_tab)))),
                ) { app.sessions.remove(eachSession) }
                true
            }
        }
        styleTabs()
        syncingTabs = false
        when {
            sessions.isEmpty() -> if (initialDone) openDefaultSession()
            current == null || current !in sessions -> showSession(sessions.last())
        }
    }

    /** The last tab was closed: open an adb shell when connected, else a local shell. */
    private fun openDefaultSession() {
        val state = app.connection.state.value
        val session = if (state is State.Connected) newAdbSession(Kind.ADB_SHELL, state.serial) else newLocalShell()
        session?.let(::showSession)
    }

    /**
     * A key was pressed in a tab whose program has exited: start it again in the same tab.
     *
     * Parameters:
     *     Mandatory:
     *         - session (TerminalSession): The finished session.
     */
    private fun restart(session: TerminalSession) {
        if (userConnecting) return
        if (session.kind == Kind.LOCAL_SHELL) {
            newLocalShell(replacing = session)?.let(::showSession)
            return
        }
        connectThen { serial -> newAdbSession(session.kind, serial, replacing = session)?.let(::showSession) }
    }

    /**
     * An item of the "+" menu.
     *
     * Parameters:
     *     Mandatory:
     *         - id (Int): R.id.action_new_local_shell, _adb_shell or _logcat.
     */
    private fun onNewTab(id: Int) {
        when (id) {
            R.id.action_new_local_shell -> newLocalShell()?.let(::showSession)
            R.id.action_new_adb_shell -> connectThen { serial -> newAdbSession(Kind.ADB_SHELL, serial)?.let(::showSession) }
            R.id.action_new_logcat -> connectThen { serial -> newAdbSession(Kind.LOGCAT, serial)?.let(::showSession) }
        }
    }

    /**
     * Runs an action that needs adb: at once when connected, otherwise after connecting. A failed
     * connection is handled by [handleOffline].
     *
     * Parameters:
     *     Mandatory:
     *         - action ((String) -> Unit): Gets the serial of the connected device.
     */
    private fun connectThen(action: (String) -> Unit) {
        val current = app.connection.state.value
        if (current is State.Connected) {
            action(current.serial)
            return
        }
        userConnecting = true
        lifecycleScope.launch {
            try {
                when (val state = app.connection.connect()) {
                    is State.Connected -> action(state.serial)
                    is State.Offline -> handleOffline(state, userAsked = true)
                    else -> Unit
                }
            } finally {
                userConnecting = false
            }
        }
    }

    /**
     * An item of the main menu.
     *
     * Parameters:
     *     Mandatory:
     *         - id (Int): The item's R.id.action_* id.
     */
    private fun onMenu(id: Int) {
        val session = binding.terminal.session
        when (id) {
            R.id.action_paste -> binding.terminal.paste()
            R.id.action_reset -> session?.let { shown ->
                synchronized(shown.emulator) { shown.emulator.reset() }
                binding.terminal.requestFrame()
            }
            R.id.action_close_tab -> session?.let(app.sessions::remove)
            R.id.action_wireless -> openSheet()
            R.id.action_adb_status -> showAdbStatus()
            R.id.action_settings -> startActivity(Intent(this, SettingsActivity::class.java))
            R.id.action_diagnostics -> session?.let(::showDiagnostics)
            R.id.action_exit -> exitApp()
        }
    }

    // -----------------------------------------------------------------------------------------
    // Exit

    /** "Close all and exit": asks first when confirm_exit is on and programs are running. */
    private fun exitApp() {
        val running = app.sessions.sessions.value.count { eachSession -> eachSession.isRunning }
        if (config.confirmExit && running > 0) {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.exit_title)
                .setMessage(resources.getQuantityString(R.plurals.exit_message, running, running))
                .setPositiveButton(R.string.exit_confirm) { _, _ -> doExit() }
                .setNegativeButton(android.R.string.cancel, null)
                .showStyled()
        } else {
            doExit()
        }
    }

    /** Ends every session and adb's server, closes the screen, then ends the process. */
    private fun doExit() {
        lifecycleScope.launch {
            app.shutdown()
            finishAndRemoveTask()
            // Nothing of the app keeps running (or drawing battery) after Exit.
            Handler(Looper.getMainLooper()).postDelayed({ Process.killProcess(Process.myPid()) }, EXIT_DELAY_MS)
        }
    }

    // -----------------------------------------------------------------------------------------
    // Connection

    /**
     * Shows the connection on the lamp (green, amber while working, red), and brings up the adb
     * shell when a connection was made elsewhere (pairing notification, set-up sheet).
     *
     * Parameters:
     *     Mandatory:
     *         - state (State): The connection.
     */
    private fun renderState(state: State) {
        val color = when (state) {
            is State.Connected -> getColor(R.color.lamp_connected)
            is State.Working -> getColor(R.color.lamp_working)
            else -> getColor(R.color.lamp_offline)
        }
        binding.status.imageTintList = ColorStateList.valueOf(color)
        val text = describe(state)
        binding.status.contentDescription = text
        TooltipCompat.setTooltipText(binding.status, text)
        setPulsing(state is State.Working)

        val previous = lastState
        lastState = state
        if (state is State.Connected && previous !is State.Connected && initialDone && !userConnecting) {
            ensureAdbShell(state.serial)
        }
    }

    /**
     * The lamp is the connect button. Red: connect now (and open adb shell), or show the set-up
     * when pairing is needed. Green or amber: show the Wireless debugging panel.
     */
    private fun onLampTapped() {
        if (app.connection.state.value is State.Offline || app.connection.state.value is State.Idle) {
            connectThen(::ensureAdbShell)
        } else {
            openSheet()
        }
    }

    /**
     * The lamp breathes only while connecting; otherwise nothing animates.
     *
     * Parameters:
     *     Mandatory:
     *         - on (Boolean): Start (true) or stop the breathing.
     */
    private fun setPulsing(on: Boolean) {
        if (on) {
            if (pulse == null) {
                pulse = ObjectAnimator.ofFloat(binding.status, View.ALPHA, 1f, PULSE_LOW_ALPHA).apply {
                    duration = PULSE_DURATION_MS
                    repeatMode = ValueAnimator.REVERSE
                    repeatCount = ValueAnimator.INFINITE
                    start()
                }
            }
        } else {
            pulse?.cancel()
            pulse = null
            binding.status.alpha = 1f
        }
    }

    /**
     * Parameters:
     *     Mandatory:
     *         - state (State): The connection.
     * Returns:
     *     String: A short description, e.g. "Connected · 127.0.0.1:41213".
     */
    fun describe(state: State): String = when (state) {
        State.Idle -> getString(R.string.status_offline)
        is State.Working -> getString(
            when (state.step) {
                AdbConnection.Step.STARTING -> R.string.working_starting
                AdbConnection.Step.ENABLING_WIRELESS -> R.string.working_enabling
                AdbConnection.Step.SEARCHING -> R.string.working_searching
                AdbConnection.Step.CONNECTING -> R.string.working_connecting
                AdbConnection.Step.PAIRING -> R.string.working_pairing
            },
        )
        is State.Connected -> getString(R.string.status_connected) + " · " + state.serial
        is State.Offline -> reasonText(state.reason)
    }

    /**
     * Parameters:
     *     Mandatory:
     *         - reason (AdbConnection.Reason): Why the connection failed.
     * Returns:
     *     String: The explanation shown to the user.
     */
    private fun reasonText(reason: AdbConnection.Reason): String = getString(
        when (reason) {
            AdbConnection.Reason.NO_ADB -> R.string.offline_no_adb
            AdbConnection.Reason.NO_WIFI -> R.string.offline_no_wifi
            AdbConnection.Reason.WIRELESS_OFF -> R.string.offline_wireless_off
            AdbConnection.Reason.NOT_PAIRED -> R.string.offline_not_paired
            AdbConnection.Reason.FAILED -> R.string.offline_failed
        },
    )

    /**
     * A connection attempt failed. With auto_pair, a missing pairing starts the pairing helper by
     * itself. Otherwise only an attempt the user asked for opens the set-up panel; one made on
     * launch just leaves the lamp red, with no pop-ups.
     *
     * Parameters:
     *     Mandatory:
     *         - state (State.Offline): Why it failed.
     *         - userAsked (Boolean): The user started the attempt (lamp, new tab, restart).
     */
    private fun handleOffline(state: State.Offline, userAsked: Boolean) {
        val needsPairing = state.reason == AdbConnection.Reason.NOT_PAIRED ||
            state.reason == AdbConnection.Reason.WIRELESS_OFF
        when {
            needsPairing && config.autoPair -> startPairingAssistant()
            userAsked && state.reason == AdbConnection.Reason.NO_ADB ->
                Snackbar.make(binding.root, reasonText(state.reason), Snackbar.LENGTH_LONG)
                    .apply { UiFont.apply(view, uiTypeface) }
                    .show()
            userAsked -> openSheet()
        }
    }

    /** Opens the Wireless debugging set-up sheet; connecting there opens the adb shell. */
    private fun openSheet() {
        ConnectionSheet(this, app) { serial -> ensureAdbShell(serial) }.show()
    }

    /**
     * Lets the app turn Wireless debugging on by itself from now on.
     *
     * Parameters:
     *     Mandatory:
     *         - serial (String): The connected device to grant the permission through.
     */
    fun grantAutoEnable(serial: String) {
        lifecycleScope.launch {
            val granted = app.connection.grantAutoEnable(serial)
            Toast.makeText(this@MainActivity, if (granted) R.string.auto_granted else R.string.auto_failed, Toast.LENGTH_SHORT).show()
        }
    }

    /** Starts the notification pairing helper and takes the user to Developer options. */
    fun startPairingAssistant() {
        if (Build.VERSION.SDK_INT >= SDK_NOTIFICATION_PERMISSION &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            launchPairingAssistant(true)
        }
    }

    /**
     * Parameters:
     *     Mandatory:
     *         - notificationsAllowed (Boolean): The helper needs its notification; without it
     *           the user is told why nothing happens.
     */
    private fun launchPairingAssistant(notificationsAllowed: Boolean) {
        if (!notificationsAllowed) {
            Toast.makeText(this, R.string.pairing_no_notifications, Toast.LENGTH_LONG).show()
            return
        }
        PairingService.start(this)
        Toast.makeText(this, R.string.pairing_started, Toast.LENGTH_LONG).show()
        startActivity(Notifications.developerOptionsIntent())
    }

    // -----------------------------------------------------------------------------------------
    // Dialogs

    /** Which adb runs, how, its version and the connection. */
    private fun showAdbStatus() {
        val status = adbStatus ?: return
        val mode = getString(if (status.linkerMode) R.string.adb_mode_linker else R.string.adb_mode_direct)
        val message = buildString {
            append(getString(R.string.adb_status_mode, mode)).append('\n')
            append(getString(R.string.adb_status_version, status.version ?: "—")).append('\n')
            append(getString(R.string.adb_status_path, status.path ?: "—")).append('\n')
            append(getString(R.string.adb_status_connection, describe(app.connection.state.value)))
            status.linkerError?.let { error -> append("\n\n").append(getString(R.string.adb_status_linker_error, error)) }
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.menu_adb_status)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .showStyled()
    }

    /**
     * The diagnostics report of a session, with a Copy button.
     *
     * Parameters:
     *     Mandatory:
     *         - session (TerminalSession): The session to describe.
     */
    private fun showDiagnostics(session: TerminalSession) = lifecycleScope.launch {
        val report = withContext(Dispatchers.IO) { Diagnostics.report(session, adbStatus, app.paths.crashLog) }
        MaterialAlertDialogBuilder(this@MainActivity)
            .setTitle(R.string.menu_diagnostics)
            .setMessage(report)
            .setPositiveButton(R.string.action_copy) { _, _ ->
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText("Mio Terminal diagnostics", report))
                Toast.makeText(this@MainActivity, R.string.copied, Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .showStyled()
    }

    // -----------------------------------------------------------------------------------------
    // TerminalSession.Callback: called from session threads.

    /**
     * New output: redraw (at most once per frame) when it is the session on screen.
     *
     * Parameters:
     *     Mandatory:
     *         - session (TerminalSession): The session.
     */
    override fun onScreenChanged(session: TerminalSession) {
        if (session === binding.terminal.session) binding.terminal.requestFrame()
    }

    /**
     * The program set a title: show it on its tab.
     *
     * Parameters:
     *     Mandatory:
     *         - session (TerminalSession): The session.
     */
    override fun onTitleChanged(session: TerminalSession) {
        runOnUiThread {
            for (index in 0 until binding.tabs.tabCount) {
                val tab = binding.tabs.getTabAt(index) ?: continue
                if (tab.tag === session) tab.text = session.title
            }
            styleTabs()
        }
    }

    /**
     * Nothing to do: the session wrote its exit code into its screen already.
     *
     * Parameters:
     *     Mandatory:
     *         - session (TerminalSession): The session.
     */
    override fun onSessionFinished(session: TerminalSession) = Unit

    /**
     * The program rang the bell: vibrate or flash, as the bell option says.
     *
     * Parameters:
     *     Mandatory:
     *         - session (TerminalSession): The session; only the one on screen rings.
     */
    override fun onBell(session: TerminalSession) {
        if (session !== binding.terminal.session) return
        runOnUiThread {
            val now = SystemClock.uptimeMillis()
            if (now - lastBell < BELL_INTERVAL_MS) return@runOnUiThread
            lastBell = now
            when (config.bell) {
                TerminalConfig.Bell.VISUAL -> binding.terminal.flash()
                TerminalConfig.Bell.VIBRATE -> getSystemService(Vibrator::class.java)
                    ?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_TICK))
                TerminalConfig.Bell.NONE -> Unit
            }
        }
    }

    /** Suspends until the view has been laid out (and so has its size). */
    private suspend fun View.awaitLayout() = suspendCancellableCoroutine { continuation ->
        doOnLayout { if (continuation.isActive) continuation.resume(Unit) }
    }
}
