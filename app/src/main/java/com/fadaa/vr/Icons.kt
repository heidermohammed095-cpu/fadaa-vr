package com.fadaa.vr

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import kotlin.math.cos
import kotlin.math.sin

/**
 * أيقونات خطية بسيطة مرسومة بالكود — بيضاء ورفيعة مثل نظام
 * النظارات، وتنرسم حادة بأي حجم.
 */
class IconDrawable(private val kind: Int, color: Int, var level: Float = 1f) : Drawable() {

    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        this.color = color
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = color
    }
    private val path = Path()
    private val r = RectF()

    fun setColor(c: Int) {
        stroke.color = c; fill.color = c; invalidateSelf()
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val s = minOf(b.width(), b.height()) / 24f
        canvas.save()
        canvas.translate(b.exactCenterX() - 12f * s, b.exactCenterY() - 12f * s)
        canvas.scale(s, s)
        stroke.strokeWidth = 2f
        path.reset()
        when (kind) {
            GRID -> {
                for (i in 0..1) for (j in 0..1) {
                    r.set(3.5f + i * 9.5f, 3.5f + j * 9.5f, 10.5f + i * 9.5f, 10.5f + j * 9.5f)
                    canvas.drawRoundRect(r, 2.2f, 2.2f, stroke)
                }
            }
            MOUNTAIN -> {
                path.moveTo(2f, 20f); path.lineTo(9f, 9f); path.lineTo(13f, 15f)
                path.lineTo(16f, 11f); path.lineTo(22f, 20f); path.close()
                canvas.drawPath(path, stroke)
                canvas.drawCircle(17f, 5.5f, 2.2f, stroke)
            }
            SUN -> {
                canvas.drawCircle(12f, 12f, 4f, stroke)
                for (k in 0 until 8) {
                    val a = k * Math.PI / 4
                    val c = cos(a).toFloat(); val sn = sin(a).toFloat()
                    canvas.drawLine(12f + c * 7f, 12f + sn * 7f, 12f + c * 9.5f, 12f + sn * 9.5f, stroke)
                }
            }
            HAND -> {
                // قرصة: إبهام وسبابة يتلاقون
                path.moveTo(6f, 21f); path.lineTo(6f, 13f)
                path.cubicTo(6f, 9f, 9f, 7f, 12f, 8.5f)
                path.lineTo(16.5f, 4.5f)
                canvas.drawPath(path, stroke)
                path.reset()
                path.moveTo(9f, 21f); path.cubicTo(13f, 19f, 16f, 17f, 18f, 12.5f)
                path.lineTo(16.5f, 4.5f)
                canvas.drawPath(path, stroke)
                canvas.drawCircle(16.5f, 4.5f, 1.6f, fill)
            }
            GLASSES -> {
                r.set(2.5f, 7f, 21.5f, 17.5f)
                canvas.drawRoundRect(r, 4f, 4f, stroke)
                canvas.drawCircle(8f, 12.3f, 2.3f, stroke)
                canvas.drawCircle(16f, 12.3f, 2.3f, stroke)
                path.moveTo(10.5f, 17.5f); path.lineTo(12f, 15f); path.lineTo(13.5f, 17.5f)
                canvas.drawPath(path, stroke)
            }
            BATTERY -> {
                r.set(2.5f, 7f, 19.5f, 17f)
                canvas.drawRoundRect(r, 2.5f, 2.5f, stroke)
                r.set(20.5f, 10f, 22f, 14f)
                canvas.drawRoundRect(r, 0.8f, 0.8f, fill)
                val w = 13f * level.coerceIn(0f, 1f)
                r.set(4.5f, 9f, 4.5f + w, 15f)
                canvas.drawRoundRect(r, 1.2f, 1.2f, fill)
            }
            BACK -> {
                // واجهة عربية: الرجوع يأشّر لليمين
                path.moveTo(9f, 5f); path.lineTo(16f, 12f); path.lineTo(9f, 19f)
                canvas.drawPath(path, stroke)
            }
            FORWARD -> {
                path.moveTo(15f, 5f); path.lineTo(8f, 12f); path.lineTo(15f, 19f)
                canvas.drawPath(path, stroke)
            }
            RELOAD -> {
                r.set(5f, 5f, 19f, 19f)
                canvas.drawArc(r, -60f, 300f, false, stroke)
                path.moveTo(18.8f, 3.5f); path.lineTo(18.6f, 8.3f); path.lineTo(14f, 7.6f)
                canvas.drawPath(path, stroke)
            }
            ZOOM_IN, ZOOM_OUT -> {
                canvas.drawCircle(10.5f, 10.5f, 6.5f, stroke)
                canvas.drawLine(15.3f, 15.3f, 20.5f, 20.5f, stroke)
                canvas.drawLine(7.5f, 10.5f, 13.5f, 10.5f, stroke)
                if (kind == ZOOM_IN) canvas.drawLine(10.5f, 7.5f, 10.5f, 13.5f, stroke)
            }
            KEYBOARD -> {
                r.set(2.5f, 6f, 21.5f, 18f)
                canvas.drawRoundRect(r, 2.5f, 2.5f, stroke)
                for (i in 0 until 5) canvas.drawCircle(6f + i * 3f, 10f, 0.9f, fill)
                for (i in 0 until 4) canvas.drawCircle(7.5f + i * 3f, 12.8f, 0.9f, fill)
                canvas.drawLine(8f, 15.4f, 16f, 15.4f, stroke)
            }
            ROTATE -> {
                r.set(4f, 7.5f, 13f, 20f)
                canvas.drawRoundRect(r, 1.8f, 1.8f, stroke)
                r.set(9f, 3f, 21f, 11f)
                canvas.drawRoundRect(r, 1.8f, 1.8f, stroke)
            }
            CLOSE -> {
                canvas.drawLine(6.5f, 6.5f, 17.5f, 17.5f, stroke)
                canvas.drawLine(17.5f, 6.5f, 6.5f, 17.5f, stroke)
            }
            EXIT -> {
                path.moveTo(14f, 4f); path.lineTo(19f, 4f); path.lineTo(19f, 20f); path.lineTo(14f, 20f)
                canvas.drawPath(path, stroke)
                path.reset()
                canvas.drawLine(3.5f, 12f, 13.5f, 12f, stroke)
                path.moveTo(7.5f, 8f); path.lineTo(3.5f, 12f); path.lineTo(7.5f, 16f)
                canvas.drawPath(path, stroke)
            }
            ARRANGE -> {
                r.set(2f, 9f, 7.5f, 17f); canvas.drawRoundRect(r, 1.5f, 1.5f, stroke)
                r.set(9.25f, 7f, 14.75f, 17f); canvas.drawRoundRect(r, 1.5f, 1.5f, stroke)
                r.set(16.5f, 9f, 22f, 17f); canvas.drawRoundRect(r, 1.5f, 1.5f, stroke)
                canvas.drawLine(8f, 20.5f, 16f, 20.5f, stroke)
            }
            PLUS -> {
                canvas.drawLine(12f, 5f, 12f, 19f, stroke)
                canvas.drawLine(5f, 12f, 19f, 12f, stroke)
            }
            CENTER -> {
                canvas.drawCircle(12f, 12f, 7f, stroke)
                canvas.drawCircle(12f, 12f, 1.8f, fill)
                canvas.drawLine(12f, 1.5f, 12f, 5f, stroke); canvas.drawLine(12f, 19f, 12f, 22.5f, stroke)
                canvas.drawLine(1.5f, 12f, 5f, 12f, stroke); canvas.drawLine(19f, 12f, 22.5f, 12f, stroke)
            }
            PHONE -> {
                r.set(3f, 6.5f, 21f, 17.5f)
                canvas.drawRoundRect(r, 2.5f, 2.5f, stroke)
                canvas.drawLine(18.3f, 10f, 18.3f, 14f, stroke)
            }
            HELP -> {
                canvas.drawCircle(12f, 12f, 9.5f, stroke)
                path.moveTo(9.2f, 9.3f); path.cubicTo(9.2f, 6.2f, 14.8f, 6.2f, 14.8f, 9.3f)
                path.cubicTo(14.8f, 11.6f, 12f, 11.6f, 12f, 14f)
                canvas.drawPath(path, stroke)
                canvas.drawCircle(12f, 17.2f, 1.2f, fill)
            }
            SPEAKER -> {
                path.moveTo(3f, 9.5f); path.lineTo(7f, 9.5f); path.lineTo(12f, 5f)
                path.lineTo(12f, 19f); path.lineTo(7f, 14.5f); path.lineTo(3f, 14.5f); path.close()
                canvas.drawPath(path, stroke)
                r.set(11f, 8f, 18f, 16f); canvas.drawArc(r, -50f, 100f, false, stroke)
                r.set(11f, 4.5f, 21.5f, 19.5f); canvas.drawArc(r, -50f, 100f, false, stroke)
            }
        }
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) { stroke.alpha = alpha; fill.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) {
        stroke.colorFilter = colorFilter; fill.colorFilter = colorFilter
    }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        const val GRID = 1
        const val MOUNTAIN = 2
        const val SUN = 3
        const val HAND = 4
        const val GLASSES = 5
        const val BATTERY = 6
        const val BACK = 7
        const val FORWARD = 8
        const val RELOAD = 9
        const val ZOOM_IN = 10
        const val ZOOM_OUT = 11
        const val KEYBOARD = 12
        const val ROTATE = 13
        const val CLOSE = 14
        const val EXIT = 15
        const val ARRANGE = 16
        const val PLUS = 17
        const val CENTER = 18
        const val PHONE = 19
        const val SPEAKER = 20
        const val HELP = 21
    }
}
