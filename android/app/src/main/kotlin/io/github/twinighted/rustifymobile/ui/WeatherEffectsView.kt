package io.github.twinighted.rustifymobile.ui

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.Choreographer
import android.view.View
import io.github.twinighted.rustifymobile.core.Settings
import java.util.Random
import java.util.WeakHashMap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Configuration for the falling weather overlay. It is copied from Settings by
 * MainActivity; all values are plain data so the view is cheap to update.
 */
data class WeatherConfig(
    val shader: Boolean = false,
    val type: String = "off", // off, sakura, rain, stars, wind, snow, fireflies, bubbles
    val sakuraTree: Boolean = true,
    val direction: String = "top", // top or side
    val speed: Float = 1f,
    val opacity: Float = 0.85f,
    val intensity: Float = 0.6f,
    val wetGlass: Boolean = true,
    val pile: Boolean = true,
    val lightning: Boolean = true,
    val sunMoon: Boolean = true,
    val fog: Boolean = true,
    val songPetals: Boolean = true,
    val rainStyle: String = "classic", // classic or sticky (drops ride glass buttons)
    val vfxMode: String = "normal",
    // Per-effect switches for layers drawn over the player.
    val fxRain: Boolean = true,
    val fxMoon: Boolean = true,
    val fxSun: Boolean = true,
    val fxBubbles: Boolean = true,
    val fxSnow: Boolean = true,
    val fxLightning: Boolean = true,
    val fxFog: Boolean = true,
    val fxWetGlass: Boolean = true
)

/** Builds the weather overlay configuration from saved Settings. */
fun weatherConfigFrom(s: Settings): WeatherConfig = WeatherConfig(
    shader = s.weatherShader,
    type = s.weatherType,
    sakuraTree = s.weatherSakuraTree,
    direction = s.weatherDirection,
    speed = s.weatherSpeed,
    opacity = s.weatherOpacity,
    intensity = s.weatherIntensity,
    // The per-effect overlay switches are the single source of truth. Legacy
    // weather_* fields stay only so old saved settings still load.
    wetGlass = s.fxWetGlass,
    pile = s.weatherPile,
    lightning = s.fxLightning,
    sunMoon = s.fxSun || s.fxMoon,
    fog = s.fxFog,
    songPetals = s.weatherSongPetals,
    rainStyle = s.rainStyle,
    vfxMode = s.glassVfxMode,
    fxRain = s.fxRain,
    fxMoon = s.fxMoon,
    fxSun = s.fxSun,
    fxBubbles = s.fxBubbles,
    fxSnow = s.fxSnow,
    fxLightning = s.fxLightning,
    fxFog = s.fxFog,
    fxWetGlass = s.fxWetGlass
)

/**
 * A glass view can report its visible face (without glow padding) so weather
 * drops rest on the pill or switch face, not under it.
 */
interface GlassSurface {
    fun surfaceBounds(out: RectF): Boolean
}

/** One reusable entry in the live surface list. */
class SurfaceEntry {
    var view: View? = null
    val bounds = RectF()
    val rect = RectF()
}

/**
 * Glass views (round buttons, pills and the tab bar) register themselves here.
 * The weather overlay reads their current window rectangles every frame while
 * resting is on, so drops ride smoothly with buttons while a list scrolls.
 */
object EffectSurfaces {
    private val refs = WeakHashMap<View, Boolean>()
    private val loc = IntArray(2)

    fun register(view: View) {
        synchronized(refs) { refs[view] = true }
    }

    fun unregister(view: View) {
        synchronized(refs) { refs.remove(view) }
    }

    /** Fills [out] with visible surfaces in window coordinates, reusing entries. */
    fun collect(out: ArrayList<SurfaceEntry>) {
        var n = 0
        synchronized(refs) {
            for (view in refs.keys) {
                if (view.width <= 0 || view.height <= 0 || !view.isAttachedToWindow || !view.isShown) continue
                while (out.size <= n) out.add(SurfaceEntry())
                val entry = out[n]
                val ok = if (view is GlassSurface) {
                    view.surfaceBounds(entry.bounds)
                } else {
                    entry.bounds.set(0f, 0f, view.width.toFloat(), view.height.toFloat())
                    true
                }
                if (!ok) continue
                view.getLocationInWindow(loc)
                entry.view = view
                entry.rect.set(
                    entry.bounds.left + loc[0],
                    entry.bounds.top + loc[1],
                    entry.bounds.right + loc[0],
                    entry.bounds.bottom + loc[1]
                )
                n++
            }
        }
        while (out.size > n) out.removeAt(out.size - 1)
    }
}

/**
 * One lightweight hardware-accelerated Canvas weather layer. It never consumes
 * touches and never creates a bitmap per particle. A single Choreographer
 * callback runs only while the effect is visible, enabled, unpaused and the
 * screen is on; paused, hidden or shader-off states remove the callback. In
 * battery saver it updates at about 30 fps.
 */
class WeatherEffectsView(context: Context) : View(context) {
    var accentProvider: () -> Int = { Color.WHITE }
    var playingProvider: () -> Boolean = { false }

    var config: WeatherConfig = WeatherConfig()
        set(value) {
            if (field == value) return
            val old = field
            field = value
            if (old.type != value.type || old.direction != value.direction ||
                old.sakuraTree != value.sakuraTree || old.shader != value.shader ||
                old.vfxMode != value.vfxMode || old.rainStyle != value.rainStyle ||
                old.fxRain != value.fxRain || old.fxBubbles != value.fxBubbles || old.fxSnow != value.fxSnow) {
                resetField()
            } else if (old.intensity != value.intensity && value.type != "off") {
                // Intensity changes the live particle count without restarting the field.
                resizeCount()
            }
            syncFrames()
            invalidate()
        }

    var paused: Boolean = true
        set(value) {
            if (field == value) return
            field = value
            if (value) stopFrames() else syncFrames()
            if (value) lastFrameNs = 0L
            invalidate()
        }

    private val dm = resources.displayMetrics.density
    private val choreographer: Choreographer by lazy { Choreographer.getInstance() }
    private val loc = IntArray(2)
    private var posted = false
    private var lastFrameNs = 0L
    private val powerManager = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private var saveMode = false
    private var saveModeCheckedAt = 0L
    private var elapsed = 0f
    private var rnd = Random(7L)
    private var fieldType = ""
    private var fieldDirection = ""
    private var fieldTree = false
    private var activeCount = 0
    private val surfaces = ArrayList<SurfaceEntry>()
    private var lightX = 0f
    private var lightY = 0f
    private var lightningNext = 7.5f
    private var lightningT = -1f
    private var shootingNext = 2.5f
    private var shootingT = -1f
    private var shootingAngle = 0.5f

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val haze = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fogPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val petalPath = Path()
    private val rectTmp = RectF()
    private var fogShader: LinearGradient? = null
    private var fogOpacityBits = 0
    private var wetShader: LinearGradient? = null
    private var wetW = 0
    private var wetH = 0
    private var sunShader: RadialGradient? = null
    private var sunShaderR = 0f
    private var fogH = 0
    private var skyShader: LinearGradient? = null
    private var skyW = 0
    private var skyH = 0
    private var skyOpacityBits = 0

    private class Particle {
        var x = 0f
        var y = 0f
        var vx = 0f
        var vy = 0f
        var size = 1f
        var rot = 0f
        var vr = 0f
        var phase = 0f
        var depth = 0.5f
        var alpha = 1f
        var state = 0 // 0 falling, 1 resting, 2 sliding/fading
        var stateTime = 0f
        var landSurface: View? = null
        var landOffX = 0f
        var landStack = 0f
        var slideT = 0f
        var slideVx = 0f
        var slideVy = 0f
        var seed = 0f
        var twinkle = 0f
    }

    private val particles = Array(MAX_PARTICLES) { Particle() }
    private val treeClusters = Array(6) { FloatArray(3) }

    init {
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onTouchEvent(event: android.view.MotionEvent): Boolean = false

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        resetField()
        syncFrames()
    }

    override fun onDetachedFromWindow() {
        stopFrames()
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) stopFrames() else syncFrames()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE) syncFrames() else stopFrames()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        fogShader = null
        wetShader = null
        sunShader = null
        skyShader = null
        resetField()
    }

    /** True when the selected weather type is allowed by its own effect switch. */
    private fun effectEnabled(type: String): Boolean = when (type) {
        "off" -> false
        "rain" -> config.fxRain
        "snow" -> config.fxSnow
        "bubbles" -> config.fxBubbles
        else -> true
    }

    /** Sun/moon and fog are shared layers; they stay alive even if the main effect is off. */
    private fun sharedEnabled(): Boolean =
        (config.sunMoon && (config.fxSun || config.fxMoon)) || (config.fog && config.fxFog) ||
            (config.lightning && config.fxLightning) || (config.wetGlass && config.fxWetGlass)

    private fun isActiveNow(): Boolean =
        !paused && RenderGate.foreground && RenderGate.screenOn && config.shader && config.type != "off" &&
            (effectEnabled(config.type) || sharedEnabled()) &&
            isAttachedToWindow && isShown && windowVisibility == View.VISIBLE && visibility == View.VISIBLE &&
            width > 0 && height > 0

    private fun syncFrames() {
        if (isActiveNow()) {
            if (!posted) {
                posted = true
                lastFrameNs = 0L
                choreographer.postFrameCallback(frame)
            }
        } else {
            stopFrames()
        }
    }

    private fun stopFrames() {
        if (posted) {
            posted = false
            choreographer.removeFrameCallback(frame)
        }
        lastFrameNs = 0L
    }

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!isActiveNow()) {
                posted = false
                return
            }
            if (lastFrameNs == 0L) {
                lastFrameNs = frameTimeNanos
            }
            // Battery saver: draw and update at about 30 fps instead of every display frame.
            val wall = SystemClock.elapsedRealtime()
            if (wall - saveModeCheckedAt >= 1000L) {
                saveModeCheckedAt = wall
                saveMode = runCatching { powerManager?.isPowerSaveMode == true }.getOrDefault(false)
            }
            val since = frameTimeNanos - lastFrameNs
            // Slow effects run at about 60 fps on 120 Hz screens: half the draw
            // work with the same visible motion. Battery saver stays at 30 fps.
            val minStep = if (saveMode) 26_000_000L else 15_000_000L
            if (since > 0L && since < minStep) {
                choreographer.postFrameCallback(this)
                return
            }
            val dt = (since / 1_000_000_000.0).toFloat().coerceIn(0f, 0.05f)
            lastFrameNs = frameTimeNanos
            if (dt > 0f) {
                elapsed += dt
                updateWeather(dt)
            }
            invalidate()
            if (isActiveNow()) {
                choreographer.postFrameCallback(this)
            } else {
                posted = false
            }
        }
    }

    // ---- Field setup and particle motion ----

    private fun resetField() {
        val type = config.type
        fieldType = type
        fieldDirection = config.direction
        fieldTree = config.sakuraTree
        elapsed = 0f
        lightningNext = 7.0f + rnd.nextFloat() * 8f
        lightningT = -1f
        shootingNext = 2.0f + rnd.nextFloat() * 4f
        shootingT = -1f
        surfaces.clear()
        rnd = Random(1009L + type.hashCode() * 31L + config.direction.hashCode())
        activeCount = targetCount(type)
        for (i in 0 until activeCount) spawn(particles[i], randomY = true)
    }

    private fun resizeCount() {
        val want = targetCount(config.type)
        if (want > activeCount) {
            for (i in activeCount until want) spawn(particles[i], randomY = true)
        }
        activeCount = want
    }

    private fun insane(): Boolean = config.vfxMode == "insane"
    private fun vfxOff(): Boolean = config.vfxMode == "off"
    private fun sizeBoost(): Float = if (insane()) 1.22f else 1f

    private fun targetCount(type: String): Int {
        // Deliberately capped lower than earlier builds: each particle costs Canvas
        // draw calls every frame. Insane mode adds depth and glow, not a flood of new particles.
        val base = when (type) {
            "rain" -> 96
            "snow" -> 78
            "sakura" -> 68
            "stars" -> 108
            "wind" -> 56
            "fireflies" -> 32
            "bubbles" -> 46
            else -> 0
        }
        val modeMul = if (insane()) 1.06f else 1f
        return (base * modeMul * config.intensity.coerceIn(0.2f, 1f)).toInt().coerceIn(8, MAX_PARTICLES)
    }

    private fun speedScale(): Float = config.speed.coerceIn(0.25f, 2f)
    private fun densityScale(): Float = sqrt((width * height).toFloat() / (1080f * 2200f)).coerceIn(0.65f, 1.35f)
    private fun sideFlow(): Boolean = config.direction == "side"

    private fun spawn(p: Particle, randomY: Boolean = false) {
        val w = width.toFloat().coerceAtLeast(1f)
        val h = height.toFloat().coerceAtLeast(1f)
        val deep = sizeBoost()
        p.state = 0
        p.stateTime = 0f
        p.landSurface = null
        p.landOffX = 0f
        p.landStack = 0f
        p.slideT = 0f
        p.vr = 0f
        p.rot = rnd.nextFloat() * 360f
        p.depth = rnd.nextFloat()
        p.phase = rnd.nextFloat() * 6.2832f
        p.seed = rnd.nextFloat()
        p.twinkle = rnd.nextFloat() * 6.2832f
        when (config.type) {
            "rain" -> {
                p.size = (9f + rnd.nextFloat() * 17f) * dm * densityScale() * deep
                p.depth = (0.25f + rnd.nextFloat() * 0.75f) * (if (insane()) 1.08f else 1f).coerceAtMost(1f)
                p.alpha = 0.25f + p.depth * 0.55f
                if (sideFlow()) {
                    p.x = -20f * dm
                    p.y = rnd.nextFloat() * h
                    p.vx = (w * (0.35f + p.depth * 0.45f)) * speedScale() * (0.8f + config.intensity * 0.3f)
                    p.vy = (h * 0.16f) * speedScale()
                } else {
                    p.x = rnd.nextFloat() * (w + 160f * dm) - 80f * dm
                    p.y = if (randomY) rnd.nextFloat() * h else -30f * dm - rnd.nextFloat() * 100f * dm
                    p.vx = -(80f + p.depth * 60f) * dm * speedScale()
                    p.vy = (780f + p.depth * 620f) * dm * speedScale()
                }
            }
            "snow" -> {
                p.size = (2.2f + rnd.nextFloat() * 5.6f) * dm * densityScale() * deep
                if (rnd.nextFloat() < 0.18f) p.size *= 1.45f
                p.alpha = 0.45f + p.depth * 0.5f
                if (sideFlow()) {
                    p.x = -20f * dm
                    p.y = rnd.nextFloat() * h
                    p.vx = (90f + p.depth * 150f) * dm * speedScale()
                    p.vy = (30f + rnd.nextFloat() * 70f) * dm * speedScale()
                } else {
                    p.x = rnd.nextFloat() * w
                    p.y = if (randomY) rnd.nextFloat() * h else -24f * dm - rnd.nextFloat() * 90f * dm
                    p.vx = (rnd.nextFloat() - 0.5f) * 36f * dm * speedScale()
                    p.vy = (50f + p.depth * 105f) * dm * speedScale()
                }
                p.vr = (rnd.nextFloat() - 0.5f) * 70f
            }
            "sakura" -> {
                p.size = (5.5f + rnd.nextFloat() * 7.5f) * dm * densityScale() * deep
                p.alpha = 0.7f + p.depth * 0.3f
                val fromTree = config.sakuraTree && rnd.nextFloat() < 0.22f
                if (fromTree) {
                    // Tree is drawn in the lower-left corner; petals drift from its crown.
                    p.x = (width * (0.08f + rnd.nextFloat() * 0.20f))
                    p.y = (height * (0.62f + rnd.nextFloat() * 0.12f))
                    p.vx = (40f + rnd.nextFloat() * 110f) * dm * speedScale()
                    p.vy = (18f + rnd.nextFloat() * 55f) * dm * speedScale()
                } else if (sideFlow()) {
                    p.x = -24f * dm
                    p.y = rnd.nextFloat() * h * 0.92f
                    p.vx = (80f + p.depth * 150f) * dm * speedScale()
                    p.vy = (24f + rnd.nextFloat() * 60f) * dm * speedScale()
                } else {
                    p.x = rnd.nextFloat() * (w + 80f * dm) - 20f * dm
                    p.y = if (randomY) rnd.nextFloat() * h else -24f * dm - rnd.nextFloat() * 90f * dm
                    p.vx = (rnd.nextFloat() - 0.5f) * 42f * dm * speedScale()
                    p.vy = (42f + p.depth * 92f) * dm * speedScale()
                }
                p.vr = (rnd.nextFloat() - 0.5f) * 150f
            }
            "wind" -> {
                p.size = (2.5f + rnd.nextFloat() * 5f) * dm * densityScale() * deep
                p.alpha = 0.35f + p.depth * 0.45f
                if (sideFlow()) {
                    p.x = -24f * dm - rnd.nextFloat() * 80f * dm
                    p.y = rnd.nextFloat() * h * 0.92f
                    p.vx = (140f + p.depth * 210f) * dm * speedScale()
                    p.vy = (rnd.nextFloat() - 0.5f) * 60f * dm * speedScale()
                } else {
                    p.x = rnd.nextFloat() * w
                    p.y = if (randomY) rnd.nextFloat() * h else -24f * dm - rnd.nextFloat() * 80f * dm
                    p.vx = (50f + rnd.nextFloat() * 100f) * dm * speedScale()
                    p.vy = (80f + p.depth * 150f) * dm * speedScale()
                }
                p.vr = (rnd.nextFloat() - 0.5f) * 190f
            }
            "stars" -> {
                p.size = (0.8f + rnd.nextFloat() * 2.1f) * dm * densityScale() * deep
                p.x = rnd.nextFloat() * w
                p.y = rnd.nextFloat() * h * 0.86f
                p.alpha = 0.28f + p.depth * 0.68f
                p.vx = 0f
                p.vy = 0f
            }
            "fireflies" -> {
                p.size = (1.8f + rnd.nextFloat() * 2.6f) * dm * densityScale() * deep
                p.x = rnd.nextFloat() * w
                p.y = h * (0.30f + rnd.nextFloat() * 0.62f)
                p.vx = (rnd.nextFloat() - 0.5f) * 26f * dm * speedScale()
                p.vy = (rnd.nextFloat() - 0.5f) * 18f * dm * speedScale()
                p.alpha = 0.55f + rnd.nextFloat() * 0.4f
            }
            "bubbles" -> {
                // Translucent soap bubbles rise from the bottom, or drift in from the side.
                p.size = (8f + rnd.nextFloat() * 19f) * dm * densityScale() * deep
                p.depth = 0.25f + rnd.nextFloat() * 0.75f
                p.alpha = 0.28f + p.depth * 0.50f
                if (sideFlow()) {
                    p.x = -30f * dm - rnd.nextFloat() * 90f * dm
                    p.y = h * (0.12f + rnd.nextFloat() * 0.82f)
                    p.vx = (w * (0.055f + p.depth * 0.075f)) * speedScale()
                    p.vy = -(34f + p.depth * 64f) * dm * speedScale()
                } else {
                    p.x = rnd.nextFloat() * w
                    p.y = if (randomY) rnd.nextFloat() * h else h + 26f * dm + rnd.nextFloat() * 110f * dm
                    p.vx = (rnd.nextFloat() - 0.5f) * 22f * dm * speedScale()
                    p.vy = -(64f + p.depth * 118f) * dm * speedScale()
                }
                p.vr = (rnd.nextFloat() - 0.5f) * 36f
            }
            else -> {}
        }
    }

    private fun stickyRain(): Boolean = config.rainStyle == "sticky" && config.type == "rain"

    private fun updateWeather(dt: Float) {
        // Read the button faces every frame while resting or sticky rain is on: a
        // resting drop is anchored to its own surface view, so it moves with the button.
        if (config.pile || stickyRain()) refreshSurfaces() else if (surfaces.isNotEmpty()) surfaces.clear()
        val w = width.toFloat()
        val h = height.toFloat()
        val sp = speedScale()
        val type = config.type
        // Lightning is a shared extra: it runs whenever its own switch is on,
        // whatever main weather type is selected.
        if (config.lightning && config.fxLightning) updateLightning(dt, w, h)
        if (type == "stars") {
            updateShootingStar(dt, w, h)
            return
        }
        for (i in 0 until activeCount) {
            val p = particles[i]
            if (p.state == 1) {
                p.stateTime -= dt
                val cur = surfaceRectFor(p.landSurface)
                if (cur == null || cur.bottom < -24f * dm || cur.top > h + 24f * dm) {
                    spawn(p)
                    continue
                }
                p.x = (cur.left + p.landOffX).coerceIn(cur.left + p.size * 0.25f, (cur.right - p.size * 0.25f).coerceAtLeast(cur.left + p.size * 0.25f))
                p.y = cur.top - p.size * 0.18f - p.landStack * p.size * 0.22f
                if (p.stateTime <= 0f) {
                    p.state = 2
                    p.stateTime = 0.55f
                    p.slideT = 0f
                    p.slideVx = if (rnd.nextBoolean()) 54f * dm else -54f * dm
                    p.slideVy = 30f * dm
                }
                continue
            }
            if (p.state == 2) {
                p.stateTime -= dt
                p.slideT += dt
                val cur = surfaceRectFor(p.landSurface)
                if (cur != null && cur.bottom > -24f * dm && cur.top < h + 24f * dm) {
                    val baseX = cur.left + p.landOffX
                    val baseY = cur.top - p.size * 0.18f - p.landStack * p.size * 0.22f
                    p.x = baseX + p.slideVx * p.slideT
                    p.y = baseY + p.slideVy * p.slideT
                } else {
                    p.x += p.slideVx * dt
                    p.y += p.slideVy * dt
                }
                p.rot += p.vr * dt * 0.4f
                if (p.stateTime <= 0f) spawn(p)
                continue
            }
            val prevY = p.y
            val prevX = p.x
            when (type) {
                "rain" -> {
                    p.x += p.vx * dt
                    p.y += p.vy * dt
                    if (landOnGlass(p, prevX, prevY, type)) continue
                    if (sideFlow()) {
                        if (p.x > w + 30f * dm) spawn(p)
                    } else if (p.y > h + 24f * dm) {
                        spawn(p)
                    }
                }
                "snow" -> {
                    p.phase += dt * (1.2f + p.depth)
                    p.x += (p.vx + sin(p.phase) * 26f * dm * sp) * dt
                    p.y += p.vy * dt
                    p.rot += p.vr * dt
                    if (landOnGlass(p, prevX, prevY, type)) continue
                    if (sideFlow()) {
                        if (p.x > w + 30f * dm) spawn(p)
                    } else if (p.y > h + 24f * dm) spawn(p)
                }
                "sakura" -> {
                    p.phase += dt * (1.5f + p.depth)
                    p.rot += p.vr * dt
                    p.x += (p.vx + sin(p.phase * 1.15f) * 42f * dm * sp) * dt
                    p.y += (p.vy + cos(p.phase) * 12f * dm) * dt
                    if (landOnGlass(p, prevX, prevY, type)) continue
                    if (sideFlow() || config.sakuraTree) {
                        if (p.y > h + 34f * dm || p.x > w + 42f * dm) spawn(p)
                    } else if (p.y > h + 30f * dm || p.x < -50f * dm || p.x > w + 50f * dm) {
                        spawn(p)
                    }
                }
                "wind" -> {
                    p.phase += dt * (2.1f + p.depth)
                    p.rot += p.vr * dt
                    p.x += (p.vx + sin(p.phase) * 55f * dm) * dt
                    p.y += (p.vy + cos(p.phase * 1.4f) * 42f * dm) * dt
                    if (landOnGlass(p, prevX, prevY, type)) continue
                    if (p.x > w + 40f * dm || p.y > h + 40f * dm) spawn(p)
                }
                "fireflies" -> {
                    p.phase += dt * (0.55f + p.depth * 0.65f)
                    p.x += (p.vx + sin(p.phase * 0.9f) * 26f * dm * sp) * dt
                    p.y += (p.vy + cos(p.phase * 1.3f) * 18f * dm * sp) * dt
                    if (p.x < -30f * dm) p.x = w + 20f * dm
                    if (p.x > w + 36f * dm) p.x = -20f * dm
                    if (p.y < h * 0.18f) p.y = h * 0.88f
                    if (p.y > h * 0.96f) p.y = h * 0.26f
                }
                "bubbles" -> {
                    p.phase += dt * (0.9f + p.depth * 0.8f)
                    p.rot += p.vr * dt
                    p.x += (p.vx + sin(p.phase * 1.35f) * 24f * dm * sp) * dt
                    p.y += (p.vy + cos(p.phase * 0.85f) * 12f * dm * sp) * dt
                    if (sideFlow()) {
                        if (p.x > w + 40f * dm || p.y < -36f * dm) spawn(p)
                    } else if (p.y < -36f * dm) {
                        spawn(p)
                    }
                }
                else -> {}
            }
        }
    }

    private fun surfaceRectFor(view: View?): RectF? {
        if (view == null) return null
        for (i in 0 until surfaces.size) {
            val e = surfaces[i]
            if (e.view === view) return e.rect
        }
        return null
    }

    private fun landOnGlass(p: Particle, prevX: Float, prevY: Float, type: String): Boolean {
        val sticky = stickyRain()
        if (!config.pile && !sticky) return false
        if (!sticky && p.depth < 0.32f && type != "sakura") return false
        val w = width.toFloat()
        val h = height.toFloat()
        for (i in 0 until surfaces.size) {
            val entry = surfaces[i]
            val r = entry.rect
            if (r.width() <= 4f || r.top < 0f || r.top > h) continue
            val inX = p.x >= r.left - p.size && p.x <= r.right + p.size
            if (!inX) continue
            val enteredTop = prevY <= r.top + 2f * dm && p.y >= r.top - 1f * dm
            val overlapped = sideFlow() && p.x >= r.left && p.x <= r.right &&
                p.y >= r.top && p.y <= r.bottom && prevX < r.left
            if (enteredTop || overlapped) {
                // Limit the number of resting particles on one surface so piles stay light.
                var restingHere = 0
                for (j in 0 until activeCount) {
                    val q = particles[j]
                    if (q.state != 0 && q.landSurface === entry.view) restingHere++
                }
                if (restingHere > if (sticky) 16 else 9) {
                    p.state = 0
                    return false
                }
                val landingX = p.x.coerceIn(r.left + p.size * 0.35f, (r.right - p.size * 0.35f).coerceAtLeast(r.left + p.size * 0.35f))
                p.state = 1
                p.stateTime = if (sticky) 1.8f + p.seed * 1.4f else 0.65f + p.seed * 1.45f
                p.landSurface = entry.view
                p.landOffX = landingX - r.left
                p.landStack = (restingHere % if (sticky) 4 else 3).toFloat()
                p.x = landingX
                p.y = r.top - p.size * 0.18f - p.landStack * p.size * 0.22f
                return true
            }
        }
        return false
    }

    private fun refreshSurfaces() {
        EffectSurfaces.collect(surfaces)
        if (surfaces.isEmpty()) return
        getLocationInWindow(loc)
        val ox = loc[0].toFloat()
        val oy = loc[1].toFloat()
        for (i in 0 until surfaces.size) {
            surfaces[i].rect.offset(-ox, -oy)
        }
    }

    private fun updateLightning(dt: Float, w: Float, h: Float) {
        lightningNext -= dt
        if (lightningT < 0f && lightningNext <= 0f) {
            lightningT = 0f
            lightningNext = 9f + rnd.nextFloat() * 11f
            lightX = w * (0.15f + rnd.nextFloat() * 0.7f)
            lightY = h * (0.08f + rnd.nextFloat() * 0.25f)
        }
        if (lightningT >= 0f) {
            lightningT += dt
            if (lightningT > 0.42f) lightningT = -1f
        }
    }

    private fun updateShootingStar(dt: Float, w: Float, h: Float) {
        shootingNext -= dt
        if (shootingT < 0f && shootingNext <= 0f) {
            shootingT = 0f
            shootingNext = 5f + rnd.nextFloat() * 8f
            shootingAngle = 0.35f + rnd.nextFloat() * 0.55f
        }
        if (shootingT >= 0f) {
            shootingT += dt
            if (shootingT > 0.95f) shootingT = -1f
        }
    }

    // ---- Drawing ----

    override fun onDraw(canvas: Canvas) {
        if (!isActiveNow() || width <= 0 || height <= 0) return
        if (fieldType != config.type || fieldDirection != config.direction || fieldTree != config.sakuraTree) resetField()
        val w = width.toFloat()
        val h = height.toFloat()
        val opacity = config.opacity.coerceIn(0.2f, 1f)
        // Lightning and wet glass are shared extras: they obey their own switches and
        // do not depend on which main weather type is selected.
        drawLightning(canvas, w, h, opacity)
        if (effectEnabled(config.type)) {
            when (config.type) {
                "rain" -> drawRain(canvas, w, h, opacity)
                "snow" -> drawSnow(canvas, w, h, opacity)
                "sakura" -> drawSakura(canvas, w, h, opacity)
                "wind" -> drawWind(canvas, w, h, opacity)
                "stars" -> drawStars(canvas, w, h, opacity)
                "fireflies" -> drawFireflies(canvas, w, h, opacity)
                "bubbles" -> drawBubbles(canvas, w, h, opacity)
            }
        } else {
            // The chosen main effect is switched off, but shared Sun/Moon/Fog still draw.
            drawSunMoon(canvas, w, h, opacity * 0.55f)
            drawFog(canvas, w, h, opacity, 0.22f)
        }
        drawWetGlass(canvas, w, h, opacity)
    }

    private fun accent(): Int {
        val raw = runCatching { accentProvider() }.getOrDefault(Color.WHITE)
        return raw
    }

    private fun isPlaying(): Boolean = runCatching { playingProvider() }.getOrDefault(false)

    private fun al(color: Int, a: Float): Int {
        val alpha = (a.coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
        return (color and 0x00FFFFFF) or (alpha shl 24)
    }

    private fun mix(a: Int, b: Int, t: Float): Int {
        val k = t.coerceIn(0f, 1f)
        val ia = 1f - k
        return Color.argb(
            255,
            (Color.red(a) * ia + Color.red(b) * k).toInt().coerceIn(0, 255),
            (Color.green(a) * ia + Color.green(b) * k).toInt().coerceIn(0, 255),
            (Color.blue(a) * ia + Color.blue(b) * k).toInt().coerceIn(0, 255)
        )
    }

    /** Current local hour without allocating a Calendar on every frame. */
    private fun isDayNow(): Boolean {
        val now = System.currentTimeMillis()
        val tz = java.util.TimeZone.getDefault()
        val hour = (((now + tz.getOffset(now)) / 3_600_000L) % 24L).toInt()
        return hour in 6..18
    }

    private fun drawSunMoon(canvas: Canvas, w: Float, h: Float, opacity: Float) {
        if (!config.sunMoon || vfxOff()) return
        val day = isDayNow()
        // Sun and moon each have their own switch.
        if (day && !config.fxSun) return
        if (!day && !config.fxMoon) return
        val cx = w - 42f * dm
        val cy = 78f * dm
        val r = 19f * dm
        if (day) {
            if (sunShader == null || sunShaderR != r) {
                sunShaderR = r
                sunShader = RadialGradient(
                    cx, cy, r * 2.4f,
                    intArrayOf(al(0xFFFFE6A8.toInt(), 0.9f), al(0xFFFFC66B.toInt(), 0.35f), al(0xFFFFB347.toInt(), 0f)),
                    floatArrayOf(0f, 0.42f, 1f), Shader.TileMode.CLAMP
                )
            }
            glow.shader = sunShader
            glow.alpha = (opacity * 255f).toInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, r * 2.4f, glow)
            glow.shader = null
            glow.alpha = 255
            fill.color = al(0xFFFFDFA0.toInt(), 0.92f * opacity)
            canvas.drawCircle(cx, cy, r * 0.56f, fill)
            stroke.color = al(0xFFFFE9B8.toInt(), 0.42f * opacity)
            stroke.strokeWidth = 1.4f * dm
            for (i in 0 until 8) {
                val a = i * 0.7854f + 0.22f
                val inner = r * 0.80f
                val outer = r * (1.02f + if (i % 2 == 0) 0.10f else 0f)
                canvas.drawLine(cx + cos(a) * inner, cy + sin(a) * inner, cx + cos(a) * outer, cy + sin(a) * outer, stroke)
            }
        } else {
            // Crescent moon: a pale disc with a soft cut-out disc shifted to the upper right.
            fill.color = al(0xFFE9F0FF.toInt(), 0.90f * opacity)
            canvas.drawCircle(cx, cy, r * 0.62f, fill)
            glow.color = al(0xFFDCE8FF.toInt(), 0.12f * opacity)
            canvas.drawCircle(cx, cy, r * 1.15f, glow)
            fill.color = al(0xFF10121A.toInt(), 0.92f * opacity)
            canvas.drawCircle(cx + r * 0.30f, cy - r * 0.22f, r * 0.54f, fill)
            fill.color = al(0xFFFFFFFF.toInt(), 0.45f * opacity)
            canvas.drawCircle(cx - r * 0.24f, cy + r * 0.12f, r * 0.10f, fill)
        }
    }

    private fun drawFog(canvas: Canvas, w: Float, h: Float, opacity: Float, strength: Float = 0.24f) {
        if (!config.fog || !config.fxFog || vfxOff()) return
        val fogH = (h * 0.22f).toInt().coerceAtLeast(40)
        val opacityBits = opacity.toRawBits()
        if (fogShader == null || fogH != this.fogH || opacityBits != fogOpacityBits) {
            this.fogH = fogH
            fogOpacityBits = opacityBits
            fogShader = LinearGradient(
                0f, (h - fogH).coerceAtLeast(0f), 0f, h,
                intArrayOf(al(0xFFDDE8F2.toInt(), 0f), al(0xFFDDE8F2.toInt(), 0.16f * strength / 0.24f), al(0xFFEAF3FA.toInt(), 0.22f * strength / 0.24f)),
                floatArrayOf(0f, 0.58f, 1f), Shader.TileMode.CLAMP
            )
        }
        fogPaint.shader = fogShader
        fogPaint.alpha = (opacity * 255f).toInt().coerceIn(0, 255)
        val top = (h - fogH).coerceAtLeast(0f)
        canvas.drawRect(0f, top, w, h, fogPaint)
        fogPaint.shader = null
        fogPaint.alpha = 255
        // Slow drifting wisps drawn as very soft translucent ovals.
        for (i in 0 until 4) {
            val phase = elapsed * (0.045f + i * 0.012f) + i * 1.7f
            val cx = ((phase % 1f + 1f) % 1f) * (w + 260f * dm) - 130f * dm
            val cy = h - (16f + i * 11f) * dm
            val rx = (130f + i * 38f) * dm
            val ry = (18f + i * 5f) * dm
            haze.color = al(0xFFEAF4FF.toInt(), 0.055f * opacity * (0.5f + 0.5f * sin(phase * 5f)))
            canvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, haze)
        }
    }

    /** Rare soft lightning: one short, low-alpha wash, never a harsh strobe. */
    private fun drawLightning(canvas: Canvas, w: Float, h: Float, opacity: Float) {
        if (!config.lightning || !config.fxLightning || lightningT < 0f || vfxOff()) return
        val t = lightningT
        val env = if (t < 0.10f) t / 0.10f else ((0.42f - t) / 0.32f).coerceIn(0f, 1f)
        val a = env * env * 0.13f * opacity
        fill.color = al(0xFFD8E6FF.toInt(), a)
        canvas.drawRect(0f, 0f, w, h, fill)
        glow.color = al(0xFFF0F5FF.toInt(), a * 1.6f)
        canvas.drawCircle(lightX, lightY, 110f * dm, glow)
        path.reset()
        path.moveTo(lightX, lightY - 20f * dm)
        path.lineTo(lightX - 12f * dm, lightY + 26f * dm)
        path.lineTo(lightX + 4f * dm, lightY + 22f * dm)
        path.lineTo(lightX - 8f * dm, lightY + 66f * dm)
        stroke.color = al(0xFFF4F8FF.toInt(), env * 0.70f * opacity)
        stroke.strokeWidth = 1.6f * dm
        canvas.drawPath(path, stroke)
    }

    private fun drawRain(canvas: Canvas, w: Float, h: Float, opacity: Float) {
        // Rain streaks. Shared lightning/wet glass/fog are drawn around this by onDraw.
        drawSunMoon(canvas, w, h, opacity * 0.55f)
        val side = sideFlow()
        for (i in 0 until activeCount) {
            val p = particles[i]
            if (p.state != 0) {
                // Resting or sliding drop: a real bead sitting on the button face.
                val fade = if (p.state == 1) 1f else (p.stateTime / 0.55f).coerceIn(0f, 1f)
                val a = p.alpha * 0.92f * fade * opacity
                if (a <= 0.01f) continue
                // Sticky rain draws larger glossy beads that stay on the button as it moves.
                val bead = if (stickyRain()) 0.30f else 0.19f
                val br = (p.size * bead).coerceAtLeast(if (stickyRain()) 1.9f * dm else 1.3f * dm)
                stroke.strokeWidth = br * 0.9f
                stroke.color = al(0xFFD8ECFF.toInt(), a * 0.55f)
                if (p.state == 2) canvas.drawLine(p.x, p.y - br * 0.6f, p.x, p.y - br * 2.2f, stroke)
                fill.color = al(0xFFD8ECFF.toInt(), a * 0.85f)
                canvas.drawCircle(p.x, p.y, br, fill)
                fill.color = al(0xFFFFFFFF.toInt(), a * 0.80f)
                canvas.drawCircle(p.x - br * 0.30f, p.y - br * 0.32f, br * 0.38f, fill)
                continue
            }
            val tx = p.x + p.vx * 0.025f
            val ty = p.y + p.vy * 0.025f
            if (p.depth > 0.72f) {
                stroke.strokeWidth = 2.1f * dm
                stroke.color = al(0xFFCFE8FF.toInt(), p.alpha * 0.80f * opacity)
            } else {
                stroke.strokeWidth = 1.05f * dm
                stroke.color = al(0xFFB8D8F2.toInt(), p.alpha * 0.54f * opacity)
            }
            canvas.drawLine(p.x, p.y, tx, ty, stroke)
            if (p.depth > 0.86f && side) {
                stroke.strokeWidth = 1f * dm
                stroke.color = al(0xFFE4F3FF.toInt(), p.alpha * 0.36f * opacity)
                canvas.drawLine(p.x - 2f * dm, p.y + 2.5f * dm, tx - 2f * dm, ty + 2.5f * dm, stroke)
            }
            // Splash marks at the bottom for foreground drops.
            if (!side && p.depth > 0.80f && p.y > h - 32f * dm && p.y < h - 4f * dm && (i % 3 == 0)) {
                stroke.strokeWidth = 1f * dm
                stroke.color = al(0xFFE0F1FF.toInt(), 0.35f * opacity)
                canvas.drawLine(p.x - 4f * dm, p.y + 5f * dm, p.x - 7f * dm, p.y + 1f * dm, stroke)
                canvas.drawLine(p.x + 4f * dm, p.y + 5f * dm, p.x + 7f * dm, p.y + 1f * dm, stroke)
            }
        }
        drawFog(canvas, w, h, opacity, 0.22f)
    }

    private fun drawWetGlass(canvas: Canvas, w: Float, h: Float, opacity: Float) {
        if (!config.wetGlass || !config.fxWetGlass) return
        // Soft wet-glass reflection across the lower screen and fog only.
        // No per-button overlays: the dock, chips and switches stay one clean shape.
        val bandTop = h * 0.80f
        if (wetShader == null || wetW != width || wetH != height) {
            wetW = width
            wetH = height
            wetShader = LinearGradient(
                0f, bandTop, w, h,
                intArrayOf(al(0xFFDCEEFF.toInt(), 0f), al(0xFFEAF7FF.toInt(), 0.045f), al(0xFFDCEEFF.toInt(), 0f)),
                floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP
            )
        }
        haze.shader = wetShader
        canvas.drawRect(0f, bandTop, w, h, haze)
        haze.shader = null
        drawFog(canvas, w, h, opacity, 0.30f)
    }

    private fun drawBubbles(canvas: Canvas, w: Float, h: Float, opacity: Float) {
        if (!config.fxBubbles) return
        drawSunMoon(canvas, w, h, opacity * 0.45f)
        for (i in 0 until activeCount) {
            val p = particles[i]
            val r = (p.size * 0.5f).coerceAtLeast(2f * dm)
            val a = p.alpha * opacity
            if (a <= 0.01f) continue
            // Clear body with a cool glass tint.
            fill.color = al(0xFFCFEAFF.toInt(), a * 0.12f)
            canvas.drawCircle(p.x, p.y, r, fill)
            // Thin bright rim, stronger on the light side.
            stroke.strokeWidth = (1.15f + p.depth * 0.9f) * dm
            stroke.color = al(0xFFEAF7FF.toInt(), a * 0.62f)
            canvas.drawCircle(p.x, p.y, r, stroke)
            stroke.strokeWidth = 0.9f * dm
            stroke.color = al(0xFFFFFFFF.toInt(), a * 0.38f)
            val rim = r * 0.98f
            canvas.drawArc(p.x - rim, p.y - rim, p.x + rim, p.y + rim, 198f, 74f, false, stroke)
            // Small specular highlight at the upper left.
            fill.color = al(0xFFFFFFFF.toInt(), a * 0.82f)
            canvas.drawCircle(p.x - r * 0.34f, p.y - r * 0.34f, (r * 0.17f).coerceAtLeast(0.9f * dm), fill)
            fill.color = al(0xFFFFFFFF.toInt(), a * 0.34f)
            canvas.drawCircle(p.x + r * 0.30f, p.y + r * 0.32f, (r * 0.10f).coerceAtLeast(0.7f * dm), fill)
            if (insane()) {
                glow.color = al(0xFFBFE4FF.toInt(), a * 0.14f)
                canvas.drawCircle(p.x, p.y, r * 1.9f, glow)
            }
        }
        drawFog(canvas, w, h, opacity, 0.18f)
    }

    private fun drawSnow(canvas: Canvas, w: Float, h: Float, opacity: Float) {
        if (!config.fxSnow) return
        drawSunMoon(canvas, w, h, opacity * 0.75f)
        for (i in 0 until activeCount) {
            val p = particles[i]
            if (p.state == 2) {
                val a = (p.stateTime / 0.55f).coerceIn(0f, 1f)
                drawSnowflake(canvas, p.x, p.y, p.size * 1.1f, p.rot, p.alpha * a * opacity, p.depth)
            } else if (p.state == 1) {
                drawSnowflake(canvas, p.x, p.y, p.size * 0.9f, p.rot, p.alpha * 0.9f * opacity, p.depth)
            } else {
                drawSnowflake(canvas, p.x, p.y, p.size, p.rot, p.alpha * opacity, p.depth)
            }
        }
        drawFog(canvas, w, h, opacity, 0.25f)
    }

    private fun drawSnowflake(canvas: Canvas, x: Float, y: Float, size: Float, rot: Float, alpha: Float, depth: Float) {
        if (size > 4.4f * dm && depth > 0.45f) {
            // Detailed six-arm crystal for foreground flakes.
            val r = size
            val cr = cos(Math.toRadians(rot.toDouble())).toFloat()
            val sr = sin(Math.toRadians(rot.toDouble())).toFloat()
            stroke.strokeWidth = (0.95f + depth * 0.6f) * dm
            stroke.color = al(0xFFF4FAFF.toInt(), alpha * 0.88f)
            for (arm in 0 until 3) {
                val a = arm * 1.0472f
                val dx = cos(a)
                val dy = sin(a)
                val rx = dx * cr - dy * sr
                val ry = dx * sr + dy * cr
                canvas.drawLine(x - rx * r, y - ry * r, x + rx * r, y + ry * r, stroke)
                val bx = rx * r * 0.58f
                val by = ry * r * 0.58f
                var branch = -1
                while (branch <= 1) {
                    val side = branch * 0.55f
                    val bdx = dx * 0.72f + (-dy) * side
                    val bdy = dy * 0.72f + dx * side
                    val brx = bdx * cr - bdy * sr
                    val bry = bdx * sr + bdy * cr
                    canvas.drawLine(x + bx, y + by, x + bx + brx * r * 0.30f, y + by + bry * r * 0.30f, stroke)
                    branch += 2
                }
            }
            fill.color = al(0xFFFFFFFF.toInt(), alpha * 0.85f)
            canvas.drawCircle(x, y, size * 0.20f, fill)
        } else {
            fill.color = al(0xFFF7FBFF.toInt(), alpha * 0.86f)
            canvas.drawCircle(x, y, size, fill)
            if (size > 2.4f * dm) {
                fill.color = al(0xFFFFFFFF.toInt(), alpha * 0.45f)
                canvas.drawCircle(x - size * 0.25f, y - size * 0.25f, size * 0.38f, fill)
            }
        }
    }

    private fun drawSakura(canvas: Canvas, w: Float, h: Float, opacity: Float) {
        if (config.sakuraTree) drawSakuraTree(canvas, w, h, opacity)
        drawSunMoon(canvas, w, h, opacity * 0.50f)
        val playing = isPlaying()
        val accent = accent()
        val basePink = 0xFFFFB7C9.toInt()
        val petalColor = if (playing && config.songPetals) mix(basePink, accent, 0.50f) else basePink
        val light = mix(petalColor, Color.WHITE, 0.56f)
        val deep = mix(petalColor, 0xFFD65C86.toInt(), 0.36f)
        for (i in 0 until activeCount) {
            val p = particles[i]
            if (p.state == 2) continue
            val a = if (p.state == 1) p.alpha * 0.94f * opacity else p.alpha * opacity
            val size = p.size * (if (p.state == 1) 0.9f else 1f)
            val squash = if (p.state == 1) 0.55f else (0.48f + 0.52f * abs(cos(p.phase + p.rot * 0.01f)))
            drawPetal(canvas, p.x, p.y, size, p.rot, squash, petalColor, light, deep, a)
        }
        drawFog(canvas, w, h, opacity, 0.16f)
    }

    private fun drawPetal(canvas: Canvas, x: Float, y: Float, size: Float, rot: Float, squash: Float, color: Int, light: Int, deep: Int, alpha: Float) {
        val save = canvas.save()
        canvas.translate(x, y)
        canvas.rotate(rot)
        canvas.scale(1f, squash.coerceIn(0.35f, 1f))
        petalPath.reset()
        petalPath.moveTo(0f, size)
        petalPath.cubicTo(-size * 0.95f, size * 0.25f, -size * 0.80f, -size * 0.72f, -size * 0.10f, -size)
        petalPath.cubicTo(size * 0.05f, -size * 0.74f, size * 0.28f, -size * 0.62f, size * 0.34f, -size * 0.86f)
        petalPath.cubicTo(size * 0.78f, -size * 0.50f, size * 0.82f, size * 0.34f, 0f, size)
        petalPath.close()
        fill.color = al(color, alpha)
        canvas.drawPath(petalPath, fill)
        // Curled lighter edge and a soft inner glow.
        fill.color = al(light, alpha * 0.50f)
        rectTmp.set(-size * 0.42f, -size * 0.64f, size * 0.16f, -size * 0.05f)
        canvas.drawOval(rectTmp, fill)
        fill.color = al(deep, alpha * 0.34f)
        rectTmp.set(-size * 0.06f, size * 0.10f, size * 0.32f, size * 0.62f)
        canvas.drawOval(rectTmp, fill)
        stroke.strokeWidth = (0.65f * dm).coerceAtLeast(0.6f)
        stroke.color = al(deep, alpha * 0.55f)
        canvas.drawLine(0f, size * 0.72f, size * 0.02f, -size * 0.48f, stroke)
        canvas.drawLine(size * 0.02f, -size * 0.20f, -size * 0.28f, -size * 0.56f, stroke)
        stroke.color = al(light, alpha * 0.65f)
        canvas.drawLine(-size * 0.42f, size * 0.10f, -size * 0.10f, -size * 0.55f, stroke)
        canvas.restoreToCount(save)
    }

    private fun drawSakuraTree(canvas: Canvas, w: Float, h: Float, opacity: Float) {
        val sway = sin(elapsed * 0.55f) * 6f * dm
        val sway2 = sin(elapsed * 0.42f + 1.1f) * 4f * dm
        val baseX = w * 0.08f
        val baseY = h * 0.98f
        val treeH = min(h * 0.36f, 330f * dm)
        val trunkTopX = baseX + 28f * dm + sway
        val trunkTopY = baseY - treeH
        // Trunk.
        path.reset()
        path.moveTo(baseX - 16f * dm, baseY)
        path.cubicTo(baseX - 4f * dm, baseY - treeH * 0.28f, trunkTopX - 12f * dm, baseY - treeH * 0.62f, trunkTopX, trunkTopY)
        path.cubicTo(trunkTopX + 15f * dm, baseY - treeH * 0.55f, baseX + 22f * dm, baseY - treeH * 0.24f, baseX + 22f * dm, baseY)
        path.close()
        fill.color = al(0xFF6A4A3C.toInt(), 0.75f * opacity)
        canvas.drawPath(path, fill)
        stroke.color = al(0xFF8A6656.toInt(), 0.55f * opacity)
        stroke.strokeWidth = 4.2f * dm
        stroke.strokeCap = Paint.Cap.ROUND
        canvas.drawLine(baseX + 2f * dm, baseY - treeH * 0.32f, baseX - 36f * dm + sway * 0.7f, baseY - treeH * 0.62f, stroke)
        canvas.drawLine(baseX + 6f * dm, baseY - treeH * 0.46f, baseX + 58f * dm + sway, baseY - treeH * 0.74f, stroke)
        canvas.drawLine(trunkTopX - 2f * dm, baseY - treeH * 0.72f, trunkTopX - 42f * dm + sway2, baseY - treeH * 0.86f, stroke)
        canvas.drawLine(trunkTopX + 4f * dm, baseY - treeH * 0.76f, trunkTopX + 46f * dm + sway2, baseY - treeH * 0.84f, stroke)
        stroke.strokeCap = Paint.Cap.BUTT
        // Blossom clusters in soft layered pinks, swaying a little with the branches.
        val playing = isPlaying()
        val accent = accent()
        val pink = if (playing && config.songPetals) mix(0xFFFFC3D4.toInt(), accent, 0.42f) else 0xFFFFC3D4.toInt()
        val clusterData = treeClusters
        clusterData[0][0] = baseX - 30f; clusterData[0][1] = baseY - treeH * 0.66f; clusterData[0][2] = 30f
        clusterData[1][0] = baseX + 48f; clusterData[1][1] = baseY - treeH * 0.78f; clusterData[1][2] = 34f
        clusterData[2][0] = trunkTopX - 8f; clusterData[2][1] = baseY - treeH * 0.94f; clusterData[2][2] = 42f
        clusterData[3][0] = trunkTopX - 58f; clusterData[3][1] = baseY - treeH * 0.86f; clusterData[3][2] = 31f
        clusterData[4][0] = trunkTopX + 56f; clusterData[4][1] = baseY - treeH * 0.88f; clusterData[4][2] = 33f
        clusterData[5][0] = baseX + 10f; clusterData[5][1] = baseY - treeH * 0.76f; clusterData[5][2] = 38f
        for (c in clusterData) {
            val cx = c[0] + sway * (0.55f + c[1] / h)
            val cy = c[1] + sway2 * 0.35f
            val r = c[2] * dm
            fill.color = al(pink, 0.20f * opacity)
            canvas.drawCircle(cx, cy, r, fill)
            fill.color = al(mix(pink, Color.WHITE, 0.40f), 0.32f * opacity)
            canvas.drawCircle(cx - r * 0.28f, cy - r * 0.18f, r * 0.62f, fill)
            fill.color = al(mix(pink, 0xFFE36B92.toInt(), 0.30f), 0.28f * opacity)
            canvas.drawCircle(cx + r * 0.32f, cy + r * 0.20f, r * 0.55f, fill)
            for (k in 0 until 5) {
                val a = k * 1.2566f + c[0] * 0.01f
                val bx = cx + cos(a) * r * 0.45f
                val by = cy + sin(a) * r * 0.40f
                fill.color = al(mix(pink, Color.WHITE, 0.72f), 0.55f * opacity)
                canvas.drawCircle(bx, by, r * 0.22f, fill)
            }
        }
    }

    private fun drawWind(canvas: Canvas, w: Float, h: Float, opacity: Float) {
        drawSunMoon(canvas, w, h, opacity * 0.45f)
        val side = sideFlow()
        val playing = isPlaying()
        val leafColor = if (playing) mix(0xFFC7D8B8.toInt(), accent(), 0.45f) else 0xFFC7D8B8.toInt()
        // Curved wind ribbons.
        stroke.strokeCap = Paint.Cap.ROUND
        for (i in 0 until 11) {
            val phase = (elapsed * (0.24f + (i % 4) * 0.05f) * speedScale() + i * 0.31f) % 1.6f - 0.3f
            val a = (0.10f + (i % 3) * 0.035f) * opacity
            stroke.color = al(0xFFE3EEF5.toInt(), a)
            stroke.strokeWidth = (1.2f + (i % 3) * 0.55f) * dm
            val baseY = h * (0.12f + (i * 0.073f) % 0.70f)
            path.reset()
            if (side) {
                val x = phase * (w + 260f * dm) - 130f * dm
                val bend = (40f + i * 7f) * dm
                path.moveTo(x, baseY)
                path.cubicTo(x + 90f * dm, baseY - bend, x + 190f * dm, baseY + bend, x + 300f * dm, baseY - 8f * dm)
            } else {
                val y = phase * (h + 220f * dm) - 110f * dm
                val bend = (34f + i * 5f) * dm
                path.moveTo(w * (0.08f + (i * 0.131f) % 0.82f), y)
                path.cubicTo(w * 0.2f + bend, y + 60f * dm, w * 0.35f - bend, y + 120f * dm, w * 0.5f, y + 176f * dm)
            }
            canvas.drawPath(path, stroke)
        }
        stroke.strokeCap = Paint.Cap.BUTT
        for (i in 0 until activeCount) {
            val p = particles[i]
            if (p.state == 2) continue
            val a = p.alpha * opacity * (if (p.state == 1) 0.9f else 1f)
            if (p.seed < 0.58f) {
                // Leaf: small curved almond shape.
                val save = canvas.save()
                canvas.translate(p.x, p.y)
                canvas.rotate(p.rot)
                path.reset()
                path.moveTo(-p.size, 0f)
                path.cubicTo(-p.size * 0.35f, -p.size * 0.75f, p.size * 0.55f, -p.size * 0.62f, p.size, 0f)
                path.cubicTo(p.size * 0.50f, p.size * 0.62f, -p.size * 0.30f, p.size * 0.72f, -p.size, 0f)
                path.close()
                fill.color = al(leafColor, a)
                canvas.drawPath(path, fill)
                stroke.strokeWidth = 0.7f * dm
                stroke.color = al(mix(leafColor, Color.WHITE, 0.45f), a * 0.65f)
                canvas.drawLine(-p.size * 0.72f, 0f, p.size * 0.72f, 0f, stroke)
                canvas.restoreToCount(save)
            } else {
                // Light dust / seed speck with a soft trail.
                stroke.strokeWidth = (0.9f + p.depth * 0.8f) * dm
                stroke.color = al(0xFFEAF4F6.toInt(), a * 0.56f)
                canvas.drawLine(p.x, p.y, p.x - p.vx * 0.035f, p.y - p.vy * 0.035f, stroke)
                fill.color = al(0xFFFFFFFF.toInt(), a * 0.55f)
                canvas.drawCircle(p.x, p.y, p.size * 0.42f, fill)
            }
        }
        drawFog(canvas, w, h, opacity, 0.22f)
    }

    private fun drawStars(canvas: Canvas, w: Float, h: Float, opacity: Float) {
        drawSunMoon(canvas, w, h, opacity * 0.90f)
        // Soft dark blue vignette at the top and warm horizon glow (cached shader).
        val bits = opacity.toRawBits()
        if (skyShader == null || skyW != width || skyH != height || skyOpacityBits != bits) {
            skyW = width; skyH = height; skyOpacityBits = bits
            skyShader = LinearGradient(0f, 0f, 0f, h, intArrayOf(al(0xFF0B1226.toInt(), 0.22f * opacity), al(0xFF16223B.toInt(), 0.07f * opacity), al(0xFFFFD7A8.toInt(), 0.03f * opacity)), floatArrayOf(0f, 0.62f, 1f), Shader.TileMode.CLAMP)
        }
        haze.shader = skyShader
        canvas.drawRect(0f, 0f, w, h, haze)
        haze.shader = null
        for (i in 0 until activeCount) {
            val p = particles[i]
            val tw = 0.55f + 0.45f * sin(elapsed * (0.9f + p.depth * 1.8f) + p.twinkle)
            val a = p.alpha * tw * opacity
            fill.color = al(if (p.depth > 0.7f) 0xFFF8FBFF.toInt() else 0xFFDCE8FF.toInt(), a)
            canvas.drawCircle(p.x, p.y, p.size * (0.8f + tw * 0.35f), fill)
            if (p.depth > 0.82f) {
                stroke.strokeWidth = 0.8f * dm
                stroke.color = al(0xFFFFFFFF.toInt(), a * 0.55f)
                val r = p.size * 2.6f
                canvas.drawLine(p.x - r, p.y, p.x + r, p.y, stroke)
                canvas.drawLine(p.x, p.y - r, p.x, p.y + r, stroke)
            }
        }
        // A few shooting stars.
        if (shootingT >= 0f) {
            val t = shootingT / 0.95f
            val alpha = (1f - t).coerceIn(0f, 1f) * opacity * 0.85f
            val startX = w * 0.12f
            val startY = h * 0.12f
            val dx = if (sideFlow()) w * 0.85f else w * 0.65f
            val dy = if (sideFlow()) h * 0.10f else h * 0.32f
            val hx = startX + dx * t
            val hy = startY + dy * t
            val tx = hx - cos(shootingAngle) * 110f * dm
            val ty = hy - sin(shootingAngle) * 110f * dm
            val sh = LinearGradient(hx, hy, tx, ty, intArrayOf(al(0xFFFFFFFF.toInt(), alpha), al(0xFFDCEBFF.toInt(), 0f)), null, Shader.TileMode.CLAMP)
            stroke.shader = sh
            stroke.strokeWidth = 1.8f * dm
            canvas.drawLine(hx, hy, tx, ty, stroke)
            stroke.shader = null
            fill.color = al(0xFFFFFFFF.toInt(), alpha)
            canvas.drawCircle(hx, hy, 1.7f * dm, fill)
        }
        drawFog(canvas, w, h, opacity, 0.18f)
    }

    private fun drawFireflies(canvas: Canvas, w: Float, h: Float, opacity: Float) {
        drawSunMoon(canvas, w, h, opacity * 0.55f)
        val playing = isPlaying()
        val accent = accent()
        val base = if (playing) mix(0xFFFFD36E.toInt(), accent, 0.35f) else 0xFFFFD36E.toInt()
        // Soft bokeh patches near the grass line.
        for (i in 0 until 5) {
            val cx = w * (0.12f + i * 0.18f) + sin(elapsed * 0.16f + i) * 14f * dm
            val cy = h * (0.88f + (i % 3) * 0.025f)
            glow.color = al(base, 0.045f * opacity)
            canvas.drawCircle(cx, cy, (34f + i * 9f) * dm, glow)
        }
        for (i in 0 until activeCount) {
            val p = particles[i]
            val pulse = 0.40f + 0.60f * (0.5f + 0.5f * sin(elapsed * (1.5f + p.depth * 1.2f) + p.phase))
            val a = p.alpha * pulse * opacity
            val r = p.size
            glow.color = al(base, a * (if (insane()) 0.18f else 0.12f))
            canvas.drawCircle(p.x, p.y, r * (if (insane()) 7.2f else 5.6f), glow)
            glow.color = al(base, a * (if (insane()) 0.30f else 0.22f))
            canvas.drawCircle(p.x, p.y, r * 3.0f, glow)
            fill.color = al(mix(base, Color.WHITE, 0.62f), a * 0.95f)
            canvas.drawCircle(p.x, p.y, r, fill)
            stroke.strokeWidth = 0.7f * dm
            stroke.color = al(0xFFF7F0C2.toInt(), a * 0.60f)
            canvas.drawLine(p.x - r * 1.7f, p.y, p.x + r * 1.7f, p.y, stroke)
            canvas.drawLine(p.x, p.y - r * 1.7f, p.x, p.y + r * 1.7f, stroke)
        }
        drawFog(canvas, w, h, opacity, 0.20f)
    }

    companion object {
        private const val MAX_PARTICLES = 140
    }
}
