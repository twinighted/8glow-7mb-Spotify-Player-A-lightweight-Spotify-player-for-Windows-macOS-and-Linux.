package io.github.twinighted.rustifymobile.core

import android.app.ActivityManager
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
import android.hardware.display.DisplayManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.provider.Settings
import android.view.Choreographer
import android.view.Display
import android.view.WindowManager
import io.github.twinighted.rustifymobile.RustifyApp
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStreamWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

/**
 * Spyware logging edition (0.2.9.7 Spyware only).
 *
 * Every line has wall clock time to the millisecond and ms since app start.
 * Logs are plain .txt files in the app files dir: log-0001.txt, log-0002.txt, ...
 * One file holds up to 25 MB; a new file starts at 25 MB. Old files are never
 * deleted, trimmed or rotated away. There is no clear function.
 * Tokens, passwords, auth headers, cookies, client secrets and message text are
 * never logged. Network lines carry host, path, method, status, bytes and timing.
 */
object SpyLogger {
    const val MAX_FILE_BYTES = 25L * 1024L * 1024L
    const val ENABLED = true
    private const val SAMPLE_MS = 100L
    private const val VERSION = "0.2.9.7 Spyware"

    private val started = AtomicBoolean(false)
    private val lock = Any()
    @Volatile private var app: Application? = null
    @Volatile private var fileNo = 0
    @Volatile private var fileSize = 0L
    private var writer: BufferedWriter? = null
    private var out: FileOutputStream? = null
    private val rejected = AtomicInteger(0)
    @Volatile private var droppedLines = 0L

    private val writerThread = ThreadPoolExecutor(
        1, 1, 0L, TimeUnit.MILLISECONDS, ArrayBlockingQueue(4096)
    ) { r -> Thread(r, "SpyLog").apply { isDaemon = true } }

    private val scheduler = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "SpySample").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var samplerFuture: ScheduledFuture<*>? = null
    private val samplerLock = Any()
    private var framesRunning = false
    private var mainHeartbeatRunning = false
    private val wallFmt = ThreadLocal.withInitial { SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US) }
    private val unsupportedLogged = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    // Logger self-cost counters (writer thread only, read on main).
    @Volatile private var loggerBytes = 0L
    @Volatile private var loggerDiskNs = 0L
    @Volatile private var loggerCpuNs = 0L
    @Volatile private var loggerLines = 0L
    @Volatile private var lastCostAt = 0L
    @Volatile private var lastCostBytes = 0L
    @Volatile private var lastCostDiskNs = 0L
    @Volatile private var lastCostCpuNs = 0L
    @Volatile private var lastCostDropped = 0L
    @Volatile private var startupBatteryPct = -1
    @Volatile private var lastBatteryLogAt = 0L
    @Volatile private var lastBatteryPctLog = -1
    @Volatile private var lastHourAt = 0L
    @Volatile private var hourlyNetUp = 0L
    @Volatile private var hourlyNetDown = 0L
    @Volatile private var hourlyArtBytes = 0L
    @Volatile private var hourlyDownloadBytes = 0L
    @Volatile private var hourlyRequestCount = 0L

    private var lastAppJiffies = -1L
    private var lastTotalJiffies = -1L
    private var lastIdleJiffies = -1L
    private var lastPssKb = 0L
    private var lastPeakLogPss = 0L
    private var lastGcCount = 0L
    private var lastGcTime = 0L
    private var lastBlockGcCount = 0L
    private var lastBlockGcTime = 0L
    private var lastMainBeat = 0L
    private var lastSampleAt = 0L
    private var lastSampleLineAt = 0L
    private var lastCoreAt = 0L
    private var lastCoreJiffies = LongArray(0)
    private var lastCoreIdle = LongArray(0)
    private var lastCutleryAt = 0L
    private var lastThreadCpu = HashMap<String, Long>()
    private var lastThreadAt = 0L
    private var lastSysAt = 0L
    private var lastSysCpu = Float.NaN
    private var lastNetBytes = 0L
    private var lastNetAt = 0L
    private var lastHourNetAt = 0L
    private var lastHourBatteryAt = 0L
    private var lastHourBatteryPct = -1
    @Volatile private var lastHourNetUp = 0L
    @Volatile private var lastHourNetDown = 0L
    private var lastMinuteAt = 0L
    private var lastMinuteNetUp = 0L
    private var lastMinuteNetDown = 0L
    private var lastMinuteNetCount = 0L
    private var lastMinuteDiskBytes = 0L
    private var lastMinuteDiskAt = 0L

    // Frame window counters, updated by the Choreographer callback on the main thread.
    private val frameLock = Any()
    private var frameCount = 0
    private var framePeakMs = 0.0
    private var slowFrames = 0
    private var jankFrames = 0
    private var droppedFrames = 0
    private var lastFrameNanos = 0L
    private val frameTimes = ArrayList<Double>(64)
    private var screenFrameTimes = ArrayList<Double>(256)
    private var screenFrameName = ""
    private var lastFrameP50 = 0.0
    private var lastFrameP95 = 0.0
    private var lastFrameP99 = 0.0
    @Volatile private var refreshHz = 60f
    @Volatile private var refreshMs = 16.6667
    @Volatile private var lastDropLogKey = ""
    @Volatile private var shaderFirstUseDone = false

    // 0.2.9.7 feature timing: pulse, glow and glass blur. Main thread writes, sampler resets.
    private data class BucketAgg(var frames: Long = 0L, var totalMs: Double = 0.0, var maxMs: Double = 0.0)
    private val perfLock = Any()
    private var glowFrameCount = 0L
    private var glowTotalNs = 0L
    private var glowMaxNs = 0L
    private var glowOutlineTotal = 0L
    private var glassCardCount = 0L
    private var glassTotalNs = 0L
    private var glassMaxNs = 0L
    private var glassLastW = 0
    private var glassLastH = 0
    private var tabBlurCount = 0L
    private var tabBlurTotalNs = 0L
    private var tabBlurMaxNs = 0L
    @Volatile private var lastTabBlurAtMs = 0L
    private var lastVfxSummaryAt = 0L
    private var lastVfxWindowLogAt = 0L
    @Volatile private var lastGlowAtMs = 0L
    @Volatile private var lastGlassAtMs = 0L
    @Volatile private var lastPulseAtMs = 0L
    @Volatile private var lastGlassExpectedAtMs = 0L
    @Volatile private var frameToken = 0L
    private val featureSkipAt = HashMap<String, Long>()
    private val frameWindowBuckets = HashMap<String, BucketAgg>()
    private val frameCmpTotals = HashMap<String, BucketAgg>()
    private var glowFrameToken = -1L
    private var glowPendingNs = 0L
    private var glowPendingOutlines = 0

    // Device and system state.
    @Volatile private var batteryPct = -1
    @Volatile private var batteryTempC = Float.NaN
    @Volatile private var batteryCurrentMa = Float.NaN
    @Volatile private var batteryStatus = "unknown"
    @Volatile private var batteryPlugged = "none"
    @Volatile private var batterySaver = false
    @Volatile private var doze = false
    @Volatile private var thermalStatus = 0
    @Volatile private var screenOn = true
    @Volatile private var netState = "none"
    @Volatile private var netSignal = ""
    @Volatile private var musicVolume = -1
    @Volatile private var lastNetworkCallbackAt = 0L
    @Volatile private var lastOrientation = -1
    @Volatile private var lastConfig = ""
    @Volatile private var screenOnAt = 0L
    @Volatile private var screenOffAt = 0L
    @Volatile var inBackgroundSince = 0L
    private var gpuLoadPath: String? = null
    private var gpuMemPath: String? = null
    private var gpuFreqPath: String? = null
    private var gpuTempPath: String? = null
    private var procStatReadable = true
    private var procSmapsReadable = true
    private var procMeminfoReadable = true
    private var procCoreReadable = true
    private var procThreadReadable = true
    private var cpuFreqPaths: List<String> = emptyList()
    private var cpuMaxFreqPaths: List<String> = emptyList()
    private var bigCorePaths: List<String> = emptyList()
    private var cpuFreqReadable = false
    private var telephonyReadable = false
    private var telephonyManager: Any? = null
    @Volatile private var processStartAt = 0L
    @Volatile private var lastRefreshLogAt = 0L
    @Volatile private var lastConfigLogAt = 0L
    @Volatile private var lastThermalLogAt = 0L
    @Volatile private var redrawCount = 0L
    @Volatile private var redrawByEffect = HashMap<String, Long>()
    @Volatile private var activeAnimations = 0
    @Volatile private var loggerWrites = 0L
    @Volatile private var loggerMaxWriteNs = 0L

    // Ring buffer of the last 50 user actions, dumped in full on a crash or ANR.
    private val actionRing = ArrayDeque<String>()
    private val actionRingLock = Any()

    // Per-screen time, scroll jank and screen on/off time.
    private val scrollByScreen = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val scrollJankByScreen = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val screenOnMsByScreen = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val screenOffMsByScreen = java.util.concurrent.ConcurrentHashMap<String, Long>()
    @Volatile private var sessionScreenOnMs = 0L
    @Volatile private var sessionScreenOffMs = 0L
    @Volatile private var lastScreenStateAt = 0L
    @Volatile private var screenStateIsOn = true
    @Volatile private var lastScrollAt = 0L
    private val effectDrops = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val netMsByTransport = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val netCountByTransport = java.util.concurrent.ConcurrentHashMap<String, Long>()
    @Volatile private var activeProfile = "Default"
    @Volatile private var audioFocusKind = ""
    @Volatile private var audioFocusAt = 0L
    @Volatile private var routeChangeAt = 0L
    @Volatile private var routeChangeLabel = ""
    @Volatile private var lastSessionCheckpointAt = 0L
    @Volatile private var pendingActionTapAt = 0L
    @Volatile private var tempMinC = Float.NaN
    @Volatile private var tempMaxC = Float.NaN
    @Volatile private var chargingChanges = 0

    // Session / feature counters.
    private val sessionStartedAt = SystemClock.elapsedRealtime()
    @Volatile var playbackActive = false
        set(value) {
            field = value
            if (value) startSampler() else if (!appInForeground) stopSampler()
        }
    @Volatile private var fgFlag = true
    var appInForeground: Boolean
        get() = fgFlag
        set(value) {
            val was = fgFlag
            if (was == value) return
            val now = SystemClock.elapsedRealtime()
            if (lastScreenStateAt > 0L) flushScreenState(now)
            fgFlag = value
            lastScreenStateAt = now
            if (value) {
                startSampler()
                if (!was) startFrames()
            } else {
                synchronized(frameLock) {
                    frameCount = 0; framePeakMs = 0.0; slowFrames = 0; jankFrames = 0; droppedFrames = 0
                    frameTimes.clear()
                    frameWindowBuckets.clear()
                }
                synchronized(perfLock) {
                    glowFrameCount = 0L; glowTotalNs = 0L; glowMaxNs = 0L; glowOutlineTotal = 0L
                    glowPendingNs = 0L; glowPendingOutlines = 0; glowFrameToken = -1L
                    glassCardCount = 0L; glassTotalNs = 0L; glassMaxNs = 0L
                    tabBlurCount = 0L; tabBlurTotalNs = 0L; tabBlurMaxNs = 0L
                    lastVfxWindowLogAt = 0L
                }
                if (!playbackActive) stopSampler()
            }
        }
    @Volatile var currentScreen: String? = null
    @Volatile private var screenOpenedAt = 0L
    @Volatile private var tapsTotal = 0L
    @Volatile private var rageTapCount = 0L
    @Volatile private var lastTapAt = 0L
    @Volatile private var lastTapX = 0f
    @Volatile private var lastTapY = 0f
    @Volatile private var lastTapTarget = ""
    @Volatile private var lastScreenSwitchAt = 0L
    @Volatile private var lastBackAt = 0L
    @Volatile private var lastRustBucketAt = 0L
    private val rustBucketMs = HashMap<String, Long>()
    private val screenVisits = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val errorByScreen = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val endpointMs = HashMap<String, ArrayList<Long>>()
    private val count429 = java.util.concurrent.atomic.AtomicLong()

    fun startupMs(): Long = if (processStartAt == 0L) 0L else SystemClock.elapsedRealtime() - processStartAt

    fun init(application: Application) {
        if (!started.compareAndSet(false, true)) return
        processStartAt = SystemClock.elapsedRealtime()
        app = application
        lastHourAt = processStartAt
        synchronized(lock) { openNewestFile() }
        discoverDeviceFiles(application)
        registerBattery(application)
        registerNetwork(application)
        registerAudio(application)
        registerSystem(application)
        startSampler()
        startFrames()
        startMainHeartbeat()
        event("APP", "START version=$VERSION code=${RustifyApp.VERSION_CODE} pid=${Process.myPid()} uid=${Process.myUid()} fg=1 device=${Build.MANUFACTURER}_${Build.MODEL} android=${Build.VERSION.RELEASE} api=${Build.VERSION.SDK_INT} cores=${Runtime.getRuntime().availableProcessors()}")
        event("APP", "cold_or_warm processStartMs=${startupMs()} lastScreen=${currentScreen ?: "none"} queueRestore=unknown")
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        event("APP", "open day=$day wallMs=${System.currentTimeMillis()} sessionStartElapsedMs=$sessionStartedAt")
        event("PROFILE", "active=${activeProfile} namesOnly=1")
        lastScreenStateAt = SystemClock.elapsedRealtime()
        logPreviousExitReasons(application)
    }

    /** Logs what the OS reports for recent process exits, including background kills and ANRs. */
    private fun logPreviousExitReasons(application: Application) {
        if (Build.VERSION.SDK_INT < 30) return
        runCatching {
            val am = application.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager ?: return
            val prefs = application.getSharedPreferences("spy_exit_reports", Context.MODE_PRIVATE)
            val lastSeen = prefs.getLong("last_exit_timestamp", 0L)
            var newest = lastSeen
            val reasons = am.getHistoricalProcessExitReasons(application.packageName, 0, 5)
            for (info in reasons) {
                val proc = info.processName ?: ""
                if (!proc.startsWith(application.packageName)) continue
                if (info.timestamp <= lastSeen) continue
                if (info.timestamp > newest) newest = info.timestamp
                val background = info.importance >= 300 && info.reason != 10
                event("KILL", "os_report reason=${info.reason} background=$background status=${info.status} importance=${info.importance} timestamp=${info.timestamp} pssKb=${info.pss} rssKb=${info.rss} description=${(info.description ?: "").replace('\n', ' ').take(100)}")
            }
            if (newest > lastSeen) prefs.edit().putLong("last_exit_timestamp", newest).apply()
            if (reasons.isEmpty()) event("KILL", "os_report history=empty")
        }
    }

    /** Logs one data point as unsupported once at start (or when first known unsupported). */
    fun unsupported(name: String, reason: String) {
        if (!unsupportedLogged.add(name)) return
        event("UNSUPPORTED", "unsupported: $name reason=$reason")
    }

    // ---------------------------------------------------------------- writer

    private fun logsDir(): File {
        val dir = app?.filesDir ?: return File("/data/local/tmp")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun files(): List<File> = logsDir().listFiles { f ->
        f.isFile && f.name.matches(Regex("log-\\d+\\.txt"))
    }?.sortedBy { it.name } ?: emptyList()

    fun totalBytes(): Long = files().sumOf { it.length() }

    private fun appVersion(): String = runCatching { RustifyApp.VERSION_NAME }.getOrDefault(VERSION)

    private fun headerLine(): String {
        val a = app
        val abis = Build.SUPPORTED_ABIS.joinToString(",")
        val refresh = runCatching {
            val wm = a?.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            wm?.defaultDisplay?.refreshRate ?: 0f
        }.getOrDefault(0f)
        val dm = a?.resources?.displayMetrics
        return clockPrefix() + " # Rustify Mobile Spyware log v2 version=${appVersion()} code=${RustifyApp.VERSION_CODE} device=${Build.MANUFACTURER}_${Build.MODEL} " +
            "hardware=${Build.HARDWARE} android=${Build.VERSION.RELEASE} api=${Build.VERSION.SDK_INT} abi=$abis " +
            "display=${dm?.widthPixels ?: 0}x${dm?.heightPixels ?: 0}@${"%.0f".format(dm?.density ?: 0f)}dpi refresh=${"%.1f".format(refresh)} " +
            "cores=${Runtime.getRuntime().availableProcessors()} epoch=${System.currentTimeMillis()}"
    }

    private fun openNewestFile() {
        val dir = logsDir()
        val existing = files()
        var number = existing.lastOrNull()?.name?.removePrefix("log-")?.removeSuffix(".txt")?.toIntOrNull() ?: 0
        var target: File
        if (number == 0) {
            number = 1
            target = File(dir, nameFor(number))
            openFile(target, append = false)
            writeLocked(headerLine() + "\n")
        } else {
            target = File(dir, nameFor(number))
            if (target.length() >= MAX_FILE_BYTES) {
                number += 1
                target = File(dir, nameFor(number))
                openFile(target, append = false)
                writeLocked(headerLine() + "\n")
            } else {
                openFile(target, append = true)
            }
        }
        fileNo = number
    }

    private fun nameFor(n: Int): String = "log-" + n.toString().padStart(4, '0') + ".txt"

    private fun openFile(file: File, append: Boolean) {
        runCatching { writer?.flush(); out?.close() }
        val fos = FileOutputStream(file, append)
        out = fos
        writer = BufferedWriter(OutputStreamWriter(fos, Charsets.UTF_8))
        fileSize = if (append) file.length() else 0L
    }

    private fun rollLocked() {
        val next = fileNo + 1
        val prevSize = fileSize
        runCatching { writer?.flush(); out?.close() }
        val file = File(logsDir(), nameFor(next))
        openFile(file, append = false)
        fileNo = next
        writeLocked(headerLine() + "\n")
        writeLocked(line("E", "LOG", "ROLL new=${file.name} prevSize=$prevSize"))
    }

    /** Last-line defense: removes tokens, auth values, cookies, secrets, JWT and URL query strings. */
    private fun redact(text: String): String {
        var s = Regex("(?i)(bearer\\s+)[A-Za-z0-9._~+/=-]+").replace(text, "$1<redacted>")
        s = Regex("eyJ[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\.[A-Za-z0-9_-]+\\b").replace(s, "<redacted_jwt>")
        s = Regex("(?i)((?:access_token|refresh_token|id_token|token|password|passwd|secret|client_secret|authorization|cookie|set-cookie)\\s*[=:]\\s*)[^\\s,;\"']+").replace(s, "$1<redacted>")
        s = Regex("([?&])([^\\s=&]+)=([^&\\s]+)").replace(s, "$1$2=<redacted>")
        s = Regex("(?i)(https?://[^\\s?]+)\\?[^\\s]+").replace(s, "$1?<redacted>")
        return s
    }

    /** Must hold [lock]. Appends one or more complete lines and flushes right away. */
    private fun writeLocked(text: String) {
        if (writer == null) return
        val t0 = System.nanoTime()
        val cpu0 = android.os.Debug.threadCpuTimeNanos()
        val cleaned = redact(text)
        val data = cleaned.toByteArray(Charsets.UTF_8)
        if (fileSize > 0 && fileSize + data.size > MAX_FILE_BYTES) rollLocked()
        val w = writer ?: return
        runCatching {
            w.write(cleaned)
            w.flush()
        }
        val writeNs = (System.nanoTime() - t0).coerceAtLeast(0L)
        loggerDiskNs += writeNs
        if (writeNs > loggerMaxWriteNs) loggerMaxWriteNs = writeNs
        loggerCpuNs += (android.os.Debug.threadCpuTimeNanos() - cpu0).coerceAtLeast(0L)
        fileSize += data.size
        loggerBytes += data.size
        loggerLines++
        loggerWrites++
    }

    private fun clockPrefix(): String {
        val wall = wallFmt.get()!!.format(Date())
        val up = SystemClock.elapsedRealtime()
        val since = if (processStartAt == 0L) 0L else (up - processStartAt).coerceAtLeast(0L)
        return "$wall +${since}ms"
    }

    private fun line(level: String, cat: String, msg: String): String {
        val safe = msg.replace('\n', ' ').replace('\r', ' ')
        return "${clockPrefix()} $level $cat $safe\n"
    }

    /** Writes one complete line now (queued to the single writer thread, flushed immediately). */
    private fun write(level: String, cat: String, msg: String) {
        if (!started.get()) return
        val text = line(level, cat, msg)
        val task = Runnable { synchronized(lock) { writeLocked(text) } }
        try {
            writerThread.execute(task)
        } catch (_: Throwable) {
            rejected.incrementAndGet()
            droppedLines++
        }
    }

    fun event(cat: String, msg: String) = write("E", cat, msg)

    fun warn(cat: String, msg: String) = write("W", cat, msg)

    /** Error line with full detail; a throwable adds its full Kotlin stack trace (every line stamped). */
    fun error(cat: String, msg: String, t: Throwable? = null) {
        if (!started.get()) return
        val scr = currentScreen ?: "none"
        errorByScreen[scr] = (errorByScreen[scr] ?: 0L) + 1L
        val first = line("X", cat, msg)
        val text = if (t == null) first else {
            val prefix = clockPrefix() + " X $cat   "
            // Stack frames only. Throwable messages can carry response bodies, URLs or user data.
            val frames = t.stackTrace.take(80).joinToString("\n") { prefix + "at $it" }
            first.trimEnd() + " type=${t.javaClass.name}\n" + frames + "\n"
        }
        try {
            writerThread.execute { synchronized(lock) { writeLocked(text) } }
        } catch (_: Throwable) {
            rejected.incrementAndGet()
            droppedLines++
        }
    }

    /** Crash stack trace written synchronously before the app dies. */
    fun crash(thread: Thread, throwable: Throwable) {
        if (!started.get()) return
        val prefix = clockPrefix() + " CRASH CRASH   "
        // Frames only; no exception message text, which could hold personal data or secrets.
        val frames = throwable.stackTrace.take(120).joinToString("\n") { prefix + "at $it" }
        val text = line("CRASH", "CRASH", "thread=${thread.name} type=${throwable.javaClass.name}") +
            frames + "\n"
        synchronized(lock) {
            runCatching { writeLocked(text); writer?.flush(); out?.fd?.sync() }
            writeLocked(actionRingDump("crash"))
            runCatching { writer?.flush(); out?.fd?.sync() }
        }
    }

    private fun actionRingDump(reason: String): String {
        val copy = synchronized(actionRingLock) { actionRing.toList() }
        val sb = StringBuilder()
        sb.append(clockPrefix()).append(" RING reason=").append(reason).append(" count=").append(copy.size).append('\n')
        for (a in copy) sb.append(a).append('\n')
        return sb.toString()
    }

    private fun dumpActionRing(reason: String) {
        if (!started.get()) return
        val text = actionRingDump(reason)
        try {
            writerThread.execute { synchronized(lock) { writeLocked(text); runCatching { writer?.flush(); out?.fd?.sync() } } }
        } catch (_: Throwable) {
            rejected.incrementAndGet()
            droppedLines++
        }
    }

    /** Adds one user action to the in-memory 50-entry ring buffer. */
    fun noteAction(kind: String, detail: String = "") {
        val extra = if (detail.isBlank()) "" else " " + detail.replace('\n', ' ').replace('\r', ' ').take(220)
        val entry = clockPrefix() + " ACT kind=" + kind + " screen=" + (currentScreen ?: "?") + extra
        synchronized(actionRingLock) {
            actionRing.addLast(entry)
            while (actionRing.size > 50) actionRing.removeFirst()
        }
    }

    /** MARK bookmark: long press anywhere adds a timestamped MARK line to find that moment later. */
    fun mark(source: String, detail: String = "") {
        val extra = if (detail.isBlank()) "" else " $detail"
        event("MARK", "bookmark source=$source screen=${currentScreen ?: "?"} playing=${if (playbackActive) 1 else 0} fg=${if (appInForeground) 1 else 0}$extra")
    }

    fun slow(kind: String, name: String, ms: Long, detail: String = "") {
        val extra = if (detail.isBlank()) "" else " $detail"
        write("SLOW", kind, "name=$name ms=$ms$extra")
    }

    inline fun <T> timed(cat: String, name: String, thresholdMs: Long = 400L, detail: () -> String = { "" }, block: () -> T): T {
        val t0 = SystemClock.elapsedRealtime()
        return try {
            val result = block()
            val ms = SystemClock.elapsedRealtime() - t0
            if (ms >= thresholdMs) slow(cat, name, ms, detail())
            result
        } catch (t: Throwable) {
            error(cat, "FAIL name=$name ms=${SystemClock.elapsedRealtime() - t0} detail=${detail()}", t)
            throw t
        }
    }

    // ---------------------------------------------------------------- screen / UI helpers

    fun screenOpen(name: String): Long {
        event("SCREEN", "OPEN name=$name from=${currentScreen ?: "?"}")
        return SystemClock.elapsedRealtime()
    }

    fun screenClose(name: String, token: Long) {
        val ms = SystemClock.elapsedRealtime() - token
        event("SCREEN", "CLOSE name=$name loadMs=$ms")
        if (ms > 500L) slow("screen", name, ms, "state=load")
    }

    fun screenShown(name: String, loadMs: Long) {
        event("SCREEN", "SHOWN name=$name loadMs=$loadMs")
        if (loadMs > 500L) slow("screen", name, loadMs, "state=load")
    }

    fun setScreen(name: String) {
        val prev = currentScreen
        if (prev == name) return
        val now = SystemClock.elapsedRealtime()
        val onPrev = if (screenOpenedAt > 0L) now - screenOpenedAt else 0L
        if (prev != null) {
            screenVisits[prev] = (screenVisits[prev] ?: 0L) + 1L
            flushScreenState(now, prev)
            event("SCREEN", "LEFT name=$prev timeOnMs=$onPrev scrollDy=${scrollByScreen[prev] ?: 0L} scrollJank=${scrollJankByScreen[prev] ?: 0L}")
            flushScreenFrames(prev)
        }
        noteAction("screen", "name=$name from=${prev ?: "none"}")
        if (screenOpenedAt > 0L) {
            val transition = if (lastScreenSwitchAt > 0L) (now - lastScreenSwitchAt).coerceAtLeast(0L) else 0L
            event("SCREEN", "TRANSITION from=${prev ?: "none"} to=$name switchMs=$transition")
        }
        currentScreen = name
        screenOpenedAt = now
        lastScreenStateAt = now
        lastScreenSwitchAt = now
        screenFrameName = name
        synchronized(frameLock) { screenFrameTimes.clear() }
        event("SCREEN", "ENTER name=$name")
    }

    private fun flushScreenState(now: Long, endingScreen: String? = null) {
        val prevAt = lastScreenStateAt
        if (prevAt > 0L && now > prevAt) {
            val delta = now - prevAt
            val scr = endingScreen ?: currentScreen ?: "none"
            if (screenStateIsOn && appInForeground) {
                sessionScreenOnMs += delta
                screenOnMsByScreen[scr] = (screenOnMsByScreen[scr] ?: 0L) + delta
            } else {
                sessionScreenOffMs += delta
                screenOffMsByScreen[scr] = (screenOffMsByScreen[scr] ?: 0L) + delta
            }
        }
        lastScreenStateAt = now
        if (endingScreen != null) {
            event("SCREEN", "time name=$endingScreen onMs=${screenOnMsByScreen[endingScreen] ?: 0L} offMs=${screenOffMsByScreen[endingScreen] ?: 0L} screenOnTotalMs=$sessionScreenOnMs")
        }
    }

    private fun flushScreenFrames(name: String) {
        val arr: DoubleArray
        synchronized(frameLock) {
            if (screenFrameTimes.isEmpty()) return
            arr = screenFrameTimes.toDoubleArray()
            screenFrameTimes.clear()
        }
        arr.sort()
        val p50 = arr[(arr.size * 50 / 100).coerceAtMost(arr.size - 1)]
        val p95 = arr[(arr.size * 95 / 100).coerceAtMost(arr.size - 1)]
        val p99 = arr[(arr.size * 99 / 100).coerceAtMost(arr.size - 1)]
        event("FRAME", "screen_leave name=$name frames=${arr.size} p50=${fmt2(p50.toFloat())} p95=${fmt2(p95.toFloat())} p99=${fmt2(p99.toFloat())}")
    }

    fun noteTap(target: String, area: String, durMs: Long, up: Long, dx: Float = 0f, dy: Float = 0f) {
        val now = SystemClock.elapsedRealtime()
        val delta = now - lastTapAt
        val sameTarget = lastTapTarget == target
        tapsTotal++
        if (sameTarget && delta < 80L) {
            rageTapCount++
            event("UI", "rage_tap count=$rageTapCount deltaMs=$delta screen=${currentScreen ?: "?"} target=$target")
        } else if (sameTarget && delta < 320L) {
            event("UI", "double_tap deltaMs=$delta screen=${currentScreen ?: "?"} target=$target")
        }
        lastTapAt = now
        lastTapTarget = target
        noteAction("tap", "target=$target area=$area durMs=$durMs")
        event("UI", "tap screen=${currentScreen ?: "?"} target=$target area=$area durMs=$durMs up=$up dx=${dx.toInt()} dy=${dy.toInt()}")
    }

    fun noteLongPress(target: String, durMs: Long, source: String = "gesture") {
        mark(source, "target=$target durMs=$durMs")
    }

    fun noteMissedTap(x: Float, y: Float, target: String) {
        event("UI", "missed_tap screen=${currentScreen ?: "?"} x=${x.toInt()} y=${y.toInt()} nearest=$target")
    }

    fun noteBack() {
        val now = SystemClock.elapsedRealtime()
        lastBackAt = now
        event("UI", "back_gesture screen=${currentScreen ?: "?"}")
    }

    fun noteScroll(screen: String, dy: Int, depthPct: Int) {
        lastScrollAt = SystemClock.elapsedRealtime()
        scrollByScreen[screen] = (scrollByScreen[screen] ?: 0L) + kotlin.math.abs(dy.toLong())
        event("UI", "scroll screen=$screen dy=$dy depthPct=$depthPct")
    }

    fun noteTab(from: String, to: String, animate: Boolean) {
        event("UI", "tab_select from=$from to=$to animate=$animate")
    }

    fun noteRedraw(effect: String = "pulse") {
        redrawCount++
        synchronized(redrawByEffect) {
            redrawByEffect[effect] = (redrawByEffect[effect] ?: 0L) + 1L
        }
    }

    fun noteActiveAnimations(count: Int, which: String = "") {
        activeAnimations = count
        if (count > 0) event("UI", "animations_active count=$count which=${which.take(160)}")
    }

    fun noteFeature(name: String, detail: String = "") {
        val extra = if (detail.isBlank()) "" else " $detail"
        event("FEATURE", "use=$name$extra")
    }

    fun noteKeyboard(open: Boolean, screen: String) {
        event("UI", "keyboard=${if (open) "open" else "close"} screen=$screen")
    }

    fun noteInset(top: Int, bottom: Int, ime: Int) {
        event("UI", "insets top=$top bottom=$bottom ime=$ime")
    }

    fun noteOrientation(orientation: Int) {
        if (orientation != lastOrientation) {
            lastOrientation = orientation
            val name = when (orientation) {
                android.content.res.Configuration.ORIENTATION_LANDSCAPE -> "landscape"
                android.content.res.Configuration.ORIENTATION_PORTRAIT -> "portrait"
                else -> "other"
            }
            event("SYS", "orientation=$name screen=${currentScreen ?: "?"}")
            noteFeature("orientation_change")
        }
    }

    // ---------------------------------------------------------------- feature / network / audio / pulse events

    /** Reported network call: host, path without query, method, status, bytes, timing, retries and reuse only. */
    fun network(host: String, path: String, method: String, status: Int, up: Long, down: Long, totalMs: Long,
                connectMs: Long = -1L, secureMs: Long = -1L, firstByteMs: Long = -1L, retries: Int = 0,
                reused: Boolean = false, kind: String = "http", error: String = "") {
        val cleanPath = path.substringBefore('?').substringBefore('#').take(140)
        val cleanHost = host.lowercase(Locale.US).take(100)
        val err = if (error.isBlank()) "" else " error=${error.replace('\n', ' ').take(120)}"
        if (status == 429) {
            count429.incrementAndGet()
            event("NET", "http_429 host=$cleanHost path=$cleanPath method=$method count=${count429.get()} retries=$retries")
        }
        synchronized(endpointMs) {
            if (endpointMs.size >= 256 && !endpointMs.containsKey(cleanPath)) endpointMs.clear()
            val list = endpointMs.getOrPut(cleanPath) { ArrayList() }
            if (list.size < 240) list.add(totalMs)
        }
        if (status == 0 && error.isNotBlank()) event("NET", "offline_failure host=$cleanHost path=$cleanPath method=$method")
        val transport = netState
        netMsByTransport[transport] = (netMsByTransport[transport] ?: 0L) + totalMs
        netCountByTransport[transport] = (netCountByTransport[transport] ?: 0L) + 1L
        event("NET", "kind=$kind method=$method host=$cleanHost path=$cleanPath status=$status up=$up down=$down totalMs=$totalMs connectMs=$connectMs secureMs=$secureMs firstByteMs=$firstByteMs retries=$retries reused=$reused transport=$transport loadTransportMs=$totalMs$err")
        if (totalMs >= 1500L) slow("net", kind, totalMs, "host=$cleanHost path=$cleanPath status=$status")
        hourlyNetUp += up
        hourlyNetDown += down
        hourlyRequestCount++
        if (kind == "art") hourlyArtBytes += down
        if (kind == "download") hourlyDownloadBytes += down
        if (kind == "lyrics") event("NET", "lyrics_request path=$cleanPath status=$status ms=$totalMs down=$down")
        if (kind == "image") event("NET", "image_host_response host=$cleanHost path=$cleanPath status=$status ms=$totalMs down=$down")
        if (kind == "token") event("AUTH", "token_refresh ms=$totalMs status=$status")
        if (kind == "download" && status == 0) event("DOWNLOAD", "stall host=$cleanHost path=$cleanPath totalMs=$totalMs")
    }

    fun noteDownload(eventName: String, queue: Int = -1, parallel: Int = -1, bytes: Long = -1L, ms: Long = -1L, detail: String = "") {
        val sb = StringBuilder("event=$eventName")
        if (queue >= 0) sb.append(" queue=$queue")
        if (parallel >= 0) sb.append(" parallel=$parallel")
        if (bytes >= 0L) sb.append(" bytes=$bytes")
        if (ms >= 0L) sb.append(" ms=$ms")
        if (detail.isNotBlank()) sb.append(" ").append(detail)
        event("DOWNLOAD", sb.toString())
    }

    /** Adds one Rust core call duration to the split buckets (decode, beatMapScan, pulseMath, ffi, api, player). */
    fun noteRustCall(method: String, ms: Long, ok: Boolean = true) {
        val bucket = when {
            method.contains("player") && (method.contains("Timing") || method.contains("Scan")) -> "beatMapScan"
            method.contains("player") -> "decodePlayer"
            method.contains("api") -> "api"
            else -> "ffi"
        }
        synchronized(rustBucketMs) { rustBucketMs[bucket] = (rustBucketMs[bucket] ?: 0L) + ms }
        val now = SystemClock.elapsedRealtime()
        if (ms >= 50L || !ok) event("RUST", "call=$method bucket=$bucket ms=$ms ok=$ok")
        if (now - lastRustBucketAt >= 1000L) {
            val window = if (lastCutleryAt == 0L) now - lastRustBucketAt else now - lastCutleryAt
            lastCutleryAt = now
            lastRustBucketAt = now
            val copy = synchronized(rustBucketMs) { HashMap(rustBucketMs).also { rustBucketMs.clear() } }
            if (copy.isNotEmpty()) {
                val s = copy.entries.joinToString(" ") { "${it.key}Ms=${it.value}" }
                event("RUST", "core_split windowMs=$window $s pulseMathMs=${pulseMathMs()}")
            }
        }
    }

    fun notePulseMath(ms: Long) {
        synchronized(rustBucketMs) { rustBucketMs["pulseMath"] = (rustBucketMs["pulseMath"] ?: 0L) + ms }
    }

    private fun pulseMathMs(): Long = synchronized(rustBucketMs) { rustBucketMs["pulseMath"] ?: 0L }

    fun pulseBeat(real: Boolean, filler: Boolean, expectedMs: Long, actualMs: Long, kind: String) {
        // expectedMs is the beat position in song time; actualMs is the audio position at the tick.
        event("PULSE", "beat kind=$kind real=$real filler=$filler expectedBeatPosMs=$expectedMs audioPosMs=$actualMs offsetMs=${actualMs - expectedMs}")
    }

    fun hapticCall(requestedAmp: Int, requestedMs: Long, allowedAmp: Int, allowedMs: Long, success: Boolean, error: String = "") {
        event("HAPTIC", "call requestedAmp=$requestedAmp requestedMs=$requestedMs allowedAmp=$allowedAmp allowedMs=$allowedMs success=$success${if (error.isBlank()) "" else " error=${error.take(100)}"}")
        if (!success) event("HAPTIC", "failure error=${error.take(100)}")
    }

    fun hapticSkipped(reason: String) {
        if (reason == "unsupported" || reason == "screen_off" || reason == "strength_zero") event("HAPTIC", "skipped reason=$reason")
    }

    fun noteLyrics(eventName: String, detail: String = "") {
        val extra = if (detail.isBlank()) "" else " $detail"
        event("LYRICS", "$eventName$extra")
    }

    fun noteCache(kind: String, hit: Boolean, detail: String = "") {
        event("CACHE", "kind=$kind hit=$hit${if (detail.isBlank()) "" else " $detail"}")
    }

    /** Cover art load failure with the requesting song hash (when known), art hash and the reason. */
    fun artFailure(url: String, reason: String, targetPx: Int = 0, trackHash: Int = 0) {
        val clean = url.substringBefore('?').substringBefore('#').take(140)
        val artHash = Integer.toHexString(clean.hashCode())
        val songPart = if (trackHash != 0) Integer.toHexString(trackHash) else "unknown"
        event("ART", "load_failed songHash=$songPart songKnown=${trackHash != 0} artHash=$artHash path=$clean targetPx=$targetPx reason=${reason.take(80)}")
    }

    /** Active settings profile, logged on startup and on every change. */
    fun noteProfile(name: String) {
        val safe = name.trim().take(32).ifEmpty { "Default" }
        if (safe == activeProfile) return
        val prev = activeProfile
        activeProfile = safe
        noteAction("profile", "name=$safe from=$prev")
        event("PROFILE", "changed from=$prev to=$safe namesOnly=1")
    }

    /** Audio focus change with reason; reaction delay is filled in when playback follows. */
    fun noteAudioFocus(event: String, reason: String) {
        if (event == "gained" || event == "lost" || event == "ducked") {
            audioFocusKind = event
            audioFocusAt = SystemClock.elapsedRealtime()
        }
        event("AUDIO", "focus=$event reason=$reason screen=${currentScreen ?: "?"} playing=${if (playbackActive) 1 else 0}")
    }

    /** Focus abandoned by the app itself; does not arm a reaction delay. */
    fun noteAudioFocusReleased() {
        audioFocusKind = ""
        audioFocusAt = 0L
        event("AUDIO", "focus=lost reason=abandoned_by_app playing=${if (playbackActive) 1 else 0}")
    }

    fun noteAudioFocusReacted(playing: Boolean, volume: Float) {
        val at = audioFocusAt
        if (at <= 0L) return
        val delay = SystemClock.elapsedRealtime() - at
        event("AUDIO", "focus_reacted event=$audioFocusKind playing=$playing volume=${String.format(Locale.US, "%.2f", volume)} delayMs=$delay")
        audioFocusAt = 0L
    }

    /** Queue edit action; completion delay is logged against the next queue change. */
    fun noteQueueEdit(action: String, detail: String = "") {
        val extra = if (detail.isBlank()) "" else " " + detail
        noteAction("queue", "action=$action$extra")
        if (lastTapAt > 0L) pendingActionTapAt = lastTapAt
        val since = sinceLastTapMs()
        event("PLAY", "queue_edit action=$action tapElapsedMs=$since tapToActionMs=$since$extra")
    }

    fun captureActionTap() {
        if (lastTapAt > 0L) pendingActionTapAt = lastTapAt
    }

    /** Milliseconds since the last tap, or -1 when no tap was recorded. */
    fun sinceLastTapMs(): Long {
        val t = lastTapAt
        return if (t > 0L) SystemClock.elapsedRealtime() - t else -1L
    }

    /** Delay from the tap that caused the pending transport action to its first sound. */
    fun consumeActionTapToSoundMs(): Long {
        val t = if (pendingActionTapAt > 0L) pendingActionTapAt else lastTapAt
        pendingActionTapAt = 0L
        return if (t > 0L) SystemClock.elapsedRealtime() - t else -1L
    }

    /** Audio output route change start; the move delay is logged when sound resumes. */
    fun noteRouteChange(label: String) {
        routeChangeAt = SystemClock.elapsedRealtime()
        routeChangeLabel = label
        event("AUDIO", "route_change to=$label playing=${if (playbackActive) 1 else 0}")
    }

    fun clearRouteChange() {
        routeChangeAt = 0L
        routeChangeLabel = ""
    }

    fun noteRouteMoved(label: String) {
        val at = routeChangeAt
        if (at <= 0L) return
        val delay = SystemClock.elapsedRealtime() - at
        event("AUDIO", "route_sound_moved from=${routeChangeLabel.ifEmpty { "unknown" }} to=$label delayMs=$delay")
        routeChangeAt = 0L
    }

    /** Token refresh timing. The token value is never passed here. */
    fun tokenRefreshResult(startedWallMs: Long, durationMs: Long, ok: Boolean) {
        val line = "refresh startedWallMs=$startedWallMs durationMs=$durationMs ok=$ok reason=auth_refresh"
        if (ok) event("TOKEN", line) else warn("TOKEN", line)
    }

    /** Called when playback state changes; fills the audio focus reaction delay. */
    fun onPlaybackStateChanged(playing: Boolean, volume: Float) {
        if (audioFocusAt > 0L) {
            if (audioFocusKind == "ducked" && volume < 0.99f) noteAudioFocusReacted(playing, volume)
            else if (audioFocusKind == "lost" && !playing) noteAudioFocusReacted(playing, volume)
            else if (audioFocusKind == "gained" && playing) noteAudioFocusReacted(playing, volume)
        }
    }

    // ---------------------------------------------------------------- system state helpers

    private fun discoverDeviceFiles(a: Application) {
        val load = listOf(
            "/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage",
            "/sys/class/kgsl/kgsl-3d0/gpu_utilization",
            "/sys/kernel/gpu/gpu_utilization",
            "/sys/class/misc/mali0/device/utilization",
            "/sys/devices/platform/mali.0/utilization",
            "/sys/module/mali/parameters/mali_gpu_utilization"
        )
        gpuLoadPath = load.firstOrNull { File(it).canRead() }
        val mem = listOf(
            "/sys/class/kgsl/kgsl-3d0/gpu_memory",
            "/sys/class/kgsl/kgsl-3d0/mem_usage",
            "/sys/kernel/gpu/gpu_mem",
            "/sys/kernel/gpu/gpu_memory"
        )
        gpuMemPath = mem.firstOrNull { File(it).canRead() }
        val freq = listOf(
            "/sys/class/kgsl/kgsl-3d0/gpuclk",
            "/sys/class/kgsl/kgsl-3d0/devfreq/cur_freq",
            "/sys/kernel/gpu/gpu_clock"
        )
        gpuFreqPath = freq.firstOrNull { File(it).canRead() }
        gpuTempPath = findGpuTempPath()
        procStatReadable = runCatching { File("/proc/stat").readLines().firstOrNull()?.startsWith("cpu ") == true }.getOrDefault(false)
        procSmapsReadable = runCatching { File("/proc/self/smaps_rollup").canRead() }.getOrDefault(false)
        procMeminfoReadable = runCatching { File("/proc/meminfo").canRead() }.getOrDefault(false)
        procCoreReadable = runCatching { File("/proc/stat").useLines { it.any { l -> l.startsWith("cpu0 ") } } }.getOrDefault(false)
        procThreadReadable = runCatching { File("/proc/self/task").listFiles()?.isNotEmpty() == true }.getOrDefault(false)
        cpuFreqPaths = (0 until Runtime.getRuntime().availableProcessors()).map { i ->
            "/sys/devices/system/cpu/cpu$i/cpufreq/scaling_cur_freq"
        }.filter { File(it).canRead() }
        cpuMaxFreqPaths = (0 until Runtime.getRuntime().availableProcessors()).map { i ->
            "/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq"
        }.filter { File(it).canRead() }
        cpuFreqReadable = cpuFreqPaths.isNotEmpty()
        bigCorePaths = cpuMaxFreqPaths
        audioManagerRef.set(a.getSystemService(Context.AUDIO_SERVICE) as? AudioManager)
        runCatching { musicVolume = (audioManagerRef.get())?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: -1 }
        updateDisplayRate(a)
        screenOn = runCatching { (a.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true }.getOrDefault(true)
        inBackgroundSince = if (screenOn) 0L else SystemClock.elapsedRealtime()
        screenOffAt = if (screenOn) 0L else SystemClock.elapsedRealtime()
        screenOnAt = if (screenOn) SystemClock.elapsedRealtime() else 0L
        val tm = a.getSystemService(Context.TELEPHONY_SERVICE)
        telephonyManager = tm
        telephonyReadable = runCatching {
            val m = tm?.javaClass?.getMethod("getDataNetworkType")
            m?.invoke(tm)
            true
        }.getOrDefault(false)
        checkUnsupported()
        val sb = StringBuilder("gpuLoad=${gpuLoadPath ?: "NA"} gpuMem=${gpuMemPath ?: "NA"} gpuTemp=${gpuTempPath ?: "NA"} gpuFreq=${gpuFreqPath ?: "NA"} procStat=$procStatReadable cores=$procCoreReadable coreFreq=$cpuFreqReadable threads=$procThreadReadable smaps=$procSmapsReadable telephony=$telephonyReadable")
        event("DEV", sb.toString())
        val bm = a.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        if (bm != null) {
            runCatching {
                val cur = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
                if (cur != Int.MIN_VALUE && cur != 0) batteryCurrentMa = cur / 1000f
            }
            runCatching { batteryPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }
        }
        startupBatteryPct = batteryPct
        event("BATTERY", "start pct=$batteryPct currentMa=${fmt1(batteryCurrentMa)} tempC=${fmt1(batteryTempC)} status=$batteryStatus plugged=$batteryPlugged")
        if (!shaderFirstUseDone) {
            shaderFirstUseDone = true
            unsupported("shader_compile_time", "no stable public Android API for shader compile timing")
        }
    }

    private fun checkUnsupported() {
        if (gpuLoadPath == null) unsupported("gpu_load", "GPU sysfs path is not readable without root on this phone")
        if (gpuMemPath == null) unsupported("gpu_memory", "GPU memory sysfs path is not readable without root on this phone")
        if (gpuFreqPath == null) unsupported("gpu_clock", "GPU clock sysfs path is not readable without root on this phone")
        if (gpuTempPath == null) unsupported("gpu_temperature", "GPU thermal sysfs path is not readable without root on this phone")
        if (!cpuFreqReadable) unsupported("cpu_frequency_throttling", "CPU cpufreq sysfs paths are not readable without root on this phone")
        if (!procCoreReadable) unsupported("cpu_per_core", "/proc/stat per-core lines are not readable on this phone")
        if (!procThreadReadable) unsupported("cpu_per_thread", "/proc/self/task is not readable on this phone")
        if (!telephonyReadable) unsupported("signal_type_changes", "Telephony network type needs READ_PHONE_STATE or is not readable")
        // Always unavailable without root or privileged hidden APIs.
        unsupported("discord_process_cpu_ram", "Android does not allow reading another app process stats without root")
        unsupported("cpu_time_by_process_system", "Android hides system and other process CPU time without root")
        unsupported("wakelocks_by_name", "BatteryStats wakelock list is a hidden API without root")
        unsupported("wakeups_alarms_jobs", "Alarm and job wakeup counts are hidden APIs without root")
        unsupported("radio_active_time", "Radio active time is a hidden API without root")
        unsupported("signal_strength", "Cell signal strength needs READ_PHONE_STATE and is not read here")
        unsupported("bluetooth_codec_and_latency", "Bluetooth codec and latency need privileged Bluetooth APIs")
        unsupported("audio_output_buffer_underruns_resampler", "Playback engine buffer, underrun and resampler counters are not exposed to the app")
        unsupported("app_exit_reason_exact", "Android does not report the exact system kill or swipe reason to the app")
        unsupported("battery_logging_on_vs_off", "Logging cannot be turned off inside the logging edition; battery on is logged hourly")
        unsupported("battery_cost_per_effect_on_off", "Frame time on and off is logged in FRAME cmp buckets; per-effect battery drain in mAh cannot be isolated from total phone drain")
        unsupported("exact_overdraw", "Exact GPU overdraw is not available through public Android APIs")
        unsupported("content_providers_loaded_at_start", "Content provider load list is not exposed to the app")
        unsupported("discord_socket_wakeups_when_idle", "Discord gateway socket wakeup count is not exposed to the app")
        unsupported("gpu_blur_layer_count", "GPU blurred layer count is not exposed to the app")
        unsupported("cpu_time_lock_wait_rust_core", "Rust core lock wait counters are not instrumented in this build")
        unsupported("tempo_confidence_score", "saved timing map stores tempo and beats but no confidence score field")
        unsupported("text_layout_time", "Android view API does not expose text layout time")
        unsupported("lyrics_scroll_frame_time", "lyrics scrolling is included in the frame sampler and not split out")
        unsupported("window_resize_time", "no separate window resize timing hook in this build")
        unsupported("layout_depth_per_screen", "view tree depth is not walked on every screen open in this build")
        unsupported("per_effect_isolated_frame_cost", "general frame drops are split equally across active effects; direct draw cost is logged for pulse tick, glow frame and glass card blur, and frame time is bucketed by pulse style, glow on/off and glass on/off")
        unsupported("dns_lookup_time", "HttpURLConnection does not expose DNS lookup time")
        unsupported("http_connection_reuse_exact", "HttpURLConnection does not expose connection reuse")
        unsupported("startup_disk_read_bytes_ms", "startup reads are covered by startup segments, not split per file read")
        unsupported("exit_tap_to_closed_ms", "process exit time after finish is not observable to the app")
        unsupported("playback_error_codec_file_info", "player error text is hashed for privacy, so codec and file details are not logged")
        unsupported("first_content_load_per_screen", "screen switch time is logged, but first content render is not split per screen")
        unsupported("restore_last_screen_queue_ms", "last screen restore time is included in startup, queue restore time is not split")
        unsupported("network_timing_split_connect_secure_first_byte", "Rust core returns only total request time, not connect, TLS and first byte split")
        unsupported("home_load_and_cache_vs_network", "Home fetch is logged as screen and network time, cache vs network is not split")
        unsupported("search_latency", "Search requests are logged in network lines, search screen latency is not timed separately")
        unsupported("typing_speed", "text input is never read to protect personal content, so typing speed is not logged")
        unsupported("pull_to_refresh", "screens do not use a pull-to-refresh gesture, so it is not logged")
        unsupported("keyboard_open_layout_shift", "keyboard open and close and inset values are logged, layout shift pixels are not measured")
        unsupported("layout_measure_draw_per_screen", "screen switch time is logged, measure and draw are not split per screen")
        unsupported("animation_state_on_screen_off", "screen on and off and active effects are logged, animation state snapshots are not taken")
        unsupported("pause_and_seek_output_delay", "player snapshot timing is logged, output delay after pause and seek is not isolated")
        unsupported("per_song_timeline_complete", "first sound and lyrics timing are logged, a single completed per-song timeline line is not written")
        unsupported("anr_last_lines", "Android does not give the app its own ANR trace; the app writes its own 50-action ring on a long main-thread stall")
        unsupported("network_bytes_per_song_played", "network bytes are logged per request and per minute, not attributed to one song")
        unsupported("background_switches_per_hour", "foreground and background switches are logged per event, not as an hourly split")
    }

    private fun findGpuTempPath(): String? {
        val direct = listOf(
            "/sys/class/kgsl/kgsl-3d0/temp",
            "/sys/class/kgsl/kgsl-3d0/thermal/temp",
            "/sys/kernel/gpu/gpu_temp"
        )
        direct.firstOrNull { File(it).canRead() }?.let { return it }
        return runCatching {
            val zones = File("/sys/class/thermal").listFiles { f -> f.name.startsWith("thermal_zone") } ?: return null
            for (z in zones) {
                val type = runCatching { File(z, "type").readText().trim().lowercase() }.getOrDefault("")
                if (type.contains("gpu") || type.contains("kgsl") || type.contains("adreno") || type.contains("mali")) {
                    val temp = File(z, "temp")
                    if (temp.canRead()) return temp.absolutePath
                }
            }
            null
        }.getOrNull()
    }

    private fun updateDisplayRate(a: Application) {
        val wm = a.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
        val hz = runCatching { wm?.defaultDisplay?.refreshRate ?: 0f }.getOrDefault(0f)
        if (hz > 1f) {
            refreshHz = hz
            refreshMs = 1000.0 / hz
        }
        val dm = a.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
        runCatching<Unit> {
            dm?.registerDisplayListener(object : DisplayManager.DisplayListener {
                override fun onDisplayAdded(displayId: Int) {}
                override fun onDisplayRemoved(displayId: Int) {}
                override fun onDisplayChanged(displayId: Int) {
                    val d = dm.getDisplay(displayId) ?: return
                    val rate = runCatching { d.mode?.refreshRate ?: d.refreshRate }.getOrDefault(0f)
                    if (rate > 1f && kotlin.math.abs(rate - refreshHz) > 0.5f) {
                        event("SYS", "refresh_rate old=${fmt1(refreshHz)} new=${fmt1(rate)} mode=${d.mode?.modeId ?: -1}")
                        noteRefresh(rate)
                    }
                }
            }, main)
        }
    }

    private fun noteRefresh(rate: Float) {
        refreshHz = rate
        refreshMs = 1000.0 / rate
        lastRefreshLogAt = SystemClock.elapsedRealtime()
    }

    private fun registerBattery(a: Application) {
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                runCatching {
                    val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
                    val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
                    if (level >= 0 && scale > 0) batteryPct = (level * 100 / scale).coerceIn(0, 100)
                    val temp = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
                    if (temp != Int.MIN_VALUE) batteryTempC = temp / 10f
                    val newStatus = when (intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)) {
                        BatteryManager.BATTERY_STATUS_CHARGING -> "charging"
                        BatteryManager.BATTERY_STATUS_DISCHARGING -> "discharging"
                        BatteryManager.BATTERY_STATUS_FULL -> "full"
                        BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "notcharging"
                        else -> "unknown"
                    }
                    val newPlug = when (intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)) {
                        0 -> "none"
                        BatteryManager.BATTERY_PLUGGED_AC -> "ac"
                        BatteryManager.BATTERY_PLUGGED_USB -> "usb"
                        BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
                        else -> "other"
                    }
                    if (batteryTempC.isFinite()) {
                        if (!tempMinC.isFinite() || batteryTempC < tempMinC) tempMinC = batteryTempC
                        if (!tempMaxC.isFinite() || batteryTempC > tempMaxC) tempMaxC = batteryTempC
                    }
                    if (newStatus != batteryStatus || newPlug != batteryPlugged) {
                        chargingChanges++
                        event("BATTERY", "charging old=$batteryStatus/$batteryPlugged new=$newStatus/$newPlug pct=$batteryPct tempC=${fmt1(batteryTempC)}")
                    }
                    batteryStatus = newStatus
                    batteryPlugged = newPlug
                }
            }
        }
        runCatching {
            val sticky = a.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            if (sticky != null) receiver.onReceive(a, sticky)
            a.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        }
    }

    private fun registerNetwork(a: Application) {
        runCatching {
            val cm = a.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            netState = if (cm.activeNetwork == null) "offline" else transport(cm.getNetworkCapabilities(cm.activeNetwork))
            val req = android.net.NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
            cm.registerNetworkCallback(req, object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    runCatching {
                        val caps = cm.getNetworkCapabilities(network)
                        val s = transport(caps)
                        if (s != netState) {
                            netState = s
                            lastNetworkCallbackAt = SystemClock.elapsedRealtime()
                            event("NET", "route available=$s validated=${caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) ?: false}")
                        }
                    }
                }
                override fun onLost(network: Network) {
                    runCatching {
                        val active = cm.activeNetwork
                        val s = if (active == null) "offline" else transport(cm.getNetworkCapabilities(active))
                        if (s != netState) {
                            netState = s
                            event("NET", "route lost=$s")
                        }
                    }
                }
                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    runCatching {
                        val s = transport(caps)
                        if (s != netState) {
                            netState = s
                            event("NET", "route changed=$s")
                        }
                    }
                }
            })
        }
    }

    /** Current network transport label (wifi, cell, eth, vpn, bt, other, offline). */
    fun currentTransport(): String = netState

    private fun transport(caps: NetworkCapabilities?): String = when {
        caps == null -> "offline"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "wifi"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "cell"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "eth"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> "vpn"
        caps.hasTransport(NetworkCapabilities.TRANSPORT_BLUETOOTH) -> "bt"
        else -> "other"
    }

    private fun audioDeviceLabel(d: AudioDeviceInfo): String = when (d.type) {
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "wired_headset"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "wired_headphones"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "bt_a2dp"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "bt_sco"
        AudioDeviceInfo.TYPE_USB_HEADSET -> "usb_headset"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "usb_device"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "speaker"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "earpiece"
        AudioDeviceInfo.TYPE_TELEPHONY -> "telephony"
        AudioDeviceInfo.TYPE_LINE_ANALOG -> "line_analog"
        AudioDeviceInfo.TYPE_HDMI -> "hdmi"
        else -> "type_${d.type}"
    }

    private val audioManagerRef = java.util.concurrent.atomic.AtomicReference<AudioManager?>()

    private fun registerAudio(a: Application) {
        runCatching {
            val audio = a.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            audioManagerRef.set(audio)
            audio.registerAudioDeviceCallback(object : AudioDeviceCallback() {
                override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) {
                    runCatching { for (d in addedDevices) event("AUDIO", "route_added=${audioDeviceLabel(d)} name=${d.productName} sink=${d.isSink}") }
                }
                override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) {
                    runCatching { for (d in removedDevices) event("AUDIO", "route_removed=${audioDeviceLabel(d)} name=${d.productName} sink=${d.isSink}") }
                }
            }, main)
            a.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    val state = intent.getIntExtra("state", -1)
                    val name = intent.getStringExtra("name") ?: ""
                    event("AUDIO", "headset_plug state=${if (state == 1) "plugged" else "unplugged"} name=$name")
                }
            }, IntentFilter(Intent.ACTION_HEADSET_PLUG), Context.RECEIVER_NOT_EXPORTED)
            a.contentResolver.registerContentObserver(Settings.System.CONTENT_URI, true, object : ContentObserver(main) {
                override fun onChange(selfChange: Boolean) {
                    val cur = runCatching { audio.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1)
                    if (cur >= 0 && cur != musicVolume) {
                        val max = runCatching { audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(0)
                        val old = musicVolume
                        musicVolume = cur
                        event("AUDIO", "volume stream=music old=$old new=$cur max=$max pct=${if (max > 0) cur * 100 / max else 0}")
                    }
                }
            })
        }
    }

    private fun registerSystem(a: Application) {
        runCatching {
            val pm = a.getSystemService(Context.POWER_SERVICE) as? PowerManager
            batterySaver = pm?.isPowerSaveMode ?: false
            doze = runCatching { pm?.isDeviceIdleMode ?: false }.getOrDefault(false)
            a.registerReceiver(object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    when (intent.action) {
                        PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> {
                            batterySaver = pm?.isPowerSaveMode ?: false
                            event("SYS", "battery_saver=$batterySaver")
                        }
                        PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED -> {
                            val now = runCatching { pm?.isDeviceIdleMode ?: false }.getOrDefault(false)
                            if (now != doze) {
                                doze = now
                                event("SYS", "doze=${if (now) "enter" else "exit"}")
                            }
                        }
                        Intent.ACTION_SCREEN_ON -> {
                            val now = SystemClock.elapsedRealtime()
                            flushScreenState(now)
                            screenOn = true
                            screenStateIsOn = true
                            lastScreenStateAt = now
                            val offFor = if (screenOffAt > 0L) now - screenOffAt else 0L
                            event("SYS", "screen=on offForMs=$offFor screenOnTotalMs=$sessionScreenOnMs screenOffTotalMs=$sessionScreenOffMs")
                            screenOnAt = now
                        }
                        Intent.ACTION_SCREEN_OFF -> {
                            val now = SystemClock.elapsedRealtime()
                            flushScreenState(now)
                            screenOn = false
                            screenStateIsOn = false
                            lastScreenStateAt = now
                            event("SYS", "screen=off onForMs=${if (screenOnAt > 0L) now - screenOnAt else 0L} screenOnTotalMs=$sessionScreenOnMs screenOffTotalMs=$sessionScreenOffMs")
                            screenOffAt = now
                            noteFeatureSkip("pulse", "screen_off")
                            noteFeatureSkip("glow", "screen_off")
                            noteFeatureSkip("glass_blur", "screen_off")
                            noteFeatureSkip("tab_blur", "screen_off")
                        }
                    }
                }
            }, IntentFilter().apply {
                addAction(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED)
                addAction(PowerManager.ACTION_DEVICE_IDLE_MODE_CHANGED)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }, Context.RECEIVER_NOT_EXPORTED)
            if (Build.VERSION.SDK_INT >= 29) {
                runCatching {
                    thermalStatus = pm?.currentThermalStatus ?: 0
                    pm?.addThermalStatusListener({ r -> main.post(r) }) { status ->
                        if (status != thermalStatus) {
                            event("SYS", "thermal old=$thermalStatus new=$status")
                            thermalStatus = status
                        }
                    }
                }
            }
        }
    }

    fun onTrimMemory(level: Int) {
        event("SYS", "trim_memory level=$level")
        if (level >= 40) event("SYS", "memory_trimmed pss=${fmt1((lastPssKb / 1024.0).toFloat())} javaMb=${fmt1(javaUsedMb())} nativeMb=${fmt1(Debug.getNativeHeapAllocatedSize() / 1048576.0f)} freeMb=${fmt1(freeMemMb())}")
    }

    fun onWindowFocus(hasFocus: Boolean) {
        event("APP", "window_focus=$hasFocus")
    }

    fun onLowMemory() {
        event("SYS", "low_memory callback screen=${currentScreen ?: "?"} pss=${fmt1((lastPssKb / 1024.0).toFloat())}")
    }

    // ---------------------------------------------------------------- frame tracking

    private fun startFrames() {
        if (framesRunning) return
        framesRunning = true
        val cb = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                if (!started.get() || !appInForeground) {
                    framesRunning = false
                    lastFrameNanos = 0L
                    return
                }
                val prev = lastFrameNanos
                lastFrameNanos = frameTimeNanos
                if (prev > 0L) {
                    val ms = (frameTimeNanos - prev) / 1_000_000.0
                    if (ms > 0.0 && ms < 5000.0) {
                        val period = refreshMs
                        synchronized(frameLock) {
                            frameCount++
                            frameTimes.add(ms)
                            screenFrameTimes.add(ms)
                            if (ms > framePeakMs) framePeakMs = ms
                            if (ms > period * 1.5) {
                                slowFrames++
                                droppedFrames += ((ms / period).roundToInt() - 1).coerceAtLeast(1)
                            }
                            if (ms > period * 3.0) jankFrames++
                        }
                        frameToken++
                        val nowMs = SystemClock.uptimeMillis()
                        val s = runCatching { AppState.settings }.getOrNull()
                        val pulseKey = when {
                            s == null || !s.animations || !s.bpmPulse -> "off"
                            lastPulseAtMs == 0L || nowMs - lastPulseAtMs > 120L -> "off"
                            s.pulseLinear -> "linear"
                            else -> "old"
                        }
                        val glowKey = if (lastGlowAtMs > 0L && nowMs - lastGlowAtMs <= 120L) "on" else "off"
                        val glassKey = when {
                            (lastGlassAtMs > 0L && nowMs - lastGlassAtMs <= 120L) || (lastTabBlurAtMs > 0L && nowMs - lastTabBlurAtMs <= 120L) -> "on"
                            lastGlassExpectedAtMs > 0L && nowMs - lastGlassExpectedAtMs <= 120L -> "off"
                            else -> "none"
                        }
                        synchronized(frameLock) {
                            addBucket(frameWindowBuckets, "pulse:$pulseKey", ms)
                            addBucket(frameWindowBuckets, "glow:$glowKey", ms)
                            addBucket(frameWindowBuckets, "glass:$glassKey", ms)
                            addBucket(frameCmpTotals, "pulse:$pulseKey", ms)
                            addBucket(frameCmpTotals, "glow:$glowKey", ms)
                            addBucket(frameCmpTotals, "glass:$glassKey", ms)
                        }
                    }
                }
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
        main.post { runCatching { Choreographer.getInstance().postFrameCallback(cb) } }
    }

    private fun addBucket(map: HashMap<String, BucketAgg>, key: String, ms: Double) {
        val b = map[key] ?: BucketAgg().also { map[key] = it }
        b.frames++
        b.totalMs += ms
        if (ms > b.maxMs) b.maxMs = ms
    }

    /** BpmPulse changed the visible pulse value in this frame. */
    fun notePulseFrame() {
        lastPulseAtMs = SystemClock.uptimeMillis()
    }

    /** A frosted card was on screen this frame (blur may be on or skipped/off). */
    fun noteGlassCardFrame() {
        lastGlassExpectedAtMs = SystemClock.uptimeMillis()
    }

    private fun commitGlowPendingLocked() {
        if (glowPendingNs <= 0L) return
        glowFrameCount++
        glowTotalNs += glowPendingNs
        if (glowPendingNs > glowMaxNs) glowMaxNs = glowPendingNs
        glowOutlineTotal += glowPendingOutlines.toLong()
        glowPendingNs = 0L
        glowPendingOutlines = 0
    }

    /** One DockGlow.draw call; all calls in one display frame are grouped and reported per frame. */
    fun noteGlowDraw(ns: Long) {
        if (!started.get()) return
        lastGlowAtMs = SystemClock.uptimeMillis()
        synchronized(perfLock) {
            if (frameToken != glowFrameToken) {
                commitGlowPendingLocked()
                glowFrameToken = frameToken
            }
            glowPendingNs += ns.coerceAtLeast(0L)
            glowPendingOutlines++
        }
    }

    /** Closes the current glow draw frame early on lifecycle pause, stop or screen off. */
    fun flushGlowDraws() {
        if (!started.get()) return
        synchronized(perfLock) { commitGlowPendingLocked() }
    }

    /** One tab-strip blur draw in GlassTabBar. */
    fun noteTabStripBlur(ns: Long) {
        if (!started.get()) return
        lastTabBlurAtMs = SystemClock.uptimeMillis()
        synchronized(perfLock) {
            tabBlurCount++
            tabBlurTotalNs += ns.coerceAtLeast(0L)
            if (ns > tabBlurMaxNs) tabBlurMaxNs = ns
        }
    }

    /** One frosted card blur draw in GlassCard. */
    fun noteGlassBlur(ns: Long, w: Int, h: Int) {
        if (!started.get()) return
        lastGlassAtMs = SystemClock.uptimeMillis()
        synchronized(perfLock) {
            glassCardCount++
            glassTotalNs += ns.coerceAtLeast(0L)
            if (ns > glassMaxNs) glassMaxNs = ns
            glassLastW = w
            glassLastH = h
        }
    }

    /** Pulse, glow or glass blur skipped because it is off, hidden, background or screen off. Throttled to one line per minute per reason. */
    fun noteFeatureSkip(feature: String, reason: String) {
        if (!started.get()) return
        val key = feature + ":" + reason
        val now = SystemClock.elapsedRealtime()
        synchronized(perfLock) {
            val last = featureSkipAt[key]
            if (last != null && now - last < 60000L) return
            featureSkipAt[key] = now
        }
        event("VFX", "skip feature=$feature reason=$reason screen=${currentScreen ?: "?"} fg=${if (appInForeground) 1 else 0} screenOn=${if (screenOn) 1 else 0}")
    }

    private fun startMainHeartbeat() {
        if (mainHeartbeatRunning) return
        mainHeartbeatRunning = true
        val hb = object : Runnable {
            override fun run() {
                val now = SystemClock.elapsedRealtime()
                val prev = lastMainBeat
                lastMainBeat = now
                if (prev > 0L) {
                    val delay = now - prev - 500L
                    if (delay > 250L) {
                        slow("mainStall", "uiThread", delay, "gapMs=${now - prev} screen=${currentScreen ?: "?"} effects=${compactEffects()} moving=1")
                        event("STALL", "durationMs=${now - prev} screen=${currentScreen ?: "?"} frameP95=${fmt2(lastFrameP95.toFloat())} playing=${if (playbackActive) 1 else 0}")
                    }
                    if (delay > 4000L) {
                        event("ANR", "main_thread_stall gapMs=${now - prev} screen=${currentScreen ?: "?"} ringCount=50")
                        dumpActionRing("anr")
                    }
                }
                main.postDelayed(this, 500L)
            }
        }
        lastMainBeat = SystemClock.elapsedRealtime()
        main.postDelayed(hb, 500L)
    }

    private fun compactEffects(): String {
        val s = AppState.settings
        return "anim=${if (s.animations) 1 else 0},pulse=${if (s.bpmPulse) 1 else 0},filler=${if (s.beatFiller) 1 else 0},vfx=${s.glassVfxMode}"
    }

    // ---------------------------------------------------------------- sampler (every 0.1 s)

    private fun samplingNeeded(): Boolean = appInForeground || playbackActive

    private fun startSampler() {
        synchronized(samplerLock) {
            val cur = samplerFuture
            if (cur != null && !cur.isCancelled && !cur.isDone) return
            samplerFuture = scheduler.scheduleWithFixedDelay({ runCatching { sampleOnce() } }, SAMPLE_MS, SAMPLE_MS, TimeUnit.MILLISECONDS)
        }
    }

    private fun stopSampler() {
        synchronized(samplerLock) {
            samplerFuture?.cancel(false)
            samplerFuture = null
        }
    }

    private fun readProcFile(path: String, maxBytes: Int = 8192): String? = runCatching {
        val f = File(path)
        if (!f.canRead()) return null
        f.inputStream().use { ins ->
            val buf = ByteArray(maxBytes)
            val n = ins.read(buf)
            if (n <= 0) "" else String(buf, 0, n)
        }
    }.getOrNull()

    private fun sampleOnce() {
        if (!started.get() || !samplingNeeded()) return
        val now = SystemClock.elapsedRealtime()
        val a = app
        val dt = if (lastSampleAt == 0L) SAMPLE_MS else (now - lastSampleAt).coerceIn(1L, 5000L)
        lastSampleAt = now

        // CPU: app jiffies from /proc/self/stat and total from /proc/stat, one read per window.
        var appCpu = Float.NaN
        var totalCpu = Float.NaN
        if (procStatReadable) {
            runCatching {
                val stat = File("/proc/self/stat").readText()
                val close = stat.lastIndexOf(')')
                if (close > 0) {
                    val parts = stat.substring(close + 2).trim().split(Regex("\\s+"))
                    if (parts.size > 13) {
                        val appJ = parts[11].toLong() + parts[12].toLong()
                        val lines = File("/proc/stat").readText().lines()
                        val cpuLine = lines.firstOrNull { it.startsWith("cpu ") }
                        if (cpuLine != null) {
                            val nums = cpuLine.trim().split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
                            if (nums.size >= 5) {
                                val idle = nums[3] + nums[4]
                                val total = nums.take(8).sum()
                                if (lastTotalJiffies >= 0 && total > lastTotalJiffies && appJ >= lastAppJiffies) {
                                    val dTotal = (total - lastTotalJiffies).toDouble()
                                    val dApp = (appJ - lastAppJiffies).toDouble()
                                    appCpu = (100.0 * dApp / dTotal).toFloat()
                                    totalCpu = (100.0 * (1.0 - (idle - lastIdleJiffies) / dTotal)).toFloat()
                                }
                                lastTotalJiffies = total; lastIdleJiffies = idle; lastAppJiffies = appJ
                            }
                        }
                        // Per-core CPU and big/little split.
                        if (procCoreReadable) {
                            val cores = ArrayList<LongArray>()
                            for (l in lines) {
                                if (l.startsWith("cpu") && l.length > 3 && l[3].isDigit()) {
                                    val nums = l.trim().split(Regex("\\s+")).drop(1).mapNotNull { it.toLongOrNull() }
                                    if (nums.size >= 5) cores.add(longArrayOf(nums.take(8).sum(), nums[3] + nums[4]))
                                }
                            }
                            if (cores.isNotEmpty()) {
                                if (lastCoreJiffies.size == cores.size && lastCoreAt > 0L) {
                                    val sbC = StringBuilder()
                                    var totalCore = 0.0
                                    var bigTime = 0.0
                                    var allCoreTime = 0.0
                                    val maxFreqs = cpuMaxFreqPaths.map { p -> readFirstNumber(p, -1f) }
                                    val maxAll = maxFreqs.maxOrNull() ?: 0f
                                    for (i in cores.indices) {
                                        val dtCore = (cores[i][0] - lastCoreJiffies[i]).toDouble()
                                        val idleC = (cores[i][1] - lastCoreIdle[i]).toDouble()
                                        val pct = if (dtCore > 0) ((1.0 - idleC / dtCore) * 100.0).coerceIn(0.0, 100.0) else 0.0
                                        totalCore += pct
                                        allCoreTime += dtCore.coerceAtLeast(0.0)
                                        if (maxFreqs.getOrNull(i) ?: 0f >= maxAll * 0.9f) bigTime += dtCore.coerceAtLeast(0.0)
                                        if (i < 8) sbC.append(" c$i=").append(fmt1(pct.toFloat()))
                                    }
                                    val bigPct = if (allCoreTime > 0) (bigTime / allCoreTime * 100.0).coerceIn(0.0, 100.0) else 0.0
                                    sbC.append(" avg=").append(fmt1((totalCore / cores.size).toFloat())).append(" bigCorePct=").append(fmt1(bigPct.toFloat()))
                                    if (now - lastCoreAt >= 900L) event("CPU", "cores=${cores.size}$sbC freqs=${readFreqs()}")
                                }
                                lastCoreJiffies = LongArray(cores.size) { cores[it][0] }
                                lastCoreIdle = LongArray(cores.size) { cores[it][1] }
                                lastCoreAt = now
                            }
                        }
                    }
                }
            }.onFailure { procStatReadable = false }
        }

        // GPU load/memory/temp/frequency where readable.
        val gpuLoad = readFirstNumber(gpuLoadPath, 100f)
        val gpuMem = readFirstNumber(gpuMemPath, -1f)
        val gpuFreq = readFirstNumber(gpuFreqPath, -1f)
        val gpuTemp = readTempC(gpuTempPath)

        // RAM and GC.
        var pssKb = 0L
        var peakKb = 0L
        if (procSmapsReadable) {
            runCatching {
                for (l in File("/proc/self/smaps_rollup").readLines()) {
                    if (l.startsWith("Pss:")) {
                        pssKb = l.trim().split(Regex("\\s+")).getOrNull(1)?.toLongOrNull() ?: 0L
                        break
                    }
                }
            }.onFailure { procSmapsReadable = false }
        }
        if (pssKb == 0L && a != null) {
            runCatching {
                val am = a.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                val mi = am?.getProcessMemoryInfo(intArrayOf(Process.myPid()))?.firstOrNull()
                if (mi != null) pssKb = mi.totalPss.toLong()
            }
        }
        runCatching {
            File("/proc/self/status").forEachLine { l ->
                if (l.startsWith("VmHWM:")) peakKb = l.trim().split(Regex("\\s+")).getOrNull(1)?.toLongOrNull() ?: 0L
            }
        }
        val nativeMb = runCatching { Debug.getNativeHeapAllocatedSize() / 1048576.0 }.getOrDefault(0.0)
        var javaTotalMb = 0.0
        var javaUsedMb = 0.0
        runCatching {
            val rt = Runtime.getRuntime()
            javaTotalMb = rt.totalMemory() / 1048576.0
            javaUsedMb = (rt.totalMemory() - rt.freeMemory()) / 1048576.0
        }
        var totalKb = 0L
        var availKb = 0L
        if (procMeminfoReadable) {
            runCatching {
                File("/proc/meminfo").forEachLine { l ->
                    if (l.startsWith("MemTotal:")) totalKb = l.trim().split(Regex("\\s+")).getOrNull(1)?.toLongOrNull() ?: 0L
                    else if (l.startsWith("MemAvailable:")) availKb = l.trim().split(Regex("\\s+")).getOrNull(1)?.toLongOrNull() ?: 0L
                }
            }.onFailure { procMeminfoReadable = false }
        }
        val totalUsedMb = if (totalKb > 0L) (totalKb - availKb) / 1024.0 else 0.0
        val freeMb = availKb / 1024.0
        val pssMb = pssKb / 1024.0
        val peakMb = peakKb / 1024.0
        val ramDeltaMb = if (lastPssKb > 0L) (pssKb - lastPssKb) / 1024.0 else 0.0
        lastPssKb = pssKb

        // Battery current and temperature.
        runCatching {
            val bm = a?.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
            if (bm != null) {
                val cur = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)
                if (cur != Int.MIN_VALUE && cur != 0) batteryCurrentMa = cur / 1000f
                val cap = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
                if (cap in 0..100) batteryPct = cap
            }
        }

        // Screen, network and telephony type.
        screenOn = runCatching { (a?.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isInteractive ?: true }.getOrDefault(true)
        val net = netState
        runCatching {
            val tm = telephonyManager
            if (tm != null && telephonyReadable) {
                val type = tm.javaClass.getMethod("getDataNetworkType").invoke(tm) as? Int ?: 0
                val label = when (type) {
                    13 -> "lte"; 20 -> "nr5g"; 18 -> "iwlan"; 0 -> "unknown"; else -> "type_$type"
                }
                if (label != netSignal) {
                    netSignal = label
                    event("NET", "signal_type=$label")
                }
            }
        }

        // FPS and frame percentiles in this window.
        val fc: Int
        val peakFt: Double
        val slowFc: Int
        val jankFc: Int
        val dropFc: Int
        val farr: DoubleArray
        val redraws: Long
        val redrawMap: Map<String, Long>
        synchronized(frameLock) {
            fc = frameCount; peakFt = framePeakMs; slowFc = slowFrames; jankFc = jankFrames; dropFc = droppedFrames
            frameCount = 0; framePeakMs = 0.0; slowFrames = 0; jankFrames = 0; droppedFrames = 0
            farr = frameTimes.toDoubleArray()
            frameTimes.clear()
        }
        if (farr.isNotEmpty()) {
            farr.sort()
            lastFrameP50 = farr[(farr.size * 50 / 100).coerceAtMost(farr.size - 1)]
            lastFrameP95 = farr[(farr.size * 95 / 100).coerceAtMost(farr.size - 1)]
            lastFrameP99 = farr[(farr.size * 99 / 100).coerceAtMost(farr.size - 1)]
        }
        if (jankFc > 0 && now - lastScrollAt < 600L) {
            val scr = currentScreen ?: "?"
            scrollJankByScreen[scr] = (scrollJankByScreen[scr] ?: 0L) + jankFc
        }
        synchronized(this) {
            redraws = redrawCount
            redrawCount = 0
            redrawMap = HashMap(redrawByEffect)
            redrawByEffect.clear()
        }
        val fps = if (dt > 0L) fc * 1000.0 / dt else 0.0
        val avgFt = if (fc > 0) dt.toDouble() / fc else 0.0
        val hb = frameTimes // placeholder to keep array references simple

        // Thread count, open files and sockets.
        var threads = -1
        var openFiles = -1
        var openSockets = -1
        if (procThreadReadable) {
            runCatching { threads = File("/proc/self/task").listFiles()?.size ?: -1 }
            runCatching {
                val fds = File("/proc/self/fd").listFiles()
                if (fds != null) {
                    openFiles = fds.size
                    var socks = 0
                    for (fd in fds) {
                        val link = runCatching { java.nio.file.Files.readSymbolicLink(fd.toPath()).toString() }.getOrDefault("")
                        if (link.contains("socket:")) socks++
                    }
                    openSockets = socks
                }
            }
        }
        // Per-thread CPU and memory split every 1 s.
        if (procThreadReadable && now - lastThreadAt >= 1000L) {
            lastThreadAt = now
            runCatching {
                val cur = HashMap<String, Long>()
                File("/proc/self/task").listFiles()?.forEach { td ->
                    val name = runCatching { File(td, "comm").readText().trim() }.getOrDefault("tid${td.name}")
                    val stat = runCatching { File(td, "stat").readText() }.getOrDefault("")
                    val close = stat.lastIndexOf(')')
                    if (close > 0) {
                        val parts = stat.substring(close + 2).trim().split(Regex("\\s+"))
                        if (parts.size > 13) cur[name] = parts[11].toLongOrNull()?.plus(parts[12].toLongOrNull() ?: 0L) ?: 0L
                    }
                }
                if (lastThreadCpu.isNotEmpty()) {
                    val deltas = cur.entries.mapNotNull { (n, v) -> lastThreadCpu[n]?.let { n to (v - it) } }.filter { it.second > 0 }.sortedByDescending { it.second }.take(6)
                    if (deltas.isNotEmpty()) event("CPU", "threads=" + deltas.joinToString(",") { "${it.first}=${it.second}j" })
                }
                lastThreadCpu = cur
            }
        }
        // Disk cache sizes and app data every 5 s, disk space hourly; cache stats are small.
        if (now - lastSysAt >= 5000L) {
            lastSysAt = now
            runCatching {
                val cacheArt = File(a?.cacheDir, "art").let { d -> if (d.exists()) d.walkTopDown().filter { it.isFile }.sumOf { it.length() } else 0L }
                val filesLyrics = File(a?.filesDir, "lyrics").let { d -> if (d.exists()) d.walkTopDown().filter { it.isFile }.sumOf { it.length() } else 0L }
                val filesTiming = File(a?.filesDir, "timing").let { d -> if (d.exists()) d.walkTopDown().filter { it.isFile }.sumOf { it.length() } else 0L }
                val filesDownloads = File(a?.filesDir, "downloads").let { d -> if (d.exists()) d.walkTopDown().filter { it.isFile }.sumOf { it.length() } else 0L }
                val dataBytes = a?.filesDir?.walkTopDown()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
                val cacheBytes = a?.cacheDir?.walkTopDown()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L
                val freeDisk = a?.filesDir?.usableSpace ?: 0L
                event("STORAGE", "artCacheBytes=$cacheArt lyricsBytes=$filesLyrics timingBytes=$filesTiming downloadsBytes=$filesDownloads appDataBytes=$dataBytes cacheBytes=$cacheBytes freeDiskBytes=$freeDisk logFiles=${files().size} logBytes=${totalBytes()}")
            }
        }

        // GC counters.
        runCatching {
            val gcCount = Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull() ?: 0L
            val gcTime = Debug.getRuntimeStat("art.gc.gc-time")?.toLongOrNull() ?: 0L
            val blockCount = Debug.getRuntimeStat("art.gc.blocking-gc-count")?.toLongOrNull() ?: 0L
            val blockTime = Debug.getRuntimeStat("art.gc.blocking-gc-time")?.toLongOrNull() ?: 0L
            if (lastGcCount > 0L) {
                if (gcCount > lastGcCount) event("GC", "run count=${gcCount - lastGcCount} timeMs=${gcTime - lastGcTime} heapUsedMb=${fmt1(javaUsedMb.toFloat())}")
                if (blockCount > lastBlockGcCount || blockTime > lastBlockGcTime) {
                    val pause = blockTime - lastBlockGcTime
                    slow("gcPause", "art", pause, "count=${blockCount - lastBlockGcCount} heapUsedMb=${fmt1(javaUsedMb.toFloat())}")
                }
            }
            lastGcCount = gcCount; lastGcTime = gcTime; lastBlockGcCount = blockCount; lastBlockGcTime = blockTime
        }

        // Compact sample line every 0.1 s; raw counters and peaks update in the same window.
        val sb = StringBuilder(300)
        sb.append("dt=").append(dt)
        sb.append(" cpuA=").append(fmt1(appCpu)).append(" cpuT=").append(fmt1(totalCpu))
        sb.append(" pkCpuA=").append(fmt1(appCpu)).append(" pkCpuT=").append(fmt1(totalCpu))
        sb.append(" gpu=").append(fmt1(gpuLoad)).append(" gpuMem=").append(fmt1(gpuMem)).append(" gpuTemp=").append(fmt1(gpuTemp)).append(" gpuFreq=").append(if (gpuFreq >= 0f) (gpuFreq / 1000000f).let { fmt1(it) } + "MHz" else "NA")
        sb.append(" pss=").append(fmt1(pssMb.toFloat())).append(" native=").append(fmt1(nativeMb.toFloat()))
        sb.append(" java=").append(fmt1(javaUsedMb.toFloat())).append("/").append(fmt1(javaTotalMb.toFloat()))
        sb.append(" ramUsed=").append(fmt1(totalUsedMb.toFloat())).append(" ramFree=").append(fmt1(freeMb.toFloat())).append(" peak=").append(fmt1(peakMb.toFloat()))
        sb.append(" ramJump=").append(fmt2(ramDeltaMb.toFloat()))
        sb.append(" bat=").append(batteryPct).append(" batTemp=").append(fmt1(batteryTempC)).append(" batCurMa=").append(fmt1(batteryCurrentMa)).append(" batState=").append(batteryStatus).append(" plugged=").append(batteryPlugged)
        sb.append(" saver=").append(if (batterySaver) 1 else 0).append(" doze=").append(if (doze) 1 else 0).append(" thermal=").append(thermalStatus)
        sb.append(" scr=").append(if (screenOn) "on" else "off").append(" net=").append(net).append(" signal=").append(netSignal.ifEmpty { "NA" })
        sb.append(" hz=").append(fmt1(refreshHz))
        sb.append(" fps=").append(fmt1(fps.toFloat())).append(" ftAvg=").append(fmt2(avgFt.toFloat())).append(" pkFt=").append(fmt2(peakFt.toFloat()))
        sb.append(" p50=").append(fmt2(lastFrameP50.toFloat())).append(" p95=").append(fmt2(lastFrameP95.toFloat())).append(" p99=").append(fmt2(lastFrameP99.toFloat()))
        sb.append(" slowF=").append(slowFc).append(" jankF=").append(jankFc).append(" dropF=").append(dropFc)
        sb.append(" threads=").append(threads).append(" fds=").append(openFiles).append(" sockets=").append(openSockets)
        sb.append(" fg=").append(if (appInForeground) 1 else 0).append(" playing=").append(if (playbackActive) 1 else 0)
        sb.append(" screen=").append(currentScreen ?: "none")
        if (now - lastSampleLineAt >= SAMPLE_MS) {
            lastSampleLineAt = now
            write("S", "SAMPLE", sb.toString())
        }

        if (redraws > 0) {
            event("UI", "redraws count=$redraws perSec=${fmt1((redraws * 1000.0 / dt).toFloat())} by=${redrawMap.entries.joinToString(",") { "${it.key}=${it.value}" }} effects=${compactEffects()}")
        }

        if (dropFc > 0 || peakFt > refreshMs * 3.0) {
            slow("frames", currentScreen ?: "?", (peakFt.roundToInt()).toLong(), "drop=$dropFc slow=$slowFc jank=$jankFc fps=${fmt1(fps.toFloat())} peakFt=${fmt2(peakFt.toFloat())} fg=${if (appInForeground) 1 else 0} playing=${if (playbackActive) 1 else 0} screen=${currentScreen ?: "?"} effects=${compactEffects()} filler=${if (AppState.settings.beatFiller) 1 else 0} moving=1 p50=${fmt2(lastFrameP50.toFloat())} p95=${fmt2(lastFrameP95.toFloat())} p99=${fmt2(lastFrameP99.toFloat())}")
        }
        if (dropFc > 0 || jankFc > 0) {
            val s = runCatching { AppState.settings }.getOrNull()
            val effects = ArrayList<String>()
            if (s != null) {
                if (s.bpmPulse) effects.add("pulse")
                if (s.glassVfxMode != "off" && s.vfxBassRim) effects.add("glow")
                if (s.animations) effects.add("animations")
                if (s.beatFiller) effects.add("filler")
                if (s.tabStripBlur) effects.add("blur")
                if (s.weatherType != "off") {
                    for (w in s.weatherType.split(',')) if (w.isNotBlank() && w != "off") effects.add(w.trim())
                }
                if (s.glassVfxMode == "insane") effects.add("insane_background")
            }
            if (effects.isEmpty()) effects.add("none")
            val uniq = effects.distinct()
            val share = dropFc.toFloat() / uniq.size
            val attributed = Math.round(share)
            for (e in uniq) {
                effectDrops[e] = (effectDrops[e] ?: 0L) + attributed
                event("FRAME", "effect=$e drops=$dropFc dropsAttributed=$attributed attribution=equal_split activeEffects=${uniq.size} activeSet=${uniq.joinToString("+")} slow=$slowFc jank=$jankFc windowMs=$dt p95=${fmt2(lastFrameP95.toFloat())} screen=${currentScreen ?: "?"} scrollDy=${scrollByScreen[currentScreen ?: "?"] ?: 0L} scrollJank=${scrollJankByScreen[currentScreen ?: "?"] ?: 0L}")
            }
        }
        if (ramDeltaMb > 8.0) slow("memory", "pssJump", (ramDeltaMb * 100).roundToInt().toLong(), "deltaMb=${fmt2(ramDeltaMb.toFloat())} pss=${fmt1(pssMb.toFloat())} java=${fmt1(javaUsedMb.toFloat())} native=${fmt1(nativeMb.toFloat())}")
        if (pssMb > 0.0 && peakMb > 0.0 && lastPeakLogPss > 0L && pssMb > lastPeakLogPss + 40.0) {
            slow("memory", "pssHigh", (pssMb - lastPeakLogPss).roundToInt().toLong(), "pss=${fmt1(pssMb.toFloat())} peak=${fmt1(peakMb.toFloat())}")
            lastPeakLogPss = pssMb.toLong()
        } else if (lastPeakLogPss == 0L && pssMb > 0.0) {
            lastPeakLogPss = pssMb.toLong()
        }

        // 0.2.9.7 feature telemetry: pulse style, glow, glass blur and frame-time comparison buckets.
        // Aggregated every 1 s (per-frame averages and peaks kept); the 0.1 s SAMPLE line stays at 10 Hz.
        if (now - lastVfxWindowLogAt >= 1000L) {
        val vfxDt = if (lastVfxWindowLogAt == 0L) dt else (now - lastVfxWindowLogAt).coerceIn(1L, 10000L)
        lastVfxWindowLogAt = now
        val sVfx = runCatching { AppState.settings }.getOrNull()
        val pulseStyleLabel = when {
            sVfx == null -> "unknown"
            !sVfx.animations || !sVfx.bpmPulse -> "off"
            sVfx.pulseLinear -> "linear"
            else -> "old_wave"
        }
        val fB: Map<String, BucketAgg>
        synchronized(frameLock) {
            fB = HashMap(frameWindowBuckets)
            frameWindowBuckets.clear()
        }
        for ((key, b) in fB.entries.sortedBy { it.key }) {
            val kind = key.substringBefore(':')
            val bucket = key.substringAfter(':')
            val avg = if (b.frames > 0) (b.totalMs / b.frames).toFloat() else 0f
            val detail = when (kind) {
                "pulse" -> "pulseStyle=$pulseStyleLabel scrollDy=${scrollByScreen[currentScreen ?: "?"] ?: 0L}"
                "glow" -> "glowOn=${if (sVfx?.dockGlow == true) 1 else 0} glowSpeed=${fmt3(sVfx?.dockGlowSpeed ?: 0f)} glowOpacity=${fmt3(sVfx?.dockGlowOpacity ?: 0f)}"
                else -> "glassStrength=${fmt3(sVfx?.tabBlurStrength ?: 0f)}"
            }
            event("FRAME", "cmp kind=$kind bucket=$bucket frames=${b.frames} avgMs=${fmt2(avg)} maxMs=${fmt2(b.maxMs.toFloat())} windowMs=$vfxDt $detail screen=${currentScreen ?: "?"}")
        }
        val gf: Long; val gt: Long; val gmax: Long; val gout: Long
        val gc: Long; val glt: Long; val glmax: Long; val gw: Int; val gh: Int
        val tbc: Long; val tbt: Long; val tbmax: Long
        synchronized(perfLock) {
            commitGlowPendingLocked()
            gf = glowFrameCount; gt = glowTotalNs; gmax = glowMaxNs; gout = glowOutlineTotal
            glowFrameCount = 0L; glowTotalNs = 0L; glowMaxNs = 0L; glowOutlineTotal = 0L
            gc = glassCardCount; glt = glassTotalNs; glmax = glassMaxNs; gw = glassLastW; gh = glassLastH
            glassCardCount = 0L; glassTotalNs = 0L; glassMaxNs = 0L
            tbc = tabBlurCount; tbt = tabBlurTotalNs; tbmax = tabBlurMaxNs
            tabBlurCount = 0L; tabBlurTotalNs = 0L; tabBlurMaxNs = 0L
        }
        if (gf > 0L) {
            event("GLOW", "draw frames=$gf avgMs=${fmt3((gt / gf / 1_000_000.0).toFloat())} maxMs=${fmt3((gmax / 1_000_000.0).toFloat())} avgOutlines=${fmt2((gout.toDouble() / gf).toFloat())} enabled=${if (sVfx?.dockGlow == true) 1 else 0} speed=${fmt3(sVfx?.dockGlowSpeed ?: 0f)} opacity=${fmt3(sVfx?.dockGlowOpacity ?: 0f)} screen=${currentScreen ?: "?"} windowMs=$vfxDt")
        }
        if (gc > 0L) {
            event("GLASS", "blur cardDraws=$gc avgMs=${fmt3((glt / gc / 1_000_000.0).toFloat())} maxMs=${fmt3((glmax / 1_000_000.0).toFloat())} lastSize=${gw}x${gh} strength=${fmt3(sVfx?.tabBlurStrength ?: 0f)} screen=${currentScreen ?: "?"} windowMs=$vfxDt")
        }
        if (tbc > 0L) {
            event("GLASS", "blur tabStripDraws=$tbc avgMs=${fmt3((tbt / tbc / 1_000_000.0).toFloat())} maxMs=${fmt3((tbmax / 1_000_000.0).toFloat())} strength=${fmt3(sVfx?.tabBlurStrength ?: 0f)} screen=${currentScreen ?: "?"} windowMs=$vfxDt")
        }
        if (now - lastVfxSummaryAt >= 5000L) {
            lastVfxSummaryAt = now
            val nowUp = SystemClock.uptimeMillis()
            event("VFX", "pulseStyle=$pulseStyleLabel pulseOn=${if (sVfx?.bpmPulse == true) 1 else 0} pulseLinear=${if (sVfx?.pulseLinear == true) 1 else 0} glowOn=${if (sVfx?.dockGlow == true) 1 else 0} glowSpeed=${fmt3(sVfx?.dockGlowSpeed ?: 0f)} glowOpacity=${fmt3(sVfx?.dockGlowOpacity ?: 0f)} glowDrawn10s=${if (lastGlowAtMs > 0L && nowUp - lastGlowAtMs <= 10000L) 1 else 0} glassBlurOn=${if ((sVfx?.tabBlurStrength ?: 0f) > 0.001f) 1 else 0} glassStrength=${fmt3(sVfx?.tabBlurStrength ?: 0f)} glassDrawn10s=${if ((lastGlassAtMs > 0L && nowUp - lastGlassAtMs <= 10000L) || (lastTabBlurAtMs > 0L && nowUp - lastTabBlurAtMs <= 10000L)) 1 else 0} glassCardDraws=$gc glassTabDraws=$tbc glowFrames=$gf screenOn=${if (screenOn) 1 else 0} fg=${if (appInForeground) 1 else 0} screen=${currentScreen ?: "?"}")
        }
        }

        // Logger own cost, battery, minute/hourly summaries.
        logLoggerCost(now)
        logMinute(now)
        logHourly(now)
    }

    private fun javaUsedMb(): Float = runCatching {
        val rt = Runtime.getRuntime()
        (rt.totalMemory() - rt.freeMemory()) / 1048576f
    }.getOrDefault(-1f)

    private fun freeMemMb(): Float {
        return runCatching {
            var avail = 0L
            File("/proc/meminfo").forEachLine { l ->
                if (l.startsWith("MemAvailable:")) avail = l.trim().split(Regex("\\s+")).getOrNull(1)?.toLongOrNull() ?: 0L
            }
            avail / 1024f
        }.getOrDefault(-1f)
    }

    private fun readFreqs(): String {
        if (!cpuFreqReadable) return "NA"
        val parts = ArrayList<String>()
        for ((i, p) in cpuFreqPaths.withIndex()) {
            val khz = readFirstNumber(p, -1f)
            val max = readFirstNumber(cpuMaxFreqPaths.getOrNull(i), -1f)
            if (khz >= 0f) {
                val mhz = khz / 1000f
                val throttled = if (max > 0f && mhz < max / 1000f * 0.72f) "!" else ""
                parts.add("c$i=${fmt1(mhz)}$throttled")
            }
        }
        return parts.joinToString(",")
    }

    private fun logLoggerCost(now: Long) {
        if (lastCostAt == 0L) {
            lastCostAt = now
            lastCostBytes = loggerBytes
            lastCostDiskNs = loggerDiskNs
            lastCostCpuNs = loggerCpuNs
            lastCostDropped = droppedLines
            return
        }
        val elapsed = now - lastCostAt
        if (elapsed < 60_000L) return
        val cpuMs = (loggerCpuNs - lastCostCpuNs) / 1_000_000.0
        val bytes = loggerBytes - lastCostBytes
        val diskMs = (loggerDiskNs - lastCostDiskNs) / 1_000_000.0
        val dropped = droppedLines - lastCostDropped
        val pct = batteryPct
        val drain = if (lastBatteryPctLog >= 0 && pct >= 0 && elapsed > 0L) (lastBatteryPctLog - pct) * 3600000.0 / elapsed else Double.NaN
        val writes = (loggerWrites - lastCostWrites).coerceAtLeast(1L)
        val avgWriteMs = diskMs / writes
        val maxWriteMs = loggerMaxWriteNs / 1_000_000.0
        val cpuShare = if (elapsed > 0L) cpuMs / elapsed * 100.0 else 0.0
        event("LOGGER", "cost overMs=$elapsed cpuMsPerMin=${fmt2(cpuMs.toFloat())} cpuShareOfCorePct=${fmt2(cpuShare.toFloat())} bytesPerMin=$bytes writeMsPerLineAvg=${fmt2(avgWriteMs.toFloat())} writeMsPerLineMax=${fmt2(maxWriteMs.toFloat())} diskWriteMsPerMin=${fmt2(diskMs.toFloat())} droppedLines=$dropped linesPerMin=${(loggerLines - lastCostLines.coerceAtLeast(0L)).coerceAtLeast(0L)} totalBytes=${totalBytes()} files=${files().size} batteryPct=$pct batteryDrainPctPerHour=${if (drain.isFinite()) fmt2(drain.toFloat()) else "NA"} logging=on")
        lastCostWrites = loggerWrites
        loggerMaxWriteNs = 0L
        lastCostAt = now
        lastCostBytes = loggerBytes
        lastCostDiskNs = loggerDiskNs
        lastCostCpuNs = loggerCpuNs
        lastCostDropped = droppedLines
        lastCostLines = loggerLines
        if (pct >= 0) lastBatteryPctLog = pct
    }
    @Volatile private var lastCostLines = 0L
    @Volatile private var lastCostWrites = 0L

    private fun logMinute(now: Long) {
        if (lastMinuteAt == 0L) {
            lastMinuteAt = now
            lastMinuteNetUp = hourlyNetUp
            lastMinuteNetDown = hourlyNetDown
            lastMinuteNetCount = hourlyRequestCount
            lastMinuteDiskAt = now
            lastMinuteDiskBytes = loggerBytes
            return
        }
        val elapsed = now - lastMinuteAt
        if (elapsed < 60_000L) return
        val up = hourlyNetUp - lastMinuteNetUp
        val down = hourlyNetDown - lastMinuteNetDown
        val req = hourlyRequestCount - lastMinuteNetCount
        val diskBytes = loggerBytes - lastMinuteDiskBytes
        val dataBytes = runCatching { app?.filesDir?.walkTopDown()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L }.getOrDefault(0L)
        val cacheBytes = runCatching { app?.cacheDir?.walkTopDown()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L }.getOrDefault(0L)
        val freeDisk = runCatching { app?.filesDir?.usableSpace ?: 0L }.getOrDefault(0L)
        val statuses = if (req > 0) "req=$req" else "req=0"
        event("MINUTE", "netUpBytes=$up netDownBytes=$down $statuses loggerDiskBytes=$diskBytes appDataBytes=$dataBytes cacheBytes=$cacheBytes freeDiskBytes=$freeDisk pssMb=${fmt1((lastPssKb / 1024.0).toFloat())} batteryPct=$batteryPct fg=${if (appInForeground) 1 else 0} playing=${if (playbackActive) 1 else 0}")
        lastMinuteAt = now
        lastMinuteNetUp = hourlyNetUp
        lastMinuteNetDown = hourlyNetDown
        lastMinuteNetCount = hourlyRequestCount
        lastMinuteDiskAt = now
        lastMinuteDiskBytes = loggerBytes
    }

    private fun logHourly(now: Long) {
        if (lastHourAt == 0L) {
            lastHourAt = now
            lastHourNetAt = now
            lastHourNetUp = hourlyNetUp
            lastHourNetDown = hourlyNetDown
            lastHourBatteryPct = batteryPct
            lastHourBatteryAt = now
            return
        }
        if (now - lastHourAt < 3_600_000L) return
        val elapsed = now - lastHourAt
        val up = hourlyNetUp - lastHourNetUp
        val down = hourlyNetDown - lastHourNetDown
        val pct = batteryPct
        val drop = if (lastHourBatteryPct >= 0 && pct >= 0) lastHourBatteryPct - pct else -1
        val avgSpeed = if (elapsed > 0L) hourlyDownloadBytes * 1000.0 / elapsed else 0.0
        event("HOURLY", "windowMs=$elapsed netUpBytes=$up netDownBytes=$down artBytes=$hourlyArtBytes downloadBytes=$hourlyDownloadBytes avgDownloadBps=${fmt1((avgSpeed / 1024.0).toFloat())}KiB requests=$hourlyRequestCount batteryPct=$pct batteryDropPct=$drop batteryDrainPctPerHour=${if (elapsed > 0) fmt2((drop * 3600000.0 / elapsed).toFloat()) else "NA"} logFiles=${files().size} logBytes=${totalBytes()} screenTimeOnMs=${if (screenOnAt > 0) now - screenOnAt else 0L}")
        lastHourAt = now
        lastHourNetUp = hourlyNetUp
        lastHourNetDown = hourlyNetDown
        lastHourBatteryPct = pct
        lastHourBatteryAt = now
        hourlyArtBytes = 0L
        hourlyDownloadBytes = 0L
        logFeatureSummary(reqCount = hourlyRequestCount)
    }

    private fun logFeatureSummary(reqCount: Long) {
        val s = runCatching { AppState.settings }.getOrNull()
        val ep = synchronized(endpointMs) {
            endpointMs.entries.sortedByDescending { it.value.size }.take(12).joinToString(";") { e ->
                val a = e.value.toLongArray().also { it.sort() }
                val p50 = a.getOrElse((a.size * 50 / 100).coerceAtMost(a.size - 1)) { 0L }
                val p95 = a.getOrElse((a.size * 95 / 100).coerceAtMost(a.size - 1)) { 0L }
                "${e.key}:n=${a.size}:p50=$p50:p95=$p95"
            }
        }
        val screens = screenVisits.entries.joinToString(",") { "${it.key}=${it.value}" }
        val errs = errorByScreen.entries.joinToString(",") { "${it.key}=${it.value}" }
        val screenTime = screenOnMsByScreen.entries.joinToString(",") { "${it.key}=on${it.value}/off${screenOffMsByScreen[it.key] ?: 0L}" }
        val transports = netCountByTransport.entries.joinToString(",") { "${it.key}=n${it.value}/ms${netMsByTransport[it.key] ?: 0L}" }
        val drops = effectDrops.entries.joinToString(",") { "${it.key}=${it.value}" }
        val scrolls = scrollByScreen.entries.joinToString(",") { "${it.key}=dy${it.value}/jank${scrollJankByScreen[it.key] ?: 0L}" }
        val cmp = synchronized(frameLock) {
            frameCmpTotals.entries.sortedBy { it.key }.joinToString(",") { e ->
                val b = e.value
                val avg = if (b.frames > 0) (b.totalMs / b.frames).toFloat() else 0f
                "${e.key}:n=${b.frames}:avg${fmt2(avg)}:max${fmt2(b.maxMs.toFloat())}"
            }
        }
        event("FEATURE", "settings profile=$activeProfile beatFiller=${s?.beatFiller} bpmPulse=${s?.bpmPulse} pulseLinear=${s?.pulseLinear} dockGlow=${s?.dockGlow} dockGlowSpeed=${s?.dockGlowSpeed} dockGlowOpacity=${s?.dockGlowOpacity} tabStripBlur=${s?.tabStripBlur} tabBlurStrength=${s?.tabBlurStrength} haptic=${s?.pulseHaptic} accurate=${s?.accuratePulses} animations=${s?.animations} weather=${s?.weatherType} vfx=${s?.glassVfxMode} bitchord=${s?.bitchordPlayer} offline=${s?.offlineMode} discord=${s?.discordPresence} screens=$screens screenTime=$screenTime scroll=$scrolls loadByTransport=$transports effectDrops=$drops errorByScreen=$errs frameCmp=$cmp http429=${count429.get()} requests=$reqCount endpoints=$ep sessionScreenOnMs=$sessionScreenOnMs sessionScreenOffMs=$sessionScreenOffMs")
    }



    private fun fmt1(v: Float): String = if (v.isFinite()) "%.1f".format(Locale.US, v) else "NA"
    private fun fmt2(v: Float): String = if (v.isFinite()) "%.2f".format(Locale.US, v) else "NA"
    private fun fmt3(v: Float): String = if (v.isFinite()) "%.3f".format(Locale.US, v) else "NA"

    private fun readFirstNumber(path: String?, max: Float): Float {
        if (path == null) return Float.NaN
        val txt = readProcFile(path, 64)?.trim() ?: return Float.NaN
        val m = Regex("-?\\d+(?:\\.\\d+)?").find(txt) ?: return Float.NaN
        val v = m.value.toFloatOrNull() ?: return Float.NaN
        return if (max > 0f) v.coerceIn(0f, max) else v
    }

    private fun readTempC(path: String?): Float {
        val v = readFirstNumber(path, -1f)
        if (!v.isFinite()) return Float.NaN
        return if (v > 200f) v / 1000f else v
    }

    // ---------------------------------------------------------------- export / share

    /** Flushes pending writes and builds one combined .txt in cache for sharing. Log files stay untouched. */
    fun buildExportFile(): File? {
        if (!started.get()) return null
        runCatching { writerThread.submit { synchronized(lock) { writer?.flush() } }.get(5, TimeUnit.SECONDS) }
        val dir = File(app!!.cacheDir, "spy-export")
        if (!dir.exists()) dir.mkdirs()
        val dest = File(dir, "rustify-spyware-logs.txt")
        runCatching {
            dest.outputStream().bufferedWriter().use { w ->
                w.write(clockPrefix() + " # Rustify Mobile $VERSION combined log export\n")
                w.write(clockPrefix() + " # exported=${System.currentTimeMillis()} sourceFiles=${files().size} totalBytes=${totalBytes()}\n")
                for (f in files()) {
                    w.write(clockPrefix() + " # ===== ${f.name} (${f.length()} bytes) =====\n")
                    f.inputStream().bufferedReader().use { r -> r.copyTo(w) }
                    w.write(clockPrefix() + " # ===== end ${f.name} =====\n")
                }
                w.flush()
            }
            return dest
        }
        return null
    }

    fun exportDir(): File = File(app!!.cacheDir, "spy-export")

    /** Writes a session length and day checkpoint on normal stop or destroy (throttled to 5 s). */
    fun sessionCheckpoint(reason: String) {
        if (!started.get()) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastSessionCheckpointAt < 5_000L) return
        lastSessionCheckpointAt = now
        flushScreenState(now, currentScreen)
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())
        event("APP", "session_length reason=$reason day=$day sessionMs=${now - sessionStartedAt} screenOnMs=$sessionScreenOnMs screenOffMs=$sessionScreenOffMs screen=${currentScreen ?: "none"}")
    }

    fun markShutdown() {
        if (!started.get()) return
        val now = SystemClock.elapsedRealtime()
        flushScreenState(now, currentScreen)
        val text = line("E", "APP", "EXIT shutdownHook pid=${Process.myPid()} sessionMs=${now - sessionStartedAt} taps=$tapsTotal rageTaps=$rageTapCount screens=${currentScreen ?: "none"} profile=$activeProfile screenOnMs=$sessionScreenOnMs screenOffMs=$sessionScreenOffMs batteryStartPct=$startupBatteryPct batteryEndPct=$batteryPct batteryTempMinC=${fmt1(tempMinC)} batteryTempMaxC=${fmt1(tempMaxC)} chargingChanges=$chargingChanges screenTimeByScreen=${screenOnMsByScreen.entries.joinToString(",") { "${it.key}=on${it.value}/off${screenOffMsByScreen[it.key] ?: 0L}" }} sessionLength=${now - sessionStartedAt} featureSummary=see_FEATURE_lines")
        synchronized(lock) {
            runCatching { writeLocked(text); writer?.flush(); out?.fd?.sync() }
        }
    }
}

/** Resolves the log files and the combined export file for sharing. */
fun spyLogFileFor(context: Context, name: String): File? {
    if (name.matches(Regex("log-\\d+\\.txt"))) {
        val f = File(context.filesDir, name)
        return f.takeIf { it.isFile }
    }
    if (name == "rustify-spyware-logs.txt") {
        val f = File(File(context.cacheDir, "spy-export"), name)
        return f.takeIf { it.isFile }
    }
    return null
}
