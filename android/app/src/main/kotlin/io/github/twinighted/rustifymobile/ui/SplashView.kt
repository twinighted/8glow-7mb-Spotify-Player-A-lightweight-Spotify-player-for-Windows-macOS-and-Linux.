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
import android.view.View
import android.view.animation.OvershootInterpolator

/**
 * Fresh-start shader splash (the sakura idea). A GPU-only AGSL background draws
 * a turning green/mint/pink/teal vortex, soft centre rays, caustic light lines
 * and two layers of twinkling round stars. Over it, five green notes and eight
 * pink leaves orbit fast on different rings, spin, merge in the centre, and the
 * green Spotify mark snaps in with overshoot, ripple rings and ~140 green dots.
 * Everything then fades to pure black while the calm logo waits for the UI.
 *
 * Frame callbacks run only during the intro and the short exit fade. While the
 * logo holds (UI not ready yet) or when the window is hidden/screen off, no
 * callback or timer runs.
 */
class SplashView(context: Context) : View(context) {
    companion object {
        private const val MERGE_START = 1120f
        private const val MERGE_END = 1640f
        private const val LOGO_START = 1540f
        private const val LOGO_POP_MS = 520f
        private const val RING_START = 1760f
        private const val RING_MS = 680f
        private const val DOT_START = 1850f
        private const val DOT_MS = 900f
        private const val FADE_START = 2460f
        private const val FADE_MS = 660f
        private const val HOLD_AT = FADE_START + FADE_MS
        private const val EXIT_MS = 260f
        private const val DOT_COUNT = 140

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
                if (r > 1.62) {
                    return half4(0.0, 0.0, 0.0, 1.0);
                }
                float ang = atan(uv.y, uv.x);
                float a = ang + uTime * 1.35 * (1.35 - 0.65 * smoothstep(0.05, 0.95, r)) + r * 2.6;
                float swirl = 0.5 + 0.5 * sin(a * 2.0 + r * 7.0 - uTime * 2.4);
                float swirl2 = 0.5 + 0.5 * sin(a * 3.0 - r * 5.0 + uTime * 1.8);
                float3 green = float3(0.118, 0.843, 0.376);
                float3 mint = float3(0.55, 1.0, 0.82);
                float3 pink = float3(1.0, 0.43, 0.70);
                float3 teal = float3(0.06, 0.86, 0.78);
                float3 col = mix(green, teal, smoothstep(0.0, 1.0, swirl));
                col = mix(col, pink, smoothstep(0.35, 1.0, swirl2) * smoothstep(0.12, 0.78, r) * 0.78);
                col = mix(col, mint, exp(-r * 4.4) * 0.55);
                float body = smoothstep(1.42, 0.12, r);
                col *= (0.20 + 0.80 * body) * (0.58 + 0.42 * swirl);
                // Soft rays from the centre and bright caustics, using repeated products instead of pow.
                float ray1 = max(0.0, sin(ang * 7.0 + uTime * 1.5 + r * 4.0 * sin(uTime * 0.7)));
                float ray1_2 = ray1 * ray1;
                float ray1_4 = ray1_2 * ray1_2;
                col += mix(mint, float3(1.0), 0.35) * (ray1_4 * ray1) * exp(-r * 2.6) * 0.42;
                float ray2 = max(0.0, sin(ang * 11.0 - uTime * 1.9 + 1.3));
                float ray2_2 = ray2 * ray2;
                float ray2_4 = ray2_2 * ray2_2;
                float ray2_8 = ray2_4 * ray2_4;
                col += pink * (ray2_8 * ray2) * exp(-r * 3.4) * 0.24;
                float c1 = sin(uv.x * 18.0 + sin(uv.y * 11.0 + uTime * 1.3) * 2.4 + uTime * 0.8);
                float c2 = sin(uv.y * 21.0 - sin(uv.x * 13.0 - uTime * 1.1) * 2.2 - uTime * 0.6);
                float k1 = 1.0 - abs(c1);
                float k1_2 = k1 * k1;
                float k1_4 = k1_2 * k1_2;
                float k1_8 = k1_4 * k1_4;
                float k2 = 1.0 - abs(c2);
                float k2_2 = k2 * k2;
                float k2_4 = k2_2 * k2_2;
                float k2_8 = k2_4 * k2_4;
                float caustic = (k1_8 * k1_8) + 0.75 * (k2_8 * k2_8 * k2_2);
                col += mix(mint, float3(1.0), 0.55) * caustic * smoothstep(1.0, 0.15, r) * 0.55;
                // Two layers of twinkling round stars.
                float stars = 0.0;
                for (int layer = 0; layer < 2; layer++) {
                    float cells = (layer == 0) ? 11.0 : 19.0;
                    float2 g = uv * cells + float2(layer * 3.7, layer * 5.1);
                    float2 cell = floor(g);
                    float2 f = fract(g) - 0.5;
                    float n = hash21(cell + float2(layer * 7.3, 1.9));
                    float2 off = (float2(fract(n * 13.7), fract(n * 7.3)) - 0.5) * 0.62;
                    float d = length(f - off);
                    float tw = 0.35 + 0.65 * (0.5 + 0.5 * sin(uTime * (2.6 + layer * 1.7) + n * 6.2831));
                    float size = (layer == 0) ? 0.055 : 0.038;
                    stars += smoothstep(size, 0.0, d) * tw * ((layer == 0) ? 0.75 : 0.55);
                }
                col += float3(0.92, 1.0, 0.96) * stars;
                col *= smoothstep(1.62, 0.32, r);
                col *= (1.0 - clamp(uFade, 0.0, 1.0));
                return half4(col, 1.0);
            }
        """.trimIndent()
    }

    private val dm = resources.displayMetrics.density
    private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val spritePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val logoPop = OvershootInterpolator(2.4f)
    private val choreographer: Choreographer by lazy { Choreographer.getInstance() }

    private var shader: RuntimeShader? = null
    private var shaderTried = false
    private var fallbackGradient: Shader? = null
    private var fallbackW = 0
    private var fallbackH = 0

    // Small sprites are drawn once. Per-frame work is only matrix placement and blips.
    private val noteGreen = makeNoteSprite(0xFF1ED760.toInt())
    private val noteMint = makeNoteSprite(0xFF7BFFC0.toInt())
    private val leafPink = makeLeafSprite(0xFFFF6FB5.toInt())
    private val leafLight = makeLeafSprite(0xFFFF9CCB.toInt())
    private val logoMark = makeLogoSprite()

    private val noteRings = floatArrayOf(0.19f, 0.28f, 0.36f, 0.43f, 0.24f)
    private val noteSpeeds = floatArrayOf(7.6f, -6.4f, 8.8f, -5.8f, 9.4f)
    private val noteSpins = floatArrayOf(4.2f, -3.6f, 5.2f, -4.6f, 3.8f)
    private val noteStarts = floatArrayOf(0.2f, 1.5f, 2.9f, 4.3f, 5.4f)
    private val noteSizes = floatArrayOf(42f, 36f, 44f, 34f, 38f)
    private val noteSprites = arrayOf(noteGreen, noteGreen, noteMint, noteGreen, noteMint)

    private val leafRings = floatArrayOf(0.15f, 0.26f, 0.32f, 0.22f, 0.38f, 0.30f, 0.41f, 0.17f)
    private val leafSpeeds = floatArrayOf(-7.0f, 6.6f, -8.4f, 7.8f, -6.2f, 8.9f, -5.6f, 7.2f)
    private val leafSpins = floatArrayOf(5.6f, -4.8f, 6.4f, -5.4f, 4.6f, -6.2f, 5.0f, -4.2f)
    private val leafStarts = floatArrayOf(0.5f, 2.1f, 3.4f, 4.6f, 5.8f, 1.1f, 2.7f, 0.0f)
    private val leafSizes = floatArrayOf(31f, 26f, 34f, 28f, 36f, 30f, 27f, 33f)
    private val leafSprites = arrayOf(leafPink, leafLight, leafPink, leafLight, leafPink, leafLight, leafPink, leafLight)

    private val dotAngle = FloatArray(DOT_COUNT)
    private val dotSpeed = FloatArray(DOT_COUNT)
    private val dotSize = FloatArray(DOT_COUNT)
    private val dotShade = IntArray(DOT_COUNT)
    private val dotColors = intArrayOf(0xFF1ED760.toInt(), 0xFF7BFFC0.toInt(), 0xFFB6FFD9.toInt())
    private val scratch = RectF()

    private var startNs = 0L
    private var exitStartNs = 0L
    private var lastDrawNs = 0L
    private var uiReady = false
    private var exiting = false
    private var finished = false
    private var needsFrames = false
    private var posted = false
    private var onFinished: (() -> Unit)? = null

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            posted = false
            if (finished) return
            onFrame()
        }
    }

    init {
        isClickable = false
        var seed = 0x5EED1234L
        fun next(): Float {
            seed = (seed * 1664525L + 1013904223L) and 0xFFFFFFFFL
            return (seed / 4294967296f)
        }
        for (i in 0 until DOT_COUNT) {
            dotAngle[i] = next() * (Math.PI.toFloat() * 2f)
            dotSpeed[i] = 0.35f + next() * 0.95f
            dotSize[i] = 0.55f + next() * 0.85f
            dotShade[i] = (next() * 3f).toInt().coerceIn(0, 2)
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
        if (!needsFrames || posted || finished || !isShown) return
        posted = true
        choreographer.postFrameCallback(frame)
    }

    private fun onFrame() {
        if (finished) return
        val elapsed = ((System.nanoTime() - startNs) / 1_000_000f)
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
        val fadeT = smoothstep(FADE_START, HOLD_AT, elapsed)
        val fadeLeft = 1f - fadeT
        val minDim = minOf(w, h)
        val cx = w / 2f
        val cy = h / 2f

        // 1) Full-screen GPU shader. Once the fade has reached black it is not drawn at all.
        if (elapsed < HOLD_AT && fadeT < 0.999f) {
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
                    fallbackW = width; fallbackH = height
                    fallbackGradient = RadialGradient(
                        cx, cy, minDim * 0.72f,
                        intArrayOf(0xFF2DE39A.toInt(), 0xFF1ED760.toInt(), 0xFFFF6FB5.toInt(), Color.BLACK),
                        floatArrayOf(0f, 0.35f, 0.68f, 1f), Shader.TileMode.CLAMP
                    )
                }
                shaderPaint.shader = fallbackGradient
                shaderPaint.alpha = ((1f - fadeT) * 255f).toInt().coerceIn(0, 255)
                canvas.drawRect(0f, 0f, w, h, shaderPaint)
                shaderPaint.alpha = 255
                shaderPaint.shader = null
            }
        }

        // 2) Five green notes and eight pink leaves orbit, spin and merge.
        if (elapsed < MERGE_END) {
            val merge = smoothstep(MERGE_START, MERGE_END, elapsed)
            val shrink = 1f - merge
            val alpha = (1f - smoothstep(MERGE_START + 120f, MERGE_END, elapsed)).coerceIn(0f, 1f)
            drawOrbit(canvas, noteSprites, noteRings, noteSpeeds, noteSpins, noteStarts, noteSizes, elapsed, minDim, cx, cy, shrink, alpha)
            drawOrbit(canvas, leafSprites, leafRings, leafSpeeds, leafSpins, leafStarts, leafSizes, elapsed, minDim, cx, cy, shrink, alpha)
        }

        val logoSize = minDim * 0.34f
        val logoR = logoSize / 2f
        val popT = ((elapsed - LOGO_START) / LOGO_POP_MS).coerceIn(0f, 1f)

        // 3) Expanding ripple rings from the logo snap-in.
        val ringBase = elapsed - RING_START
        if (ringBase > 0f && ringBase < RING_MS + 260f && fadeLeft > 0.01f) {
            for (i in 0 until 3) {
                val rt = ((ringBase - i * 120f) / RING_MS).coerceIn(0f, 1f)
                if (rt <= 0f || rt >= 1f) continue
                val radius = logoR * (1.04f + (0.95f + i * 0.52f) * rt)
                ringPaint.strokeWidth = ((4.6f - 3.1f * rt) * dm).coerceAtLeast(1f)
                ringPaint.color = Ui.withAlpha(if (i == 1) Color.WHITE else 0xFF7BFFC0.toInt(), ((1f - rt) * (1f - rt) * 0.62f * fadeLeft))
                canvas.drawCircle(cx, cy, radius, ringPaint)
            }
        }

        // 4) Burst of about 140 green dots from behind the mark.
        val dotT = ((elapsed - DOT_START) / DOT_MS).coerceIn(0f, 1f)
        if (elapsed >= DOT_START && dotT < 1f && fadeLeft > 0.01f) {
            val dotAlpha = (1f - smoothstep(0.45f, 1f, dotT)) * fadeLeft
            for (i in 0 until DOT_COUNT) {
                val dist = logoR * (0.95f + dotT * (1.05f + dotSpeed[i] * 2.35f))
                val x = cx + kotlin.math.cos(dotAngle[i]) * dist
                val y = cy + kotlin.math.sin(dotAngle[i]) * dist
                val radius = ((2.0f + dotSize[i] * 2.1f) * dm * (1f - 0.62f * dotT)).coerceAtLeast(0.6f * dm)
                dotPaint.color = Ui.withAlpha(dotColors[dotShade[i]], (dotAlpha * 0.95f).coerceIn(0f, 1f))
                canvas.drawCircle(x, y, radius, dotPaint)
            }
        }

        // 5) Spotify mark: snap in with overshoot, hold calmly, then fade on exit.
        if (elapsed >= LOGO_START || exitingNow) {
            val eased = if (popT > 0f) logoPop.getInterpolation(popT) else 1f
            var scale = if (exitingNow) 1f else (0.18f + 0.82f * eased)
            var alpha = if (exitingNow) 1f - exitT else popT.coerceIn(0f, 1f)
            if (exitingNow) scale *= 1f + 0.06f * exitT
            if (!exitingNow && popT > 0f) {
                // Soft green halo while the mark pops; it is gone before the calm hold.
                val halo = (1f - smoothstep(0.25f, 0.95f, popT)) * 0.22f + (1f - fadeT) * 0.05f
                if (halo > 0.005f) {
                    dotPaint.color = Ui.withAlpha(0xFF1ED760.toInt(), halo.coerceIn(0f, 0.3f))
                    canvas.drawCircle(cx, cy, logoR * 1.55f * scale, dotPaint)
                }
            }
            val size = logoSize * scale
            spritePaint.alpha = (alpha.coerceIn(0f, 1f) * 255f).toInt()
            scratch.set(cx - size / 2f, cy - size / 2f, cx + size / 2f, cy + size / 2f)
            canvas.drawBitmap(logoMark, null, scratch, spritePaint)
            spritePaint.alpha = 255
        }
    }

    private fun drawOrbit(
        canvas: Canvas,
        sprites: Array<Bitmap>,
        rings: FloatArray,
        speeds: FloatArray,
        spins: FloatArray,
        starts: FloatArray,
        sizes: FloatArray,
        elapsed: Float,
        minDim: Float,
        cx: Float,
        cy: Float,
        shrink: Float,
        alpha: Float
    ) {
        if (alpha <= 0.01f) return
        val t = elapsed / 1000f
        for (i in sprites.indices) {
            val angle = starts[i] + speeds[i] * t
            val radius = minDim * rings[i] * shrink
            val x = cx + kotlin.math.cos(angle) * radius
            val y = cy + kotlin.math.sin(angle) * radius
            val bmp = sprites[i]
            val target = sizes[i] * dm * (0.72f + 0.28f * shrink)
            val scale = target / bmp.width
            val save = canvas.save()
            canvas.translate(x, y)
            canvas.rotate((starts[i] * 57.3f + spins[i] * t * 57.2958f) % 360f)
            canvas.scale(scale, scale)
            spritePaint.alpha = (alpha * 255f).toInt().coerceIn(0, 255)
            canvas.drawBitmap(bmp, -bmp.width / 2f, -bmp.height / 2f, spritePaint)
            canvas.restoreToCount(save)
            spritePaint.alpha = 255
        }
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 <= edge0) return if (x >= edge1) 1f else 0f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun makeNoteSprite(color: Int): Bitmap {
        val bmp = Bitmap.createBitmap(128, 128, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.FILL
        }
        c.drawCircle(46f, 94f, 20f, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 12f
        p.strokeCap = Paint.Cap.ROUND
        c.drawLine(63f, 92f, 63f, 30f, p)
        val flag = Path().apply {
            moveTo(63f, 32f)
            cubicTo(84f, 35f, 102f, 49f, 101f, 74f)
        }
        c.drawPath(flag, p)
        return bmp
    }

    private fun makeLeafSprite(color: Int): Bitmap {
        val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.FILL
        }
        val leaf = Path().apply {
            moveTo(48f, 8f)
            cubicTo(76f, 22f, 86f, 50f, 48f, 88f)
            cubicTo(10f, 50f, 20f, 22f, 48f, 8f)
            close()
        }
        c.drawPath(leaf, p)
        val vein = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = Ui.lighten(color, 0.35f)
            style = Paint.Style.STROKE
            strokeWidth = 3.2f
            strokeCap = Paint.Cap.ROUND
        }
        c.drawLine(48f, 20f, 48f, 78f, vein)
        c.drawLine(48f, 38f, 36f, 30f, vein)
        c.drawLine(48f, 52f, 62f, 43f, vein)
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
