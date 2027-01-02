package io.github.twinighted.rustifymobile.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.os.PowerManager
import android.os.SystemClock
import android.view.View
import io.github.twinighted.rustifymobile.RustifyApp
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.ImageLoader
import io.github.twinighted.rustifymobile.core.SongPalette
import io.github.twinighted.rustifymobile.core.SpyLogger

/**
 * Optional moving song-colour light around the dock bar, mini player and each
 * dock icon outline. It draws one soft travelling sweep along each outline,
 * crossfades colours when the track changes, pauses when hidden or no song
 * plays, and runs at half speed while battery saver is on. Default off, so it
 * adds no draw cost unless the user turns it on.
 */
object DockGlow {
    private const val FADE_MS = 420L

    private const val SLOTS = 8
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val matrix = Matrix()
    private val shaders = arrayOfNulls<SweepGradient>(SLOTS)
    private val slotC1 = IntArray(SLOTS)
    private val slotC2 = IntArray(SLOTS)
    private val slotAlpha = FloatArray(SLOTS) { -1f }
    private val slotCx = FloatArray(SLOTS) { Float.NaN }
    private val slotCy = FloatArray(SLOTS) { Float.NaN }

    private var phase = 0.0
    private var lastMs = 0L
    private var lastPrepareMs = 0L
    private var lastAccent = 0
    private var frameOpacity = 0f
    private var lastTrackKey = ""
    private var paletteKey = ""
    private var palette: SongPalette? = null
    private var paletteCheckMs = 0L
    private var target1 = 0
    private var target2 = 0
    private var from1 = 0
    private var from2 = 0
    private var shown1 = 0
    private var shown2 = 0
    private var fadeStartMs = 0L
    private var logFrameToken = -1L
    private var logFrameNs = 0L
    private var logFrameOutlines = 0
    private var lastSaverLogged: Boolean? = null

    private var powerManager: PowerManager? = null
    private var powerContext: Context? = null

    /** Draws the moving light along [rect] with rounded corners of [radius]. */
    fun draw(canvas: Canvas, rect: RectF, radius: Float, dm: Float, accent: Int, view: View, slot: Int) {
        val s = AppState.settings
        if (!s.animations) {
            SpyLogger.noteFeatureSkip("glow", "animations_off")
            flushLogFrame()
            return
        }
        if (!s.dockGlow) {
            SpyLogger.noteFeatureSkip("glow", "off")
            flushLogFrame()
            return
        }
        if (!BpmPulse.isRunning || !RenderGate.effectsAllowed(view) || !view.isShown) {
            SpyLogger.noteFeatureSkip("glow", if (!RenderGate.effectsAllowed(view) || !view.isShown) RenderGate.skipReason(view) else "no_song_or_paused")
            lastMs = 0L
            lastPrepareMs = 0L
            flushLogFrame()
            return
        }
        if (rect.width() <= 1f || rect.height() <= 1f) return
        val drawStart = System.nanoTime()
        // All outlines of one view draw in the same millisecond: advance phase,
        // palette and battery state once per frame, then reuse them.
        val now = SystemClock.elapsedRealtime()
        if (now != lastPrepareMs || accent != lastAccent) {
            lastPrepareMs = now
            lastAccent = accent
            val dt = if (lastMs == 0L) 0.0 else ((now - lastMs).coerceIn(0L, 50L)) / 1000.0
            lastMs = now
            val saver = isBatterySaver(view.context)
            if (lastSaverLogged != saver) {
                lastSaverLogged = saver
                SpyLogger.event("GLOW", "state saver=${if (saver) 1 else 0} speed=${s.dockGlowSpeed} opacity=${s.dockGlowOpacity} enabled=1 screen=${SpyLogger.currentScreen ?: "?"}")
            }
            val speed = s.dockGlowSpeed.coerceIn(0f, 1f)
            val cyclesPerSec = (0.035f + speed * 0.22f) * (if (saver) 0.5f else 1f)
            phase = (phase + dt * cyclesPerSec) % 1.0
            updateColors(view.context, accent, now)
            frameOpacity = (0.18f + 0.82f * s.dockGlowOpacity.coerceIn(0f, 1f)).coerceIn(0f, 1f)
        }
        if (shown1 == 0) return
        val opacity = frameOpacity
        val cx = rect.centerX()
        val cy = rect.centerY()
        val i = slot.coerceIn(0, SLOTS - 1)
        var sweep = shaders[i]
        if (sweep == null || slotC1[i] != shown1 || slotC2[i] != shown2 || slotAlpha[i] != opacity ||
            slotCx[i] != cx || slotCy[i] != cy) {
            slotC1[i] = shown1
            slotC2[i] = shown2
            slotAlpha[i] = opacity
            slotCx[i] = cx
            slotCy[i] = cy
            sweep = SweepGradient(
                cx, cy,
                intArrayOf(
                    Color.TRANSPARENT,
                    Ui.withAlpha(shown1, 0.85f * opacity),
                    Ui.withAlpha(shown2, opacity),
                    Ui.withAlpha(shown1, 0.30f * opacity),
                    Color.TRANSPARENT,
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 0.10f, 0.19f, 0.30f, 0.40f, 1f)
            )
            shaders[i] = sweep
        }
        matrix.setRotate((phase * 360.0).toFloat(), cx, cy)
        sweep.setLocalMatrix(matrix)
        stroke.shader = sweep
        // Soft wide halo plus a thin bright core: two strokes, no extra blur pass.
        stroke.strokeWidth = 5.0f * dm
        stroke.alpha = (150f * opacity).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(rect, radius, radius, stroke)
        stroke.strokeWidth = 1.8f * dm
        stroke.alpha = 255
        canvas.drawRoundRect(rect, radius, radius, stroke)
        stroke.shader = null
        val drawNs = (System.nanoTime() - drawStart).coerceAtLeast(0L)
        val token = SpyLogger.currentFrameToken()
        if (token != logFrameToken) {
            flushLogFrame()
            logFrameToken = token
        }
        logFrameNs += drawNs
        logFrameOutlines++
    }

    fun flushLogFrameNow() = flushLogFrame()

    private fun flushLogFrame() {
        if (logFrameNs > 0L) {
            SpyLogger.noteGlowFrame(logFrameNs, logFrameOutlines)
            logFrameNs = 0L
            logFrameOutlines = 0
        }
    }

    private fun updateColors(context: Context, accent: Int, now: Long) {
        val app = context.applicationContext as? RustifyApp
        val track = app?.controller?.state?.track
        val key = track?.let { it.id.ifEmpty { it.uri } }.orEmpty()
        if (key != paletteKey) {
            paletteKey = key
            palette = null
            paletteCheckMs = 0L
        }
        if (palette == null && track != null && now - paletteCheckMs >= 300L) {
            paletteCheckMs = now
            palette = runCatching { ImageLoader.paletteFor(track) }.getOrNull()
        }
        val pal = palette
        val fallback = BpmPulse.pulseColor(accent)
        val c1 = pal?.dominant ?: fallback
        val c2 = pal?.accent ?: c1
        if (shown1 == 0) {
            target1 = c1; target2 = c2
            from1 = c1; from2 = c2
            shown1 = c1; shown2 = c2
            lastTrackKey = key
            fadeStartMs = now - FADE_MS
            return
        }
        if (key != lastTrackKey) {
            lastTrackKey = key
            from1 = shown1; from2 = shown2
            target1 = c1; target2 = c2
            fadeStartMs = now
        } else if (c1 != target1 || c2 != target2) {
            // The cover palette can finish loading just after the track change.
            from1 = shown1; from2 = shown2
            target1 = c1; target2 = c2
            fadeStartMs = now
        }
        val t = ((now - fadeStartMs).toFloat() / FADE_MS.toFloat()).coerceIn(0f, 1f)
        shown1 = Ui.mix(from1, target1, t)
        shown2 = Ui.mix(from2, target2, t)
    }

    private fun isBatterySaver(context: Context): Boolean {
        val app = context.applicationContext
        if (powerContext !== app) {
            powerContext = app
            powerManager = app.getSystemService(Context.POWER_SERVICE) as? PowerManager
        }
        return runCatching { powerManager?.isPowerSaveMode == true }.getOrDefault(false)
    }
}
