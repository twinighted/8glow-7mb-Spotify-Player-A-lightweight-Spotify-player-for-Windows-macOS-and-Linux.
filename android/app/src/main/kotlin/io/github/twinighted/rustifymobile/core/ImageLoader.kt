package io.github.twinighted.rustifymobile.core

import android.content.Context
import android.content.SharedPreferences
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
 *
 * It also extracts a small song palette (dominant colour, second accent, dark
 * base) from the playing song's artwork on the phone and caches it per art URL.
 */
object ImageLoader {
    private val main = Handler(Looper.getMainLooper())
    private val paletteLock = Any()
    private val executor = Executors.newFixedThreadPool(2) { r -> Thread(r, "rustify-art").apply { isDaemon = true } }
    private val memory = object : LruCache<String, Bitmap>(MAX_MEM_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }
    private val palettes = ConcurrentHashMap<String, SongPalette>()
    private var prefs: SharedPreferences? = null
    private var cacheDir: File? = null
    private val inFlight = HashMap<String, MutableList<(Bitmap?) -> Unit>>()
    private val inFlightPalette = HashSet<String>()
    private val evictedUrls = LinkedHashSet<String>()
    private val lock = Any()
    private val hashCache = ConcurrentHashMap<String, String>()

    fun init(context: Context, dir: File) {
        cacheDir = File(dir, "art").apply { mkdirs() }
        prefs = context.applicationContext.getSharedPreferences("rustify_palettes", Context.MODE_PRIVATE)
    }

    /**
     * Evicts cached artwork when Android reports memory pressure. The LRU only
     * holds bitmaps that are not needed right now, and eviction never recycles a
     * bitmap that a visible view might still draw (the GC frees it safely).
     */
    @Suppress("DEPRECATION")
    fun onTrimMemory(level: Int) {
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_COMPLETE) {
            memory.evictAll()
        } else if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            memory.trimToSize(memory.size() / 2)
        }
    }

    /** Drops memory bitmaps for artwork URLs that left the player queue. Palettes stay. */
    fun evictUrls(urls: Collection<String>) {
        if (urls.isEmpty()) return
        runCatching {
            val clean = urls.filter { it.isNotEmpty() }
            val prefixes = clean.map { "$it|" }
            if (prefixes.isEmpty()) return
            // Remember evicted URLs so a decode already in flight cannot put the
            // bitmap back into the LRU after the song leaves the queue. The check
            // and the put share this lock, so eviction and caching cannot race.
            synchronized(lock) {
                for (u in clean) {
                    evictedUrls.add(u)
                    if (evictedUrls.size > EVICTED_MARKER_LIMIT) {
                        evictedUrls.remove(evictedUrls.iterator().next())
                    }
                }
                val keys = memory.snapshot().keys.filter { key -> prefixes.any { key.startsWith(it) } }
                for (key in keys) memory.remove(key)
                inFlightPalette.removeAll { key -> prefixes.any { key.startsWith(it) } }
            }
        }
    }

    /** Clears only artwork memory and disk files; palettes and saved songs stay. */
    fun clearArtworkCache(): Long {
        memory.evictAll()
        var freed = 0L
        runCatching {
            cacheDir?.listFiles()?.forEach { f ->
                freed += f.length()
                f.delete()
            }
        }
        return freed
    }

    /** Clears all in-memory and on-disk artwork plus the saved song palettes. Returns freed bytes. */
    fun clearCache(): Long {
        SpyLogger.event("CACHE", "kind=art clear_request note=log_files_untouched")
        memory.evictAll()
        palettes.clear()
        softGlows.clear()
        var freed = 0L
        runCatching {
            cacheDir?.listFiles()?.forEach { f ->
                freed += f.length()
                f.delete()
            }
        }
        runCatching {
            val p = prefs ?: return@runCatching
            val counts = p.all.values.sumOf { it.toString().length.toLong() }
            p.edit().clear().apply()
            freed += counts
        }
        return freed
    }

    fun get(url: String, targetPx: Int, cb: (Bitmap?) -> Unit) = getInternal(url, targetPx, false, cb)

    /**
     * Shared bitmap loader. [wantPalette] is true only for the playing song: extracting
     * a 40x40 colour palette for every list thumbnail and avatar wasted CPU on each image.
     */
    private fun getInternal(url: String, targetPx: Int, wantPalette: Boolean, cb: (Bitmap?) -> Unit, trackHash: Int = 0) {
        if (url.isEmpty()) {
            SpyLogger.noteCache("art", false, "reason=no_url targetPx=$targetPx")
            cb(null)
            return
        }
        val key = "$url|$targetPx"
        val cachedBmp = memory.get(key)
        if (cachedBmp != null && (!wantPalette || palettes[url] != null)) {
            SpyLogger.noteCache("art", true, "tier=memory targetPx=$targetPx")
            cb(cachedBmp)
            return
        }
        SpyLogger.noteCache("art", false, "tier=memory targetPx=$targetPx")
        imageDecodeLog(url, targetPx)
        val ready: Boolean
        synchronized(lock) {
            if (wantPalette) inFlightPalette.add(key)
            // A request for this URL means the song is in the queue again, including
            // a request that joins a decode that is already in flight.
            evictedUrls.remove(url)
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
            val bmp = memory.get(key) ?: runCatching { load(key, url, targetPx, trackHash) }.getOrNull()
            if (bmp != null) {
                synchronized(lock) {
                    if (url !in evictedUrls) memory.put(key, bmp)
                }
            }
            val callbacks: List<(Bitmap?) -> Unit>
            val paletteNeeded: Boolean
            synchronized(lock) {
                callbacks = inFlight.remove(key) ?: emptyList()
                paletteNeeded = bmp != null && inFlightPalette.remove(key)
            }
            if (paletteNeeded) {
                synchronized(paletteLock) {
                    if (palettes[url] == null) runCatching {
                        val pAt = android.os.SystemClock.elapsedRealtime()
                        val pal = extractPalette(url, bmp!!)
                        SpyLogger.event("ART", "palette_extract ms=${android.os.SystemClock.elapsedRealtime() - pAt} ok=true dominant=${Integer.toHexString(pal.dominant)} cacheSize=${palettes.size}")
                    }.onFailure { SpyLogger.warn("ART", "palette_extract ok=false fallback=neutral") }
                }
            }
            main.post { for (c in callbacks) c(bmp) }
        }
    }

    /** Saved palette for this song, or the neutral palette when its art URL is known but empty? */
    fun paletteFor(track: Track): SongPalette? {
        val url = track.artUrl
        if (url.isEmpty()) return SongPalette.NEUTRAL
        palettes[url]?.let { return it }
        val p = prefs ?: return null
        val raw = p.getString(hashKey(url), null) ?: return null
        val a = raw.indexOf(',')
        if (a <= 0) return null
        val b = raw.indexOf(',', a + 1)
        if (b <= a + 1 || raw.indexOf(',', b + 1) >= 0) return null
        val v0 = raw.substring(0, a).toLongOrNull() ?: return null
        val v1 = raw.substring(a + 1, b).toLongOrNull() ?: return null
        val v2 = raw.substring(b + 1).toLongOrNull() ?: return null
        if (v0 !in 0..0xFFFFFFFFL || v1 !in 0..0xFFFFFFFFL || v2 !in 0..0xFFFFFFFFL) return null
        val pal = SongPalette(v0.toInt(), v1.toInt(), v2.toInt())
        palettes[url] = pal
        return pal
    }

    /** Palette extraction entry for a playing song. Calls back on the main thread. */
    fun warmPalette(track: Track, cb: (SongPalette?) -> Unit) {
        paletteFor(track)?.let { cb(it); return }
        val url = track.artUrl
        if (url.isEmpty()) {
            cb(SongPalette.NEUTRAL)
            return
        }
        // Decode at a small size and extract the palette once on the worker thread.
        getInternal(url, 128, true, { _ -> cb(paletteFor(track)) }, track.id.hashCode())
    }

    /** Main accent for the playing song. Never invents green for an artwork. */
    fun accentFor(track: Track): Int {
        paletteFor(track)?.let { return it.dominant }
        // Palette not extracted yet: use a neutral tone, never green, so the wash
        // switches to the real palette as soon as the artwork is read.
        return SongPalette.NEUTRAL.dominant
    }

    private val softGlows = java.util.concurrent.ConcurrentHashMap<String, Int>()

    /**
     * Soft, not neon song-palette colour for the thumbnail glow and every pulse
     * outline. Cached per track artwork; neutral fallback when there is no art.
     */
    fun pulseColorFor(track: Track?): Int {
        if (track == null) return soften(SongPalette.NEUTRAL.dominant)
        val key = track.artUrl.ifEmpty { "_neutral" }
        softGlows[key]?.let { return it }
        // paletteFor also reads the saved prefs palette, so a cached song still gets its colour.
        val pal = paletteFor(track) ?: return soften(SongPalette.NEUTRAL.dominant)
        val soft = soften(pal.dominant)
        softGlows[key] = soft
        return soft
    }

    /** Lowers saturation and lifts the colour a little so the glow stays soft and clean. */
    private fun soften(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[1] = (hsv[1] * 0.78f).coerceIn(0f, 0.72f)
        hsv[2] = (hsv[2] * 0.94f + 0.06f).coerceIn(0.35f, 0.92f)
        val soft = Color.HSVToColor(hsv)
        // A small white lift keeps the glow gentle on black.
        return Color.rgb(
            (Color.red(soft) + (255 - Color.red(soft)) * 10 / 100).coerceIn(0, 255),
            (Color.green(soft) + (255 - Color.green(soft)) * 10 / 100).coerceIn(0, 255),
            (Color.blue(soft) + (255 - Color.blue(soft)) * 10 / 100).coerceIn(0, 255)
        )
    }

    private fun hashKey(url: String): String {
        hashCache[url]?.let { return it }
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
        val hex = "0123456789abcdef"
        val out = CharArray(32)
        for (i in 0 until 16) {
            val v = digest[i].toInt() and 0xFF
            out[i * 2] = hex[v ushr 4]
            out[i * 2 + 1] = hex[v and 0x0F]
        }
        val key = String(out)
        if (hashCache.size > 4096) hashCache.clear()
        hashCache[url] = key
        return key
    }

    private fun savePalette(url: String, pal: SongPalette) {
        palettes[url] = pal
        softGlows.remove(url)
        val p = prefs ?: return
        runCatching {
            if (p.all.size > 400) p.edit().clear().apply()
            p.edit().putString(hashKey(url), "${pal.dominant},${pal.accent},${pal.base}").apply()
        }
    }

    /** Extracts dominant, second accent and dark base colours from one small bitmap. */
    private fun extractPalette(url: String, bmp: Bitmap): SongPalette {
        val size = 40
        val small = Bitmap.createScaledBitmap(bmp, size, size, true)
        val pixels = IntArray(size * size)
        small.getPixels(pixels, 0, size, 0, 0, size, size)
        if (small !== bmp) small.recycle()

        val bins = 18
        val hueW = DoubleArray(bins)
        val hueR = DoubleArray(bins)
        val hueG = DoubleArray(bins)
        val hueB = DoubleArray(bins)
        val hueCount = IntArray(bins)
        var sumR = 0.0; var sumG = 0.0; var sumB = 0.0
        var lumSum = 0.0; var satSum = 0.0; var valSum = 0.0
        var colorfulPixels = 0
        val hsv = FloatArray(3)
        for (c in pixels) {
            if (Color.alpha(c) < 128) continue
            val r = Color.red(c); val g = Color.green(c); val b = Color.blue(c)
            sumR += r; sumG += g; sumB += b
            Color.colorToHSV(c, hsv)
            val h = hsv[0]; val s = hsv[1]; val v = hsv[2]
            lumSum += (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255.0
            satSum += s; valSum += v
            if (s >= 0.16f && v >= 0.08f) {
                colorfulPixels++
                val bin = ((h / 20f).toInt().coerceIn(0, bins - 1))
                val w = s * (0.30f + v * 0.70f)
                hueW[bin] += w.toDouble()
                hueR[bin] += r * w
                hueG[bin] += g * w
                hueB[bin] += b * w
                hueCount[bin]++
            }
        }
        val count = pixels.size.coerceAtLeast(1)
        val avgR = (sumR / count).toInt().coerceIn(0, 255)
        val avgG = (sumG / count).toInt().coerceIn(0, 255)
        val avgB = (sumB / count).toInt().coerceIn(0, 255)
        val avgColor = Color.rgb(avgR, avgG, avgB)
        val avgLum = lumSum / count
        val avgSat = satSum / count
        val avgVal = valSum / count
        val darkArt = avgLum < 0.15 || avgVal < 0.24f

        // Rank hue bins by weight without sorting a list each time.
        var best = -1
        var bestW = 0.0
        for (b in 0 until bins) {
            if (hueW[b] > bestW) {
                bestW = hueW[b]
                best = b
            }
        }

        val dominant: Int
        var accent: Int
        if (best >= 0 && colorfulPixels >= (pixels.size * 0.06).toInt() && hueW[best] > 0.4) {
            dominant = binColor(hueR[best] / hueW[best], hueG[best] / hueW[best], hueB[best] / hueW[best], darkArt)
            // Second accent: the strongest other hue far enough from the first.
            var secondBin = -1
            var secondW = 0.0
            for (b in 0 until bins) {
                if (b == best || hueW[b] <= 0.0 || hueCount[b] < 3) continue
                val dist = Math.abs(b - best)
                val hueDist = Math.min(dist, bins - dist) * 20
                if (hueDist >= 30 && hueW[b] > secondW) {
                    secondW = hueW[b]
                    secondBin = b
                }
            }
            val second = if (secondBin >= 0) {
                val b = secondBin
                binColor(hueR[b] / hueW[b], hueG[b] / hueW[b], hueB[b] / hueW[b], false)
            } else null
            accent = second ?: vary(dominant, 28f, if (darkArt) 1.55f else 1.18f, 1.15f)
        } else {
            // Monochrome / dark artwork: keep its own feel instead of forcing a colour.
            dominant = shadeNeutral(avgColor, avgSat.toFloat(), darkArt)
            accent = vary(dominant, 18f, 1.28f, 1.05f)
        }
        if (darkArt) accent = lightenForAccent(accent)
        val base = darkBase(dominant, darkArt)
        val pal = SongPalette(dominant, accent, base)
        savePalette(url, pal)
        return pal
    }

    private fun binColor(r: Double, g: Double, b: Double, darkArt: Boolean): Int {
        val c = Color.rgb(r.toInt().coerceIn(0, 255), g.toInt().coerceIn(0, 255), b.toInt().coerceIn(0, 255))
        if (!darkArt) return c
        val hsv = FloatArray(3)
        Color.colorToHSV(c, hsv)
        hsv[1] = hsv[1].coerceAtMost(0.65f)
        hsv[2] = hsv[2].coerceIn(0.28f, 0.48f)
        return Color.HSVToColor(hsv)
    }

    private fun shadeNeutral(avg: Int, avgSat: Float, darkArt: Boolean): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(avg, hsv)
        hsv[1] = hsv[1].coerceAtMost(0.30f)
        hsv[2] = if (darkArt) hsv[2].coerceIn(0.16f, 0.32f) else hsv[2].coerceIn(0.42f, 0.88f)
        return Color.HSVToColor(hsv)
    }

    private fun vary(color: Int, hueShift: Float, valueMul: Float, satMul: Float): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[0] = (hsv[0] + hueShift + 360f) % 360f
        hsv[1] = (hsv[1] * satMul).coerceIn(0f, 0.85f)
        hsv[2] = (hsv[2] * valueMul).coerceIn(0f, 0.95f)
        return Color.HSVToColor(hsv)
    }

    private fun lightenForAccent(color: Int): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[1] = hsv[1].coerceAtLeast(0.35f).coerceAtMost(0.78f)
        hsv[2] = hsv[2].coerceIn(0.62f, 0.88f)
        return Color.HSVToColor(hsv)
    }

    private fun darkBase(dominant: Int, darkArt: Boolean): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(dominant, hsv)
        // Dark smoky base: keeps the artwork's hue so pink stays pink and dark stays charcoal.
        hsv[1] = (hsv[1] * 0.50f).coerceIn(0f, 0.55f)
        hsv[2] = if (darkArt) 0.055f else 0.105f
        return Color.HSVToColor(hsv)
    }

    private fun load(key: String, url: String, targetPx: Int, trackHash: Int = 0): Bitmap? {
        val t0 = android.os.SystemClock.elapsedRealtime()
        val bytes = readSource(url, trackHash) ?: run {
            SpyLogger.warn("IMAGE", "load_failed url=${safeUrl(url)} targetPx=$targetPx ms=${android.os.SystemClock.elapsedRealtime() - t0}")
            SpyLogger.artFailure(url, "read_or_network_failed", targetPx, trackHash)
            return null
        }
        val readMs = android.os.SystemClock.elapsedRealtime() - t0
        val decAt = android.os.SystemClock.elapsedRealtime()
        decode(bytes, targetPx)?.let {
            SpyLogger.event("IMAGE", "decode url=${safeUrl(url)} bytes=${bytes.size} targetPx=$targetPx shown=${it.width}x${it.height} readMs=$readMs decodeMs=${android.os.SystemClock.elapsedRealtime() - decAt}")
            return it
        }
        // A truncated cache file fails to decode: drop it and fetch once more.
        if (url.startsWith("https://")) {
            diskFile(url)?.delete()
            val fresh = readSource(url, trackHash) ?: run {
                SpyLogger.artFailure(url, "decode_retry_read_failed", targetPx, trackHash)
                return null
            }
            return decode(fresh, targetPx) ?: run {
                SpyLogger.artFailure(url, "decode_failed", targetPx, trackHash)
                null
            }
        }
        SpyLogger.artFailure(url, "decode_failed", targetPx, trackHash)
        return null
    }

    private fun safeUrl(url: String): String = url.substringBefore('?').substringBefore('#').take(140)

    private fun imageDecodeLog(url: String, targetPx: Int) {
        // Decode timing is logged inside load(); this marks the requested shown size for cache analysis.
        if (targetPx > 0) SpyLogger.event("IMAGE", "request url=${safeUrl(url)} targetPx=$targetPx")
    }

    private fun decode(bytes: ByteArray, targetPx: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        // Pick the smallest power-of-two sample that still covers the display size.
        var sample = 1
        if (targetPx > 0) {
            val longest = maxOf(bounds.outWidth, bounds.outHeight)
            while (longest / (sample * 2) >= targetPx) sample *= 2
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.RGB_565
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts) ?: return null
        if (targetPx <= 0) return decoded
        // inSampleSize only halves in powers of two, so finish with one exact display-size
        // scale-down. This keeps small views (thumb 96 px, mini 160 px) from holding a
        // 2x larger bitmap in the heap, which is the biggest native/RAM cost.
        val crop = targetPx.coerceIn(32, MAX_ART_DIMEN_PX)
        val longest = maxOf(decoded.width, decoded.height)
        if (longest <= crop + (crop / 8)) return decoded
        val ratio = crop.toFloat() / longest.toFloat()
        val nw = (decoded.width * ratio).toInt().coerceAtLeast(1)
        val nh = (decoded.height * ratio).toInt().coerceAtLeast(1)
        val scaled = runCatching { Bitmap.createScaledBitmap(decoded, nw, nh, true) }.getOrNull() ?: return decoded
        if (scaled !== decoded) decoded.recycle()
        return scaled
    }

    private fun diskFile(url: String): File? {
        val dir = cacheDir ?: return null
        val digest = hashKey(url)
        return File(dir, digest)
    }

    private fun readSource(url: String, trackHash: Int = 0): ByteArray? {
        if (url.startsWith("file://") || url.startsWith("/")) {
            val path = if (url.startsWith("file://")) url.removePrefix("file://") else url
            val f = File(path)
            return if (f.exists() && f.length() in 1..MAX_IMAGE_BYTES) runCatching { f.readBytes() }.getOrNull() else null
        }
        if (!url.startsWith("https://")) return null
        diskFile(url)?.takeIf { it.exists() && it.length() > 0 }?.let { f -> return runCatching { f.readBytes() }.getOrNull() }
        val bytes = downloadBytes(url, trackHash) ?: return null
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

    fun downloadBytes(url: String, trackHash: Int = 0): ByteArray? {
        if (!url.startsWith("https://")) return null
        val t0 = android.os.SystemClock.elapsedRealtime()
        val parsed = runCatching { URL(url) }.getOrNull()
        val host = parsed?.host ?: "unknown"
        val path = (parsed?.path ?: "").take(140)
        return runCatching {
            val conn = URL(url).openConnection() as HttpsURLConnection
            conn.connectTimeout = 8000
            conn.readTimeout = 12000
            conn.instanceFollowRedirects = true
            conn.setRequestProperty("User-Agent", "RustifyMobile/0.2.9.6")
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    SpyLogger.network(host, path, "GET", code, 0L, 0L, android.os.SystemClock.elapsedRealtime() - t0, kind = "art", error = "http_$code")
                    SpyLogger.artFailure(url, "http_$code", 0, trackHash)
                    return null
                }
                if (conn.contentLengthLong > MAX_IMAGE_BYTES) {
                    SpyLogger.warn("IMAGE", "download_too_large host=$host path=$path bytes=${conn.contentLengthLong}")
                    SpyLogger.artFailure(url, "too_large", 0, trackHash)
                    return null
                }
                val declared = conn.contentLengthLong
                val out = java.io.ByteArrayOutputStream(
                    if (declared in 1..MAX_IMAGE_BYTES) declared.toInt() else 16 * 1024
                )
                conn.inputStream.use { input ->
                    val buf = ByteArray(16 * 1024)
                    var total = 0
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_IMAGE_BYTES) {
                            SpyLogger.artFailure(url, "too_large_stream", 0, trackHash)
                            return null
                        }
                        out.write(buf, 0, n)
                    }
                }
                val result = out.toByteArray()
                SpyLogger.network(host, path, "GET", code, 0L, result.size.toLong(), android.os.SystemClock.elapsedRealtime() - t0, kind = "art")
                result
            } finally {
                conn.disconnect()
            }
        }.onFailure {
            SpyLogger.artFailure(url, "network_exception", 0, trackHash)
            SpyLogger.error("IMAGE", "download_failed host=$host path=$path ms=${android.os.SystemClock.elapsedRealtime() - t0}", it)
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
    private const val MAX_MEM_BYTES = 6 * 1024 * 1024
    private const val MAX_ART_DIMEN_PX = 1024
    private const val EVICTED_MARKER_LIMIT = 512
}

/** Palette of the playing song: dominant colour, second accent and dark base. */
data class SongPalette(val dominant: Int, val accent: Int, val base: Int) {
    companion object {
        val NEUTRAL = SongPalette(0xFF3A3F47.toInt(), 0xFF8C93A0.toInt(), 0xFF101216.toInt())
    }
}
