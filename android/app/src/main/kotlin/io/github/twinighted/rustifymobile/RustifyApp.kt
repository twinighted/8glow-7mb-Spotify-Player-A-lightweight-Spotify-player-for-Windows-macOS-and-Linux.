package io.github.twinighted.rustifymobile

import android.app.Application
import android.os.Build
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.BeatHaptic
import io.github.twinighted.rustifymobile.core.Core
import io.github.twinighted.rustifymobile.core.DiscordConnection
import io.github.twinighted.rustifymobile.core.DiscordGatewayPresence
import io.github.twinighted.rustifymobile.core.ImageLoader
import io.github.twinighted.rustifymobile.core.Native
import io.github.twinighted.rustifymobile.core.PlayerController
import io.github.twinighted.rustifymobile.core.Repo
import io.github.twinighted.rustifymobile.core.SpyLogger
import io.github.twinighted.rustifymobile.core.Store
import io.github.twinighted.rustifymobile.core.TokenBridge
import io.github.twinighted.rustifymobile.core.TokenStore
import io.github.twinighted.rustifymobile.core.WrappedStats
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

class RustifyApp : Application() {
    lateinit var store: Store
        private set
    lateinit var tokenStore: TokenStore
        private set
    lateinit var controller: PlayerController
        private set

    private val freshStartLock = Any()
    private var freshStartAvailable = true
    private val handlingCrash = AtomicBoolean(false)

    @Volatile
    var nativeReady: Boolean = false
        private set

    /** Set by MainActivity: called on the main thread when Spotify rejects the session. */
    @Volatile
    var onSessionExpired: (() -> Unit)? = null

    override fun onCreate() {
        super.onCreate()
        SpyLogger.init(this)
        runCatching { Runtime.getRuntime().addShutdownHook(Thread { SpyLogger.markShutdown() }) }
        val segStart = android.os.SystemClock.elapsedRealtime()
        store = Store(this)
        val tStore = android.os.SystemClock.elapsedRealtime() - segStart
        val t0 = android.os.SystemClock.elapsedRealtime()
        tokenStore = TokenStore(this)
        TokenBridge.init(tokenStore)
        Repo.app = this
        controller = PlayerController(this)
        io.github.twinighted.rustifymobile.core.AudioFocusTracker.init(this, controller)
        installCrashHandler()
        val tCorePrep = android.os.SystemClock.elapsedRealtime() - t0
        SpyLogger.event("STARTUP", "segments storeMs=$tStore tokenStoreMs=$tCorePrep loadedClasses=${runCatching { android.os.Debug.getLoadedClassCount() }.getOrDefault(-1)} providers=see_unsupported")
        SpyLogger.event("STARTUP", "startMemory pssMb=${runCatching { val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager; (am.getProcessMemoryInfo(intArrayOf(android.os.Process.myPid())).firstOrNull()?.totalPss ?: 0) / 1024f }.getOrDefault(-1f)} javaMb=${runCatching { (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1048576f }.getOrDefault(-1f)} nativeMb=${runCatching { android.os.Debug.getNativeHeapAllocatedSize() / 1048576f }.getOrDefault(-1f)} freeMb=${runCatching { val mi = android.app.ActivityManager.MemoryInfo(); (getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager).getMemoryInfo(mi); mi.availMem / 1048576L }.getOrDefault(-1L)}")

        val files = filesDir.absolutePath
        val cache = cacheDir.absolutePath
        val external = (getExternalFilesDir(null) ?: File(filesDir, "external")).absolutePath
        val device = "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        val initAt = android.os.SystemClock.elapsedRealtime()
        val init = Core.init(this, files, cache, external, device)
        nativeReady = init.optBoolean("ok", false) && Native.ensureLoaded()
        SpyLogger.event("STARTUP", "coreInitMs=${android.os.SystemClock.elapsedRealtime() - initAt} ready=$nativeReady")
        if (!nativeReady) SpyLogger.error("RUST", "native init failed errorType=${(Native.loadError ?: init.optString("error", "unknown")).substringBefore(':').take(60)}")
        else SpyLogger.event("RUST", "native ready core=${Core.version()}")
        val settingsAt = android.os.SystemClock.elapsedRealtime()
        AppState.loadFromCore()
        AppState.bootstrapProfiles(this)
        SpyLogger.event("STARTUP", "settingsLoadMs=${android.os.SystemClock.elapsedRealtime() - settingsAt}")
        val imageAt = android.os.SystemClock.elapsedRealtime()
        ImageLoader.init(this, cacheDir)
        SpyLogger.event("STARTUP", "imageInitMs=${android.os.SystemClock.elapsedRealtime() - imageAt}")
        DiscordConnection.init(this)
        DiscordConnection.onTokenChanged = { token -> DiscordGatewayPresence.onTokenUpdated(token) }
        // Discord Rich Presence is never loaded at app startup. The gateway client
        // starts only after the user turns on Share playing song.
        BeatHaptic.init(this)
        WrappedStats.init(this)
        io.github.twinighted.rustifymobile.ui.RenderGate.init(this)

        if (nativeReady) {
            // Home prefetch starts only from the foreground splash in MainActivity,
            // never from widget, tile or alarm receiver starts in the background.
            val restoreAt = android.os.SystemClock.elapsedRealtime()
            AppState.signedIn = Repo.restoreSession()
            SpyLogger.event("STARTUP", "restoreSessionMs=${android.os.SystemClock.elapsedRealtime() - restoreAt} signedIn=${AppState.signedIn}")
        }
        SpyLogger.event("STARTUP", "onCreateDone totalMs=${android.os.SystemClock.elapsedRealtime() - segStart}")
    }

    /** True only for the first activity start of this process (fresh start, not a return from background). */
    fun consumeFreshStart(): Boolean {
        synchronized(freshStartLock) {
            if (!freshStartAvailable) return false
            freshStartAvailable = false
            return true
        }
    }

    private fun installCrashHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            if (handlingCrash.compareAndSet(false, true)) {
                runCatching { SpyLogger.crash(thread, throwable) }
                runCatching { writeCrashLog(thread, throwable) }
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    fun buildCrashText(thread: Thread, throwable: Throwable): String {
        val sw = java.io.StringWriter()
        throwable.printStackTrace(java.io.PrintWriter(sw))
        val stack = sw.toString().take(48 * 1024)
        return "Rustify Mobile $VERSION_NAME crash\nthread: ${thread.name}\ndevice: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n\n$stack"
    }

    fun writeCrashLog(thread: Thread, throwable: Throwable) {
        val text = buildCrashText(thread, throwable)
        val nativeOk = if (nativeReady) Core.writeCrash(text).optBoolean("ok", false) else false
        if (!nativeOk) {
            // Fallback when the Rust core is not available: write directly.
            runCatching {
                File(filesDir, "last-crash.txt").writeText(text)
            }
            runCatching {
                getExternalFilesDir(null)?.let { dir ->
                    if (!dir.exists()) dir.mkdirs()
                    File(dir, "last-crash.txt").writeText(text)
                }
            }
        }
    }

    /** Reads last-crash.txt without the Rust core (used when the core did not load). */
    fun fallbackCrashText(): String =
        runCatching { File(filesDir, "last-crash.txt").takeIf { it.exists() }?.readText().orEmpty() }.getOrDefault("")

    /** Deletes last-crash.txt from both locations without the Rust core. */
    fun clearCrashFiles() {
        runCatching { File(filesDir, "last-crash.txt").delete() }
        runCatching { getExternalFilesDir(null)?.let { File(it, "last-crash.txt").delete() } }
    }

    override fun onTerminate() {
        SpyLogger.event("APP", "EXIT onTerminate")
        super.onTerminate()
    }

    companion object {
        const val VERSION_NAME = "0.2.9.7 Spyware"
        const val VERSION_CODE = 20907
    }
}
