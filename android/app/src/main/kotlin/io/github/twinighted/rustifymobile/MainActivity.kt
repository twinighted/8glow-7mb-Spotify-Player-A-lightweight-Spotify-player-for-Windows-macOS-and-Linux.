package io.github.twinighted.rustifymobile

import android.Manifest
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.RectF
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.BeatHaptic
import io.github.twinighted.rustifymobile.core.Core
import io.github.twinighted.rustifymobile.core.DiscordConnection
import io.github.twinighted.rustifymobile.core.DiscordGatewayPresence
import io.github.twinighted.rustifymobile.core.ImageLoader
import io.github.twinighted.rustifymobile.core.Json
import io.github.twinighted.rustifymobile.core.Native
import io.github.twinighted.rustifymobile.core.Repo
import io.github.twinighted.rustifymobile.core.SpyLogger
import io.github.twinighted.rustifymobile.core.Track
import io.github.twinighted.rustifymobile.core.WrappedStats
import io.github.twinighted.rustifymobile.ui.BpmPulse
import io.github.twinighted.rustifymobile.ui.DetailScreen
import io.github.twinighted.rustifymobile.ui.FullPlayer
import io.github.twinighted.rustifymobile.ui.GlassBackdrop
import io.github.twinighted.rustifymobile.ui.GlassButton
import io.github.twinighted.rustifymobile.ui.GlassCard
import io.github.twinighted.rustifymobile.ui.GlassMotion
import io.github.twinighted.rustifymobile.ui.GlassTabBar
import io.github.twinighted.rustifymobile.ui.HomeScreen
import io.github.twinighted.rustifymobile.ui.LibraryScreen
import io.github.twinighted.rustifymobile.ui.LoginScreen
import io.github.twinighted.rustifymobile.ui.MiniPlayerBar
import io.github.twinighted.rustifymobile.ui.PulseMap
import io.github.twinighted.rustifymobile.ui.RenderGate
import io.github.twinighted.rustifymobile.ui.Screen
import io.github.twinighted.rustifymobile.ui.SearchScreen
import io.github.twinighted.rustifymobile.ui.SettingsScreen
import io.github.twinighted.rustifymobile.ui.SongBackgroundView
import io.github.twinighted.rustifymobile.ui.SplashView
import io.github.twinighted.rustifymobile.ui.Ui
import io.github.twinighted.rustifymobile.ui.WeatherEffectsView
import io.github.twinighted.rustifymobile.ui.WrappedScreen
import io.github.twinighted.rustifymobile.ui.weatherConfigFrom
import org.json.JSONObject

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
    private lateinit var mini: MiniPlayerBar
    private val weatherViews = ArrayList<WeatherEffectsView>()
    private lateinit var player: FullPlayer
    private lateinit var login: LoginScreen
    private lateinit var wrapped: WrappedScreen

    private var currentTab = 0
    // Spyware logging state (events only; no behavior change).
    private var activityCreateAt = 0L
    private var startupLogged = false
    private var everResumed = false
    private var touchDownX = 0f
    private var touchDownY = 0f
    private var touchDownAt = 0L
    private var touchTargetName = ""
    private var touchMoved = false
    private var touchMaxDist = 0f
    private var touchDownViewClickable = true
    private var markLoggedForTouch = false
    private var lastScrollLogAt = 0L
    private var lastScrollY = 0
    private var lastScrollX = 0
    private val touchSlopPx by lazy { ViewConfiguration.get(this).scaledTouchSlop }
    private val markHoldRunnable = Runnable {
        if (touchDownAt > 0L && !touchMoved) {
            markLoggedForTouch = true
            SpyLogger.noteLongPress(touchTargetName, android.os.SystemClock.elapsedRealtime() - touchDownAt, "long_press_hold")
        }
    }
    private var topInset = 0
    private var bottomInset = 0
    private var imeBottom = 0
    private var chromeVisible = true
    private var resumed = false
    private val resumeTick = Runnable { maybeRestoreResume() }
    private var splash: SplashView? = null
    private var overlay: FrameLayout? = null
    private var snackbar: TextView? = null
    private var snackbarHide: Runnable? = null
    private var autoPausedByUnplug = false
    private var routePausedAtMs = 0L
    private var routeResumePending: Runnable? = null
    private fun audioRouteLabel(): String {
        val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return "unknown"
        val devices = runCatching { am.getDevices(AudioManager.GET_DEVICES_OUTPUTS) }.getOrDefault(emptyArray())
        return when {
            devices.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET || it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER } -> "bluetooth"
            devices.any { it.type == AudioDeviceInfo.TYPE_USB_HEADSET || it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_ACCESSORY } -> "usb"
            devices.any { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES } -> "headset"
            devices.any { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER } -> "speaker"
            else -> "other"
        }
    }

    private fun scheduleRouteResume(delayMs: Long) {
        routeResumePending?.let { main.removeCallbacks(it) }
        val run = Runnable {
            routeResumePending = null
            if (routePausedAtMs <= 0L) return@Runnable
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - routePausedAtMs > 5000L) {
                routePausedAtMs = 0L
                return@Runnable
            }
            routePausedAtMs = 0L
            autoPausedByUnplug = false
            if (!controller.state.isPlaying && controller.state.track != null) {
                controller.onMediaPlay()
                SpyLogger.noteRouteMoved(audioRouteLabel())
            }
        }
        routeResumePending = run
        // Short settle delay so Android finishes routing audio to the new output first.
        main.postDelayed(run, delayMs)
    }
    private val routeCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            if (addedDevices.isNullOrEmpty()) return
            if (routePausedAtMs <= 0L) {
                val label = audioRouteLabel()
                SpyLogger.noteRouteChange(label)
                main.postDelayed({ if (controller.state.isPlaying) SpyLogger.noteRouteMoved(label) else SpyLogger.clearRouteChange() }, 300L)
                return
            }
            scheduleRouteResume(300L)
        }
    }
    private val headsetReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                AudioManager.ACTION_AUDIO_BECOMING_NOISY -> {
                    if (!controller.state.isPlaying) return@onReceive
                    // A real headphone unplug leaves no private output connected. Honour
                    // the "Pause when headphones unplug" switch: pause and stay paused
                    // until the headphones return. An output swap between connected
                    // routes pauses briefly and resumes on the new route.
                    val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                    val hasPrivateOutput = am?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.any {
                        when (it.type) {
                            AudioDeviceInfo.TYPE_WIRED_HEADSET,
                            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                            AudioDeviceInfo.TYPE_USB_HEADSET,
                            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                            AudioDeviceInfo.TYPE_BLE_HEADSET,
                            AudioDeviceInfo.TYPE_BLE_SPEAKER -> true
                            else -> false
                        }
                    } ?: false
                    if (!hasPrivateOutput) {
                        SpyLogger.noteRouteChange("speaker")
                        if (!AppState.settings.pauseOnUnplug) return@onReceive
                        routeResumePending?.let { main.removeCallbacks(it) }
                        routeResumePending = null
                        routePausedAtMs = 0L
                        autoPausedByUnplug = true
                        controller.onMediaPause()
                    } else {
                        SpyLogger.noteRouteChange(audioRouteLabel())
                        routePausedAtMs = android.os.SystemClock.elapsedRealtime()
                        controller.onMediaPause()
                        // Some output switches send no device-added callback, so resume
                        // once on the new route after a short settle delay.
                        scheduleRouteResume(650L)
                    }
                }
                Intent.ACTION_HEADSET_PLUG -> {
                    if (!AppState.settings.pauseOnUnplug) return@onReceive
                    val plugged = intent.getIntExtra("state", 0) == 1
                    if (!plugged) {
                        // Wired unplug: cancel any pending route resume so audio never
                        // jumps back through the speaker.
                        routeResumePending?.let { main.removeCallbacks(it) }
                        routeResumePending = null
                        routePausedAtMs = 0L
                    } else if (autoPausedByUnplug && !controller.state.isPlaying) {
                        autoPausedByUnplug = false
                        routePausedAtMs = 0L
                        controller.onMediaPlay()
                    }
                }
            }
        }
    }
    private var lastSnackMessage = ""
    private var playbackDialog: FrameLayout? = null
    private var playbackDialogMessage: TextView? = null
    private var playbackDialogRetry: GlassButton? = null
    private var playbackDialogBase = ""
    private var playbackDialogTicker: Runnable? = null
    private var pendingOpenPlayer = false
    private var highRefresh = false
    private var refreshReset: Runnable? = null
    private var normalModeId = 0
    private var highModeId = 0
    private var lastNormalise: Boolean? = null
    private var sheetOpenForWeather = false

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
        activityCreateAt = android.os.SystemClock.elapsedRealtime()
        SpyLogger.event("APP", "activityCreate fresh=${savedInstanceState == null} sinceStartMs=${SpyLogger.startupMs()}")
        Repo.app = app
        // Cold start never touches Discord Rich Presence; the gateway client starts only after the
        // user switches Share playing song on in Settings.
        setupWindow()
        // Registered before buildUi so applyLook runs first: Settings re-renders with the new accent.
        AppState.addListener(settingsListener)
        controller.undoToast = { message, undo -> showUndoSnack(message, undo) }
        val headsetFilter = IntentFilter().apply {
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            addAction(Intent.ACTION_HEADSET_PLUG)
        }
        runCatching { registerReceiver(headsetReceiver, headsetFilter, Context.RECEIVER_NOT_EXPORTED) }
        runCatching {
            val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.registerAudioDeviceCallback(routeCallback, Handler(Looper.getMainLooper()))
        }
        buildUi()
        controller.addListener(this)
        app.onSessionExpired = { onExpiredSession() }
        // Create the splash first so it starts the shared Home request and HomeScreen joins
        // that same request during the intro, whatever tab was open last.
        // Restore the small cached header identity before the first frame so an
        // offline start still shows the cached profile picture, not a blank icon.
        if (AppState.profileName.isEmpty()) AppState.profileName = app.store.profileName
        if (AppState.avatarUrl.isEmpty()) AppState.avatarUrl = app.store.profileAvatarUrl
        val freshStart = app.consumeFreshStart()
        if (savedInstanceState == null && freshStart && !AppState.settings.quickStartup) showSplash()
        val startTab = when (AppState.settings.startPage) {
            "search" -> 1
            "library" -> 2
            "settings" -> 3
            else -> 0
        }
        selectTab(startTab, animate = false)
        applyLook()
        refreshProfileIfNeeded()
        showStartupLogsIfAny()
        registerBackCallback()
        requestNotificationPermission()
        // Spyware logging: first drawn frame, cold/warm/hot start and startup split.
        root.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                root.viewTreeObserver.removeOnPreDrawListener(this)
                if (!startupLogged) {
                    startupLogged = true
                    val ms = SpyLogger.startupMs()
                    val kind = if (savedInstanceState == null) "cold" else "warm"
                    SpyLogger.event("STARTUP", "firstFrame ms=$ms kind=$kind splash=${splash != null} tab=${tabName(currentTab)} createMs=${android.os.SystemClock.elapsedRealtime() - activityCreateAt} firstScreen=${SpyLogger.currentScreen ?: "none"}")
                    if (ms > 3000L) SpyLogger.slow("startup", "coldStart", ms, "splash=${splash != null} kind=$kind")
                }
                return true
            }
        })
    }

    private fun tabName(index: Int): String = when (index) {
        0 -> "home"
        1 -> "search"
        2 -> "library"
        else -> "settings"
    }

    // ---- Spyware logging touch/gesture helpers (do not change app behavior) ----

    private fun hitTest(v: View, rawX: Float, rawY: Float): View? {
        if (v.visibility != View.VISIBLE) return null
        if (v is android.view.ViewGroup) {
            for (i in v.childCount - 1 downTo 0) {
                hitTest(v.getChildAt(i), rawX, rawY)?.let { return it }
            }
        }
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return if (rawX >= loc[0] && rawX < loc[0] + v.width && rawY >= loc[1] && rawY < loc[1] + v.height) v else null
    }

    private fun viewLogName(v: View): String {
        // Never read view text or contentDescription: both can hold song, playlist or profile names.
        return when {
            v is GlassButton -> "GlassButton"
            v is android.widget.EditText -> "EditText"
            v is TextView -> "TextView"
            v.id != View.NO_ID -> runCatching { resources.getResourceEntryName(v.id) }.getOrDefault(v.javaClass.simpleName)
            else -> v.javaClass.simpleName
        }
    }

    private fun touchTargetAt(rawX: Float, rawY: Float): String {
        return runCatching {
            val decor = window?.decorView
            if (decor == null) "?" else viewLogName(hitTest(decor, rawX, rawY) ?: decor)
        }.getOrDefault("?")
    }

    private fun coarseArea(x: Float, y: Float): String {
        val w = resources.displayMetrics.widthPixels.coerceAtLeast(1)
        val h = resources.displayMetrics.heightPixels.coerceAtLeast(1)
        return (if (x < w / 3f) "left" else if (x < w * 2f / 3f) "center" else "right") + "_" +
            (if (y < h / 3f) "top" else if (y < h * 2f / 3f) "middle" else "bottom")
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        runCatching {
            val now = android.os.SystemClock.elapsedRealtime()
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchDownX = ev.rawX
                    touchDownY = ev.rawY
                    touchDownAt = now
                    touchMoved = false
                    markLoggedForTouch = false
                    touchMaxDist = 0f
                    touchTargetName = touchTargetAt(ev.rawX, ev.rawY)
                    touchDownViewClickable = runCatching {
                        var v: View? = window?.decorView?.let { hitTest(it, ev.rawX, ev.rawY) }
                        var clickable = false
                        while (v != null) {
                            if (v.isClickable || v.isLongClickable) { clickable = true; break }
                            v = v.parent as? View
                        }
                        clickable
                    }.getOrDefault(true)
                    main.removeCallbacks(markHoldRunnable)
                    main.postDelayed(markHoldRunnable, ViewConfiguration.getLongPressTimeout().toLong())
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = ev.rawX - touchDownX
                    val dy = ev.rawY - touchDownY
                    val dist = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
                    if (dist > touchMaxDist) touchMaxDist = dist
                    if (!touchMoved && dist > touchSlopPx) {
                        touchMoved = true
                        main.removeCallbacks(markHoldRunnable)
                    }
                }
                MotionEvent.ACTION_UP -> {
                    main.removeCallbacks(markHoldRunnable)
                    val dx = ev.rawX - touchDownX
                    val dy = ev.rawY - touchDownY
                    val dur = now - touchDownAt
                    val dist = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat()
                    val area = coarseArea(ev.rawX, ev.rawY)
                    if (!touchMoved && dist <= touchSlopPx) {
                        if (dur >= ViewConfiguration.getLongPressTimeout()) {
                            if (!markLoggedForTouch) SpyLogger.noteLongPress(touchTargetName, dur, "long_press")
                        } else {
                            SpyLogger.noteTap(touchTargetName, area, dur, now, dx, dy)
                        }
                        if (!touchDownViewClickable) SpyLogger.noteMissedTap(ev.rawX, ev.rawY, touchTargetName)
                    } else if (kotlin.math.abs(dy) > kotlin.math.abs(dx)) {
                        SpyLogger.noteScroll(SpyLogger.currentScreen ?: tabName(currentTab), dy.toInt(), ((ev.rawY / resources.displayMetrics.heightPixels.coerceAtLeast(1)) * 100).toInt())
                        SpyLogger.event("UI", "scroll_gesture screen=${SpyLogger.currentScreen ?: tabName(currentTab)} target=$touchTargetName durMs=$dur dx=${dx.toInt()} dy=${dy.toInt()} dyPerSec=${if (dur > 0) (dy * 1000 / dur).toInt() else 0}")
                    } else {
                        SpyLogger.event("UI", "swipe screen=${SpyLogger.currentScreen ?: tabName(currentTab)} target=$touchTargetName durMs=$dur dx=${dx.toInt()} dy=${dy.toInt()} area=$area")
                    }
                    if (dur > 1500L) SpyLogger.slow("gesture", "touch", dur, "target=$touchTargetName")
                    touchDownAt = 0L
                }
                MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(markHoldRunnable)
                    if (touchDownAt > 0L) SpyLogger.event("UI", "cancel target=$touchTargetName durMs=${now - touchDownAt}")
                    touchDownAt = 0L
                }
            }
        }
        return super.dispatchTouchEvent(ev)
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
        // Idle at 60 Hz; raise to the highest rate up to 120 Hz only while scrolling.
        runCatching {
            val modes = display.supportedModes
            val best = modes.filter { it.refreshRate <= 120.5f }.maxByOrNull { it.refreshRate } ?: modes.maxByOrNull { it.refreshRate }
            val normal = modes.minByOrNull { Math.abs(it.refreshRate - 60f) } ?: best
            highModeId = best?.modeId ?: 0
            normalModeId = normal?.modeId ?: highModeId
            if (normalModeId != 0) {
                window.attributes = window.attributes.apply { preferredDisplayModeId = normalModeId }
            }
        }
    }

    private fun applyRefreshRate(high: Boolean) {
        if (high == highRefresh) return
        highRefresh = high
        val id = if (high) highModeId else normalModeId
        if (id == 0) return
        runCatching {
            if (window.attributes.preferredDisplayModeId != id) {
                window.attributes = window.attributes.apply { preferredDisplayModeId = id }
            }
        }
    }

    /** High refresh only while a scroll is moving; settles back to 60 Hz when idle. */
    private fun onScrollActivity() {
        if (!resumed) return
        refreshReset?.let { main.removeCallbacks(it) }
        applyRefreshRate(true)
        val reset = Runnable { if (resumed) applyRefreshRate(false) }
        refreshReset = reset
        main.postDelayed(reset, 700L)
    }

    private var miniSnapshotPending = false
    private val miniSnapshotRefresh = Runnable {
        miniSnapshotPending = false
        if (::mini.isInitialized && chromeVisible) mini.invalidateSnapshot()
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
        // Refresh the mini pill's blurred backdrop while the page behind it scrolls.
        // Events are coalesced so this never runs while the page is still or hidden.
        contentHost.viewTreeObserver.addOnScrollChangedListener {
            if (::mini.isInitialized && chromeVisible && !miniSnapshotPending) {
                miniSnapshotPending = true
                main.postDelayed(miniSnapshotRefresh, 140L)
            }
        }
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

        // Floating frosted glass mini player above the tab bar. It stays laid out
        // while the full player is open (INVISIBLE) so the cover art can morph to
        // the exact thumb position and back.
        mini = MiniPlayerBar(this).apply {
            visibility = View.GONE
            onOpen = { openPlayer() }
            onPlayPause = { controller.togglePlay() }
            onNext = { controller.next() }
            onDoubleTapNext = { controller.next() }
            snapshotProvider = { w, h, top -> captureRegion(w, h, top) }
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.BOTTOM
                val side = (14f * dm).toInt()
                setMargins(side, 0, side, (80f * dm).toInt())
            }
        }
        root.addView(mini)

        tabBar = GlassTabBar(this).apply {
            onSelect = { index -> selectTab(index, animate = true) }
            snapshotProvider = { w, h, top -> captureTabStrip(w, h, top) }
            layoutParams = FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.BOTTOM
            }
        }
        root.addView(tabBar)
        GlassBackdrop.provider = { captureGlassWindow() }

        player = FullPlayer(this, app, { onPlayerMinimized() }, { msg -> showPlayerNotice(msg) })
        player.onSheetChanged = { open ->
            sheetOpenForWeather = open
            updateWeather()
        }
        root.addView(player, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        // Up to seven cheap weather/shader layers above the player and glass chrome,
        // below login, guide and Wrapped. Several effects can run together (sakura,
        // rain, stars, wind, snow, fireflies, bubbles); each layer never consumes
        // touches and pauses/stops on its own when hidden or off.
        for (i in 0 until 7) {
            val layer = WeatherEffectsView(this).apply {
                accentProvider = { currentAccent() }
                playingProvider = { controller.state.isPlaying }
                paused = true
            }
            weatherViews.add(layer)
            root.addView(layer, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }

        login = LoginScreen(this, this)
        root.addView(login, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        wrapped = WrappedScreen(this, this)
        wrapped.visibility = View.GONE
        root.addView(wrapped, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        BpmPulse.onBeat = {
            // Direct Vibrator tick on the main thread; no view haptic feedback is used,
            // so it works even when touch feedback is off on the phone.
            if (resumed && AppState.settings.pulseHaptic) BeatHaptic.tick()
        }
        BpmPulse.onFillerBeat = {
            // Lighter extra tick on the filled beats; the normal tick above stays unchanged.
            if (resumed && AppState.settings.pulseHaptic && AppState.settings.beatFiller) BeatHaptic.tick(0.55f)
        }
        root.viewTreeObserver.addOnScrollChangedListener { onScrollActivity() }
        root.viewTreeObserver.addOnScrollChangedListener {
            val now = android.os.SystemClock.elapsedRealtime()
            val dy = root.scrollY - lastScrollY
            val dx = root.scrollX - lastScrollX
            lastScrollY = root.scrollY; lastScrollX = root.scrollX
            if ((dx != 0 || dy != 0) && now - lastScrollLogAt >= 180L) {
                lastScrollLogAt = now
                SpyLogger.event("UI", "scroll_changed screen=${SpyLogger.currentScreen ?: tabName(currentTab)} dx=$dx dy=$dy")
            }
        }

        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val ime = insets.getInsets(WindowInsets.Type.ime())
            val oldTop = topInset; val oldBottom = bottomInset; val oldIme = imeBottom
            topInset = bars.top
            bottomInset = bars.bottom
            imeBottom = ime.bottom
            if (topInset != oldTop || bottomInset != oldBottom || imeBottom != oldIme) {
                SpyLogger.noteInset(topInset, bottomInset, imeBottom)
                if ((imeBottom > 0) != (oldIme > 0)) SpyLogger.noteKeyboard(imeBottom > 0, SpyLogger.currentScreen ?: tabName(currentTab))
            }
            applyInsets()
            insets
        }
        setContentView(root)
        BpmPulse.attachFrameView(root)
        tabBar.setTabConfig(AppState.settings.tabHome, AppState.settings.tabSearch, AppState.settings.tabLibrary, AppState.settings.hideTabLabels, currentTab, false)
        root.requestApplyInsets()
        root.post { applyInsets() }
    }

    private fun applyInsets() {
        if (!::tabBar.isInitialized) return
        tabBar.bottomInsetPx = bottomInset
        tabBar.requestLayout()
        val tabBarPx = (78f * dm).toInt()
        val hasTrack = controller.state.track != null
        val miniPx = if (hasTrack) (72f * dm).toInt() else 0
        // Screens and detail pages clip their rows at this bottom padding, so no row draws under
        // the tab bar or the mini player pill. Never shrink it when an IME inset is reported:
        // some ROMs report a small bottom IME inset for gesture navigation, which used to cut rows.
        val chromeBottom = maxOf(bottomInset + tabBarPx + miniPx, imeBottom + (8f * dm).toInt())
        for (s in screens) s.setInsets(topInset, chromeBottom)
        detail.setInsets(topInset, chromeBottom)
        login.setInsets(topInset, maxOf(bottomInset, imeBottom) + (8f * dm).toInt())
        player.setInsets(topInset, bottomInset)
        if (::mini.isInitialized) {
            val lp = mini.layoutParams as? FrameLayout.LayoutParams
            if (lp != null) {
                val side = (14f * dm).toInt()
                lp.setMargins(side, 0, side, bottomInset + (78f * dm).toInt() + (2f * dm).toInt())
                mini.layoutParams = lp
            }
        }
        updateWeather()
    }

    /** Captures a half-size strip of the page behind the mini pill for its soft glass blur. */
    private fun captureRegion(w: Int, h: Int, top: Int): Bitmap? {
        if (!resumed || !io.github.twinighted.rustifymobile.ui.RenderGate.foreground) return null
        if (w <= 0 || h <= 0 || !::root.isInitialized) return null
        return runCatching {
            val bmp = Bitmap.createBitmap((w + 1) / 2, (h + 1) / 2, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.scale(0.5f, 0.5f)
            canvas.translate(-(root.left.toFloat()), -top.toFloat())
            screenBg.draw(canvas)
            contentHost.draw(canvas)
            bmp
        }.getOrNull()
    }

    /** Captures one half-size full-window backdrop shared by frosted glass cards. */
    private fun captureGlassWindow(): Bitmap? {
        if (!resumed || !io.github.twinighted.rustifymobile.ui.RenderGate.foreground) return null
        if (!::root.isInitialized || root.width <= 0 || root.height <= 0) return null
        GlassBackdrop.noteWindow(root.width, root.height)
        return runCatching {
            val bmp = Bitmap.createBitmap((root.width + 1) / 2, (root.height + 1) / 2, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.scale(0.5f, 0.5f)
            canvas.translate(-root.left.toFloat(), -root.top.toFloat())
            screenBg.draw(canvas)
            if (::player.isInitialized && player.isOpen) player.drawBackdropForGlass(canvas)
            bmp
        }.getOrNull()
    }

    /** Captures only the bottom strip behind the glass tab bar, and only when that blur is on. */
    private fun captureTabStrip(w: Int, h: Int, top: Int): Bitmap? {
        if (!resumed || !io.github.twinighted.rustifymobile.ui.RenderGate.foreground) return null
        if (!AppState.settings.tabStripBlur || AppState.settings.tabBlurStrength <= 0.001f || w <= 0 || h <= 0 || !::root.isInitialized) return null
        return runCatching {
            val bmp = Bitmap.createBitmap((w + 1) / 2, (h + 1) / 2, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            canvas.scale(0.5f, 0.5f)
            canvas.translate(0f, -top.toFloat())
            screenBg.draw(canvas)
            contentHost.draw(canvas)
            bmp
        }.getOrNull()
    }

    // ---- Tabs and navigation ----

    private fun tabVisible(index: Int): Boolean {
        val s = AppState.settings
        return when (index) {
            0 -> s.tabHome
            1 -> s.tabSearch
            2 -> s.tabLibrary
            else -> true
        }
    }

    /** A hidden open tab moves to Library, or Settings when Library itself is hidden. */
    private fun fallbackTab(prefer: Int): Int {
        if (tabVisible(prefer)) return prefer
        if (prefer != 2 && tabVisible(2)) return 2
        return 3
    }

    private fun selectTab(index: Int, animate: Boolean) {
        val tabT0 = android.os.SystemClock.elapsedRealtime()
        val fromName = tabName(currentTab)
        var target = index.coerceIn(0, screens.size - 1)
        if (!tabVisible(target)) target = fallbackTab(target)
        val changed = target != currentTab
        if (detail.visibility == View.VISIBLE) closeDetail()
        if (screens[currentTab].visibility == View.VISIBLE && changed) screens[currentTab].onHidden()
        currentTab = target
        for (i in screens.indices) {
            screens[i].visibility = if (i == currentTab) View.VISIBLE else View.GONE
        }
        screens[currentTab].onShown()
        tabBar.setTabConfig(AppState.settings.tabHome, AppState.settings.tabSearch, AppState.settings.tabLibrary, AppState.settings.hideTabLabels, currentTab, animate)
        tabBar.setSelectedScreen(currentTab, animate = animate)
        app.store.lastTab = currentTab
        if (::mini.isInitialized) mini.invalidateSnapshot()
        val name = tabName(currentTab)
        if (changed) {
            SpyLogger.event("SCREEN", "tab from=$fromName to=$name animate=$animate loadMs=${android.os.SystemClock.elapsedRealtime() - tabT0}")
            SpyLogger.noteTab(fromName, name, animate)
            SpyLogger.setScreen(name)
        }
        val tabMs = android.os.SystemClock.elapsedRealtime() - tabT0
        if (tabMs > 400L) SpyLogger.slow("screen", "tab:$name", tabMs, "from=$fromName")
        if (currentTab == 3 || currentTab == 0) SpyLogger.event("UI", "screen_content active=${currentTab} tab=$name views=${screens.getOrNull(currentTab)?.childCount ?: 0}")
    }

    fun openAccount() {
        if (AppState.signedIn) selectTab(3, animate = true) else openLogin()
    }

    fun openLogin() {
        SpyLogger.event("SCREEN", "open name=login from=${SpyLogger.currentScreen ?: tabName(currentTab)}")
        SpyLogger.setScreen("login")
        login.prepare()
        login.visibility = View.VISIBLE
        login.bringToFront()
        login.onHostResume()
        updateWeather()
    }

    fun closeLogin() {
        login.cancelLogin()
        login.visibility = View.GONE
        if (SpyLogger.currentScreen == "login") SpyLogger.setScreen(tabName(currentTab))
        updateWeather()
    }

    /** Called by the login screen after the browser pairing is approved. */
    fun onSignedIn(username: String) {
        AppState.signedIn = true
        if (username.isNotBlank()) {
            AppState.profileName = username
            app.store.profileName = username
        }
        login.cancelLogin()
        closeLogin()
        refreshProfileIfNeeded()
        controller.resetForSession()
        onSessionChanged()
        showSnack("Signed in · music plays on this phone")
        main.removeCallbacks(resumeTick)
        main.postDelayed(resumeTick, 400L)
    }

    fun openDetail(kind: String, id: String) {
        SpyLogger.event("SCREEN", "open name=detail:$kind id=$id from=${SpyLogger.currentScreen ?: tabName(currentTab)}")
        SpyLogger.setScreen("detail:$kind")
        screens[currentTab].visibility = View.GONE
        detail.visibility = View.VISIBLE
        detail.bringToFront()
        detail.show(kind, id)
    }

    fun closeDetail() {
        if (detail.visibility != View.VISIBLE) return
        SpyLogger.event("SCREEN", "close name=detail from=${SpyLogger.currentScreen ?: "detail"}")
        detail.visibility = View.GONE
        screens[currentTab].visibility = View.VISIBLE
        screens[currentTab].onShown()
        SpyLogger.setScreen(tabName(currentTab))
    }

    /** Every song tap, Play all and Shuffle comes here: playback starts and the full player opens. */
    fun playTracks(tracks: List<Track>, index: Int, contextUri: String? = null) {
        if (tracks.isEmpty()) return
        val picked = tracks.getOrNull(index.coerceIn(0, tracks.size - 1))
        val cur = controller.state.track
        // Tapping the row of the song that is already playing only opens the player;
        // it must not restart the song, seek or reset the queue.
        if (picked != null && cur != null && cur.uri == picked.uri && controller.state.isPlaying) {
            openPlayer()
            return
        }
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
        SpyLogger.event("SCREEN", "open name=player trackHash=${Integer.toHexString(controller.state.track?.id?.hashCode() ?: 0)} from=${SpyLogger.currentScreen ?: tabName(currentTab)}")
        SpyLogger.setScreen("player")
        // Keep the page and mini pill visible behind the player while the cover art
        // grows out of the pill and the wash fades in; chrome hides when motion ends.
        player.open()
    }

    /** Called by the full player when the open motion has fully covered the page. */
    fun onPlayerOpened() {
        if (::player.isInitialized && player.isOpen) {
            setChromeVisible(false)
            SpyLogger.event("SCREEN", "shown name=player")
        }
    }

    private fun onPlayerMinimized() {
        setChromeVisible(true)
        SpyLogger.event("SCREEN", "close name=player")
        if (SpyLogger.currentScreen == "player") SpyLogger.setScreen(tabName(currentTab))
    }

    // ---- Shared art <-> mini pill morph (called by FullPlayer) ----

    fun miniThumbRectInWindow(out: RectF): Boolean {
        if (!::mini.isInitialized || !::root.isInitialized) return false
        if (controller.state.track == null) return false
        return mini.thumbRectInWindow(out)
    }

    fun onArtMorphStart(startProgress: Float = 0f) {
        if (!::mini.isInitialized) return
        mini.thumbHidden = true
        mini.morphProgress = startProgress.coerceIn(0f, 1f)
        // Visible even while the chrome flag is false: the pill is part of the
        // open/close shared-element motion and sits under the player wash.
        if (controller.state.track != null) mini.visibility = View.VISIBLE
        mini.invalidate()
    }

    /** Vertical swipe down: reveal the page and pill behind the player as the finger moves. */
    fun onPlayerDragStart() {
        setChromeVisible(true)
    }

    fun onPlayerDragProgress(progress: Float) {
        if (!::mini.isInitialized) return
        val p = progress.coerceIn(0f, 1f)
        // A previous drag reversal hid the chrome; bring the page back under the wash.
        if (p > 0f && !chromeVisible) setChromeVisible(true)
        if (controller.state.track != null) {
            mini.thumbHidden = true
            mini.morphProgress = p
            if (mini.visibility != View.VISIBLE) mini.visibility = View.VISIBLE
        }
        mini.invalidate()
    }

    /** Drag cancelled or settled back without closing: hide the chrome and pill again. */
    fun onPlayerDragCancel() {
        if (::player.isInitialized && player.isOpen) setChromeVisible(false)
        onArtMorphEnd()
    }

    fun onArtMorphProgress(progress: Float) {
        if (!::mini.isInitialized) return
        mini.thumbHidden = true
        mini.morphProgress = progress.coerceIn(0f, 1f)
        mini.invalidate()
    }

    fun onArtMorphEnd() {
        if (!::mini.isInitialized) return
        mini.thumbHidden = false
        mini.morphProgress = 1f
        mini.visibility = if (controller.state.track != null && chromeVisible) View.VISIBLE else if (controller.state.track != null) View.INVISIBLE else View.GONE
        mini.invalidate()
    }

    fun onArtMorphEndOnPause() {
        if (!::mini.isInitialized) return
        mini.thumbHidden = false
        mini.morphProgress = 1f
        mini.invalidate()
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
        if (::mini.isInitialized) {
            // Keep INVISIBLE (not GONE) while the player is open so layout and thumb
            // coordinates stay valid for the open-close cover morph.
            mini.visibility = when {
                controller.state.track == null -> View.GONE
                visible -> View.VISIBLE
                else -> View.INVISIBLE
            }
            if (visible) mini.invalidateSnapshot()
        }
        applyInsets()
        updateBpmPulse()
        updateWeather()
    }

    // ---- Session actions ----

    fun signOut() {
        Repo.signOut()
        AppState.signedIn = false
        AppState.profileName = ""
        AppState.avatarUrl = ""
        app.store.profileName = ""
        app.store.profileAvatarUrl = ""
        controller.resetForSession()
        onSessionChanged()
        showSnack("Signed out")
    }

    fun showWrapped() {
        if (!::wrapped.isInitialized) return
        SpyLogger.event("SCREEN", "open name=wrapped from=${SpyLogger.currentScreen ?: tabName(currentTab)}")
        SpyLogger.setScreen("wrapped")
        dismissPlaybackError()
        wrapped.show()
        wrapped.bringToFront()
        updateWeather()
    }

    /**
     * Restores the last playing song, queue and position, paused, once per app
     * process when "Resume where you left off" is on. No network call of its own
     * beyond the normal playback start. The process-wide flag keeps an Activity
     * recreation (rotation) from restoring twice.
     */
    private fun maybeRestoreResume() {
        if (!resumed) return
        if (resumeAttempted) return
        if (!AppState.signedIn || !app.nativeReady) return
        // Wait for the splash and login screen to finish, and never replace playback
        // that the user already started (or that survived in this process).
        if (splash != null || login.visibility == View.VISIBLE) return
        if (controller.state.track != null) {
            resumeAttempted = true
            return
        }
        resumeAttempted = true
        if (!AppState.settings.resumeLast) return
        val raw = app.store.resumeState
        if (raw.isBlank()) return
        val root = runCatching { JSONObject(raw) }.getOrNull() ?: return
        val arr = root.optJSONArray("tracks") ?: return
        val tracks = ArrayList<Track>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val uri = o.optString("uri")
            val title = o.optString("title")
            if (uri.isEmpty() || title.isEmpty()) continue
            tracks.add(
                Track(
                    id = o.optString("id"),
                    uri = uri,
                    title = title,
                    artist = o.optString("artist"),
                    artistId = o.optString("artistId"),
                    album = o.optString("album"),
                    albumId = o.optString("albumId"),
                    artUrl = o.optString("artUrl"),
                    durationMs = o.optLong("durationMs")
                )
            )
        }
        val uri = root.optString("uri")
        val idx = tracks.indexOfFirst { it.uri == uri }
        if (idx < 0) return
        val label = root.optString("label").ifBlank { "Queue" }
        val ctx = root.optString("contextUri").ifBlank { null }
        val pos = root.optLong("positionMs")
        val wantedUri = tracks[idx].uri
        controller.hydrateRestoredQueue(tracks, idx, label, ctx)
        Repo.restoreResume(tracks, idx, label, ctx, pos) { ok ->
            if (ok) {
                controller.refreshNow()
                main.postDelayed({ controller.refreshNow() }, 600L)
                main.postDelayed({ controller.refreshNow() }, 1400L)
                main.postDelayed({
                    if (controller.state.track?.uri == wantedUri) toast("Resumed where you left off, paused")
                }, 1500L)
            }
        }
    }

    /** Clears local recently played and recent searches. Downloads and Wrapped stay untouched. */
    fun clearListeningHistory() {
        Repo.clearListeningHistory()
        home.reload()
        screens[1].markDirty()
        screens[2].markDirty()
        toast("Listening history cleared")
    }

    /** Offline mode changes what every music screen lists: refresh them from downloads only. */
    fun onOfflineModeChanged() {
        home.markDirty()
        screens[1].markDirty()
        screens[2].markDirty()
        if (detail.visibility == View.VISIBLE) {
            detail.visibility = View.GONE
            screens[currentTab].visibility = View.VISIBLE
            screens[currentTab].onShown()
        }
        showSnack(if (AppState.settings.offlineMode) "Offline mode on · showing downloaded songs" else "Offline mode off · showing all music")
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
            val root = Repo.api("GET", "/me").asObject()
            val name = root?.optString("display_name").orEmpty()
            val avatar = root?.let { Json.firstImage(it.optJSONArray("images")) }.orEmpty()
            if (name.isNotEmpty()) {
                AppState.profileName = name
                app.store.profileName = name
            }
            if (avatar.isNotEmpty()) {
                AppState.avatarUrl = avatar
                app.store.profileAvatarUrl = avatar
            }
            main.post {
                home.refreshHeader()
                if (screens[3].visibility == View.VISIBLE) screens[3].markDirty()
            }
        }
    }

    // ---- Look ----

    /** Song palette accent; neutral white when nothing plays (never green by default). */
    private fun currentAccent(): Int {
        val t = controller.state.track ?: return Ui.WHITE
        val s = AppState.settings
        if (s.pulseMode == "custom") {
            val parsed = runCatching { Color.parseColor(s.customColor) }.getOrNull()
            if (parsed != null) return parsed
        }
        return ImageLoader.accentFor(t)
    }

    private var lastTextSize = ""

    private fun applyLook() {
        val s = AppState.settings
        val textSizeChanged = lastTextSize != s.textSize
        lastTextSize = s.textSize
        Ui.applyTextScale(s.textSize)
        if (textSizeChanged) {
            home.markDirty()
            screens[1].markDirty()
            screens[2].markDirty()
            screens[3].markDirty()
            detail.refreshTextSize()
            if (::player.isInitialized && player.isOpen) player.applyTextScale()
        }
        if (!s.pauseOnUnplug) autoPausedByUnplug = false
        applyLauncherIcon(s)
        // Turning the switch off clears immediately in Settings before it saves; this
        // path only refreshes the gateway card after card settings or playback change.
        if (AppState.discordRuntimeOn) {
            DiscordGatewayPresence.setSignInState(DiscordConnection.snapshot().signedIn)
            DiscordGatewayPresence.onPlaybackChanged(controller.state, AppState.signedIn)
        }
        val t = controller.state.track
        val accent = currentAccent()
        if (t != null) screenBg.applyPalette(ImageLoader.paletteFor(t), accent) else screenBg.applyAccent(Ui.WHITE)
        // The tab bar follows the real song accent (white when idle); Transparent mode
        // uses it for the brighter selected icon/label and its soft glow.
        tabBar.applyAccent(accent)
        for (scr in screens) scr.applyAccent(accent)
        detail.applyLookAccent(accent)
        // Glass, outline, transparency, tab visibility and label settings repaint every glass view.
        tabBar.setTabConfig(s.tabHome, s.tabSearch, s.tabLibrary, s.hideTabLabels, currentTab, false)
        if (!tabVisible(currentTab)) selectTab(fallbackTab(currentTab), animate = false)
        tabBar.invalidate()
        invalidateTree(contentHost)
        screenBg.invalidate()
        screenBg.setIdle(!controller.state.isPlaying && s.amoledIdle, animate = true)
        if (::player.isInitialized && player.isOpen) {
            invalidateTree(player)
            player.bindTrack()
        }
        if (::mini.isInitialized) {
            updateMini()
            mini.invalidate()
        }
        // Apply volume normalisation to a warm engine only when the setting changes.
        if (lastNormalise != s.volumeNormalise) {
            lastNormalise = s.volumeNormalise
            if (AppState.signedIn && app.nativeReady) Repo.playerSetNormalize(s.volumeNormalise)
        }
        GlassMotion.onSettingsChanged()
        updateBpmPulse()
        updateWeather()
    }

    private fun updateMini() {
        if (!::mini.isInitialized) return
        val s = controller.state
        val t = s.track
        if (t == null) {
            mini.visibility = View.GONE
            mini.invalidate()
            return
        }
        val artAccent = currentAccent()
        mini.update(t.title, t.artist, t.artUrl, s.isPlaying, artAccent, controller.positionMs(), t.durationMs)
        mini.visibility = when {
            !chromeVisible -> View.INVISIBLE
            else -> View.VISIBLE
        }
    }

    /** Weather pauses when the app is hidden, the splash or a sheet/guide/Wrapped is up, or the keyboard is open. */
    private fun updateWeather() {
        if (weatherViews.isEmpty()) return
        val s = AppState.settings
        val basePaused = !resumed || splash != null || imeBottom > 0 || sheetOpenForWeather ||
            (::player.isInitialized && player.sheetOpen) ||
            (::wrapped.isInitialized && wrapped.isShowing()) ||
            (::login.isInitialized && login.visibility == View.VISIBLE)
        val types = if (s.weatherType == "off") emptyList() else AppState.parseWeatherTypes(s.weatherType).split(',').filter { it.isNotBlank() && it != "off" }
        val base = weatherConfigFrom(s)
        for (i in weatherViews.indices) {
            val layer = weatherViews[i]
            if (i >= types.size) {
                layer.config = base.copy(shader = false, type = "off")
                layer.paused = true
                continue
            }
            val t = types[i]
            layer.config = base.copy(
                type = t,
                sakuraTree = base.sakuraTree && t == "sakura",
                // Sun/moon, fog, lightning and wet glass are shared layers drawn once on
                // the first layer, independent of which main weather type is selected.
                lightning = base.lightning && i == 0,
                wetGlass = base.wetGlass && i == 0,
                sunMoon = base.sunMoon && i == 0,
                fog = base.fog && i == 0
            )
            layer.paused = basePaused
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
        // Start the one shared Home request with the splash, whatever tab opens. Home joins
        // it or reads its fresh result. Idle glass motion stays off behind the splash so
        // only the intro draws frames.
        if (AppState.signedIn) Repo.prefetchHome()
        // Warm the native playback engine while the splash is visible so the first
        // tap starts audio without engine start-up delay.
        if (AppState.signedIn && app.nativeReady) Repo.bg { Core.playerWarm() }
        GlassMotion.setForeground(false)
        for (v in weatherViews) v.paused = true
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
        SpyLogger.event("SPLASH", "end toHomeMs=${SpyLogger.startupMs()}")
        splash?.let { runCatching { root.removeView(it) } }
        splash = null
        GlassMotion.setForeground(resumed)
        home.onSplashFinished()
        updateBpmPulse()
        updateWeather()
        if (AppState.signedIn) main.removeCallbacks(resumeTick)
        main.postDelayed(resumeTick, 500L)
    }

    private var pulseMapText = ""
    private var pulseMap: PulseMap? = null

    /** Runs one shared beat clock only while resumed, visible, playing and a tempo is known. */
    private fun updateBpmPulse() {
        val s = controller.state
        val settings = AppState.settings
        val visual = settings.animations && settings.bpmPulse
        val glowVisual = settings.animations && settings.dockGlow
        val bassVisual = settings.animations && settings.vfxBassRim
        val thumbVisual = settings.animations && settings.pulseThumbnail
        val homeVisual = settings.animations && settings.homeVisualizer
        val haptic = settings.pulseHaptic && BeatHaptic.available()
        val mapText = if (settings.accuratePulses) controller.timingText else ""
        if (mapText != pulseMapText) {
            pulseMapText = mapText
            pulseMap = PulseMap.parse(mapText)
        }
        val map = if (settings.accuratePulses) pulseMap else null
        // Soft song-palette colour shared by the thumbnail glow, pulse outlines and haptic visual pulse.
        val pulseCol = if (s.track == null) 0 else if (settings.pulseMode == "custom") {
            runCatching { Color.parseColor(settings.customColor) }.getOrDefault(ImageLoader.pulseColorFor(s.track))
        } else ImageLoader.pulseColorFor(s.track)
        BpmPulse.setGlowColor(pulseCol)
        val mapBpm = map?.bpm ?: 0f
        val validBpm = (mapBpm.isFinite() && mapBpm >= 40f && mapBpm <= 600f) ||
            (s.bpm.isFinite() && s.bpm >= 40f && s.bpm <= 600f)
        val levelsNeeded = bassVisual || thumbVisual || homeVisual
        val on = resumed && controller.visible && splash == null && s.isPlaying &&
            (visual || glowVisual || levelsNeeded || haptic) && (validBpm || levelsNeeded || glowVisual)
        if (on) {
            if (!visual) SpyLogger.noteFeatureSkip("pulse_visual", if (!settings.bpmPulse) "pulse_off" else "animations_off")
            BpmPulse.start(
                if (validBpm) s.bpm else 0f,
                { controller.positionMs() },
                accurate = settings.accuratePulses,
                bass = { controller.liveBass },
                mid = { controller.liveMid },
                treble = { controller.liveTreble },
                beatPhaseMs = s.beatPhaseMs,
                levelsOnly = !validBpm,
                beatPhase = { controller.liveBeatPhaseMs },
                timing = map,
                trackKey = s.track?.id?.ifEmpty { s.track.uri }.orEmpty()
            )
        } else {
            BpmPulse.stop()
            val reason = when {
                !settings.animations -> "animations_off"
                !RenderGate.screenOn -> "screen_off"
                !resumed || !controller.visible -> "background_or_hidden"
                splash != null -> "splash"
                !s.isPlaying -> "no_song_or_paused"
                !visual && !glowVisual && !levelsNeeded && !haptic -> "effects_off"
                else -> "inactive"
            }
            SpyLogger.noteFeatureSkip("pulse", reason)
        }
    }

    // ---- Startup crash / watchdog screen and text overlays ----

    private fun showStartupLogsIfAny() {
        val crash = if (app.nativeReady) Core.readCrash() else app.fallbackCrashText()
        val watchdog = if (app.nativeReady) Core.readWatchdog() else ""
        if (watchdog.isNotEmpty() || crash.isNotEmpty()) SpyLogger.event("APP", "startupLogs crash=${crash.length} watchdog=${watchdog.length}")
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

    /** Short toast with an Undo action that stays for a few seconds. */
    fun showUndoSnack(message: String, onUndo: () -> Unit) {
        snackbar?.let { runCatching { root.removeView(it) } }
        snackbarHide?.let { main.removeCallbacks(it) }
        val tv = Ui.pill(this, "$message · Undo", currentAccent(), 13f).apply {
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            contentDescription = "$message. Tap to undo."
            setOnClickListener {
                hideSnack()
                onUndo()
            }
        }
        val lp = FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            setMargins((20f * dm).toInt(), 0, (20f * dm).toInt(), bottomInset + (128f * dm).toInt())
        }
        root.addView(tv, lp)
        snackbar = tv
        lastSnackMessage = "$message#undo"
        val hide = Runnable { hideSnack() }
        snackbarHide = hide
        main.postDelayed(hide, 4800L)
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
            SpyLogger.noteBack()
            handleBack()
        }
    }

    private fun handleBack() {
        when {
            playbackDialog != null -> dismissPlaybackError()
            wrapped.isShowing() -> {
                SpyLogger.event("SCREEN", "close name=wrapped")
                wrapped.hide()
                if (SpyLogger.currentScreen == "wrapped") SpyLogger.setScreen(tabName(currentTab))
                updateWeather()
            }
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

    // ---- Launcher icon picker ----

    private var appliedLauncherIcon = ""

    /** Switches the launcher activity-alias without changing the package or app data. */
    private fun applyLauncherIcon(s: io.github.twinighted.rustifymobile.core.Settings) {
        if (appliedLauncherIcon == s.launcherIcon) return
        appliedLauncherIcon = s.launcherIcon
        val wantGlass = s.launcherIcon == "glass"
        val defaultAlias = ComponentName(this, "$packageName.MainActivityDefault")
        val glassAlias = ComponentName(this, "$packageName.MainActivityGlass")
        runCatching {
            packageManager.setComponentEnabledSetting(
                if (wantGlass) glassAlias else defaultAlias,
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                PackageManager.DONT_KILL_APP
            )
            packageManager.setComponentEnabledSetting(
                if (wantGlass) defaultAlias else glassAlias,
                PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
        }
    }

    // ---- Local music import ----

    private val localMusicFolder: File get() = File(filesDir, "local_music")
    /** Dedicated single thread so copying large audio files never stalls catalog or settings work. */
    private val localImportIo = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "rustify-local-import").apply { isDaemon = true }
    }

    /** Rescans the app music folder and refreshes the Local list. */
    fun rescanLocalMusic() {
        val folder = localMusicFolder
        runCatching { folder.mkdirs() }
        Repo.scanLocalMusic(folder.absolutePath) { result ->
            result.onSuccess { tracks ->
                screens[2].markDirty()
                toast("Found ${tracks.size} local track${if (tracks.size == 1) "" else "s"}")
            }.onFailure { err -> toast(err.message ?: "Couldn't scan local music.") }
        }
    }

    /** Opens the phone picker for audio files. Chosen files are copied into the app folder. */
    fun importLocalMusic() {
        runCatching {
            localMusicFolder.mkdirs()
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "audio/*"
                putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
            }
            startActivityForResult(intent, REQUEST_LOCAL_MUSIC)
        }.onFailure { toast("Couldn't open the file picker.") }
    }

    @Deprecated("Activity result API is not bundled; this Activity uses the platform callback.")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQUEST_LOCAL_MUSIC || resultCode != RESULT_OK || data == null) return
        val uris = ArrayList<Uri>()
        val clip = data.clipData
        if (clip != null) {
            for (i in 0 until clip.itemCount) clip.getItemAt(i)?.uri?.let { uris.add(it) }
        } else data.data?.let { uris.add(it) }
        if (uris.isEmpty()) return
        toast("Importing ${uris.size} audio file${if (uris.size == 1) "" else "s"}…")
        localImportIo.execute {
            val folder = localMusicFolder
            folder.mkdirs()
            var copied = 0
            var skipped = 0
            for (uri in uris) {
                runCatching {
                    val name = localFileDisplayName(uri)?.let { safeAudioName(it) } ?: "track-${System.currentTimeMillis()}.mp3"
                    val sourceSize = localFileSize(uri)
                    val sameName = File(folder, name)
                    if (sourceSize > 0 && sameName.isFile && sameName.length() == sourceSize) {
                        skipped++
                        return@runCatching
                    }
                    var target = sameName
                    var n = 1
                    val base = name.substringBeforeLast('.')
                    val ext = name.substringAfterLast('.', "")
                    while (target.exists()) {
                        target = File(folder, if (ext.isEmpty()) "$base-${n}" else "$base-${n}.$ext")
                        n++
                    }
                    val part = File(folder, ".${target.name}.part")
                    runCatching {
                        contentResolver.openInputStream(uri)?.use { input ->
                            part.outputStream().use { output -> input.copyTo(output) }
                        } ?: error("empty stream")
                        if (!part.renameTo(target)) error("rename failed")
                        copied++
                    }.onFailure {
                        part.delete()
                        target.delete()
                    }
                }
            }
            if (copied == 0) {
                main.post { toast(if (skipped > 0) "Those files are already in Local music." else "Couldn't read the selected files.") }
                return@execute
            }
            Repo.scanLocalMusic(folder.absolutePath) { result ->
                result.onSuccess { tracks ->
                    screens[2].markDirty()
                    val extra = if (skipped > 0) " · skipped $skipped duplicate${if (skipped == 1) "" else "s"}" else ""
                    toast("Imported $copied file${if (copied == 1) "" else "s"}$extra · ${tracks.size} local track${if (tracks.size == 1) "" else "s"}")
                }.onFailure { err -> toast(err.message ?: "Couldn't scan local music.") }
            }
        }
    }

    private fun localFileSize(uri: Uri): Long = runCatching {
        contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
        } ?: -1L
    }.getOrDefault(-1L)

    private fun localFileDisplayName(uri: Uri): String? {
        val name = runCatching {
            contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        }.getOrNull()
        return name?.takeIf { it.isNotBlank() } ?: uri.lastPathSegment?.substringAfterLast('/')
    }

    private fun safeAudioName(raw: String): String {
        val cleaned = raw.filter { !it.isISOControl() && it != '/' && it != '\\' && it != ':' && it != '*' && it != '?' && it != '"' && it != '<' && it != '>' && it != '|' }
            .trim().take(120)
        val base = if (cleaned.contains('.')) cleaned else "$cleaned.mp3"
        return base.ifEmpty { "track.mp3" }
    }

    // ---- Lifecycle ----

    override fun onStart() {
        super.onStart()
        SpyLogger.appInForeground = true
        SpyLogger.event("APP", "activityStart")
        controller.setVisible(true)
        login.onHostResume()
    }

    override fun onResume() {
        super.onResume()
        SpyLogger.appInForeground = true
        if (!everResumed) {
            everResumed = true
            SpyLogger.event("STARTUP", "resume kind=initial sinceStartMs=${SpyLogger.startupMs()} screen=${SpyLogger.currentScreen ?: "?"}")
        } else {
            SpyLogger.event("STARTUP", "hot_resume sinceStartMs=${SpyLogger.startupMs()} screen=${SpyLogger.currentScreen ?: "?"}")
        }
        SpyLogger.event("APP", "resume fg=1 screen=${SpyLogger.currentScreen ?: "?"}")
        resumed = true
        io.github.twinighted.rustifymobile.ui.RenderGate.setForeground(true)
        applyRefreshRate(false)
        Core.setForeground(true)
        DiscordConnection.setForeground(true)
        DiscordConnection.refreshIfNeeded()
        if (AppState.discordRuntimeOn) {
            DiscordGatewayPresence.setSignInState(DiscordConnection.snapshot().signedIn)
            // Re-send the current song while returning to the front; background state stays untouched.
            DiscordGatewayPresence.onPlaybackChanged(controller.state, AppState.signedIn)
        }
        if (AppState.signedIn) main.removeCallbacks(resumeTick)
        main.postDelayed(resumeTick, 700L)
        GlassMotion.setForeground(splash == null)
        main.removeCallbacks(heartbeat)
        main.postDelayed(heartbeat, 1000L)
        updateBpmPulse()
        updateWeather()
        if (playbackDialog != null) {
            updatePlaybackDialog()
        }
    }

    private fun lifecycleSkipReason(): String {
        val interactive = runCatching {
            (getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager)?.isInteractive ?: true
        }.getOrDefault(true)
        return if (!interactive || !RenderGate.screenOn) "screen_off" else "background"
    }

    private fun noteVfxSkips(reason: String) {
        io.github.twinighted.rustifymobile.ui.DockGlow.flushLogFrameNow()
        SpyLogger.noteFeatureSkip("pulse", reason)
        SpyLogger.noteFeatureSkip("glow", reason)
        SpyLogger.noteFeatureSkip("glass_blur", reason)
        SpyLogger.noteFeatureSkip("tab_blur", reason)
    }

    override fun onPause() {
        SpyLogger.event("APP", "pause fg=0 screen=${SpyLogger.currentScreen ?: "?"}")
        SpyLogger.appInForeground = false
        resumed = false
        noteVfxSkips(lifecycleSkipReason())
        io.github.twinighted.rustifymobile.ui.RenderGate.setForeground(false)
        main.removeCallbacks(resumeTick)
        refreshReset?.let { main.removeCallbacks(it) }
        applyRefreshRate(false)
        GlassMotion.setForeground(false)
        BpmPulse.stop()
        BeatHaptic.cancel()
        for (v in weatherViews) v.paused = true
        playbackDialogTicker?.let { main.removeCallbacks(it) }
        WrappedStats.flush()
        screenBg.stopAnimations()
        if (::player.isInitialized) player.stopMotionForPause()
        main.removeCallbacks(heartbeat)
        DiscordConnection.setForeground(false)
        Core.setForeground(false)
        super.onPause()
    }

    override fun onStop() {
        io.github.twinighted.rustifymobile.ui.RenderGate.setForeground(false)
        SpyLogger.event("APP", "stop background=1 screen=${SpyLogger.currentScreen ?: "?"}")
        SpyLogger.appInForeground = false
        noteVfxSkips(lifecycleSkipReason())
        controller.setVisible(false)
        controller.flushResume()
        DiscordConnection.setForeground(false)
        GlassMotion.setForeground(false)
        BpmPulse.stop()
        BeatHaptic.cancel()
        for (v in weatherViews) v.paused = true
        screenBg.stopAnimations()
        login.onHostPause()
        hideSnack()
        playbackDialogTicker?.let { main.removeCallbacks(it) }
        main.removeCallbacksAndMessages(null)
        SpyLogger.sessionCheckpoint("onStop")
        super.onStop()
    }

    override fun onDestroy() {
        io.github.twinighted.rustifymobile.ui.RenderGate.setForeground(false)
        SpyLogger.sessionCheckpoint("onDestroy")
        SpyLogger.event("APP", "destroy isFinishing=$isFinishing screen=${SpyLogger.currentScreen ?: "?"}")
        noteVfxSkips("destroyed")
        GlassMotion.setForeground(false)
        BpmPulse.stop()
        BpmPulse.detachFrameView()
        BpmPulse.onBeat = null
        BpmPulse.onFillerBeat = null
        for (v in weatherViews) v.paused = true
        screenBg.stopAnimations()
        controller.removeListener(this)
        controller.undoToast = null
        AppState.removeListener(settingsListener)
        runCatching { unregisterReceiver(headsetReceiver) }
        runCatching {
            val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            am?.unregisterAudioDeviceCallback(routeCallback)
        }
        routeResumePending?.let { main.removeCallbacks(it) }
        routeResumePending = null
        routePausedAtMs = 0L
        app.onSessionExpired = null
        main.removeCallbacksAndMessages(null)
        // Keep Rich Presence alive when the Activity closes: detach only the Settings listeners.
        // The main-process gateway socket stays up while music plays; switch off, real playback
        // stop, sign-out reset or the app process ending handles teardown.
        DiscordGatewayPresence.detachUi()
        if (::player.isInitialized) player.release()
        super.onDestroy()
    }

    // Drops cached artwork under memory pressure (halves at RUNNING_LOW, clears at COMPLETE).
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        SpyLogger.onTrimMemory(level)
        ImageLoader.onTrimMemory(level)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        SpyLogger.onLowMemory()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        SpyLogger.onWindowFocus(hasFocus)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        SpyLogger.noteOrientation(newConfig.orientation)
        SpyLogger.event("SYS", "config_change orientation=${newConfig.orientation} screen=${SpyLogger.currentScreen ?: "?"}")
        root.post { applyInsets() }
    }

    // ---- PlayerController.Listener ----

    override fun onTrackChanged() {
        applyLook()
        if (player.isOpen) player.bindTrack()
        for (s in screens) s.refreshNowPlaying()
        detail.refreshNowPlaying()
        applyInsets()
        updateMini()
        if (::mini.isInitialized) mini.invalidateSnapshot()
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
        if (controller.state.isPlaying) autoPausedByUnplug = false
        if (player.isOpen) player.updatePlayback()
        screenBg.setIdle(!controller.state.isPlaying && AppState.settings.amoledIdle, animate = true)
        updateMini()
        updateBpmPulse()
    }

    override fun onProgress() {
        if (player.isOpen) player.onProgress()
        updateMini()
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

    /** Clear, readable, dismissible card for a failed song with a real-wait countdown. */
    private fun showPlaybackError(message: String) {
        if (isFinishing || isDestroyed) return
        playbackDialogBase = message
        if (playbackDialog != null) {
            updatePlaybackDialog()
            return
        }
        val accentNow = currentAccent()
        val scrim = FrameLayout(this).apply {
            setBackgroundColor(0xBB000000.toInt())
            isClickable = true
            setOnClickListener { dismissPlaybackError() }
        }
        val card = GlassCard(this).apply {
            cornerDp = 26f
            accent = accentNow
            isClickable = true
            setOnClickListener { }
        }
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val p = (18f * dm).toInt()
            setPadding(p, p, p, p)
        }
        col.addView(Ui.label(this, "Playback problem", 20f, Color.WHITE))
        val msg = Ui.label(this, message, 14f, Color.WHITE, 0.86f).apply {
            maxLines = 7
            ellipsize = null
            setLineSpacing(2f * dm, 1f)
            setPadding(0, (8f * dm).toInt(), 0, (12f * dm).toInt())
        }
        playbackDialogMessage = msg
        col.addView(msg, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val retry = GlassButton(this).apply {
            configure("repeat", "Retry", 46f, true, accentNow, 18f)
            textSp = 14f
            contentDescription = "Retry playback"
            action = {
                if (controller.retryRemainingMs() <= 0L) {
                    dismissPlaybackError()
                    controller.retryPlayback()
                }
            }
        }
        playbackDialogRetry = retry
        row.addView(retry)
        val close = GlassButton(this).apply {
            configure(null, "Close", 42f, false, accentNow)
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
        updatePlaybackDialog()
    }

    /** Updates the wait countdown and unlocks Retry as soon as the real wait has passed. */
    private fun updatePlaybackDialog() {
        val msg = playbackDialogMessage ?: return
        playbackDialogTicker?.let { main.removeCallbacks(it) }
        val remainMs = controller.retryRemainingMs()
        val secs = ((remainMs + 999L) / 1000L).coerceAtLeast(0L)
        val waiting = secs > 0L
        msg.text = if (waiting) "${playbackDialogBase}\n\nReady in ${secs}s." else playbackDialogBase
        val retry = playbackDialogRetry
        if (retry != null) {
            retry.isEnabled = !waiting
            retry.alpha = if (waiting) 0.5f else 1f
            val label = if (waiting) "Wait ${secs}s" else "Retry"
            if (retry.text != label) {
                retry.configure("repeat", label, 46f, !waiting, currentAccent(), 18f)
                retry.textSp = 14f
                retry.contentDescription = if (waiting) "Retry available in $secs seconds" else "Retry playback"
            }
        }
        if (waiting && resumed && playbackDialog != null) {
            val tick = Runnable {
                if (resumed && playbackDialog != null) updatePlaybackDialog()
            }
            playbackDialogTicker = tick
            main.postDelayed(tick, 250L)
        }
    }

    private fun dismissPlaybackError() {
        playbackDialogTicker?.let { main.removeCallbacks(it) }
        playbackDialogTicker = null
        playbackDialog?.let { runCatching { root.removeView(it) } }
        playbackDialog = null
        playbackDialogMessage = null
        playbackDialogRetry = null
    }

    companion object {
        private const val REQUEST_LOCAL_MUSIC = 317
        /** Process-wide: "Resume where you left off" runs at most once per app start. */
        @Volatile private var resumeAttempted = false
    }
}
