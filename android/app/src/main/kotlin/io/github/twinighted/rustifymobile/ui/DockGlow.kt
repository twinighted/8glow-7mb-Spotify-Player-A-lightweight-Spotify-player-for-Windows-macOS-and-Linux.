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

/**
 * Optional full-rim song-colour glow around the dock pill only. The whole outer
 * outline glows at once as one continuous rim, including the rounded ends, and
 * its colours drift and travel around the full rim. It pauses when hidden, in
 * the background or the screen is off, does not run when no song plays, and
 * runs at half speed while battery saver is on. Default off.
 */
object DockGlow {
    private const val FADE_MS = 420L

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val matrix = Matrix()
    private var shader: SweepGradient? = null
    private var shaderC1 = 0
    private var shaderC2 = 0
    private var shaderOpacity = -1f
    private var shaderCx = Float.NaN
    private var shaderCy = Float.NaN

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

    private var powerManager: PowerManager? = null
    private var powerContext: Context? = null

    /** Draws the full continuous rim around the dock [rect] with rounded corners of [radius]. */
    fun draw(canvas: Canvas, rect: RectF, radius: Float, dm: Float, accent: Int, view: View) {
        val s = AppState.settings
        if (!s.animations || !s.dockGlow) return
        if (!BpmPulse.isRunning || !RenderGate.effectsAllowed(view) || !view.isShown) {
            lastMs = 0L
            lastPrepareMs = 0L
            return
        }
        if (rect.width() <= 1f || rect.height() <= 1f) return
        val now = SystemClock.elapsedRealtime()
        if (now != lastPrepareMs || accent != lastAccent) {
            lastPrepareMs = now
            lastAccent = accent
            val dt = if (lastMs == 0L) 0.0 else ((now - lastMs).coerceIn(0L, 50L)) / 1000.0
            lastMs = now
            val saver = isBatterySaver(view.context)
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
        if (shader == null || shaderC1 != shown1 || shaderC2 != shown2 || shaderOpacity != opacity ||
            shaderCx != cx || shaderCy != cy) {
            shaderC1 = shown1
            shaderC2 = shown2
            shaderOpacity = opacity
            shaderCx = cx
            shaderCy = cy
            val mid12 = Ui.mix(shown1, shown2, 0.5f)
            val mid21 = Ui.mix(shown2, shown1, 0.5f)
            shader = SweepGradient(
                cx, cy,
                intArrayOf(
                    Ui.withAlpha(shown1, opacity),
                    Ui.withAlpha(mid12, opacity),
                    Ui.withAlpha(shown2, opacity),
                    Ui.withAlpha(mid21, opacity),
                    Ui.withAlpha(shown1, opacity)
                ),
                floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f)
            )
        }
        val sweep = shader ?: return
        matrix.setRotate((phase * 360.0).toFloat(), cx, cy)
        sweep.setLocalMatrix(matrix)
        stroke.shader = sweep
        // Soft wide halo plus a thin bright core: the whole rim glows together.
        stroke.strokeWidth = 5.0f * dm
        stroke.alpha = (150f * opacity).toInt().coerceIn(0, 255)
        canvas.drawRoundRect(rect, radius, radius, stroke)
        stroke.strokeWidth = 1.8f * dm
        stroke.alpha = 255
        canvas.drawRoundRect(rect, radius, radius, stroke)
        stroke.shader = null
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
