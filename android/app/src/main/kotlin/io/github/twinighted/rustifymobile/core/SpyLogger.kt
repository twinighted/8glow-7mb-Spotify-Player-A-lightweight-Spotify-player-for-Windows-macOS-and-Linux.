package io.github.twinighted.rustifymobile.core

import android.app.ActivityManager
import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.ContentObserver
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
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Spyware build logger (0.2.9.1 only).
 *
 * Writes plain .txt files directly in the app files dir: log-0001.txt,
 * log-0002.txt, ... A new file starts when the current one reaches 25 MB.
 * Old log files are never deleted and there is no rotation cap or cleanup.
 * Every write flushes immediately so events are on disk the moment they happen.
 */
object SpyLogger {
    const val MAX_FILE_BYTES = 25L * 1024L * 1024L
    private const val SAMPLE_MS = 100L
    private const val HEADER_PREFIX = "# Rustify Mobile Spyware log v1"

    private val started = AtomicBoolean(false)
    private val lock = Any()
    @Volatile private var app: Application? = null
    @Volatile private var fileNo = 0
    @Volatile private var fileSize = 0L
    private var writer: BufferedWriter? = null
    private var out: FileOutputStream? = null

    private val executor = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "SpyLog").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var samplerFuture: java.util.concurrent.ScheduledFuture<*>? = null
    private val samplerLock = Any()
    private var mainHeartbeatRunning = false
    private var framesRunning = false

    // Last CPU, memory and GC readings (sampled once per window, never faster than 100 ms).
    private var lastAppJiffies = -1L
    private var lastTotalJiffies = -1L
    private var lastIdleJiffies = -1L
    private var lastCpuAt = 0L
    private var lastPssKb = 0L
    private var lastGcCount = 0L
    private var lastGcTime = 0L
    private var lastBlockGcCount = 0L
    private var lastBlockGcTime = 0L
    private var lastMainBeat = 0L

    // Frame window counters, updated by the Choreographer callback on the main thread.
    private val frameLock = Any()
    private var frameCount = 0
    private var framePeakMs = 0.0
    private var slowFrames = 0
    private var jankFrames = 0
    private var droppedFrames = 0
    private var lastFrameNanos = 0L
    @Volatile private var refreshMs = 16.6667

    // Battery state, updated by the BATTERY_CHANGED receiver.
    @Volatile private var batteryPct = -1
    @Volatile private var batteryTempC = Float.NaN
    @Volatile private var batteryStatus = "unknown"
    @Volatile private var batteryPlugged = "none"

    // Screen, network, audio route and music volume state.
    @Volatile private var screenOn = true
    @Volatile private var netState = "none"
    @Volatile private var musicVolume = -1
    private val audioManagerRef = java.util.concurrent.atomic.AtomicReference<AudioManager?>()
    private var lastGpuTotal = -1L
    private var lastGpuIdle = -1L
    @Volatile private var processStartAt = 0L

    // Device sysfs files discovered once.
    private var gpuLoadPath: String? = null
    private var gpuMemPath: String? = null
    private var gpuFreqPath: String? = null
    private var gpuTempPath: String? = null
    private var procStatReadable = true
    private var procSmapsReadable = true
    private var procMeminfoReadable = true

    /** True while the process is alive; the Settings section and export exist only in this build. */
    const val ENABLED = true

    /** Milliseconds since the logger opened at process start (for startup/slow-start timing). */
    fun startupMs(): Long = if (processStartAt == 0L) 0L else SystemClock.elapsedRealtime() - processStartAt

    fun init(application: Application) {
        if (!started.compareAndSet(false, true)) return
        processStartAt = SystemClock.elapsedRealtime()
        app = application
        // Open or continue the newest log file before anything else runs.
        synchronized(lock) { openNewestFile() }
        discoverDeviceFiles()
        registerBattery(application)
        registerNetwork(application)
        registerAudio(application)
        startSampler()
        startFrames()
        startMainHeartbeat()
        event("APP", "START version=${appVersion()} code=${RustifyApp.VERSION_CODE} pid=${Process.myPid()} uid=${Process.myUid()} fg=true device=${Build.MANUFACTURER}_${Build.MODEL} android=${Build.VERSION.RELEASE} api=${Build.VERSION.SDK_INT}")
    }

    // ---------------------------------------------------------------- writer

    private fun logsDir(): File {
        val dir = app?.filesDir ?: return File("/data/local/tmp")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    /** All Spyware log files in the app files dir, oldest first. Never deletes any. */
    fun files(): List<File> = logsDir().listFiles { f ->
        f.isFile && f.name.matches(Regex("log-\\d+\\.txt"))
    }?.sortedBy { it.name } ?: emptyList()

    fun totalBytes(): Long = files().sumOf { it.length() }

    private fun headerLine(): String {
        val a = app
        val abis = Build.SUPPORTED_ABIS.joinToString(",")
        val refresh = runCatching {
            val wm = a?.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            wm?.defaultDisplay?.refreshRate ?: 0f
        }.getOrDefault(0f)
        val dm = a?.resources?.displayMetrics
        return "$HEADER_PREFIX version=${appVersion()} code=${RustifyApp.VERSION_CODE} device=${Build.MANUFACTURER}_${Build.MODEL} " +
            "hardware=${Build.HARDWARE} android=${Build.VERSION.RELEASE} api=${Build.VERSION.SDK_INT} abi=$abis " +
            "display=${dm?.widthPixels ?: 0}x${dm?.heightPixels ?: 0}@${"%.0f".format(dm?.density ?: 0f)}dpi refresh=${"%.1f".format(refresh)} " +
            "cores=${Runtime.getRuntime().availableProcessors()} epoch=${System.currentTimeMillis()}"
    }

    private fun appVersion(): String = runCatching { RustifyApp.VERSION_NAME }.getOrDefault("?")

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

    /** Must hold [lock]. Appends one or more complete lines and flushes right away. */
    private fun writeLocked(text: String) {
        val w = writer ?: return
        val data = text.toByteArray(Charsets.UTF_8)
        if (fileSize > 0 && fileSize + data.size > MAX_FILE_BYTES) rollLocked()
        runCatching {
            writer?.write(text)
            writer?.flush()
        }
        fileSize += data.size
    }

    private fun line(level: String, cat: String, msg: String): String {
        val up = SystemClock.elapsedRealtime()
        val safe = msg.replace('\n', ' ').replace('\r', ' ')
        return "$level up=$up $cat $safe\n"
    }

    /** Writes one complete line now (queued to the single writer thread, flushed immediately). */
    private fun write(level: String, cat: String, msg: String) {
        if (!started.get()) return
        val text = line(level, cat, msg)
        executor.execute { synchronized(lock) { writeLocked(text) } }
    }

    /** Event line: every tap, setting change, playback action and so on. */
    fun event(cat: String, msg: String) = write("E", cat, msg)

    fun warn(cat: String, msg: String) = write("W", cat, msg)

    /** Error line with full detail; a throwable adds its full Kotlin stack trace. */
    fun error(cat: String, msg: String, t: Throwable? = null) {
        if (!started.get()) return
        val sb = StringBuilder(line("X", cat, msg).trimEnd())
        if (t != null) {
            sb.append(" type=").append(t.javaClass.name).append(" msg=").append((t.message ?: "").replace('\n', ' '))
            sb.append('\n')
            val sw = java.io.StringWriter()
            t.printStackTrace(java.io.PrintWriter(sw))
            sb.append(sw.toString().take(24 * 1024))
            if (!sb.endsWith("\n")) sb.append('\n')
        } else {
            sb.append('\n')
        }
        val text = sb.toString()
        executor.execute { synchronized(lock) { writeLocked(text) } }
    }

    /**
     * Crash stack trace written synchronously before the app dies. Any throwable
     * detail and full stack are appended, then the file is flushed and synced.
     */
    fun crash(thread: Thread, throwable: Throwable) {
        if (!started.get()) return
        val sw = java.io.StringWriter()
        throwable.printStackTrace(java.io.PrintWriter(sw))
        val text = line("CRASH", "CRASH", "thread=${thread.name} type=${throwable.javaClass.name} msg=${(throwable.message ?: "").replace('\n', ' ')}") +
            sw.toString().take(64 * 1024) + (if (sw.toString().endsWith("\n")) "" else "\n")
        synchronized(lock) {
            runCatching { writeLocked(text); writer?.flush(); out?.fd?.sync() }
        }
    }

    // ---------------------------------------------------------------- slow actions

    /** Logs a slowdown line for any action that took longer than normal. */
    fun slow(kind: String, name: String, ms: Long, detail: String = "") {
        val extra = if (detail.isBlank()) "" else " $detail"
        write("SLOW", kind, "name=$name ms=$ms$extra")
    }

    /** Runs [block], logs an error if it throws, and logs SLOW when it takes at least [thresholdMs]. */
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

    /** Starts a screen timing token. */
    fun screenOpen(name: String): Long {
        event("SCREEN", "OPEN name=$name from=${currentScreen ?: "?"}")
        return SystemClock.elapsedRealtime()
    }

    /** Closes a screen token and logs its load time; slow loads also log a SLOW line. */
    fun screenClose(name: String, token: Long) {
        val ms = SystemClock.elapsedRealtime() - token
        event("SCREEN", "CLOSE name=$name loadMs=$ms")
        if (ms > 500L) slow("screen", name, ms, "state=load")
    }

    fun screenShown(name: String, loadMs: Long) {
        event("SCREEN", "SHOWN name=$name loadMs=$loadMs")
        if (loadMs > 500L) slow("screen", name, loadMs, "state=load")
    }

    @Volatile var currentScreen: String? = null

    fun setScreen(name: String) {
        val prev = currentScreen
        if (prev != name) {
            if (prev != null) event("SCREEN", "LEFT name=$prev")
            currentScreen = name
            event("SCREEN", "ENTER name=$name")
        }
    }

    // ---------------------------------------------------------------- system state helpers

    private fun discoverDeviceFiles() {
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
        val a = app
        if (a != null) {
            val audio = a.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            audioManagerRef.set(audio)
            if (audio != null) {
                musicVolume = runCatching { audio.getStreamVolume(AudioManager.STREAM_MUSIC) }.getOrDefault(-1)
            }
            val wm = a.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
            val rate = runCatching { wm?.defaultDisplay?.refreshRate ?: 0f }.getOrDefault(0f)
            if (rate > 1f) refreshMs = 1000.0 / rate
            val pm = a.getSystemService(Context.POWER_SERVICE) as? PowerManager
            screenOn = runCatching { pm?.isInteractive ?: true }.getOrDefault(true)
        }
        val sb = StringBuilder("gpuLoad=${gpuLoadPath ?: "NA"} gpuMem=${gpuMemPath ?: "NA"} gpuTemp=${gpuTempPath ?: "NA"} gpuFreq=${gpuFreqPath ?: "NA"} procStat=$procStatReadable smaps=$procSmapsReadable")
        synchronized(lock) { if (started.get()) executor.execute { synchronized(lock) { if (fileNo > 0) writeLocked(line("E", "DEV", sb.toString())) } } }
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
                batteryStatus = when (intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)) {
                    BatteryManager.BATTERY_STATUS_CHARGING -> "charging"
                    BatteryManager.BATTERY_STATUS_DISCHARGING -> "discharging"
                    BatteryManager.BATTERY_STATUS_FULL -> "full"
                    BatteryManager.BATTERY_STATUS_NOT_CHARGING -> "notcharging"
                    else -> "unknown"
                }
                batteryPlugged = when (intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)) {
                    0 -> "none"
                    BatteryManager.BATTERY_PLUGGED_AC -> "ac"
                    BatteryManager.BATTERY_PLUGGED_USB -> "usb"
                    BatteryManager.BATTERY_PLUGGED_WIRELESS -> "wireless"
                    else -> "other"
                }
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

    private fun registerAudio(a: Application) {
        runCatching {
            val audio = a.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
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
                            if (ms > framePeakMs) framePeakMs = ms
                            if (ms > period * 1.5) {
                                slowFrames++
                                droppedFrames += ((ms / period).roundToInt() - 1).coerceAtLeast(1)
                            }
                            if (ms > period * 3.0) jankFrames++
                        }
                    }
                }
                Choreographer.getInstance().postFrameCallback(this)
            }
        }
        main.post { runCatching { Choreographer.getInstance().postFrameCallback(cb) } }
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
                    if (delay > 250L) slow("mainStall", "uiThread", delay, "gapMs=${now - prev}")
                }
                main.postDelayed(this, 500L)
            }
        }
        lastMainBeat = SystemClock.elapsedRealtime()
        main.postDelayed(hb, 500L)
    }

    // ---------------------------------------------------------------- sampler (every 0.1 s)

    private fun samplingNeeded(): Boolean = appInForeground || playbackActive

    private fun startSampler() {
        synchronized(samplerLock) {
            val cur = samplerFuture
            if (cur != null && !cur.isCancelled && !cur.isDone) return
            samplerFuture = executor.scheduleWithFixedDelay({ runCatching { sampleOnce() } }, SAMPLE_MS, SAMPLE_MS, TimeUnit.MILLISECONDS)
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
                        val cpuLine = File("/proc/stat").readText().lineSequence().firstOrNull { it.startsWith("cpu ") }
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
                    }
                }
            }.onFailure { procStatReadable = false }
        }
        lastCpuAt = now

        // GPU load/memory/temp/frequency where the phone exposes the sysfs files.
        val gpuLoad = readFirstNumber(gpuLoadPath, max = 100f)
        val gpuMem = readFirstNumber(gpuMemPath, max = -1f)
        val gpuFreq = readFirstNumber(gpuFreqPath, max = -1f)
        val gpuTemp = readTempC(gpuTempPath)

        // RAM: app PSS and peak from proc (falls back to ActivityManager once a second if hidden).
        var pssKb = 0L
        var peakKb = 0L
        var nativeMb = 0.0
        var javaUsedMb = 0.0
        var javaTotalMb = 0.0
        var totalUsedMb = 0.0
        var freeMb = 0.0
        if (procSmapsReadable) {
            runCatching {
                val roll = File("/proc/self/smaps_rollup").readLines()
                for (l in roll) {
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
                val infos = am?.getProcessMemoryInfo(intArrayOf(Process.myPid()))
                val mi = infos?.firstOrNull()
                if (mi != null) pssKb = mi.totalPss.toLong()
            }
        }
        runCatching {
            File("/proc/self/status").forEachLine { l ->
                if (l.startsWith("VmHWM:")) peakKb = l.trim().split(Regex("\\s+")).getOrNull(1)?.toLongOrNull() ?: 0L
            }
        }
        nativeMb = runCatching { Debug.getNativeHeapAllocatedSize() / 1048576.0 }.getOrDefault(0.0)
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
        if (totalKb > 0L) {
            totalUsedMb = (totalKb - availKb) / 1024.0
            freeMb = availKb / 1024.0
        }
        val pssMb = pssKb / 1024.0
        val peakMb = peakKb / 1024.0
        val ramDeltaMb = if (lastPssKb > 0L) (pssKb - lastPssKb) / 1024.0 else 0.0
        lastPssKb = pssKb

        // Battery, screen, network.
        val batPct = batteryPct
        val batTemp = batteryTempC
        val batStatus = batteryStatus
        val plugged = batteryPlugged
        val screen = runCatching {
            val pm = a?.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.isInteractive ?: true
        }.getOrDefault(true)
        if (screen != screenOn) {
            screenOn = screen
            event("SYS", "screen=${if (screen) "on" else "off"}")
        }
        val net = netState

        // FPS, average/peak frame time, slow/jank/dropped frames in this window.
        val fc: Int
        val peakFt: Double
        val slowFc: Int
        val jankFc: Int
        val dropFc: Int
        synchronized(frameLock) {
            fc = frameCount; peakFt = framePeakMs; slowFc = slowFrames; jankFc = jankFrames; dropFc = droppedFrames
            frameCount = 0; framePeakMs = 0.0; slowFrames = 0; jankFrames = 0; droppedFrames = 0
        }
        val fps = if (dt > 0L) fc * 1000.0 / dt else 0.0
        val avgFt = if (fc > 0) dt.toDouble() / fc else 0.0

        // GC counters: log pauses and GC runs when counters move.
        runCatching {
            val gcCount = Debug.getRuntimeStat("art.gc.gc-count")?.toLongOrNull() ?: 0L
            val gcTime = Debug.getRuntimeStat("art.gc.gc-time")?.toLongOrNull() ?: 0L
            val blockCount = Debug.getRuntimeStat("art.gc.blocking-gc-count")?.toLongOrNull() ?: 0L
            val blockTime = Debug.getRuntimeStat("art.gc.blocking-gc-time")?.toLongOrNull() ?: 0L
            if (lastGcCount > 0L) {
                if (gcCount > lastGcCount) event("GC", "run count=${gcCount - lastGcCount} timeMs=${gcTime - lastGcTime} heapUsedMb=${"%.1f".format(javaUsedMb)}")
                if (blockCount > lastBlockGcCount || blockTime > lastBlockGcTime) {
                    val pause = blockTime - lastBlockGcTime
                    slow("gcPause", "art", pause, "count=${blockCount - lastBlockGcCount} heapUsedMb=${"%.1f".format(javaUsedMb)}")
                }
            }
            lastGcCount = gcCount; lastGcTime = gcTime; lastBlockGcCount = blockCount; lastBlockGcTime = blockTime
        }

        // Compact sample line. Peak CPU/RAM are the worst reading in this 0.1 s window
        // (one reading per window); pkFt is the worst frame inside the window.
        val sb = StringBuilder(220)
        sb.append("dt=").append(dt)
        sb.append(" cpuA=").append(fmt1(appCpu)).append(" cpuT=").append(fmt1(totalCpu))
        sb.append(" pkCpuA=").append(fmt1(appCpu)).append(" pkCpuT=").append(fmt1(totalCpu))
        sb.append(" gpu=").append(fmt1(gpuLoad)).append(" gpuMem=").append(fmt1(gpuMem)).append(" gpuTemp=").append(fmt1(gpuTemp)).append(" gpuFreq=").append(if (gpuFreq >= 0f) (gpuFreq / 1000000f).let { fmt1(it) } + "MHz" else "NA")
        sb.append(" pss=").append(fmt1(pssMb.toFloat())).append(" native=").append(fmt1(nativeMb.toFloat()))
        sb.append(" java=").append(fmt1(javaUsedMb.toFloat())).append("/").append(fmt1(javaTotalMb.toFloat()))
        sb.append(" ramUsed=").append(fmt1(totalUsedMb.toFloat())).append(" ramFree=").append(fmt1(freeMb.toFloat())).append(" peak=").append(fmt1(peakMb.toFloat()))
        sb.append(" ramJump=").append(fmt2(ramDeltaMb.toFloat())).append(" pkRamJump=").append(fmt2(maxOf(ramDeltaMb, 0.0).toFloat()))
        sb.append(" bat=").append(batPct).append(" batTemp=").append(fmt1(batTemp)).append(" batState=").append(batStatus).append(" plugged=").append(plugged)
        sb.append(" scr=").append(if (screen) "on" else "off").append(" net=").append(net)
        sb.append(" fps=").append(fmt1(fps.toFloat())).append(" ftAvg=").append(fmt2(avgFt.toFloat())).append(" pkFt=").append(fmt2(peakFt.toFloat()))
        sb.append(" slowF=").append(slowFc).append(" jankF=").append(jankFc).append(" dropF=").append(dropFc)
        sb.append(" fg=").append(if (appInForeground) 1 else 0).append(" playing=").append(if (playbackActive) 1 else 0)
        write("S", "SAMPLE", sb.toString())

        // Slowdowns seen in this window.
        if (dropFc > 0 || peakFt > refreshMs * 3.0) {
            slow("frames", currentScreen ?: "?", (peakFt.roundToInt()).toLong(), "drop=$dropFc slow=$slowFc jank=$jankFc fps=${fmt1(fps.toFloat())} peakFt=${fmt2(peakFt.toFloat())} fg=${if (appInForeground) 1 else 0} playing=${if (playbackActive) 1 else 0}")
        }
        if (ramDeltaMb > 8.0) slow("memory", "pssJump", (ramDeltaMb * 100).roundToInt().toLong(), "deltaMb=${fmt2(ramDeltaMb.toFloat())} pss=${fmt1(pssMb.toFloat())} java=${fmt1(javaUsedMb.toFloat())} native=${fmt1(nativeMb.toFloat())}")
        if (pssMb > 0.0 && peakMb > 0.0 && lastPeakLogPss > 0L && pssMb > lastPeakLogPss + 40.0) {
            slow("memory", "pssHigh", (pssMb - lastPeakLogPss).roundToInt().toLong(), "pss=${fmt1(pssMb.toFloat())} peak=${fmt1(peakMb.toFloat())}")
            lastPeakLogPss = pssMb.toLong()
        } else if (lastPeakLogPss == 0L && pssMb > 0.0) {
            lastPeakLogPss = pssMb.toLong()
        }
    }

    private var lastSampleAt = 0L
    private var lastPeakLogPss = 0L

    @Volatile var playbackActive = false
        set(value) {
            field = value
            if (value) startSampler()
            else if (!appInForeground) stopSampler()
        }

    @Volatile var appInForeground = true
        set(value) {
            val was = field
            field = value
            if (value) {
                startSampler()
                if (!was) startFrames()
            } else {
                synchronized(frameLock) {
                    frameCount = 0; framePeakMs = 0.0; slowFrames = 0; jankFrames = 0; droppedFrames = 0
                }
                if (!playbackActive) stopSampler()
            }
        }

    private fun fmt1(v: Float): String = if (v.isFinite()) "%.1f".format(v) else "NA"
    private fun fmt2(v: Float): String = if (v.isFinite()) "%.2f".format(v) else "NA"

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
        // Most Android thermal/kgsl files report millidegrees C.
        return if (v > 200f) v / 1000f else v
    }

    // ---------------------------------------------------------------- export / share

    /** Flushes pending writes and builds one combined .txt in cache for sharing. */
    fun buildExportFile(): File? {
        if (!started.get()) return null
        runCatching { executor.submit { synchronized(lock) { writer?.flush() } }.get(5, TimeUnit.SECONDS) }
        val dir = File(app!!.cacheDir, "spy-export")
        if (!dir.exists()) dir.mkdirs()
        val dest = File(dir, "rustify-spyware-logs.txt")
        runCatching {
            dest.outputStream().bufferedWriter().use { w ->
                w.write("# Rustify Mobile 0.2.9.1 Spyware combined log export\n")
                w.write("# exported=${System.currentTimeMillis()} sourceFiles=${files().size} totalBytes=${totalBytes()}\n")
                for (f in files()) {
                    w.write("\n===== ${f.name} (${f.length()} bytes) =====\n")
                    f.inputStream().bufferedReader().use { r -> r.copyTo(w) }
                    w.write("\n")
                }
                w.flush()
            }
            return dest
        }
        return null
    }

    fun exportDir(): File = File(app!!.cacheDir, "spy-export")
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
