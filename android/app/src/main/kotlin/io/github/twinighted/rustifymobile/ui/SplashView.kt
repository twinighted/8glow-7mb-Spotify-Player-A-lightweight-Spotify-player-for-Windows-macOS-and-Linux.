package io.github.twinighted.rustifymobile.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.animation.OvershootInterpolator
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * Fresh-start aurora burst splash (the user's pick).
 *
 * A full-screen AGSL shader paints turning green, mint, pink and teal light rays,
 * bright caustic lines and two layers of twinkling round stars on black. Nine
 * light streaks spiral into the centre in the first 0.72 s. Then the Spotify mark
 * (green #1ED760 circle, three black waves) snaps in with overshoot, a green glow
 * blooms and lets go, four white/mint/pink shock rings expand, and about 170
 * glowing particles burst outward. The mark keeps beating in a quick pulse
 * (1 -> 1.08 -> 0.985, settling toward 1 by 4.2 s) while its green glow pumps
 * gently and five glowing sparks (white, mint, pink, gold) orbit it on rings of
 * about 152, 252 and 336 px (on a 1080-wide reference screen). Everything fades
 * to black by 4.2 s with the calm mark held until the UI is ready.
 *
 * The shader compiles once and has a gradient fallback. Frame callbacks run only
 * during the intro and the short exit fade; after 4.2 s they stop while the calm
 * logo waits, and they stop at once when the window is hidden or screen off.
 */
class SplashView(context: Context) : View(context) {
    companion object {
        private const val STREAK_END = 720f
        private const val LOGO_START = 720f
        private const val LOGO_POP_MS = 720f
        private const val BEAT_START = 1440f
        private const val BEAT_PERIOD_MS = 580f
        private const val HOLD_AT = 4200f
        private const val FADE_START = 3200f
        private const val RING_START = 760f
        private const val RING_MS = 820f
        private const val BURST_START = 790f
        private const val BURST_MS = 1250f
        private const val EXIT_MS = 220f
        private const val STREAK_COUNT = 9
        private const val PARTICLE_COUNT = 170
        private const val SPARK_COUNT = 5

        val AGSL = """
            uniform float2 uRes;
            uniform float uTime;
            uniform float uFade;

            float hash21(float2 p) {
                return fract(sin(dot(p, float2(127.1, 311.7))) * 43758.5453);
            }

            half4 main(float2 p) {
                float m = min(uRes.x, uRes.y);
                float2 uv = (p - 0.5 * uRes) / m;
                float r = length(uv) * 2.0;
                if (r > 1.9) {
                    return half4(0.0, 0.0, 0.0, 1.0);
                }
                float ang = atan(uv.y, uv.x);
                float t = uTime;
                float3 green = float3(0.118, 0.843, 0.376);
                float3 mint = float3(0.55, 1.0, 0.82);
                float3 pink = float3(1.0, 0.43, 0.70);
                float3 teal = float3(0.06, 0.86, 0.78);
                float3 col = float3(0.0);

                // Turning aurora light rays from the centre.
                float r1 = max(0.0, sin(ang * 5.0 + t * 0.9 + r * 3.0 * sin(t * 0.6)));
                float r1_2 = r1 * r1;
                float r1_4 = r1_2 * r1_2;
                float3 c1col = mix(green, teal, 0.5 + 0.5 * sin(t * 0.7 + r * 2.0));
                col += c1col * (r1_4 * r1) * exp(-r * 1.8) * 0.55;

                float r2 = max(0.0, sin(ang * 8.0 - t * 1.3 + 1.7));
                float r2_2 = r2 * r2;
                float r2_4 = r2_2 * r2_2;
                float3 c2col = mix(pink, mint, 0.5 + 0.5 * sin(t * 0.5 + ang));
                col += c2col * (r2_4 * r2) * exp(-r * 2.4) * 0.38;

                float r3 = max(0.0, sin(ang * 13.0 + t * 1.7 + r * 5.0 * sin(t * 0.4)));
                float r3_2 = r3 * r3;
                float r3_4 = r3_2 * r3_2;
                float3 c3col = mix(teal, pink, 0.5 + 0.5 * sin(t * 0.8));
                col += c3col * (r3_4 * r3) * exp(-r * 3.2) * 0.25;

                // Bright caustic light lines.
                float ca1 = sin(uv.x * 16.0 + sin(uv.y * 9.0 + t * 1.1) * 2.2 + t * 0.7);
                float ca2 = sin(uv.y * 19.0 - sin(uv.x * 11.0 - t * 0.9) * 2.0 - t * 0.5);
                float k1 = 1.0 - abs(ca1);
                float k1_2 = k1 * k1;
                float k1_4 = k1_2 * k1_2;
                float k1_8 = k1_4 * k1_4;
                float k2 = 1.0 - abs(ca2);
                float k2_2 = k2 * k2;
                float k2_4 = k2_2 * k2_2;
                float caustic = (k1_8 * k1_8) + 0.7 * (k2_4 * k2_4 * k2_2);
                col += mix(mint, float3(1.0), 0.55) * caustic * (1.0 - smoothstep(0.12, 1.15, r)) * 0.45;

                // Soft aurora haze around the centre.
                col += mix(green, mint, 0.45) * exp(-r * 3.2) * 0.35;

                // Two layers of twinkling round stars.
                float stars = 0.0;
                for (int layer = 0; layer < 2; layer++) {
                    float cells = (layer == 0) ? 12.0 : 21.0;
                    float2 g = uv * cells + float2(layer * 3.7, layer * 5.1);
                    float2 cell = floor(g);
                    float2 f = fract(g) - 0.5;
                    float n = hash21(cell + float2(layer * 7.3, 1.9));
                    float2 off = (float2(fract(n * 13.7), fract(n * 7.3)) - 0.5) * 0.62;
                    float d = length(f - off);
                    float tw = 0.35 + 0.65 * (0.5 + 0.5 * sin(t * (2.6 + layer * 1.7) + n * 6.2831));
                    float size = (layer == 0) ? 0.055 : 0.038;
                    stars += (1.0 - smoothstep(0.0, size, d)) * tw * ((layer == 0) ? 0.75 : 0.55);
                }
                col += float3(0.92, 1.0, 0.96) * stars;

                col *= 1.0 - smoothstep(0.35, 1.9, r);
                col *= (1.0 - clamp(uFade, 0.0, 1.0));
                return half4(col, 1.0);
            }
        """.trimIndent()
    }

    private val dm = resources.displayMetrics.density
    private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val spritePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val streakPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val logoPop = OvershootInterpolator(2.2f)
    private val choreographer: Choreographer by lazy { Choreographer.getInstance() }

    private var shader: RuntimeShader? = null
    private var shaderTried = false
    private var fallbackGradient: Shader? = null
    private var fallbackW = 0
    private var fallbackH = 0

    // Small sprites are drawn once. Per-frame work is only matrix placement and a few blips.
    private val logoMark = makeLogoSprite()
    private val sparkSprites: Array<Bitmap> = arrayOf(
        makeSparkSprite(0xFFFFFFFF.toInt()),
        makeSparkSprite(0xFF7BFFC0.toInt()),
        makeSparkSprite(0xFFFF6FB5.toInt()),
        makeSparkSprite(0xFFFFD36E.toInt())
    )
    private val particleSprites: Array<Bitmap> = arrayOf(
        makeSparkSprite(0xFFFFFFFF.toInt()),
        makeSparkSprite(0xFF7BFFC0.toInt()),
        makeSparkSprite(0xFFFF6FB5.toInt()),
        makeSparkSprite(0xFFFFD36E.toInt()),
        makeSparkSprite(0xFF1ED760.toInt())
    )

    // 9 light streaks: start angle, start radius factor, turns, color and width.
    private val streakStarts = FloatArray(STREAK_COUNT) { i -> (i * 2.399963f) % (Math.PI.toFloat() * 2f) }
    private val streakRadii = floatArrayOf(0.78f, 0.64f, 0.86f, 0.70f, 0.58f, 0.82f, 0.66f, 0.90f, 0.74f)
    private val streakTurns = floatArrayOf(1.55f, -1.25f, 1.85f, -1.45f, 1.15f, -1.75f, 1.35f, -1.60f, 1.70f)
    private val streakColors = intArrayOf(
        0xFF1ED760.toInt(), 0xFF7BFFC0.toInt(), 0xFFFF6FB5.toInt(),
        0xFF22E0D0.toInt(), 0xFFDFFFF0.toInt(), 0xFFFFFFFF.toInt(),
        0xFFFF8FCB.toInt(), 0xFF1ED760.toInt(), 0xFF7BFFC0.toInt()
    )
    private val streakWidths = floatArrayOf(3.4f, 2.6f, 3.0f, 2.4f, 3.6f, 2.2f, 3.2f, 2.8f, 2.5f)

    // 4 shock rings: delay, growth, colour and starting stroke width.
    private val ringColors = intArrayOf(Color.WHITE, 0xFF7BFFC0.toInt(), 0xFFFF6FB5.toInt(), Color.WHITE)
    private val ringDelays = floatArrayOf(0f, 120f, 240f, 360f)
    private val ringGrowth = floatArrayOf(1.05f, 0.78f, 0.62f, 0.45f)

    // 170 glow particles.
    private val particleAngle = FloatArray(PARTICLE_COUNT)
    private val particleSpeed = FloatArray(PARTICLE_COUNT)
    private val particleSize = FloatArray(PARTICLE_COUNT)
    private val particleSprite = IntArray(PARTICLE_COUNT)
    private val particleSpin = FloatArray(PARTICLE_COUNT)

    // 5 orbiting sparks: rings 152, 252, 336 px on a 1080 reference screen.
    private val sparkSpritesForOrbit = intArrayOf(0, 1, 2, 3, 1)
    private val sparkRadiiRef = floatArrayOf(152f, 252f, 336f, 152f, 252f)
    private val sparkAngles = floatArrayOf(0.4f, 2.3f, 4.1f, 5.4f, 1.2f)
    private val sparkSpeeds = floatArrayOf(1.55f, -1.05f, 0.78f, -1.75f, 1.25f)
    private val sparkSizes = floatArrayOf(22f, 28f, 34f, 20f, 26f)

    private val scratch = RectF()
    private var minDim = 1f
    private var cx = 0f
    private var cy = 0f

    private var startNs = 0L
    private var exitStartNs = 0L
    private var lastDrawNs = 0L
    private var uiReady = false
    private var exiting = false
    private var finished = false
    private var needsFrames = false
    private var posted = false
    private var hostVisible = true
    private var onFinished: (() -> Unit)? = null

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            posted = false
            if (finished) return
            onFrame()
        }
    }

    init {
        // The splash covers the whole window and must swallow every touch: nothing under it
        // (Home cards, tab bar, buttons) may react while the intro is on screen.
        isClickable = true
        isFocusable = true
        contentDescription = "Rustify splash"
        setOnTouchListener { _, _ -> true }
        var seed = 0x5EED4201L
        fun next(): Float {
            seed = (seed * 1664525L + 1013904223L) and 0xFFFFFFFFL
            return seed / 4294967296f
        }
        for (i in 0 until PARTICLE_COUNT) {
            particleAngle[i] = next() * (Math.PI.toFloat() * 2f) + (i % 3) * 0.13f
            particleSpeed[i] = 0.45f + next() * 1.05f
            particleSize[i] = 15f + next() * 21f
            particleSprite[i] = (next() * 5f).toInt().coerceIn(0, 4)
            particleSpin[i] = (next() - 0.5f) * 1.4f
        }
    }

    fun start(finishedCallback: () -> Unit) {
        onFinished = finishedCallback
        if (startNs != 0L) return
        startNs = System.nanoTime()
        needsFrames = true
        postFrame()
    }

    /** Called by the activity when the main UI has drawn its first frame. */
    fun markUiReady() {
        uiReady = true
        if (startNs != 0L && !exiting && !finished && (System.nanoTime() - startNs) / 1_000_000L >= HOLD_AT.toLong()) {
            beginExit()
        }
    }

    private fun beginExit() {
        if (exiting || finished) return
        exiting = true
        exitStartNs = System.nanoTime()
        needsFrames = true
        invalidate()
        postFrame()
    }

    private fun postFrame() {
        if (!needsFrames || posted || finished || !isShown || !hostVisible) return
        posted = true
        choreographer.postFrameCallback(frame)
    }

    /** Stops the intro frame callback while the app is paused or hidden. */
    fun pause() {
        hostVisible = false
        if (posted) {
            posted = false
            choreographer.removeFrameCallback(frame)
        }
    }

    /** Restarts the intro callback on resume; no shader or bitmap warm-up is needed. */
    fun resume() {
        if (hostVisible) return
        hostVisible = true
        if (needsFrames) postFrame()
    }

    private fun onFrame() {
        if (finished || !hostVisible) return
        if (exiting) {
            val exitT = ((System.nanoTime() - exitStartNs) / 1_000_000f / EXIT_MS).coerceIn(0f, 1f)
            if (exitT >= 1f) {
                finish()
                return
            }
            invalidate()
            postFrame()
            return
        }
        val elapsed = (System.nanoTime() - startNs) / 1_000_000f
        if (elapsed >= HOLD_AT) {
            invalidate()
            if (uiReady) {
                beginExit()
            } else {
                // Pure black with the calm logo: stop all callbacks until UI is ready.
                needsFrames = false
            }
            return
        }
        // Hold the intro at about 60 fps even on a 120 Hz display to save power.
        val now = System.nanoTime()
        if (lastDrawNs == 0L || now - lastDrawNs >= 15_500_000L) {
            lastDrawNs = now
            invalidate()
        }
        postFrame()
    }

    private fun finish() {
        finished = true
        needsFrames = false
        posted = false
        val cb = onFinished
        onFinished = null
        cb?.invoke()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        postFrame()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = true

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == View.VISIBLE) {
            postFrame()
        } else {
            choreographer.removeFrameCallback(frame)
            posted = false
        }
    }

    override fun onDetachedFromWindow() {
        choreographer.removeFrameCallback(frame)
        posted = false
        needsFrames = false
        onFinished = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (finished || w <= 0f || h <= 0f) {
            canvas.drawColor(Color.BLACK)
            return
        }
        canvas.drawColor(Color.BLACK)
        val now = System.nanoTime()
        val elapsed = if (startNs != 0L) (now - startNs) / 1_000_000f else 0f
        val exitingNow = exiting
        val exitT = if (exitingNow) ((now - exitStartNs) / 1_000_000f / EXIT_MS).coerceIn(0f, 1f) else 0f
        cx = w / 2f
        cy = h / 2f
        minDim = minOf(w, h).coerceAtLeast(1f)

        val fadeT = smoothstep(FADE_START, HOLD_AT, elapsed)
        val fadeLeft = 1f - fadeT
        val logoSize = minDim * 0.34f
        val logoR = logoSize / 2f

        // 1) Full-screen GPU aurora shader. It is not drawn once it reaches black.
        if (!exitingNow && elapsed < HOLD_AT && fadeT < 0.999f) {
            if (!shaderTried) {
                shaderTried = true
                shader = runCatching { RuntimeShader(AGSL) }.getOrNull()
            }
            val rs = shader
            if (rs != null) {
                rs.setFloatUniform("uRes", w, h)
                rs.setFloatUniform("uTime", elapsed / 1000f)
                rs.setFloatUniform("uFade", fadeT)
                shaderPaint.shader = rs
                canvas.drawRect(0f, 0f, w, h, shaderPaint)
                shaderPaint.shader = null
            } else {
                if (fallbackGradient == null || fallbackW != width || fallbackH != height) {
                    fallbackW = width
                    fallbackH = height
                    fallbackGradient = RadialGradient(
                        cx, cy, minDim * 0.72f,
                        intArrayOf(0xFF7BFFC0.toInt(), 0xFF1ED760.toInt(), 0xFFFF6FB5.toInt(), 0xFF112A22.toInt(), Color.BLACK),
                        floatArrayOf(0f, 0.28f, 0.58f, 0.82f, 1f), Shader.TileMode.CLAMP
                    )
                }
                shaderPaint.shader = fallbackGradient
                shaderPaint.alpha = ((1f - fadeT) * 255f).toInt().coerceIn(0, 255)
                canvas.drawRect(0f, 0f, w, h, shaderPaint)
                shaderPaint.alpha = 255
                shaderPaint.shader = null
            }
        }

        // 2) Nine light streaks spiral into the centre during the first 0.72 s.
        if (RenderGate.effectsAllowed(this) && !exitingNow && elapsed < STREAK_END) {
            drawStreaks(canvas, elapsed, logoR)
        }

        // 3) Expanding shock rings from the logo snap-in.
        val ringBase = elapsed - RING_START
        if (RenderGate.effectsAllowed(this) && !exitingNow && ringBase > 0f && ringBase < RING_MS + 420f && fadeLeft > 0.01f) {
            for (i in 0 until 4) {
                val rt = ((ringBase - ringDelays[i]) / RING_MS).coerceIn(0f, 1f)
                if (rt <= 0f || rt >= 1f) continue
                val radius = logoR * (1.02f + ringGrowth[i] * 2.15f * rt)
                val stroke = (5.2f - 3.8f * rt) * dm
                ringPaint.strokeWidth = stroke.coerceAtLeast(1f)
                val edge = (1f - rt)
                ringPaint.color = Ui.withAlpha(ringColors[i], edge * edge * 0.72f * fadeLeft)
                canvas.drawCircle(cx, cy, radius, ringPaint)
            }
        }

        // 4) About 170 glowing particles burst outward from behind the mark.
        val fxAllowed = RenderGate.effectsAllowed(this)
        val burstT = ((elapsed - BURST_START) / BURST_MS).coerceIn(0f, 1f)
        if (fxAllowed && !exitingNow && elapsed >= BURST_START && burstT < 1f && fadeLeft > 0.01f) {
            drawParticles(canvas, burstT, logoR, fadeLeft)
        }

        // 5) Orbiting sparks and green glow around the mark, fading out by 4.2 s.
        val logoStarted = elapsed >= LOGO_START || exitingNow
        val popT = ((elapsed - LOGO_START) / LOGO_POP_MS).coerceIn(0f, 1f)
        val beat = beatScale(elapsed)
        if (!exitingNow && logoStarted) {
            val beatT = ((elapsed - BEAT_START) / (HOLD_AT - BEAT_START)).coerceIn(0f, 1f)
            val pumpEnv = if (beatT <= 0f || beatT >= 1f) 0f else 1f - beatT
            val glowAlpha = 0.085f + 0.16f * pumpEnv * (0.5f + 0.5f * sin((elapsed - BEAT_START) / 70f))
            // Bloom behind the mark: bright while it pops, then lets go into the gentle pump.
            val bloom = (1f - smoothstep(0.18f, 0.95f, popT)) * 0.26f
            val halo = (glowAlpha + bloom) * fadeLeft.coerceAtLeast(0.0f) + if (elapsed >= HOLD_AT) 0.085f else 0f
            if (halo > 0.004f && fxAllowed) {
                glowPaint.color = Ui.withAlpha(0xFF1ED760.toInt(), halo.coerceIn(0f, 0.4f))
                canvas.drawCircle(cx, cy, logoR * 1.72f * beat, glowPaint)
                glowPaint.color = Ui.withAlpha(0xFF7BFFC0.toInt(), (halo * 0.45f).coerceIn(0f, 0.2f))
                canvas.drawCircle(cx, cy, logoR * 1.16f * beat, glowPaint)
            }
            if (fxAllowed && elapsed < HOLD_AT && fadeLeft > 0.01f) drawSparks(canvas, elapsed, fadeLeft)
        }

        // 6) The Spotify mark: snap in with overshoot, beat, fade with the exit.
        if (logoStarted) {
            val eased = if (popT > 0f) logoPop.getInterpolation(popT) else 1f
            var scale = if (exitingNow) 1f else (0.16f + 0.84f * eased) * beat
            var alpha = if (exitingNow) 1f - exitT else popT.coerceIn(0f, 1f)
            if (exitingNow) scale *= 1f + 0.055f * exitT
            val size = logoSize * scale
            spritePaint.alpha = (alpha.coerceIn(0f, 1f) * 255f).toInt().coerceIn(0, 255)
            scratch.set(cx - size / 2f, cy - size / 2f, cx + size / 2f, cy + size / 2f)
            canvas.drawBitmap(logoMark, null, scratch, spritePaint)
            spritePaint.alpha = 255
        }
    }

    private fun drawStreaks(canvas: Canvas, elapsed: Float, logoR: Float) {
        val p = (elapsed / STREAK_END).coerceIn(0f, 1f)
        val alphaBase = if (p > 0.82f) 1f - smoothstep(0.82f, 1f, p) else 1f
        val startR = minDim * 0.62f
        val endR = logoR * 0.18f
        for (i in 0 until STREAK_COUNT) {
            val localP = ((p - i * 0.035f) / (1f - i * 0.035f)).coerceIn(0f, 1f)
            if (localP <= 0f) continue
            val e = localP * localP * (3f - 2f * localP)
            val radius = (startR * streakRadii[i] * (1f - e) + endR * e)
            val angle = streakStarts[i] + streakTurns[i] * e * Math.PI.toFloat() * 1.35f
            val px = cx + cos(angle) * radius
            val py = cy + sin(angle) * radius
            // Tail: a short spiral segment behind the head.
            val tailAngle = angle - streakTurns[i] * 0.36f
            val tailRadius = radius + (startR * 0.11f) * (1f - e * 0.5f)
            val tx = cx + cos(tailAngle) * tailRadius
            val ty = cy + sin(tailAngle) * tailRadius
            val alpha = (alphaBase * (0.45f + 0.55f * e)).coerceIn(0f, 1f)
            streakPaint.color = Ui.withAlpha(streakColors[i], alpha * 0.30f)
            streakPaint.strokeWidth = streakWidths[i] * dm * 2.2f
            canvas.drawLine(tx, ty, px, py, streakPaint)
            streakPaint.color = Ui.withAlpha(streakColors[i], alpha)
            streakPaint.strokeWidth = streakWidths[i] * dm
            canvas.drawLine(tx, ty, px, py, streakPaint)
            glowPaint.color = Ui.withAlpha(streakColors[i], alpha * 0.55f)
            canvas.drawCircle(px, py, 7.5f * dm, glowPaint)
            glowPaint.color = Ui.withAlpha(Color.WHITE, alpha * 0.9f)
            canvas.drawCircle(px, py, 2.6f * dm, glowPaint)
        }
    }

    private fun drawParticles(canvas: Canvas, t: Float, logoR: Float, fadeLeft: Float) {
        val e = 1f - (1f - t) * (1f - t)
        val alphaBase = (1f - smoothstep(0.38f, 1f, t)) * fadeLeft
        if (alphaBase <= 0.01f) return
        val maxReach = minDim * 0.72f
        for (i in 0 until PARTICLE_COUNT) {
            val dist = logoR * 0.82f + e * (maxReach * (0.22f + particleSpeed[i] * 0.78f))
            val a = particleAngle[i] + particleSpin[i] * t * 0.35f
            val x = cx + cos(a) * dist
            val y = cy + sin(a) * dist
            val bmp = particleSprites[particleSprite[i]]
            val sizeDp = particleSize[i] * (0.55f + 0.45f * (1f - t))
            val half = sizeDp * dm * 0.5f
            val alpha = (alphaBase * (0.62f + 0.38f * (1f - t))).coerceIn(0f, 1f)
            spritePaint.alpha = (alpha * 255f).toInt().coerceIn(0, 255)
            scratch.set(x - half, y - half, x + half, y + half)
            canvas.drawBitmap(bmp, null, scratch, spritePaint)
        }
        spritePaint.alpha = 255
    }

    private fun drawSparks(canvas: Canvas, elapsed: Float, fadeLeft: Float) {
        val pxPerUnit = minDim / 1080f
        val orbitT = (elapsed - LOGO_START) / 1000f
        val appear = ((elapsed - LOGO_START) / 420f).coerceIn(0f, 1f)
        if (appear <= 0f) return
        for (i in 0 until SPARK_COUNT) {
            val angle = sparkAngles[i] + sparkSpeeds[i] * orbitT
            // Fixed orbit rings (about 152 / 252 / 336 px) for the whole intro.
            val radius = sparkRadiiRef[i] * pxPerUnit
            val x = cx + cos(angle) * radius
            val y = cy + sin(angle) * radius
            val bmp = sparkSprites[sparkSpritesForOrbit[i]]
            val size = sparkSizes[i] * dm * (0.55f + 0.45f * fadeLeft) * appear
            val half = size * 0.5f
            spritePaint.alpha = ((0.55f + 0.40f * fadeLeft) * appear * fadeLeft * 255f).toInt().coerceIn(0, 255)
            scratch.set(x - half, y - half, x + half, y + half)
            canvas.drawBitmap(bmp, null, scratch, spritePaint)
        }
        spritePaint.alpha = 255
    }

    /** 1 -> 1.08 -> 0.985 -> 1 quick beat, amplitude easing to zero by 4.2 s. */
    private fun beatScale(elapsed: Float): Float {
        if (elapsed <= BEAT_START || elapsed >= HOLD_AT) return 1f
        val t = (elapsed - BEAT_START) / (HOLD_AT - BEAT_START)
        val amp = (1f - t).coerceIn(0f, 1f).pow(1.25f)
        val phase = ((elapsed - BEAT_START) % BEAT_PERIOD_MS) / BEAT_PERIOD_MS
        val shape = when {
            phase < 0.22f -> smoothstep(0f, 0.22f, phase) * 0.08f
            phase < 0.46f -> 0.08f + (-0.015f - 0.08f) * smoothstep(0.22f, 0.46f, phase)
            phase < 0.72f -> -0.015f + 0.015f * smoothstep(0.46f, 0.72f, phase)
            else -> 0f
        }
        return 1f + amp * shape
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 <= edge0) return if (x >= edge1) 1f else 0f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun makeSparkSprite(color: Int): Bitmap {
        val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = RadialGradient(
            48f, 48f, 46f,
            intArrayOf(Ui.withAlpha(Color.WHITE, 0.95f), Ui.withAlpha(color, 0.85f), Ui.withAlpha(color, 0.28f), Color.TRANSPARENT),
            floatArrayOf(0f, 0.24f, 0.58f, 1f), Shader.TileMode.CLAMP
        )
        c.drawCircle(48f, 48f, 46f, p)
        p.shader = null
        p.color = Color.WHITE
        c.drawCircle(48f, 48f, 8.5f, p)
        return bmp
    }

    private fun makeLogoSprite(): Bitmap {
        val bmp = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val green = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF1ED760.toInt()
            style = Paint.Style.FILL
        }
        c.drawCircle(128f, 128f, 120f, green)
        val black = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        black.strokeWidth = 25f
        c.drawPath(Path().apply { moveTo(64f, 108f); cubicTo(110f, 87f, 160f, 92f, 196f, 120f) }, black)
        black.strokeWidth = 22f
        c.drawPath(Path().apply { moveTo(69f, 141f); cubicTo(108f, 124f, 150f, 128f, 181f, 149f) }, black)
        black.strokeWidth = 20f
        c.drawPath(Path().apply { moveTo(76f, 173f); cubicTo(104f, 160f, 135f, 162f, 160f, 177f) }, black)
        return bmp
    }
}
