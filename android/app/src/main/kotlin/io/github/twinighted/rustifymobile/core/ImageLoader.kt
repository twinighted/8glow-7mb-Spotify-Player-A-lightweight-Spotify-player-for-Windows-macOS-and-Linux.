package io.github.twinighted.rustifymobile.core

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import java.io.File
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

/**
 * Album art loader with compressed bitmaps (RGB_565, downsampled), a small memory
 * LRU and a disk cache. HTTPS only; the platform checks certificates.
 */
object ImageLoader {
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(2) { r -> Thread(r, "rustify-art").apply { isDaemon = true } }
    private val memory = object : LruCache<String, Bitmap>(10 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val colors = ConcurrentHashMap<String, Int>()
    private var cacheDir: File? = null
    private val inFlight = HashMap<String, MutableList<(Bitmap?) -> Unit>>()
    private val lock = Any()

    fun init(dir: File) {
        cacheDir = File(dir, "art").apply { mkdirs() }
    }

    fun clearMemory() {
        memory.evictAll()
        colors.clear()
    }

    fun get(url: String, targetPx: Int, cb: (Bitmap?) -> Unit) {
        if (url.isEmpty()) {
            cb(null)
            return
        }
        val key = "$url|$targetPx"
        memory.get(key)?.let {
            cb(it)
            return
        }
        val ready: Boolean
        synchronized(lock) {
            val pending = inFlight[key]
            if (pending != null) {
                pending.add(cb)
                ready = false
            } else {
                inFlight[key] = mutableListOf(cb)
                ready = true
            }
        }
        if (!ready) return
        executor.execute {
            val bmp = runCatching { load(key, url, targetPx) }.getOrNull()
            if (bmp != null) {
                memory.put(key, bmp)
                if (!url.startsWith("file:")) extractColor(url, bmp)
            }
            val callbacks: List<(Bitmap?) -> Unit>
            synchronized(lock) { callbacks = inFlight.remove(key) ?: emptyList() }
            main.post { for (c in callbacks) c(bmp) }
        }
    }

    fun accentFor(track: Track): Int {
        Ui_Color.parse(track.colorHex)?.let { return Ui_Color.normalize(it) }
        if (track.artUrl.isNotEmpty()) colors[track.artUrl]?.let { return Ui_Color.normalize(it) }
        return Ui_Color.fromSeed(track.id.ifEmpty { track.title })
    }

    private fun extractColor(url: String, bmp: Bitmap) {
        runCatching {
            val small = Bitmap.createScaledBitmap(bmp, 10, 10, true)
            var r = 0.0; var g = 0.0; var b = 0.0; var weight = 0.0
            val hsv = FloatArray(3)
            for (y in 0 until small.height) for (x in 0 until small.width) {
                val c = small.getPixel(x, y)
                Color.colorToHSV(c, hsv)
                val w = 0.15 + hsv[1] * 1.2 + hsv[2] * 0.4
                r += Color.red(c) * w; g += Color.green(c) * w; b += Color.blue(c) * w; weight += w
            }
            if (small != bmp) small.recycle()
            if (weight > 0) {
                val c = Color.rgb((r / weight).toInt().coerceIn(0, 255), (g / weight).toInt().coerceIn(0, 255), (b / weight).toInt().coerceIn(0, 255))
                if (colors.size > 256) colors.clear()
                colors[url] = c
            }
        }
    }

    private fun load(key: String, url: String, targetPx: Int): Bitmap? {
        val bytes = readSource(url) ?: return null
        decode(bytes, targetPx)?.let { return it }
        // A truncated cache file fails to decode: drop it and fetch once more.
        if (url.startsWith("https://")) {
            diskFile(url)?.delete()
            val fresh = readSource(url) ?: return null
            return decode(fresh, targetPx)
        }
        return null
    }

    private fun decode(bytes: ByteArray, targetPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        // Pick the smallest power-of-two sample that still covers the display size.
        // A 54dp thumbnail decodes near 160px instead of a full 640px bitmap.
        var sample = 1
        if (targetPx > 0) {
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            while (longest / (sample * 2) >= targetPx) sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
    }

    private fun diskFile(url: String): File? {
        val dir = cacheDir ?: return null
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }.take(32)
        return File(dir, digest)
    }

    private fun readSource(url: String): ByteArray? {
        if (url.startsWith("file://") || url.startsWith("/")) {
            val path = if (url.startsWith("file://")) url.removePrefix("file://") else url
            val f = File(path)
            return if (f.exists() && f.length() in 1..MAX_IMAGE_BYTES) runCatching { f.readBytes() }.getOrNull() else null
        }
        if (!url.startsWith("https://")) return null
        diskFile(url)?.takeIf { it.exists() && it.length() > 0 }?.let { f -> return runCatching { f.readBytes() }.getOrNull() }
        val bytes = downloadBytes(url) ?: return null
        runCatching {
            diskFile(url)?.let { f ->
                // Write to a temp file and rename, so a crash mid-write cannot leave a partial cache entry.
                val tmp = File(f.parentFile, f.name + ".tmp")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(f)) {
                    f.delete()
                    if (!tmp.renameTo(f)) tmp.delete()
                }
                pruneDisk()
            }
        }
        return bytes
    }

    fun downloadBytes(url: String): ByteArray? {
        if (!url.startsWith("https://")) return null
        return runCatching {
            val conn = URL(url).openConnection() as HttpsURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 12000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "RustifyMobile/0.2.6")
            try {
                if (conn.responseCode !in 200..299) return null
                if (conn.contentLengthLong > MAX_IMAGE_BYTES) return null
                val out = java.io.ByteArrayOutputStream()
                conn.inputStream.use { input ->
                    val buf = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_IMAGE_BYTES) return null
                        out.write(buf, 0, n)
                    }
                }
                out.toByteArray()
            } finally {
                conn.disconnect()
            }
        }.getOrNull()
    }

    private fun pruneDisk() {
        val dir = cacheDir ?: return
        runCatching {
            val files = dir.listFiles() ?: return
            var total = files.sumOf { it.length() }
            if (total <= MAX_DISK_BYTES) return
            for (f in files.sortedBy { it.lastModified() }) {
                if (total <= MAX_DISK_BYTES) break
                total -= f.length()
                f.delete()
            }
        }
    }

    private const val MAX_IMAGE_BYTES = 6L * 1024 * 1024
    private const val MAX_DISK_BYTES = 48L * 1024 * 1024
}

/** Color helpers shared by the loader and the UI (no Android View imports). */
object Ui_Color {
    fun parse(hex: String?): Int? {
        if (hex == null || !hex.startsWith("#")) return null
        return runCatching { Color.parseColor(hex) }.getOrNull()
    }

    fun normalize(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[1] = hsv[1].coerceAtLeast(0.48f)
        hsv[2] = hsv[2].coerceIn(0.62f, 0.96f)
        return Color.HSVToColor(hsv)
    }

    fun fromSeed(seed: String): Int {
        var h = 0
        for (c in seed) h = h * 31 + c.code
        val hue = ((h % 360) + 360) % 360
        return Color.HSVToColor(floatArrayOf(hue.toFloat(), 0.62f, 0.86f))
    }
}
