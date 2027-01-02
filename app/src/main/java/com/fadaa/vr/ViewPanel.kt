package com.fadaa.vr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.opengl.GLES30
import android.opengl.GLUtils
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup

/**
 * يستضيف واجهات الأندرويد العادية (القائمة، الأشرطة، الكيبورد) داخل
 * نافذة التطبيق بس مخفية. هي مربوطة بالنافذة حتى الأزرار والمنزلقات
 * تشتغل طبيعي، بس ما تنرسم على الشاشة — إحنا نرسمها بأنفسنا على
 * صورة ونحطها بالفضاء.
 */
class OffscreenHost(context: Context) : ViewGroup(context) {

    class LP(val w: Int, val h: Int) : ViewGroup.LayoutParams(w, h)

    fun addPanel(v: View, w: Int, h: Int) = addView(v, LP(w, h))

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val lp = c.layoutParams as LP
            c.measure(
                MeasureSpec.makeMeasureSpec(lp.w, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(lp.h, MeasureSpec.EXACTLY)
            )
        }
        setMeasuredDimension(
            getDefaultSize(suggestedMinimumWidth, widthMeasureSpec),
            getDefaultSize(suggestedMinimumHeight, heightMeasureSpec)
        )
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val lp = c.layoutParams as LP
            c.layout(0, 0, lp.w, lp.h)
        }
    }

    override fun checkLayoutParams(p: LayoutParams?): Boolean = p is LP

    // بدونها الأزرار والمنزلقات تحسب نفسها داخل قائمة تمرير وتتأخر بالاستجابة
    override fun shouldDelayChildPressedState(): Boolean = false
}

/**
 * واجهة أندرويد مرسومة على نسيج.
 *
 * خيط الواجهة يرسم على صورة خلفية ويبدّلها، وخيط الرسم يرفع الصورة
 * الأمامية. القفل يحمي لحظة التبديل بس، فما أحد ينتظر الثاني طويلاً.
 */
class ViewPanel(val root: View, val pxW: Int, val pxH: Int) {

    private var front: Bitmap = Bitmap.createBitmap(pxW, pxH, Bitmap.Config.ARGB_8888)
    private var back: Bitmap = Bitmap.createBitmap(pxW, pxH, Bitmap.Config.ARGB_8888)
    private val lock = Any()
    @Volatile private var hasNew = false
    @Volatile var forceDirty = true
    private var lastDraw = 0L

    var textureId = 0; private set
    private var allocated = false
    @Volatile var hasContent = false; private set

    // ---------- خيط الواجهة ----------

    /** يرسم إذا تغيّر شي. يُستدعى حوالي 30 مرة بالثانية. */
    fun renderIfNeeded(now: Long) {
        val periodic = now - lastDraw > 1000
        if (!forceDirty && !root.isDirty && !periodic) return
        forceDirty = false
        lastDraw = now
        back.eraseColor(0)
        val c = Canvas(back)
        root.draw(c)
        synchronized(lock) {
            val t = front
            front = back
            back = t
            hasNew = true
        }
    }

    private var downTime = 0L

    /** x,y بكسلات الواجهة. من خيط الواجهة. */
    fun dispatchTouch(action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) downTime = now
        val ev = MotionEvent.obtain(if (downTime == 0L) now else downTime, now, action, x, y, 0)
        ev.source = InputDevice.SOURCE_TOUCHSCREEN
        root.dispatchTouchEvent(ev)
        ev.recycle()
        forceDirty = true
    }

    // ---------- خيط الرسم ----------

    fun uploadIfNeeded() {
        if (!hasNew) return
        if (textureId == 0) {
            val ids = IntArray(1)
            GLES30.glGenTextures(1, ids, 0)
            textureId = ids[0]
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_CLAMP_TO_EDGE)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
        }
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
        synchronized(lock) {
            if (!allocated) {
                GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, front, 0)
                allocated = true
            } else {
                GLUtils.texSubImage2D(GLES30.GL_TEXTURE_2D, 0, 0, 0, front)
            }
            hasNew = false
        }
        hasContent = true
    }

    fun releaseGl() {
        if (textureId != 0) GLES30.glDeleteTextures(1, intArrayOf(textureId), 0)
        textureId = 0
        allocated = false
        hasNew = true
    }
}
