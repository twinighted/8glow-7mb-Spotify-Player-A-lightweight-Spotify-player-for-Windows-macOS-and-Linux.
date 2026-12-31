package io.github.twinighted.rustifymobile.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.Choreographer
import android.view.View
import android.view.animation.OvershootInterpolator
import io.github.twinighted.rustifymobile.R
import io.github.twinighted.rustifymobile.core.AppState
import io.github.twinighted.rustifymobile.core.Ui_Color

/**
 * GPU shader splash for fresh starts only. The logo pops in, holds until the UI
 * says it is ready, then bursts out. Frame callbacks stop as soon as the logo has
 * popped and while waiting; nothing runs when the window is hidden.
 */
class SplashView(context: Context) : View(context) {
    companion object {
        val AGSL = """
            uniform float2 uRes;
            uniform float uTime;
            uniform float uBurst;
            uniform float uExit;
            uniform float3 uAccent;

            half4 main(float2 p) {
                float m = min(uRes.x, uRes.y);
                float2 uv = (p - uRes * 0.5) / m;
                float r = length(uv) * 2.0;
                float ang = atan(uv.y, uv.x);
                float swirl = sin(ang * 5.0 + uTime * 1.8 + r * 6.0 + uBurst * 3.0);
                float glow = exp(-r * 2.7) * (0.60 + 0.22 * swirl);
                float ray = pow(max(0.0, sin(ang * 8.0 + uTime * 0.9)), 14.0) * exp(-r * 2.5) * 0.60;
                float ringR = 0.08 + uBurst * 1.02;
                float ring = smoothstep(0.075, 0.0, abs(r - ringR)) * (1.0 - uBurst) * 0.95;
                float ring2 = smoothstep(0.040, 0.0, abs(r - ringR * 0.70)) * (1.0 - uBurst) * 0.45;
                float core = exp(-r * 8.5) * 0.55;
                float3 col = uAccent * (glow * 1.15 + ray + core * 0.55) + float3(0.86, 1.0, 0.92) * (ring + ring2);
                col *= smoothstep(1.85, 0.22, r);
                float ex = clamp(uExit, 0.0, 1.0);
                col += uAccent * ex * ex * (0.55 + 0.45 * exp(-r * 1.6));
                col *= (1.0 - smoothstep(0.35, 1.0, ex));
                return half4(col, 1.0);
            }
        """.trimIndent()
    }

    private val dm = resources.displayMetrics.density
    private val accent = FloatArray(3)
    private var shader: RuntimeShader? = null
    private val shaderPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val logo: Drawable = context.getDrawable(R.drawable.ic_spotify_mark)!!.mutate()
    private val pop = OvershootInterpolator(2.1f)

    private var startNs = 0L
    private var burst = 0f
    private var exitT = 0f
    private var popT = 0f
    private var uiReady = false
    private var exiting = false
    private var exitStartNs = 0L
    private var animating = false
    private var finished = false
    private var onFinished: (() -> Unit)? = null

    private val frame = Choreographer.FrameCallback { frameTimeNs -> onFrame(frameTimeNs) }

    init {
        isClickable = false
    }

    fun start(finishedCallback: () -> Unit) {
        onFinished = finishedCallback
        if (startNs != 0L) return
        startNs = System.nanoTime()
        animating = true
        Choreographer.getInstance().postFrameCallback(frame)
    }

    /** Called by the activity when the main UI has drawn its first frame. */
    fun markUiReady() {
        uiReady = true
        if (popT >= 1f && !exiting && !finished) beginExit()
    }

    private fun beginExit() {
        if (exiting) return
        exiting = true
        exitStartNs = System.nanoTime()
        if (!animating) {
            animating = true
            Choreographer.getInstance().postFrameCallback(frame)
        }
    }

    private fun onFrame(frameTimeNs: Long) {
        if (finished) return
        val elapsed = (frameTimeNs - startNs) / 1_000_000L
        burst = (elapsed / 520f).coerceIn(0f, 1f)
        popT = ((elapsed - 70f) / 430f).coerceIn(0f, 1f)
        var needsMore = false
        if (exiting) {
            exitT = ((frameTimeNs - exitStartNs) / 280f).coerceIn(0f, 1f)
            if (exitT >= 1f) {
                finish()
                return
            }
            needsMore = true
        } else {
            if (popT >= 1f && uiReady) {
                beginExit()
                needsMore = true
            } else if (popT < 1f) {
                needsMore = true
            }
        }
        invalidate()
        if (needsMore && animating && isShown) {
            Choreographer.getInstance().postFrameCallback(frame)
        } else if (!needsMore && !exiting) {
            // Logo has popped; hold this frame until the UI is ready. No callbacks run while waiting.
            // While the window is hidden, keep animating = true so it resumes when visible again.
            animating = false
        }
    }

    private fun finish() {
        finished = true
        animating = false
        exitT = 1f
        invalidate()
        val cb = onFinished
        onFinished = null
        cb?.invoke()
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        super.onWindowVisibilityChanged(visibility)
        if (visibility == VISIBLE && animating && !finished) {
            Choreographer.getInstance().postFrameCallback(frame)
        } else if (visibility != VISIBLE) {
            Choreographer.getInstance().removeFrameCallback(frame)
        }
    }

    override fun onDetachedFromWindow() {
        Choreographer.getInstance().removeFrameCallback(frame)
        animating = false
        onFinished = null
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawColor(Color.BLACK)
        val accentColor = if (AppState.settings.pulseMode == "custom") {
            Ui_Color.parse(AppState.settings.customColor)?.let { Ui_Color.normalize(it) } ?: Ui.GREEN
        } else Ui.GREEN
        accent[0] = Color.red(accentColor) / 255f
        accent[1] = Color.green(accentColor) / 255f
        accent[2] = Color.blue(accentColor) / 255f
        val rs = shader ?: runCatching { RuntimeShader(AGSL) }.getOrNull()?.also { shader = it }
        if (rs != null) {
            runCatching {
                rs.setFloatUniform("uRes", w, h)
                rs.setFloatUniform("uTime", (burst * 1.4f) + exitT * 0.4f)
                rs.setFloatUniform("uBurst", burst)
                rs.setFloatUniform("uExit", exitT)
                rs.setFloatUniform("uAccent", accent[0], accent[1], accent[2])
                shaderPaint.shader = rs
            }
            canvas.drawRect(0f, 0f, w, h, shaderPaint)
            shaderPaint.shader = null
        } else {
            // Fallback: radial glow.
            val g = android.graphics.RadialGradient(w / 2f, h / 2f, w * 0.7f, intArrayOf(Ui.withAlpha(accentColor, 0.55f), Ui.withAlpha(accentColor, 0.10f), Color.BLACK), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
            shaderPaint.shader = g
            canvas.drawRect(0f, 0f, w, h, shaderPaint)
            shaderPaint.shader = null
        }

        // Burst ring and sparks (procedural, tied to the same burst clock).
        val cx = w / 2f
        val cy = h / 2f
        val maxR = minOf(w, h) * 0.42f
        if (burst < 1f) {
            val r = maxR * (0.12f + burst * 0.88f)
            ringPaint.strokeWidth = (4f - 2.4f * burst) * dm
            ringPaint.color = Ui.withAlpha(Color.WHITE, (1f - burst) * 0.75f)
            canvas.drawCircle(cx, cy, r, ringPaint)
            for (i in 0 until 14) {
                val ang = (i / 14f) * Math.PI.toFloat() * 2f + 0.35f
                val d = r * (0.92f + 0.14f * (i % 3))
                dotPaint.color = Ui.withAlpha(if (i % 2 == 0) Color.WHITE else Ui.lighten(accentColor, 0.35f), (1f - burst) * 0.85f)
                canvas.drawCircle(cx + kotlin.math.cos(ang) * d, cy + kotlin.math.sin(ang) * d, (3.4f - 2.2f * burst) * dm, dotPaint)
            }
        }

        // Logo pop, hold, burst-out.
        if (popT > 0f) {
            val size = minOf(w, h) * 0.46f
            var scale = 0.55f + 0.45f * pop.getInterpolation(popT)
            if (exiting) scale *= 1f + 0.22f * exitT * exitT
            val alpha = if (exiting) (1f - (exitT - 0.25f).coerceAtLeast(0f) / 0.75f).coerceIn(0f, 1f) else popT.coerceIn(0f, 1f)
            val half = size * scale / 2f
            logo.setBounds((cx - half).toInt(), (cy - half).toInt(), (cx + half).toInt(), (cy + half).toInt())
            logo.alpha = (alpha * 255f).toInt().coerceIn(0, 255)
            // Green glow behind the mark.
            if (!exiting) {
                dotPaint.color = Ui.withAlpha(accentColor, 0.16f * alpha)
                canvas.drawCircle(cx, cy, size * 0.62f * scale, dotPaint)
            }
            logo.draw(canvas)
        }
        alpha = if (finished) 0f else 1f - ((exitT - 0.72f) / 0.28f).coerceIn(0f, 1f)
    }
}
