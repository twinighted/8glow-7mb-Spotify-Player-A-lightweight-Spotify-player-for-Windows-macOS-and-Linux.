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
        // Spyware build: open the log file and write the device header before any other init.
        SpyLogger.init(this)
        runCatching {
            Runtime.getRuntime().addShutdownHook(Thread {
                SpyLogger.event("APP", "EXIT shutdownHook pid=${android.os.Process.myPid()}")
            })
        }
        store = Store(this)
        tokenStore = TokenStore(this)
        TokenBridge.init(tokenStore)
        Repo.app = this
        controller = PlayerController(this)
        installCrashHandler()

        val files = filesDir.absolutePath
        val cache = cacheDir.absolutePath
        val external = (getExternalFilesDir(null) ?: File(filesDir, "external")).absolutePath
        val device = "${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
        val init = Core.init(this, files, cache, external, device)
        nativeReady = init.optBoolean("ok", false) && Native.ensureLoaded()
        if (!nativeReady) SpyLogger.error("RUST", "native init failed error=${Native.loadError ?: init.optString("error", "unknown")}")
        else SpyLogger.event("RUST", "native ready core=${Core.version()}")
        AppState.loadFromCore()
        ImageLoader.init(this, cacheDir)
        DiscordConnection.init(this)
        DiscordConnection.onTokenChanged = { token -> DiscordGatewayPresence.onTokenUpdated(token) }
        // Discord Rich Presence is never loaded at app startup. The gateway client
        // starts only after the user turns on Share playing song.
        BeatHaptic.init(this)
        WrappedStats.init(this)

        if (nativeReady) {
            // Home prefetch starts only from the foreground splash in MainActivity,
            // never from widget, tile or alarm receiver starts in the background.
            AppState.signedIn = Repo.restoreSession()
        }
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
                // Write the full crash stack to the Spyware log synchronously before the app dies.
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
        const val VERSION_NAME = "0.2.9.1 Spyware"
        const val VERSION_CODE = 20901
    }
}
