package io.github.twinighted.rustifymobile

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.Core
import io.github.twinighted.rustifymobile.core.ImageLoader
import io.github.twinighted.rustifymobile.core.Native
import io.github.twinighted.rustifymobile.core.Repo
import io.github.twinighted.rustifymobile.core.Track
import io.github.twinighted.rustifymobile.ui.BpmPulse
import io.github.twinighted.rustifymobile.ui.DetailScreen
import io.github.twinighted.rustifymobile.ui.FullPlayer
import io.github.twinighted.rustifymobile.ui.GlassButton
import io.github.twinighted.rustifymobile.ui.GlassCard
import io.github.twinighted.rustifymobile.ui.GlassMotion
import io.github.twinighted.rustifymobile.ui.GlassTabBar
import io.github.twinighted.rustifymobile.ui.HomeScreen
import io.github.twinighted.rustifymobile.ui.LibraryScreen
import io.github.twinighted.rustifymobile.ui.LoginScreen
import io.github.twinighted.rustifymobile.ui.Screen
import io.github.twinighted.rustifymobile.ui.SearchScreen
import io.github.twinighted.rustifymobile.ui.SettingsScreen
import io.github.twinighted.rustifymobile.ui.SongBackgroundView
import io.github.twinighted.rustifymobile.ui.SplashView
import io.github.twinighted.rustifymobile.ui.Ui

class MainActivity : Activity(), io.github.twinighted.rustifymobile.core.PlayerController.Listener {
    internal lateinit var app: RustifyApp
    private val controller get() = app.controller
    private val dm get() = resources.displayMetrics.density
    private val main = Handler(Looper.getMainLooper())

    private lateinit var root: FrameLayout
    private lateinit var screenBg: SongBackgroundView
    private lateinit var contentHost: FrameLayout
    private lateinit var screens: Array<Screen>
    private lateinit var home: HomeScreen
    private lateinit var detail: DetailScreen
    private lateinit var tabBar: GlassTabBar
    private lateinit var player: FullPlayer
    private lateinit var login: LoginScreen

    private var currentTab = 0
    private var topInset = 0
    private var bottomInset = 0
    private var imeBottom = 0
    private var chromeVisible = true
    private var resumed = false
    private var splash: SplashView? = null
    private var overlay: FrameLayout? = null
    private var snackbar: TextView? = null
    private var snackbarHide: Runnable? = null
    private var lastSnackMessage = ""
    private var playbackDialog: FrameLayout? = null
    private var playbackDialogMessage: TextView? = null
    private var pendingOpenPlayer = false

    private val settingsListener: () -> Unit = { applyLook() }

    private val heartbeat = object : Runnable {
        override fun run() {
            Core.heartbeat()
            main.postDelayed(this, 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = application as RustifyApp
        Repo.app = app
        setupWindow()
        // Registered before buildUi so applyLook runs first: Settings re-renders with the new accent.
        AppState.addListener(settingsListener)
        buildUi()
        controller.addListener(this)
        app.onSessionExpired = { onExpiredSession() }
        // Create the splash first so it starts the shared Home request and HomeScreen joins
        // that same request during the intro, whatever tab was open last.
        val freshStart = app.consumeFreshStart()
        if (savedInstanceState == null && freshStart) showSplash()
        selectTab(app.store.lastTab, animate = false)
        applyLook()
        refreshProfileIfNeeded()
        showStartupLogsIfAny()
        registerBackCallback()
        requestNotificationPermission()
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            runCatching { requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 206) }
        }
    }

    // These window colour calls are deprecated on Android 15+ where edge-to-edge is the default,
    // but they are still needed for Android 13 and 14, which this app supports.
    @Suppress("DEPRECATION")
    private fun setupWindow() {
        window.setDecorFitsSystemWindows(false)
        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        window.isNavigationBarContrastEnforced = false
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        }
        // Ask for the highest refresh rate up to 120 Hz.
        runCatching {
            val modes = display.supportedModes
            val best = modes.filter { it.refreshRate <= 120.5f }.maxByOrNull { it.refreshRate } ?: modes.maxByOrNull { it.refreshRate }
            if (best != null) {
                window.attributes = window.attributes.apply { preferredDisplayModeId = best.modeId }
            }
        }
    }

    private fun buildUi() {
        root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        screenBg = SongBackgroundView(this).apply {
            dim = 0.62f
            snapIdle(!controller.state.isPlaying && AppState.settings.amoledIdle)
        }
        root.addView(screenBg, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        contentHost = FrameLayout(this)
        root.addView(contentHost, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        home = HomeScreen(this, this)
        val search = SearchScreen(this, this)
        val library = LibraryScreen(this, this)
        val settings = SettingsScreen(this, this)
        screens = arrayOf(home, search, library, settings)
        for (s in screens) {
            s.visibility = View.GONE
            contentHost.addView(s, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }
        detail = DetailScreen(this, this)
        detail.visibility = View.GONE
        contentHost.addView(detail, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        tabBar = GlassTabBar(this).apply {
            snapshotProvider = { w, h -> captureStrip(w, h) }
            onSelect = { index -> selectTab(index, animate = true) }
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.BOTTOM
            }
        }
        root.addView(tabBar)

        player = FullPlayer(this, app, { onPlayerMinimized() }, { msg -> showPlayerNotice(msg) })
        root.addView(player, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        login = LoginScreen(this, this)
        root.addView(login, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(WindowInsets.Type.ime())
            topInset = bars.top
            bottomInset = bars.bottom
            imeBottom = ime.bottom
            applyInsets()
            insets
        }
        setContentView(root)
        tabBar.setSelected(currentTab, animate = false)
        root.requestApplyInsets()
        root.post { applyInsets() }
    }

    private fun applyInsets() {
        if (!::tabBar.isInitialized) return
        tabBar.bottomInsetPx = bottomInset
        tabBar.requestLayout()
        val tabBarPx = (78f * dm).toInt()
        // Screens and detail pages clip their rows at this bottom padding, so no row draws under
        // the tab bar. Never shrink it when an IME inset is reported: some ROMs report a small
        // bottom IME inset for gesture navigation, which used to cut the last rows.
        val chromeBottom = maxOf(bottomInset + tabBarPx, imeBottom + (8f * dm).toInt())
        for (s in screens) s.setInsets(topInset, chromeBottom)
        detail.setInsets(topInset, chromeBottom)
        login.setInsets(topInset, maxOf(bottomInset, imeBottom) + (8f * dm).toInt())
        player.setInsets(topInset, bottomInset)
    }

    private fun captureStrip(w: Int, h: Int): Bitmap? {
        if (w <= 0 || h <= 0 || !::root.isInitialized) return null
        return runCatching {
            // Captured at half size: the strip is blurred, so half resolution is plenty and uses 4x less memory.
            val bmp = Bitmap.createBitmap((w + 1) / 2, (h + 1) / 2, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.scale(0.5f, 0.5f)
            canvas.translate(0f, -(root.height - h).toFloat())
            screenBg.draw(canvas)
            contentHost.draw(canvas)
            bmp
        }.getOrNull()
    }

    // ---- Tabs and navigation ----

    private fun selectTab(index: Int, animate: Boolean) {
        val clamped = index.coerceIn(0, screens.size - 1)
        if (detail.visibility == View.VISIBLE) closeDetail()
        if (screens[currentTab].visibility == View.VISIBLE) screens[currentTab].onHidden()
        currentTab = clamped
        for (i in screens.indices) {
            screens[i].visibility = if (i == currentTab) View.VISIBLE else View.GONE
        }
        screens[currentTab].onShown()
        tabBar.setSelected(clamped, animate = animate)
        app.store.lastTab = clamped
    }

    fun openAccount() {
        if (AppState.signedIn) selectTab(3, animate = true) else openLogin()
    }

    fun openLogin() {
        login.prepare()
        login.visibility = View.VISIBLE
        login.bringToFront()
        login.onHostResume()
    }

    fun closeLogin() {
        login.cancelLogin()
        login.visibility = View.GONE
    }

    /** Called by the login screen after the browser pairing is approved. */
    fun onSignedIn(username: String) {
        AppState.signedIn = true
        if (username.isNotBlank()) AppState.profileName = username
        login.cancelLogin()
        closeLogin()
        refreshProfileIfNeeded()
        controller.resetForSession()
        onSessionChanged()
        showSnack("Signed in · music plays on this phone")
    }

    fun openDetail(kind: String, id: String) {
        screens[currentTab].visibility = View.GONE
        detail.visibility = View.VISIBLE
        detail.bringToFront()
        detail.show(kind, id)
    }

    fun closeDetail() {
        if (detail.visibility != View.VISIBLE) return
        detail.visibility = View.GONE
        screens[currentTab].visibility = View.VISIBLE
        screens[currentTab].onShown()
    }

    /** Every song tap, Play all and Shuffle comes here: playback starts and the full player opens. */
    fun playTracks(tracks: List<Track>, index: Int, contextUri: String? = null) {
        if (tracks.isEmpty()) return
        pendingOpenPlayer = true
        controller.playTracks(tracks, index, contextUri)
        // The first song needs a network round trip; onTrackChanged opens the player when it arrives.
        if (controller.state.track != null) {
            pendingOpenPlayer = false
            openPlayer()
        }
    }

    internal fun isSplashActive(): Boolean = splash != null

    fun openPlayer() {
        if (controller.state.track == null) return
        if (detail.visibility == View.VISIBLE) closeDetail()
        setChromeVisible(false)
        player.open()
    }

    private fun onPlayerMinimized() {
        setChromeVisible(true)
    }

    /** Full-player notices stay visible: inline when no sheet is open, snackbar above an open sheet. */
    private fun showPlayerNotice(message: String) {
        if (::player.isInitialized && player.isOpen) {
            if (player.sheetOpen) showSnack(message) else player.showNotice(message)
        } else showSnack(message)
    }

    private fun setChromeVisible(visible: Boolean) {
        chromeVisible = visible
        val chrome = if (visible) View.VISIBLE else View.INVISIBLE
        tabBar.visibility = chrome
        contentHost.visibility = chrome
        applyInsets()
        updateBpmPulse()
    }

    // ---- Session actions ----

    fun signOut() {
        Repo.signOut()
        AppState.signedIn = false
        AppState.profileName = ""
        controller.resetForSession()
        onSessionChanged()
        showSnack("Signed out")
    }

    private fun onExpiredSession() {
        if (isFinishing || isDestroyed) return
        controller.resetForSession()
        onSessionChanged()
        showSnack("Spotify session expired. Sign in again.")
    }

    private fun onSessionChanged() {
        pendingOpenPlayer = false
        dismissPlaybackError()
        AppState.notifyChanged()
        home.reload()
        screens[2].markDirty()
        screens[1].markDirty()
        selectTab(0, animate = false)
        applyLook()
        if (controller.visible) controller.refreshNow()
    }

    private fun refreshProfileIfNeeded() {
        if (!AppState.signedIn || !app.nativeReady) return
        Repo.bg {
            val res = Repo.api("GET", "/me")
            val name = res.asObject()?.optString("display_name").orEmpty()
            if (name.isNotEmpty()) {
                AppState.profileName = name
                main.post { if (screens[3].visibility == View.VISIBLE) screens[3].markDirty() }
            }
        }
    }

    // ---- Look ----

    /** Song palette accent; green only when nothing is playing. */
    private fun currentAccent(): Int {
        val t = controller.state.track ?: return Ui.GREEN
        return ImageLoader.accentFor(t)
    }

    private fun applyLook() {
        val t = controller.state.track
        val accent = currentAccent()
        if (t != null) screenBg.applyPalette(ImageLoader.paletteFor(t), accent) else screenBg.applyAccent(Ui.GREEN)
        tabBar.applyAccent(accent)
        for (s in screens) s.applyAccent(accent)
        detail.applyLookAccent(accent)
        // Glass, outline and transparency changes must repaint every glass view, not only the accent.
        tabBar.invalidate()
        invalidateTree(contentHost)
        screenBg.invalidate()
        screenBg.setIdle(!controller.state.isPlaying && AppState.settings.amoledIdle, animate = true)
        if (::player.isInitialized && player.isOpen) {
            invalidateTree(player)
            player.bindTrack()
        }
        GlassMotion.onSettingsChanged()
        updateBpmPulse()
    }

    private fun invalidateTree(v: View) {
        v.invalidate()
        if (v is android.view.ViewGroup) {
            for (i in 0 until v.childCount) invalidateTree(v.getChildAt(i))
        }
    }

    // ---- Splash ----

    private fun showSplash() {
        val sv = SplashView(this)
        splash = sv
        root.addView(sv, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        // Start the one shared Home request with the splash, whatever tab opens. Home joins
        // it or reads its fresh result. Idle glass motion stays off behind the splash so
        // only the intro draws frames.
        if (AppState.signedIn) Repo.prefetchHome()
        GlassMotion.setForeground(false)
        BpmPulse.stop()
        sv.start { removeSplash() }
        root.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                root.viewTreeObserver.removeOnPreDrawListener(this)
                sv.markUiReady()
                return true
            }
        })
    }

    private fun removeSplash() {
        splash?.let { runCatching { root.removeView(it) } }
        splash = null
        GlassMotion.setForeground(resumed)
        home.onSplashFinished()
        updateBpmPulse()
    }

    /** Runs one shared beat clock only while resumed, visible, playing, enabled and a tempo is known. */
    private fun updateBpmPulse() {
        val s = controller.state
        val on = resumed && controller.visible && splash == null && s.isPlaying &&
            AppState.settings.animations && AppState.settings.bpmPulse &&
            s.bpm.isFinite() && s.bpm >= 40f && s.bpm <= 220f
        if (on) {
            BpmPulse.start(s.bpm) { controller.positionMs() }
        } else {
            BpmPulse.stop()
        }
    }

    // ---- Startup crash / watchdog screen and text overlays ----

    private fun showStartupLogsIfAny() {
        val crash = if (app.nativeReady) Core.readCrash() else app.fallbackCrashText()
        val watchdog = if (app.nativeReady) Core.readWatchdog() else ""
        if (watchdog.isNotEmpty() && crash.isEmpty()) {
            showLogOverlay("Watchdog report", watchdog, "The app was busy on the last run", showClear = true)
        } else if (crash.isNotEmpty()) {
            showLogOverlay("Rustify closed with an error", crash, "Last crash", showClear = true)
        } else if (!app.nativeReady) {
            showLogOverlay(
                "Rust core is not available",
                "The Rust core did not load: ${Native.loadError ?: "unknown error"}.\n\nSpotify sign in needs the Rust core.",
                "Core unavailable",
                showClear = false
            )
        }
    }

    private fun showLogOverlay(title: String, text: String, heading: String, showClear: Boolean) {
        dismissOverlay()
        val scrim = FrameLayout(this).apply { setBackgroundColor(0xCC000000.toInt()) }
        val card = GlassCard(this).apply { cornerDp = 26f; accent = Ui.GREEN }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (18f * dm).toInt()
            setPadding(p, p, p, p)
        }
        col.addView(Ui.label(this, title, 20f, Color.WHITE))
        col.addView(Ui.label(this, heading, 12.5f, Color.WHITE, 0.66f).apply {
            setPadding(0, (4f * dm).toInt(), 0, (8f * dm).toInt())
        })
        val textView = TextView(this).apply {
            this.text = text.take(6000)
            typeface = android.graphics.Typeface.MONOSPACE
            textSize = 11f
            setTextColor(Color.WHITE)
            setBackgroundColor(0x33000000)
            val p = (10f * dm).toInt()
            setPadding(p, p, p, p)
        }
        val scroll = ScrollView(this).apply { addView(textView) }
        val lpScroll = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, (240f * dm).toInt())
        lpScroll.topMargin = (4f * dm).toInt()
        col.addView(scroll, lpScroll)
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val close = GlassButton(this).apply {
            configure("check", "Continue", 46f, true, Ui.GREEN, 19f)
            textSp = 14f
            contentDescription = "Continue to the app"
            action = {
                if (showClear) {
                    if (app.nativeReady) {
                        Core.clearCrash()
                        Core.clearWatchdog()
                    } else {
                        app.clearCrashFiles()
                    }
                }
                dismissOverlay()
            }
        }
        row.addView(close)
        val lpRow = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpRow.topMargin = (10f * dm).toInt()
        col.addView(row, lpRow)
        card.addView(col)
        val lpCard = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER
            setMargins((20f * dm).toInt(), topInset + (20f * dm).toInt(), (20f * dm).toInt(), bottomInset + (20f * dm).toInt())
        }
        scrim.addView(card, lpCard)
        root.addView(scrim, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        overlay = scrim
    }

    fun showTextOverlay(title: String, text: String) {
        showLogOverlay(title, text, "Saved log", showClear = false)
    }

    private fun dismissOverlay() {
        overlay?.let { runCatching { root.removeView(it) } }
        overlay = null
    }

    // ---- Snackbar ----

    fun toast(message: String) { showSnack(message) }

    fun showSnack(message: String) {
        if (message.isEmpty() || message == lastSnackMessage) {
            if (message == lastSnackMessage && snackbar != null) return
        }
        lastSnackMessage = message
        snackbar?.let { runCatching { root.removeView(it) } }
        snackbarHide?.let { main.removeCallbacks(it) }
        val tv = Ui.pill(this, message, currentAccent(), 13f).apply {
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setOnClickListener { hideSnack() }
            contentDescription = "Message: $message"
        }
        val lp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            setMargins((20f * dm).toInt(), 0, (20f * dm).toInt(), bottomInset + (128f * dm).toInt())
        }
        root.addView(tv, lp)
        snackbar = tv
        val hide = Runnable { hideSnack() }
        snackbarHide = hide
        main.postDelayed(hide, 2800L)
    }

    private fun hideSnack() {
        snackbar?.let { runCatching { root.removeView(it) } }
        snackbar = null
        lastSnackMessage = ""
        snackbarHide?.let { main.removeCallbacks(it) }
        snackbarHide = null
    }

    // ---- Back gesture ----

    private fun registerBackCallback() {
        onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
            handleBack()
        }
    }

    private fun handleBack() {
        when {
            playbackDialog != null -> dismissPlaybackError()
            overlay != null -> dismissOverlay()
            login.visibility == View.VISIBLE -> closeLogin()
            player.isOpen -> {
                if (!player.closeSheetIfOpen()) player.minimize()
            }
            detail.visibility == View.VISIBLE -> closeDetail()
            currentTab != 0 -> selectTab(0, animate = true)
            else -> finish()
        }
    }

    // ---- Lifecycle ----

    override fun onStart() {
        super.onStart()
        controller.setVisible(true)
        login.onHostResume()
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        Core.setForeground(true)
        GlassMotion.setForeground(splash == null)
        main.removeCallbacks(heartbeat)
        main.postDelayed(heartbeat, 1000L)
        updateBpmPulse()
    }

    override fun onPause() {
        resumed = false
        GlassMotion.setForeground(false)
        BpmPulse.stop()
        screenBg.stopAnimations()
        if (::player.isInitialized) player.stopMotionForPause()
        main.removeCallbacks(heartbeat)
        Core.setForeground(false)
        super.onPause()
    }

    override fun onStop() {
        controller.setVisible(false)
        GlassMotion.setForeground(false)
        BpmPulse.stop()
        screenBg.stopAnimations()
        login.onHostPause()
        hideSnack()
        main.removeCallbacksAndMessages(null)
        super.onStop()
    }

    override fun onDestroy() {
        GlassMotion.setForeground(false)
        BpmPulse.stop()
        screenBg.stopAnimations()
        controller.removeListener(this)
        AppState.removeListener(settingsListener)
        app.onSessionExpired = null
        main.removeCallbacksAndMessages(null)
        if (::player.isInitialized) player.release()
        super.onDestroy()
    }

    // The old trim levels are deprecated, but level >= RUNNING_LOW is still the signal to drop art.
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) ImageLoader.clearMemory()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        root.post { applyInsets() }
    }

    // ---- PlayerController.Listener ----

    override fun onTrackChanged() {
        applyLook()
        player.bindTrack()
        applyInsets()
        updateBpmPulse()
        if (pendingOpenPlayer && controller.state.track != null) {
            pendingOpenPlayer = false
            openPlayer()
        }
    }

    override fun onAppearanceChanged() {
        applyLook()
    }

    override fun onPlaybackChanged() {
        if (player.isOpen) player.updatePlayback()
        screenBg.setIdle(!controller.state.isPlaying && AppState.settings.amoledIdle, animate = true)
        updateBpmPulse()
    }

    override fun onProgress() {
        if (player.isOpen) player.onProgress()
    }

    override fun onLyricsChanged() {
        if (player.isOpen) player.onLyricsChanged()
    }

    override fun onQueueChanged() {
        if (player.isOpen) player.onQueueChanged()
    }

    override fun onError(message: String) {
        if (controller.state.track == null) pendingOpenPlayer = false
        showPlayerNotice(message)
    }

    override fun onPlaybackErrorChanged() {
        val message = controller.playbackError
        if (message != null) pendingOpenPlayer = false
        if (message == null) dismissPlaybackError() else showPlaybackError(message)
    }

    override fun onNotice() {
        val message = controller.notice ?: return
        showPlayerNotice(message)
    }

    /** Clear card for a failed song, with a Retry button. */
    private fun showPlaybackError(message: String) {
        if (isFinishing || isDestroyed) return
        if (playbackDialog != null) {
            playbackDialogMessage?.text = message
            return
        }
        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0xBB000000.toInt())
            isClickable = true
            setOnClickListener { }
        }
        val card = GlassCard(this).apply { cornerDp = 26f; accent = Ui.GREEN }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (18f * dm).toInt()
            setPadding(p, p, p, p)
        }
        col.addView(Ui.label(this, "Playback problem", 20f, Color.WHITE))
        val msg = Ui.label(this, message, 14f, Color.WHITE, 0.82f).apply {
            maxLines = 5
            ellipsize = null
            setLineSpacing(2f * dm, 1f)
            setPadding(0, (8f * dm).toInt(), 0, (12f * dm).toInt())
        }
        playbackDialogMessage = msg
        col.addView(msg, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val retry = GlassButton(this).apply {
            configure("repeat", "Retry", 46f, true, Ui.GREEN, 18f)
            textSp = 14f
            contentDescription = "Retry playback"
            action = {
                dismissPlaybackError()
                controller.retryPlayback()
            }
        }
        row.addView(retry)
        val close = GlassButton(this).apply {
            configure(null, "Close", 42f, false, Ui.GREEN)
            textSp = 13f
            contentDescription = "Close playback message"
            action = { dismissPlaybackError() }
        }
        val lpClose = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        lpClose.leftMargin = (6f * dm).toInt()
        row.addView(close, lpClose)
        col.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        card.addView(col)
        val lpCard = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER
            setMargins((20f * dm).toInt(), topInset + (20f * dm).toInt(), (20f * dm).toInt(), bottomInset + (20f * dm).toInt())
        }
        scrim.addView(card, lpCard)
        root.addView(scrim, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        playbackDialog = scrim
    }

    private fun dismissPlaybackError() {
        playbackDialog?.let { runCatching { root.removeView(it) } }
        playbackDialog = null
        playbackDialogMessage = null
    }
}
