package io.github.twinighted.rustifymobile

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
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
import io.github.twinighted.rustifymobile.core.Native
import io.github.twinighted.rustifymobile.core.Repo
import io.github.twinighted.rustifymobile.core.Track
import io.github.twinighted.rustifymobile.core.Ui_Color
import io.github.twinighted.rustifymobile.ui.DetailScreen
import io.github.twinighted.rustifymobile.ui.FullPlayer
import io.github.twinighted.rustifymobile.ui.GlassButton
import io.github.twinighted.rustifymobile.ui.GlassCard
import io.github.twinighted.rustifymobile.ui.GlassTabBar
import io.github.twinighted.rustifymobile.ui.HomeScreen
import io.github.twinighted.rustifymobile.ui.LibraryScreen
import io.github.twinighted.rustifymobile.ui.LoginScreen
import io.github.twinighted.rustifymobile.ui.MiniPlayer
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
    private lateinit var mini: MiniPlayer
    private lateinit var tabBar: GlassTabBar
    private lateinit var player: FullPlayer
    private lateinit var login: LoginScreen

    private var currentTab = 0
    private var topInset = 0
    private var bottomInset = 0
    private var imeBottom = 0
    private var splash: SplashView? = null
    private var overlay: FrameLayout? = null
    private var snackbar: TextView? = null
    private var snackbarHide: Runnable? = null
    private var lastSnackMessage = ""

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
        DemoCatalogBridge.sync(app)
        setupWindow()
        // Registered before buildUi so applyLook runs first: Settings re-renders with the new accent.
        AppState.addListener(settingsListener)
        buildUi()
        controller.addListener(this)
        app.onSessionExpired = { onExpiredSession() }
        handleIntent(intent)
        selectTab(app.store.lastTab, animate = false)
        applyLook()
        refreshProfileIfNeeded()
        showStartupLogsIfAny()
        if (app.consumeFreshStart()) showSplash()
        registerBackCallback()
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

        mini = MiniPlayer(this, controller) { openPlayer() }
        root.addView(mini, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM
        })

        tabBar = GlassTabBar(this).apply {
            snapshotProvider = { w, h -> captureStrip(w, h) }
            onSelect = { index -> selectTab(index, animate = true) }
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.BOTTOM
            }
        }
        root.addView(tabBar)

        player = FullPlayer(this, app, { onPlayerMinimized() }, { showSnack(it) })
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
    }

    private fun applyInsets() {
        if (!::tabBar.isInitialized) return
        tabBar.bottomInsetPx = bottomInset
        tabBar.requestLayout()
        (mini.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.setMargins((12f * dm).toInt(), 0, (12f * dm).toInt(), bottomInset + (76f * dm).toInt())
            mini.layoutParams = lp
        }
        val chromeBottom = if (imeBottom > 0) imeBottom + (8f * dm).toInt() else bottomInset + (76f * dm + 66f * dm).toInt()
        for (s in screens) s.setInsets(topInset, chromeBottom)
        detail.setInsets(topInset, if (imeBottom > 0) imeBottom else bottomInset + (72f * dm).toInt())
        login.setInsets(topInset, bottomInset + imeBottom)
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
    }

    fun closeLogin() {
        login.visibility = View.GONE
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

    fun playTracks(tracks: List<Track>, index: Int, contextUri: String? = null) {
        controller.playTracks(tracks, index, contextUri)
    }

    fun openPlayer() {
        if (controller.state.track == null) return
        if (detail.visibility == View.VISIBLE) closeDetail()
        setChromeVisible(false)
        player.open()
    }

    private fun onPlayerMinimized() {
        setChromeVisible(true)
        mini.bind()
    }

    private fun setChromeVisible(visible: Boolean) {
        val chrome = if (visible) View.VISIBLE else View.INVISIBLE
        tabBar.visibility = chrome
        contentHost.visibility = chrome
        mini.visibility = if (!visible) View.INVISIBLE else if (controller.state.track != null) View.VISIBLE else View.GONE
    }

    // ---- Session actions ----

    fun enterDemo() {
        // Full sign-out first: clears core tokens, the encrypted TokenStore and caches.
        Repo.signOut()
        app.store.demoMode = true
        AppState.signedIn = false
        AppState.profileName = ""
        DemoCatalogBridge.sync(app)
        controller.resetForSession()
        onSessionChanged()
        showSnack("Demo preview on · no audio")
    }

    fun signOut() {
        Repo.signOut()
        AppState.signedIn = false
        AppState.profileName = ""
        DemoCatalogBridge.clearLikes()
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
        AppState.notifyChanged()
        home.reload()
        screens[2].markDirty()
        screens[1].markDirty()
        selectTab(0, animate = false)
        applyLook()
        if (controller.visible) controller.refreshNow()
    }

    private fun refreshProfileIfNeeded() {
        if (!AppState.signedIn || app.store.demoMode || !app.nativeReady) return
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

    private fun currentAccent(): Int {
        val s = AppState.settings
        if (s.pulseMode == "custom") {
            Ui_Color.parse(s.customColor)?.let { return Ui_Color.normalize(it) }
        }
        val t = controller.state.track
        return if (t != null) io.github.twinighted.rustifymobile.core.ImageLoader.accentFor(t) else Ui.GREEN
    }

    private fun applyLook() {
        val accent = currentAccent()
        screenBg.applyAccent(accent)
        tabBar.applyAccent(accent)
        for (s in screens) s.applyAccent(accent)
        detail.applyLookAccent(accent)
        // Glass and outline opacity changes must repaint every glass view, not only the accent.
        tabBar.invalidate()
        invalidateTree(contentHost)
        screenBg.invalidate()
        screenBg.setIdle(!controller.state.isPlaying && AppState.settings.amoledIdle, animate = true)
        if (::mini.isInitialized) {
            invalidateTree(mini)
            val playerOpen = ::player.isInitialized && player.isOpen
            if (!playerOpen && controller.state.track != null) mini.bind()
        }
        if (::player.isInitialized && player.isOpen) {
            invalidateTree(player)
            player.bindTrack()
        }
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
                "The Rust core did not load: ${Native.loadError ?: "unknown error"}.\n\nSpotify sign in needs the Rust core. You can still browse the demo preview.",
                "Core unavailable",
                showClear = false,
                offerDemo = true
            )
        }
    }

    private fun showLogOverlay(title: String, text: String, heading: String, showClear: Boolean, offerDemo: Boolean = false) {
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
        if (offerDemo) {
            val demo = GlassButton(this).apply {
                configure(null, "Demo preview", 42f, false, Ui.GREEN)
                textSp = 13f
                contentDescription = "Open the demo preview"
                action = {
                    dismissOverlay()
                    enterDemo()
                }
            }
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.leftMargin = (6f * dm).toInt()
            row.addView(demo, lp)
        }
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
            setMargins((20f * dm).toInt(), 0, (20f * dm).toInt(), bottomInset + (158f * dm).toInt())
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

    // ---- Deep link (OAuth redirect: rustifymobile://callback?code=...&state=...) ----

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != "rustifymobile" || data.host != "callback") return
        val error = data.getQueryParameter("error")
        val code = data.getQueryParameter("code")
        val state = data.getQueryParameter("state").orEmpty()
        if (!error.isNullOrEmpty()) {
            openLogin()
            login.setStatus("Spotify did not allow access: $error")
            return
        }
        if (code.isNullOrEmpty()) return
        openLogin()
        login.setStatus("Finishing sign in…")
        Repo.completeLogin(code, state) { result ->
            result.onSuccess {
                AppState.signedIn = true
                closeLogin()
                refreshProfileIfNeeded()
                controller.resetForSession()
                onSessionChanged()
                showSnack("Connected to Spotify")
            }.onFailure {
                login.setStatus(it.message ?: "Sign in failed. Try again.")
            }
        }
    }

    // ---- Back gesture ----

    private fun registerBackCallback() {
        onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT) {
            handleBack()
        }
    }

    private fun handleBack() {
        when {
            overlay != null -> dismissOverlay()
            login.visibility == View.VISIBLE -> closeLogin()
            player.isOpen -> player.minimize()
            detail.visibility == View.VISIBLE -> closeDetail()
            currentTab != 0 -> selectTab(0, animate = true)
            else -> finish()
        }
    }

    // ---- Lifecycle ----

    override fun onStart() {
        super.onStart()
        controller.setVisible(true)
    }

    override fun onResume() {
        super.onResume()
        Core.setForeground(true)
        main.removeCallbacks(heartbeat)
        main.postDelayed(heartbeat, 1000L)
    }

    override fun onPause() {
        main.removeCallbacks(heartbeat)
        Core.setForeground(false)
        super.onPause()
    }

    override fun onStop() {
        controller.setVisible(false)
        hideSnack()
        main.removeCallbacksAndMessages(null)
        super.onStop()
    }

    override fun onDestroy() {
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
        if (level >= TRIM_MEMORY_RUNNING_LOW) io.github.twinighted.rustifymobile.core.ImageLoader.clearMemory()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        root.post { applyInsets() }
    }

    // ---- PlayerController.Listener ----

    override fun onTrackChanged() {
        val accent = currentAccent()
        screenBg.applyAccent(accent)
        tabBar.applyAccent(accent)
        for (s in screens) s.applyAccent(accent)
        if (!player.isOpen) mini.bind()
        player.bindTrack()
    }

    override fun onPlaybackChanged() {
        mini.updatePlayback()
        if (player.isOpen) player.updatePlayback()
        screenBg.setIdle(!controller.state.isPlaying && AppState.settings.amoledIdle, animate = true)
    }

    override fun onProgress() {
        if (mini.visibility == View.VISIBLE) mini.onProgress()
        if (player.isOpen) player.onProgress()
    }

    override fun onLyricsChanged() {
        if (player.isOpen) player.onLyricsChanged()
    }

    override fun onQueueChanged() {
        if (player.isOpen) player.onQueueChanged()
    }

    override fun onError(message: String) {
        showSnack(message)
    }
}

/** Keeps the demo catalog's like set in sync with on-device storage. */
private object DemoCatalogBridge {
    fun sync(app: RustifyApp) {
        io.github.twinighted.rustifymobile.core.DemoCatalog.likedIds = app.store.demoLikedIds
    }

    fun clearLikes() {
        io.github.twinighted.rustifymobile.core.DemoCatalog.likedIds = emptySet()
    }
}
