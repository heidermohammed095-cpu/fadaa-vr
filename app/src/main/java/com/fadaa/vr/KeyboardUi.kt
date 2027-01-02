package com.fadaa.vr

import android.content.Context
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

interface KeyboardActions {
    fun text(s: String)
    fun key(code: Int)
    fun hideKeyboard()
}

/**
 * الكيبورد العائم — عربي وإنكليزي وأرقام. يطلع لحاله لما تضغط على
 * خانة كتابة، أو من زر الكيبورد بشريط النافذة.
 */
class KeyboardUi(private val ctx: Context, private val a: KeyboardActions) {
    val root = FrameLayout(ctx)
    private val body = LinearLayout(ctx)
    private var layout = AR
    private var shift = false

    init {
        body.orientation = LinearLayout.VERTICAL
        body.background = Ui.round(Ui.GLASS, 34f)
        body.setPadding(Ui.px(14), Ui.px(12), Ui.px(14), Ui.px(12))
        body.layoutDirection = View.LAYOUT_DIRECTION_LTR
        root.addView(body, FrameLayout.LayoutParams(-1, -1))
        rebuild()
    }

    private fun rebuild() {
        body.removeAllViews()
        val rows: List<List<String>> = when (layout) {
            AR -> listOf(
                listOf("ض", "ص", "ث", "ق", "ف", "غ", "ع", "ه", "خ", "ح", "ج", "د"),
                listOf("ش", "س", "ي", "ب", "ل", "ا", "ت", "ن", "م", "ك", "ط"),
                listOf("ذ", "ئ", "ء", "ؤ", "ر", "ى", "ة", "و", "ز", "ظ", "⌫"),
            )
            EN -> listOf(
                "qwertyuiop".map { it.toString() },
                "asdfghjkl".map { it.toString() },
                listOf("⇧") + "zxcvbnm".map { it.toString() } + listOf("⌫"),
            )
            else -> listOf(
                listOf("1", "2", "3", "4", "5", "6", "7", "8", "9", "0"),
                listOf("@", "#", "$", "%", "&", "-", "+", "(", ")", "/"),
                listOf("*", "\"", "'", ":", ";", "!", "?", "_", "=", "⌫"),
            )
        }
        for (r in rows) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutDirection = if (layout == AR) View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR
            }
            for (k in r) row.addView(key(k, 1f))
            body.addView(row, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        val bottom = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        bottom.addView(iconKey(IconDrawable.CLOSE, 1.2f) { a.hideKeyboard() })
        bottom.addView(key(if (layout == AR) "EN" else "ع", 1.3f))
        bottom.addView(key(if (layout == NUM) (if (lastAlpha == AR) "أبج" else "ABC") else "123", 1.3f))
        bottom.addView(key(if (layout == AR) "،" else ",", 1f))
        bottom.addView(key("␣", 4.6f))
        bottom.addView(key(".", 1f))
        bottom.addView(key("⏎", 1.8f))
        body.addView(bottom, LinearLayout.LayoutParams(-1, 0, 1f))
    }

    private var lastAlpha = AR

    private fun key(label: String, weight: Float): View {
        val display = when {
            layout == EN && shift && label.length == 1 && label[0].isLetter() -> label.uppercase()
            label == "␣" -> if (layout == AR) "مسافة" else "space"
            else -> label
        }
        val tv = TextView(ctx).apply {
            text = display
            gravity = Gravity.CENTER
            setTextColor(Ui.WHITE)
            textSize = if (label.length > 1 && label != "⌫" && label != "⏎") 15f else 21f
            background = Ui.pressable(0x26FFFFFF, 0x80FFFFFF.toInt(), 12f)
            isClickable = true
            setOnClickListener { press(label) }
        }
        tv.layoutParams = LinearLayout.LayoutParams(0, -1, weight).apply {
            setMargins(Ui.px(3), Ui.px(3), Ui.px(3), Ui.px(3))
        }
        return tv
    }

    private fun iconKey(icon: Int, weight: Float, onClick: () -> Unit): View {
        val f = FrameLayout(ctx).apply {
            background = Ui.pressable(0x26FFFFFF, 0x80FFFFFF.toInt(), 12f)
            isClickable = true
            setOnClickListener { onClick() }
        }
        f.addView(ImageView(ctx).apply { setImageDrawable(IconDrawable(icon, Ui.WHITE)) },
            FrameLayout.LayoutParams(Ui.px(24), Ui.px(24), Gravity.CENTER))
        f.layoutParams = LinearLayout.LayoutParams(0, -1, weight).apply {
            setMargins(Ui.px(3), Ui.px(3), Ui.px(3), Ui.px(3))
        }
        return f
    }

    private fun press(label: String) {
        when (label) {
            "⌫" -> a.key(KeyEvent.KEYCODE_DEL)
            "⏎" -> a.key(KeyEvent.KEYCODE_ENTER)
            "␣" -> a.text(" ")
            "⇧" -> { shift = !shift; rebuild() }
            "EN" -> { layout = EN; lastAlpha = EN; rebuild() }
            "ع" -> { layout = AR; lastAlpha = AR; rebuild() }
            "123" -> { layout = NUM; rebuild() }
            "ABC", "أبج" -> { layout = lastAlpha; rebuild() }
            else -> {
                val s = if (layout == EN && shift) label.uppercase() else label
                a.text(s)
                if (shift) { shift = false; rebuild() }
            }
        }
    }

    companion object {
        const val W_DP = 760
        const val H_DP = 280
        private const val AR = 0
        private const val EN = 1
        private const val NUM = 2
    }
}
