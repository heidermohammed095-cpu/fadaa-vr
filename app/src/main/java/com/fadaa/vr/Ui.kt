package com.fadaa.vr

import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView

/**
 * أدوات صغيرة لبناء الواجهة بالكود.
 *
 * كل الواجهات تنبني بسياق كثافته ثابتة (2×) — فالقياسات نفسها بأي
 * موبايل، لأنها تنرسم على صورة بحجم معروف مو على شاشة الجهاز.
 */
object Ui {
    const val DENSITY = 2f
    const val GLASS = 0xE01B1B1F.toInt()
    const val GLASS_LIGHT = 0x33FFFFFF
    const val WHITE = 0xFFFFFFFF.toInt()
    const val DIM = 0xB3FFFFFF.toInt()
    const val ACCENT = 0xFF3D8BFF.toInt()

    fun context(base: Context): Context {
        val cfg = Configuration(base.resources.configuration)
        cfg.densityDpi = (160 * DENSITY).toInt()
        cfg.fontScale = 1f
        val c = base.createConfigurationContext(cfg)
        return ContextThemeWrapper(c, android.R.style.Theme_DeviceDefault)
    }

    fun px(dp: Float) = (dp * DENSITY).toInt()
    fun px(dp: Int) = (dp * DENSITY).toInt()

    fun round(color: Int, radiusDp: Float, strokeColor: Int = 0, strokeDp: Float = 0f) =
        GradientDrawable().apply {
            setColor(color)
            cornerRadius = radiusDp * DENSITY
            if (strokeDp > 0f) setStroke((strokeDp * DENSITY).toInt(), strokeColor)
        }

    fun circle(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    /** خلفية تتغير لما تنضغط — حتى المستخدم يشوف إن ضغطته وصلت. */
    fun pressable(normal: Int, pressed: Int, radiusDp: Float, oval: Boolean = false): StateListDrawable {
        fun mk(c: Int) = if (oval) circle(c) else round(c, radiusDp)
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_pressed), mk(pressed))
            addState(intArrayOf(android.R.attr.state_selected), mk(WHITE))
            addState(intArrayOf(), mk(normal))
        }
    }

    fun text(ctx: Context, s: String, sizeDp: Float, color: Int = WHITE, bold: Boolean = false) =
        TextView(ctx).apply {
            text = s
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_DIP, sizeDp)
            if (bold) typeface = Typeface.DEFAULT_BOLD
            includeFontPadding = false
        }

    fun shadowed(tv: TextView): TextView = tv.apply {
        setShadowLayer(6f, 0f, 2f, 0xCC000000.toInt())
    }

    /** زر دائري بأيقونة. */
    fun iconButton(
        ctx: Context, kind: Int, sizeDp: Int,
        bg: Int = 0x00000000, onClick: () -> Unit,
    ): FrameLayout {
        val f = FrameLayout(ctx)
        f.background = pressable(bg, 0x55FFFFFF, 0f, oval = true)
        f.isClickable = true
        val icon = IconDrawable(kind, WHITE)
        val iv = ImageView(ctx).apply { setImageDrawable(icon) }
        val inset = px(sizeDp * 0.24f)
        f.addView(iv, FrameLayout.LayoutParams(px(sizeDp) - 2 * inset, px(sizeDp) - 2 * inset, Gravity.CENTER))
        f.setOnClickListener { onClick() }
        f.tag = icon
        return f
    }

    /** يخلّي زر التبويب أبيض بأيقونة داكنة لما يكون مختار، مثل الفيديو. */
    fun setTabSelected(b: View, sel: Boolean) {
        b.isSelected = sel
        (b.tag as? IconDrawable)?.setColor(if (sel) 0xFF1B1B1F.toInt() else WHITE)
    }

    fun slider(
        ctx: Context, label: String, min: Float, max: Float, value: Float,
        fmt: (Float) -> String, onChange: (Float) -> Unit,
    ): LinearLayout {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, px(6), 0, px(6))
        }
        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val name = text(ctx, label, 17f, WHITE, bold = true)
        val valTv = text(ctx, fmt(value), 16f, DIM)
        head.addView(name, LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(valTv, LinearLayout.LayoutParams(-2, -2))
        row.addView(head)
        val sb = SeekBar(ctx).apply {
            this.max = 1000
            progress = (((value - min) / (max - min)) * 1000).toInt().coerceIn(0, 1000)
            progressTintList = ColorStateList.valueOf(WHITE)
            progressBackgroundTintList = ColorStateList.valueOf(0x55FFFFFF)
            thumbTintList = ColorStateList.valueOf(WHITE)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                    val v = min + (max - min) * p / 1000f
                    valTv.text = fmt(v)
                    onChange(v)
                }
                override fun onStartTrackingTouch(s: SeekBar?) = Unit
                override fun onStopTrackingTouch(s: SeekBar?) = Unit
            })
        }
        row.addView(sb, LinearLayout.LayoutParams(-1, px(40)))
        return row
    }

    fun switchRow(ctx: Context, label: String, sub: String?, checked: Boolean, onChange: (Boolean) -> Unit): LinearLayout {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, px(8), 0, px(8))
        }
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        col.addView(text(ctx, label, 17f, WHITE, bold = true))
        if (sub != null) col.addView(text(ctx, sub, 13f, DIM).apply { setPadding(0, px(3), 0, 0) })
        row.addView(col, LinearLayout.LayoutParams(0, -2, 1f))
        @Suppress("UseSwitchCompatOrMaterialCode")
        val sw = Switch(ctx).apply {
            isChecked = checked
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(WHITE, 0xFFBBBBBB.toInt())
            )
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(0xFF34C759.toInt(), 0x66FFFFFF)
            )
            setOnCheckedChangeListener { _, c -> onChange(c) }
        }
        row.addView(sw)
        row.isClickable = true
        row.setOnClickListener { sw.toggle() }
        return row
    }

    fun card(ctx: Context): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        background = round(GLASS, 30f)
        setPadding(px(26), px(18), px(26), px(18))
    }

    const val CLEAR = Color.TRANSPARENT
}
