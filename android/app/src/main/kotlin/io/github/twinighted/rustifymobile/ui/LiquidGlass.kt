package io.github.twinighted.rustifymobile.ui

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader

/**
 * True liquid-glass lens for the mini player and the dock. It samples the live
 * backdrop bitmap through an AGSL shader that bends and magnifies pixels inside
 * the rounded shape. The bend is strongest at the rounded rim edges, like a
 * thick glass lens. Pixels are sampled from the cached backdrop only, so the
 * cost per frame is one textured draw with no RenderEffect blur and no offscreen
 * layer. Each view owns one lens and reuses its shader, paint, path and matrix.
 */
class LiquidGlassLens {
    private var shader: RuntimeShader? = null
    private var shaderFailed = false
    private var lastBitmap: Bitmap? = null
    private var bitmapShader: BitmapShader? = null
    private val matrix = Matrix()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val clip = Path()

    fun draw(canvas: Canvas, rect: RectF, radius: Float, backdrop: Bitmap?, edgePx: Float, strengthPx: Float) {
        if (backdrop == null || backdrop.isRecycled || rect.width() <= 1f || rect.height() <= 1f) return
        val sh = shader ?: createShader()
        if (sh == null) {
            drawFallback(canvas, rect, radius, backdrop, strengthPx)
            return
        }
        val bs = if (lastBitmap !== backdrop || bitmapShader == null) {
            lastBitmap = backdrop
            BitmapShader(backdrop, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).also {
                bitmapShader = it
                sh.setInputShader("content", it)
            }
        } else {
            bitmapShader!!
        }
        matrix.reset()
        matrix.setScale(rect.width() / backdrop.width.toFloat(), rect.height() / backdrop.height.toFloat())
        matrix.postTranslate(rect.left, rect.top)
        bs.setLocalMatrix(matrix)
        sh.setFloatUniform("origin", rect.left, rect.top)
        sh.setFloatUniform("size", rect.width(), rect.height())
        sh.setFloatUniform("corner", radius.coerceIn(0f, minOf(rect.width(), rect.height()) * 0.5f))
        sh.setFloatUniform("edge", edgePx.coerceAtLeast(1f))
        sh.setFloatUniform("strength", strengthPx.coerceAtLeast(0f))
        paint.shader = sh
        canvas.drawRoundRect(rect, radius, radius, paint)
        paint.shader = null
    }

    private fun createShader(): RuntimeShader? {
        if (shaderFailed) return null
        val made = runCatching {
            RuntimeShader(AGSL).also { s ->
                shader = s
            }
        }.getOrNull()
        if (made == null) shaderFailed = true
        return made
    }

    /** Simple magnified rounded draw if a future GPU rejects the AGSL shader. */
    private fun drawFallback(canvas: Canvas, rect: RectF, radius: Float, backdrop: Bitmap, strengthPx: Float) {
        clip.reset()
        clip.addRoundRect(rect, radius, radius, Path.Direction.CW)
        val save = canvas.save()
        canvas.clipPath(clip)
        val grow = strengthPx * 0.5f
        matrix.reset()
        matrix.setScale(
            (rect.width() + grow * 2f) / backdrop.width.toFloat(),
            (rect.height() + grow * 2f) / backdrop.height.toFloat()
        )
        matrix.postTranslate(rect.left - grow, rect.top - grow)
        val sh = BitmapShader(backdrop, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
        sh.setLocalMatrix(matrix)
        fallbackPaint.shader = sh
        canvas.drawRect(rect, fallbackPaint)
        fallbackPaint.shader = null
        canvas.restoreToCount(save)
    }

    private companion object {
        // Rounded-rect distance field: bend and magnify the backdrop near the rim,
        // add a small centre magnification and a thin bright edge lift. No dark fill.
        const val AGSL = """
            uniform shader content;
            uniform float2 origin;
            uniform float2 size;
            uniform float corner;
            uniform float edge;
            uniform float strength;

            float sdRoundBox(float2 p, float2 halfSize, float r) {
                float2 q = abs(p) - halfSize + float2(r);
                return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
            }

            half4 main(float2 coord) {
                float2 local = coord - origin;
                float2 halfSize = size * 0.5;
                float2 c = local - halfSize;
                float d = sdRoundBox(c, halfSize, corner);
                float inside = -d;
                float t = 1.0 - smoothstep(0.0, edge, inside);
                t = t * t;
                float2 dir = c / (length(c) + 0.001);
                float2 p = local - dir * (t * strength);
                // Soft barrel magnification, stronger at the rim.
                p = halfSize + (p - halfSize) * (1.0 - 0.045 * t);
                half4 col = content.eval(p + origin);
                float lift = 0.10 * t;
                col.r = min(1.0, col.r + lift);
                col.g = min(1.0, col.g + lift);
                col.b = min(1.0, col.b + lift);
                return col;
            }
        """
    }
}
