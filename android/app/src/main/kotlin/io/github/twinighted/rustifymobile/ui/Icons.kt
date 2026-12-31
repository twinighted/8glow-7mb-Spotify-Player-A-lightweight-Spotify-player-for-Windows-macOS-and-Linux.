package io.github.twinighted.rustifymobile.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF

/** Vector icons drawn on a 24x24 grid. No image assets, no extra memory. */
object Icons {
    private val r = RectF()

    fun draw(canvas: Canvas, name: String, cx: Float, cy: Float, size: Float, paint: Paint, filled: Boolean = false) {
        canvas.save()
        val s = size / 24f
        canvas.translate(cx - size / 2f, cy - size / 2f)
        canvas.scale(s, s)
        paint.style = Paint.Style.STROKE
        paint.strokeWidth = 2.1f
        paint.strokeCap = Paint.Cap.ROUND
        paint.strokeJoin = Paint.Join.ROUND
        val f = Paint(paint).apply { style = Paint.Style.FILL }
        val p = Path()
        when (name) {
            "play" -> { p.moveTo(7.5f, 4.6f); p.lineTo(19.4f, 12f); p.lineTo(7.5f, 19.4f); p.close(); canvas.drawPath(p, f) }
            "pause" -> {
                r.set(6.2f, 4.8f, 10.3f, 19.2f); canvas.drawRoundRect(r, 1.7f, 1.7f, f)
                r.set(13.7f, 4.8f, 17.8f, 19.2f); canvas.drawRoundRect(r, 1.7f, 1.7f, f)
            }
            "next" -> {
                p.moveTo(5.6f, 5f); p.lineTo(15.2f, 12f); p.lineTo(5.6f, 19f); p.close(); canvas.drawPath(p, f)
                r.set(16.2f, 5f, 18.8f, 19f); canvas.drawRoundRect(r, 1.2f, 1.2f, f)
            }
            "prev" -> {
                p.moveTo(18.4f, 5f); p.lineTo(8.8f, 12f); p.lineTo(18.4f, 19f); p.close(); canvas.drawPath(p, f)
                r.set(5.2f, 5f, 7.8f, 19f); canvas.drawRoundRect(r, 1.2f, 1.2f, f)
            }
            "shuffle" -> {
                val a = Path().apply {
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
                val a = Path().apply {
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
                p.moveTo(12f, 20.2f)
                p.cubicTo(11.2f, 19.6f, 4f, 14.9f, 4f, 9.2f)
                p.cubicTo(4f, 6.4f, 6.1f, 4.3f, 8.8f, 4.3f)
                p.cubicTo(10.2f, 4.3f, 11.4f, 5f, 12f, 6.1f)
                p.cubicTo(12.6f, 5f, 13.8f, 4.3f, 15.2f, 4.3f)
                p.cubicTo(17.9f, 4.3f, 20f, 6.4f, 20f, 9.2f)
                p.cubicTo(20f, 14.9f, 12.8f, 19.6f, 12f, 20.2f)
                p.close()
                if (filled) canvas.drawPath(p, f) else canvas.drawPath(p, paint)
            }
            "download" -> {
                val a = Path().apply {
                    moveTo(12f, 3.6f); lineTo(12f, 14.6f)
                    moveTo(7.6f, 10.4f); lineTo(12f, 14.8f); lineTo(16.4f, 10.4f)
                    moveTo(4.6f, 19.6f); lineTo(19.4f, 19.6f)
                }
                canvas.drawPath(a, paint)
            }
            "downloaded" -> {
                val a = Path().apply {
                    moveTo(5f, 12.4f); lineTo(10f, 17.4f); lineTo(19.4f, 7f)
                    moveTo(4.6f, 20f); lineTo(19.4f, 20f)
                }
                canvas.drawPath(a, paint)
            }
            "lyrics" -> {
                val a = Path().apply {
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
            "canvas" -> {
                r.set(3f, 5f, 21f, 19f); canvas.drawRoundRect(r, 3.4f, 3.4f, paint)
                p.moveTo(10f, 9f); p.lineTo(16f, 12f); p.lineTo(10f, 15f); p.close(); canvas.drawPath(p, f)
            }
            "dj" -> {
                canvas.drawCircle(9.6f, 13.6f, 6.2f, paint)
                canvas.drawCircle(9.6f, 13.6f, 1.5f, f)
                val star = Path().apply {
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
                val a = Path().apply {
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
                val bar = Paint(paint).apply { strokeWidth = 2.5f }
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
            "back" -> {
                val a = Path().apply { moveTo(14.6f, 5f); lineTo(7.6f, 12f); lineTo(14.6f, 19f) }
                canvas.drawPath(a, paint)
            }
            "chevron_down" -> {
                val a = Path().apply { moveTo(5f, 9f); lineTo(12f, 16f); lineTo(19f, 9f) }
                canvas.drawPath(a, paint)
            }
            "check" -> {
                val a = Path().apply { moveTo(5f, 12.4f); lineTo(10f, 17.4f); lineTo(19.4f, 7f) }
                canvas.drawPath(a, paint)
            }
            "spotify" -> {
                canvas.drawCircle(12f, 12f, 8.6f, paint)
                val a = Path().apply {
                    moveTo(7.2f, 10.2f); cubicTo(10f, 8.8f, 14.2f, 9.2f, 16.8f, 11.3f)
                    moveTo(7.6f, 13.1f); cubicTo(10f, 12f, 13.4f, 12.4f, 15.4f, 14.1f)
                    moveTo(8.1f, 15.9f); cubicTo(9.9f, 15f, 12.2f, 15.3f, 14f, 16.5f)
                }
                canvas.drawPath(a, paint)
            }
            "trash" -> {
                val a = Path().apply {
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
                val a = Path().apply {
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
                val flag = Path().apply {
                    moveTo(10.2f, 5.2f); cubicTo(13.4f, 5.5f, 16.2f, 7.4f, 16.4f, 10.8f)
                }
                canvas.drawPath(flag, paint)
                canvas.drawCircle(7.8f, 17.6f, 2.6f, f)
            }
            "star" -> {
                val star = Path().apply {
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
                val body = Path().apply {
                    moveTo(3.8f, 9.4f); lineTo(7.6f, 9.4f); lineTo(12.2f, 5.4f); lineTo(12.2f, 18.6f)
                    lineTo(7.6f, 14.6f); lineTo(3.8f, 14.6f); close()
                }
                canvas.drawPath(body, paint)
                val wave = Path().apply {
                    moveTo(15.2f, 9.2f); cubicTo(17.0f, 10.8f, 17.0f, 13.2f, 15.2f, 14.8f)
                }
                canvas.drawPath(wave, paint)
            }
            "speaker_high" -> {
                val body = Path().apply {
                    moveTo(3.2f, 9.4f); lineTo(7.0f, 9.4f); lineTo(11.4f, 5.4f); lineTo(11.4f, 18.6f)
                    lineTo(7.0f, 14.6f); lineTo(3.2f, 14.6f); close()
                }
                canvas.drawPath(body, paint)
                val wave = Path().apply {
                    moveTo(14.2f, 9.3f); cubicTo(16.0f, 10.8f, 16.0f, 13.2f, 14.2f, 14.7f)
                    moveTo(16.6f, 7.0f); cubicTo(19.8f, 10.0f, 19.8f, 14.0f, 16.6f, 17.0f)
                }
                canvas.drawPath(wave, paint)
            }
            "connect" -> {
                r.set(5.2f, 4.6f, 20.2f, 16.2f); canvas.drawRoundRect(r, 2.6f, 2.6f, paint)
                canvas.drawLine(10.0f, 19.6f, 15.4f, 19.6f, paint)
                canvas.drawLine(12.7f, 16.2f, 12.7f, 19.6f, paint)
                val cast = Path().apply {
                    moveTo(7.8f, 14.0f); cubicTo(9.6f, 14.0f, 11.0f, 12.6f, 11.0f, 10.8f)
                    moveTo(7.8f, 11.4f); cubicTo(9.2f, 11.4f, 10.4f, 10.2f, 10.4f, 8.8f)
                }
                canvas.drawPath(cast, paint)
                canvas.drawCircle(8.0f, 8.4f, 1.15f, f)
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
