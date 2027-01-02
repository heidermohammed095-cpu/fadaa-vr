package com.fadaa.vr

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout

interface ChromeActions {
    fun back()
    fun forward()
    fun reload()
    fun smaller()
    fun bigger()
    fun keyboard()
    fun rotate()
    fun close()
}

/**
 * الشريط الصغير تحت كل نافذة — مثل الفيديو: حبة داكنة بأيقونات.
 * تحته (بالرسم، مو هنا) الخط الأبيض اللي تسحب منه النافذة.
 */
class ChromeUi(ctx: Context, a: ChromeActions) {
    val root = FrameLayout(ctx)

    init {
        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = Ui.round(Ui.GLASS, 30f)
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            setPadding(Ui.px(10), 0, Ui.px(10), 0)
        }
        val defs = listOf<Pair<Int, () -> Unit>>(
            IconDrawable.CLOSE to { a.close() },
            IconDrawable.ROTATE to { a.rotate() },
            IconDrawable.KEYBOARD to { a.keyboard() },
            IconDrawable.ZOOM_OUT to { a.smaller() },
            IconDrawable.ZOOM_IN to { a.bigger() },
            IconDrawable.RELOAD to { a.reload() },
            IconDrawable.FORWARD to { a.forward() },
            IconDrawable.BACK to { a.back() },
        )
        for ((icon, fn) in defs) {
            bar.addView(Ui.iconButton(ctx, icon, 48) { fn() }, LinearLayout.LayoutParams(Ui.px(48), Ui.px(48)).apply {
                leftMargin = Ui.px(2); rightMargin = Ui.px(2)
            })
        }
        root.addView(bar, FrameLayout.LayoutParams(-2, Ui.px(58), Gravity.CENTER))
    }

    companion object {
        const val W_DP = 460
        const val H_DP = 64
    }
}
