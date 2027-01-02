package io.github.twinighted.rustifymobile.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/**
 * Vector icons drawn on a 24x24 grid. No image assets, no extra memory.
 * Paths and helper paints are cached, so pulse redraws allocate nothing.
 */
object Icons {
    private val r = RectF()
    private val fillPaint = Paint()
    private val barPaint = Paint()
    private val pathCache = HashMap<String, Path>()

    private inline fun cachedPath(key: String, build: Path.() -> Unit): Path {
        val hit = pathCache[key]
        if (hit != null) return hit
        val p = Path().apply(build)
        pathCache[key] = p
        return p
    }

    fun draw(canvas: Canvas, name: String, cx: Float, cy: Float, size: Float, paint: Paint, filled: Boolean = false) {
        canvas.save()
        val s = size / 24f
        canvas.translate(cx - size / 2f, cy - size / 2f)
        canvas.scale(s, s)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.1f
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        val f = fillPaint
        f.set(paint)
        f.style = Paint.Style.FILL
        when (name) {
            "play" -> canvas.drawPath(cachedPath("play") { moveTo(7.5f, 4.6f); lineTo(19.4f, 12f); lineTo(7.5f, 19.4f); close() }, f)
            "pause" -> {
                r.set(6.2f, 4.8f, 10.3f, 19.2f); canvas.drawRoundRect(r, 1.7f, 1.7f, f)
                r.set(13.7f, 4.8f, 17.8f, 19.2f); canvas.drawRoundRect(r, 1.7f, 1.7f, f)
            }
            "next" -> {
                canvas.drawPath(cachedPath("next") { moveTo(5.6f, 5f); lineTo(15.2f, 12f); lineTo(5.6f, 19f); close() }, f)
                r.set(16.2f, 5f, 18.8f, 19f); canvas.drawRoundRect(r, 1.2f, 1.2f, f)
            }
            "prev" -> {
                canvas.drawPath(cachedPath("prev") { moveTo(18.4f, 5f); lineTo(8.8f, 12f); lineTo(18.4f, 19f); close() }, f)
                r.set(5.2f, 5f, 7.8f, 19f); canvas.drawRoundRect(r, 1.2f, 1.2f, f)
            }
            "shuffle" -> {
                val a = cachedPath("shuffle") {
                    moveTo(3f, 7f); lineTo(6.4f, 7f)
                    cubicTo(8.4f, 7f, 9.8f, 7.7f, 11.2f, 9.5f)
                    lineTo(14.8f, 14.5f)
                    cubicTo(16.2f, 16.3f, 17.6f, 17f, 19.6f, 17f)
                    lineTo(21f, 17f)
                    moveTo(3f, 17f); lineTo(6.4f, 17f)
                    cubicTo(8.4f, 17f, 9.8f, 16.3f, 11.2f, 14.5f)
                    moveTo(12.8f, 9.5f)
                    cubicTo(14.2f, 7.7f, 15.6f, 7f, 17.6f, 7f)
                    lineTo(21f, 7f)
                    moveTo(18.2f, 4.2f); lineTo(21f, 7f); lineTo(18.2f, 9.8f)
                    moveTo(18.2f, 14.2f); lineTo(21f, 17f); lineTo(18.2f, 19.8f)
                }
                canvas.drawPath(a, paint)
            }
            "repeat", "repeat1" -> {
                val a = cachedPath("repeat") {
                    moveTo(17f, 4.2f); lineTo(20f, 7.2f); lineTo(17f, 10.2f)
                    moveTo(4f, 12f); lineTo(4f, 10.4f)
                    cubicTo(4f, 8.6f, 5.4f, 7.2f, 7.2f, 7.2f)
                    lineTo(19.6f, 7.2f)
                    moveTo(7f, 19.8f); lineTo(4f, 16.8f); lineTo(7f, 13.8f)
                    moveTo(20f, 12f); lineTo(20f, 13.6f)
                    cubicTo(20f, 15.4f, 18.6f, 16.8f, 16.8f, 16.8f)
                    lineTo(4.4f, 16.8f)
                }
                canvas.drawPath(a, paint)
                if (name == "repeat1") {
                    canvas.drawLine(12f, 9.6f, 12f, 14.6f, paint)
                    canvas.drawLine(10.4f, 11.2f, 12f, 9.6f, paint)
                }
            }
            "heart" -> {
                val p = cachedPath("heart") {
                    moveTo(12f, 20.2f)
                    cubicTo(11.2f, 19.6f, 4f, 14.9f, 4f, 9.2f)
                    cubicTo(4f, 6.4f, 6.1f, 4.3f, 8.8f, 4.3f)
                    cubicTo(10.2f, 4.3f, 11.4f, 5f, 12f, 6.1f)
                    cubicTo(12.6f, 5f, 13.8f, 4.3f, 15.2f, 4.3f)
                    cubicTo(17.9f, 4.3f, 20f, 6.4f, 20f, 9.2f)
                    cubicTo(20f, 14.9f, 12.8f, 19.6f, 12f, 20.2f)
                    close()
                }
                if (filled) canvas.drawPath(p, f) else canvas.drawPath(p, paint)
            }
            "download" -> {
                val a = cachedPath("download") {
                    moveTo(12f, 3.6f); lineTo(12f, 14.6f)
                    moveTo(7.6f, 10.4f); lineTo(12f, 14.8f); lineTo(16.4f, 10.4f)
                    moveTo(4.6f, 19.6f); lineTo(19.4f, 19.6f)
                }
                canvas.drawPath(a, paint)
            }
            "downloaded" -> {
                val a = cachedPath("downloaded") {
                    moveTo(5f, 12.4f); lineTo(10f, 17.4f); lineTo(19.4f, 7f)
                    moveTo(4.6f, 20f); lineTo(19.4f, 20f)
                }
                canvas.drawPath(a, paint)
            }
            "lyrics" -> {
                val a = cachedPath("lyrics") {
                    moveTo(5.4f, 4f); lineTo(18.6f, 4f)
                    quadTo(21f, 4f, 21f, 6.4f); lineTo(21f, 14.6f)
                    quadTo(21f, 17f, 18.6f, 17f); lineTo(11.4f, 17f)
                    lineTo(7.2f, 20.6f); lineTo(7.2f, 17f); lineTo(5.4f, 17f)
                    quadTo(3f, 17f, 3f, 14.6f); lineTo(3f, 6.4f)
                    quadTo(3f, 4f, 5.4f, 4f); close()
                    moveTo(7f, 8.4f); lineTo(17f, 8.4f)
                    moveTo(7f, 12.2f); lineTo(14f, 12.2f)
                }
                canvas.drawPath(a, paint)
            }
            "dj" -> {
                canvas.drawCircle(9.6f, 13.6f, 6.2f, paint)
                canvas.drawCircle(9.6f, 13.6f, 1.5f, f)
                val star = cachedPath("dj_star") {
                    moveTo(18.4f, 2.6f); lineTo(19.3f, 5.2f); lineTo(21.8f, 6.1f); lineTo(19.3f, 7f)
                    lineTo(18.4f, 9.5f); lineTo(17.5f, 7f); lineTo(15f, 6.1f); lineTo(17.5f, 5.2f); close()
                }
                canvas.drawPath(star, f)
            }
            "queue" -> {
                canvas.drawLine(8.4f, 6.4f, 20f, 6.4f, paint)
                canvas.drawLine(8.4f, 12f, 20f, 12f, paint)
                canvas.drawLine(8.4f, 17.6f, 20f, 17.6f, paint)
                canvas.drawCircle(4.4f, 6.4f, 1.35f, f)
                canvas.drawCircle(4.4f, 12f, 1.35f, f)
                canvas.drawCircle(4.4f, 17.6f, 1.35f, f)
            }
            "close" -> {
                canvas.drawLine(6f, 6f, 18f, 18f, paint)
                canvas.drawLine(18f, 6f, 6f, 18f, paint)
            }
            "share" -> {
                canvas.drawLine(7.8f, 11.2f, 16.2f, 6.4f, paint)
                canvas.drawLine(7.8f, 12.8f, 16.2f, 17.6f, paint)
                canvas.drawCircle(5.6f, 12f, 2.3f, f)
                canvas.drawCircle(17.8f, 5.6f, 2.3f, f)
                canvas.drawCircle(17.8f, 18.4f, 2.3f, f)
            }
            "home" -> {
                val a = cachedPath("home") {
                    moveTo(3.4f, 11.2f); lineTo(12f, 3.8f); lineTo(20.6f, 11.2f)
                    moveTo(5.6f, 9.6f); lineTo(5.6f, 20f); lineTo(18.4f, 20f); lineTo(18.4f, 9.6f)
                    moveTo(9.8f, 20f); lineTo(9.8f, 14.4f); lineTo(14.2f, 14.4f); lineTo(14.2f, 20f)
                }
                canvas.drawPath(a, paint)
            }
            "search" -> {
                canvas.drawCircle(10.8f, 10.8f, 6.2f, paint)
                canvas.drawLine(15.4f, 15.4f, 20.4f, 20.4f, paint)
            }
            "library" -> {
                canvas.drawLine(5.2f, 5f, 5.2f, 19f, paint)
                canvas.drawLine(9f, 5f, 9f, 19f, paint)
                canvas.drawLine(12.8f, 5f, 12.8f, 19f, paint)
                val bar = barPaint
                bar.set(paint)
                bar.strokeWidth = 2.5f
                canvas.drawLine(16.4f, 5.4f, 19.8f, 19f, bar)
            }
            "settings" -> {
                canvas.drawLine(3.6f, 7f, 20.4f, 7f, paint)
                canvas.drawLine(3.6f, 12f, 20.4f, 12f, paint)
                canvas.drawLine(3.6f, 17f, 20.4f, 17f, paint)
                canvas.drawCircle(9f, 7f, 2.4f, f)
                canvas.drawCircle(15.4f, 12f, 2.4f, f)
                canvas.drawCircle(7.8f, 17f, 2.4f, f)
            }
            "back" -> canvas.drawPath(cachedPath("back") { moveTo(14.6f, 5f); lineTo(7.6f, 12f); lineTo(14.6f, 19f) }, paint)
            "chevron_down" -> canvas.drawPath(cachedPath("chevron_down") { moveTo(5f, 9f); lineTo(12f, 16f); lineTo(19f, 9f) }, paint)
            "check" -> canvas.drawPath(cachedPath("check") { moveTo(5f, 12.4f); lineTo(10f, 17.4f); lineTo(19.4f, 7f) }, paint)
            "spotify" -> {
                canvas.drawCircle(12f, 12f, 8.6f, paint)
                val a = cachedPath("spotify") {
                    moveTo(7.2f, 10.2f); cubicTo(10f, 8.8f, 14.2f, 9.2f, 16.8f, 11.3f)
                    moveTo(7.6f, 13.1f); cubicTo(10f, 12f, 13.4f, 12.4f, 15.4f, 14.1f)
                    moveTo(8.1f, 15.9f); cubicTo(9.9f, 15f, 12.2f, 15.3f, 14f, 16.5f)
                }
                canvas.drawPath(a, paint)
            }
            "trash" -> {
                val a = cachedPath("trash") {
                    moveTo(5f, 7f); lineTo(19f, 7f)
                    moveTo(9.4f, 7f); lineTo(9.4f, 4.6f); lineTo(14.6f, 4.6f); lineTo(14.6f, 7f)
                    moveTo(6.8f, 7f); lineTo(7.8f, 20f); lineTo(16.2f, 20f); lineTo(17.2f, 7f)
                    moveTo(10.4f, 10.6f); lineTo(10.4f, 16.6f)
                    moveTo(13.6f, 10.6f); lineTo(13.6f, 16.6f)
                }
                canvas.drawPath(a, paint)
            }
            "account" -> {
                canvas.drawCircle(12f, 8.4f, 3.8f, paint)
                val a = cachedPath("account") {
                    moveTo(4.8f, 20f); cubicTo(5.6f, 16f, 8.4f, 14f, 12f, 14f); cubicTo(15.6f, 14f, 18.4f, 16f, 19.2f, 20f)
                }
                canvas.drawPath(a, paint)
            }
            "music" -> {
                canvas.drawLine(9.2f, 17.6f, 9.2f, 5.6f, paint)
                canvas.drawLine(9.2f, 5.6f, 19f, 3.6f, paint)
                canvas.drawLine(19f, 3.6f, 19f, 15.6f, paint)
                canvas.drawCircle(6.8f, 17.8f, 2.5f, f)
                canvas.drawCircle(16.6f, 15.8f, 2.5f, f)
            }
            "note" -> {
                canvas.drawLine(10.2f, 17.4f, 10.2f, 5.2f, paint)
                val flag = cachedPath("note") {
                    moveTo(10.2f, 5.2f); cubicTo(13.4f, 5.5f, 16.2f, 7.4f, 16.4f, 10.8f)
                }
                canvas.drawPath(flag, paint)
                canvas.drawCircle(7.8f, 17.6f, 2.6f, f)
            }
            "star" -> {
                val star = cachedPath("star") {
                    moveTo(12f, 3.2f); lineTo(14.7f, 9.0f); lineTo(21.0f, 9.8f); lineTo(16.4f, 14.1f)
                    lineTo(17.6f, 20.4f); lineTo(12f, 17.3f); lineTo(6.4f, 20.4f); lineTo(7.6f, 14.1f)
                    lineTo(3.0f, 9.8f); lineTo(9.3f, 9.0f); close()
                }
                if (filled) canvas.drawPath(star, f) else canvas.drawPath(star, paint)
            }
            "more" -> {
                canvas.drawCircle(5.4f, 12f, 1.7f, f)
                canvas.drawCircle(12f, 12f, 1.7f, f)
                canvas.drawCircle(18.6f, 12f, 1.7f, f)
            }
            "speaker" -> {
                val body = cachedPath("speaker_body") {
                    moveTo(3.8f, 9.4f); lineTo(7.6f, 9.4f); lineTo(12.2f, 5.4f); lineTo(12.2f, 18.6f)
                    lineTo(7.6f, 14.6f); lineTo(3.8f, 14.6f); close()
                }
                canvas.drawPath(body, paint)
                val wave = cachedPath("speaker_wave") {
                    moveTo(15.2f, 9.2f); cubicTo(17.0f, 10.8f, 17.0f, 13.2f, 15.2f, 14.8f)
                }
                canvas.drawPath(wave, paint)
            }
            "speaker_high" -> {
                val body = cachedPath("speaker_high_body") {
                    moveTo(3.2f, 9.4f); lineTo(7.0f, 9.4f); lineTo(11.4f, 5.4f); lineTo(11.4f, 18.6f)
                    lineTo(7.0f, 14.6f); lineTo(3.2f, 14.6f); close()
                }
                canvas.drawPath(body, paint)
                val wave = cachedPath("speaker_high_wave") {
                    moveTo(14.2f, 9.3f); cubicTo(16.0f, 10.8f, 16.0f, 13.2f, 14.2f, 14.7f)
                    moveTo(16.6f, 7.0f); cubicTo(19.8f, 10.0f, 19.8f, 14.0f, 16.6f, 17.0f)
                }
                canvas.drawPath(wave, paint)
            }
            "moon" -> {
                val moon = cachedPath("moon") {
                    addCircle(12f, 12f, 8.2f, Path.Direction.CW)
                    val cut = Path().apply { addCircle(16.6f, 8.6f, 7.4f, Path.Direction.CW) }
                    op(cut, Path.Op.DIFFERENCE)
                }
                canvas.drawPath(moon, f)
            }
            "globe" -> {
                canvas.drawCircle(12f, 12f, 8.4f, paint)
                canvas.drawLine(3.8f, 12f, 20.2f, 12f, paint)
                r.set(8.0f, 3.8f, 16.0f, 20.2f); canvas.drawOval(r, paint)
            }
            "translate" -> {
                // 文 on the left, A on the right.
                canvas.drawLine(4.2f, 8.2f, 11.6f, 8.2f, paint)
                canvas.drawLine(7.9f, 4.8f, 7.9f, 8.2f, paint)
                canvas.drawLine(5.2f, 11.2f, 10.6f, 18.2f, paint)
                canvas.drawLine(10.6f, 11.2f, 5.2f, 18.2f, paint)
                canvas.drawLine(13.4f, 19.2f, 16.2f, 9.2f, paint)
                canvas.drawLine(16.2f, 9.2f, 19.0f, 19.2f, paint)
                canvas.drawLine(14.5f, 15.8f, 17.9f, 15.8f, paint)
            }
            else -> canvas.drawCircle(12f, 12f, 8f, paint)
        }
        canvas.restore()
    }
}
