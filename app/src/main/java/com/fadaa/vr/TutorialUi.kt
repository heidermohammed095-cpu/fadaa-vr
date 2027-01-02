package com.fadaa.vr

import android.content.Context
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

interface TutorialActions {
    fun tutorialOpenDemoWindow()
    fun tutorialDone()
}

/**
 * الشرح التفاعلي: كل خطوة ما تعبر إلا لما تسويها فعلاً بيدك.
 * إذا ما عندك كاميرا أو تحب تتجاوز، زر "التالي" موجود دائماً.
 */
class TutorialUi(private val ctx: Context, private val a: TutorialActions) {
    val root = FrameLayout(ctx)
    private val art = ImageView(ctx)
    private val title = Ui.text(ctx, "", 26f, Ui.WHITE, bold = true)
    private val body = Ui.text(ctx, "", 17f, 0xE6FFFFFF.toInt())
    private val alt = Ui.text(ctx, "", 14f, Ui.DIM)
    private val status = Ui.text(ctx, "", 16f, 0xFF7CE38B.toInt(), bold = true)
    private val dots = LinearLayout(ctx)
    private val next = Ui.text(ctx, "", 17f, Ui.WHITE, bold = true)
    private val tryBtn = Ui.text(ctx, "اضغطني", 20f, Ui.WHITE, bold = true)
    private val drawing = StepArt()

    var step = 0; private set

    private class Step(val art: Int, val title: String, val body: String, val alt: String, val waitFor: Int)

    private val steps = listOf(
        Step(StepArt.WELCOME, "أهلاً بفضاء", "كل التحكم بأصابعك: الإبهام ويّا السبابة أو الوسطى.\nمرة، مرتين، أو اضغط واثبت — كل وحدة إلها شغل.",
            "تكدر تتجاوز الشرح بأي وقت من زر \"تخطي\".", W_NONE),
        Step(StepArt.HAND, "ارفع يدك", "ارفع يدك قدّام كاميرا الموبايل، بمسافة ذراع.\nراح تشوف نقاط على أصابعك: السبابة زرقاء، والوسطى خضراء.\nطرف الوسطى هو المؤشر: وين ما تأشر بيه.",
            "ما تطلع النقاط؟ الإضاءة قليلة، أو النظارة مسدودة قدّام الكاميرا.", W_HAND),
        Step(StepArt.PINCH, "ضغطة = إبهام + سبابة مرتين", "أشّر بإصبعك الوسطاني على الزر الأزرق.\nالمس الإبهام بالسبابة مرتين بسرعة.\n(مرة وحدة = إغلاق، فانتبه)",
            "بدون يد: باوع على الزر واضغط زر الصوت أو المس الشاشة.", W_PINCH),
        Step(StepArt.RESIZE, "تكبير = إبهام + سبابة واثبت", "أشّر على النافذة، المس الإبهام بالسبابة وخليهم.\nارفع يدك = تكبر، نزّلها = تصغر. افتح أصابعك حتى تخلص.",
            "فتحتلك نافذة للتجربة.", W_RESIZE),
        Step(StepArt.MOVE, "تحريك = إبهام + وسطى واثبت", "المس الإبهام بالوسطى وخليهم.\nحرّك يدك: النافذة تمشي ويّاها. افتح أصابعك حتى تتركها.",
            "إبهام + وسطى مرة = رجوع، مرتين = ترجّع آخر نافذة سكّرتها.", W_MOVE),
        Step(StepArt.HAND, "تمرير = الثلاثة ويّا بعض", "المس الإبهام بالسبابة والوسطى سوا وخليهم.\nحرّك يدك لفوق أو لجوّه: الصفحة تتمرر.",
            "الثلاثة مرة = تحديث، مرتين = الكيبورد.", W_SCROLL),
        Step(StepArt.DONE, "قبضة = القائمة", "سكّر يدك قبضة مرة وافتحها: القائمة تطلع أو تختفي.\nقبضة مرتين = رتّب النوافذ أمامك. قبضة واثبت = توسيط المنظر.",
            "الجدول الكامل موجود بتبويب التحكم بالقائمة.", W_FIST),
    )

    init {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = Ui.round(0xF01B1B1F.toInt(), 36f)
            setPadding(Ui.px(34), Ui.px(26), Ui.px(34), Ui.px(22))
        }
        art.setImageDrawable(drawing)
        card.addView(art, LinearLayout.LayoutParams(Ui.px(210), Ui.px(120)))
        card.addView(title, LinearLayout.LayoutParams(-2, -2).apply { topMargin = Ui.px(10) })
        body.gravity = Gravity.CENTER
        body.setLineSpacing(0f, 1.3f)
        card.addView(body, LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.px(10) })
        alt.gravity = Gravity.CENTER
        card.addView(alt, LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.px(8) })

        tryBtn.gravity = Gravity.CENTER
        tryBtn.background = Ui.pressable(Ui.ACCENT, 0xFF7FB2FF.toInt(), 30f)
        tryBtn.isClickable = true
        tryBtn.setOnClickListener { if (steps[step].waitFor == W_PINCH) complete() }
        card.addView(tryBtn, LinearLayout.LayoutParams(Ui.px(220), Ui.px(64)).apply { topMargin = Ui.px(14) })

        status.gravity = Gravity.CENTER
        card.addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.px(8) })

        val bottom = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        val skip = Ui.text(ctx, "تخطي", 16f, Ui.DIM, bold = true).apply {
            gravity = Gravity.CENTER
            background = Ui.pressable(0x22FFFFFF, 0x55FFFFFF, 24f)
            isClickable = true
            setOnClickListener { finish() }
        }
        bottom.addView(skip, LinearLayout.LayoutParams(Ui.px(110), Ui.px(50)))
        dots.orientation = LinearLayout.HORIZONTAL
        dots.gravity = Gravity.CENTER
        bottom.addView(dots, LinearLayout.LayoutParams(0, Ui.px(50), 1f))
        next.gravity = Gravity.CENTER
        next.background = Ui.pressable(0x33FFFFFF, 0x66FFFFFF, 24f)
        next.isClickable = true
        next.setOnClickListener { advance() }
        bottom.addView(next, LinearLayout.LayoutParams(Ui.px(130), Ui.px(50)))
        card.addView(bottom, LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.px(12) })

        root.addView(card, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        show(0)
    }

    fun start() = show(0)

    private fun show(i: Int) {
        step = i
        val s = steps[i]
        drawing.kind = s.art
        drawing.invalidateSelf()
        title.text = s.title
        body.text = s.body
        alt.text = s.alt
        alt.visibility = if (s.alt.isEmpty()) View.GONE else View.VISIBLE
        tryBtn.visibility = if (s.waitFor == W_PINCH) View.VISIBLE else View.GONE
        status.text = when (s.waitFor) {
            W_HAND -> "بانتظار يدك…"
            W_PINCH -> "بانتظار الضغطة…"
            W_MOVE -> "بانتظار ما تحرّك النافذة…"
            W_RESIZE -> "بانتظار ما تكبّر أو تصغّر…"
            W_SCROLL -> "بانتظار ما تمرّر…"
            W_FIST -> "بانتظار القبضة…"
            else -> ""
        }
        status.setTextColor(0xB3FFFFFF.toInt())
        next.text = when (i) { 0 -> "ابدأ"; steps.size - 1 -> "خلصت"; else -> "التالي" }
        dots.removeAllViews()
        for (k in steps.indices) {
            dots.addView(View(ctx).apply { background = Ui.circle(if (k == i) Ui.WHITE else 0x55FFFFFF) },
                LinearLayout.LayoutParams(Ui.px(9), Ui.px(9)).apply { leftMargin = Ui.px(4); rightMargin = Ui.px(4) })
        }
        if (s.waitFor == W_RESIZE || s.waitFor == W_MOVE) a.tutorialOpenDemoWindow()
    }

    private fun advance() {
        if (step >= steps.size - 1) finish() else show(step + 1)
    }

    private fun complete() {
        status.text = "✓ ممتاز!"
        status.setTextColor(0xFF7CE38B.toInt())
        root.postDelayed({ advance() }, 900)
    }

    /** حدث من التتبع: إذا الخطوة الحالية تنتظره، تكتمل. */
    fun event(kind: Int) {
        if (steps[step].waitFor == kind && status.text != "✓ ممتاز!") complete()
    }

    private fun finish() = a.tutorialDone()

    /** رسمة بسيطة لكل خطوة: يد، قرصة، نافذة تتحرك، نافذة تكبر. */
    private class StepArt : Drawable() {
        var kind = WELCOME
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 5f; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
            color = 0xFFFFFFFF.toInt()
        }
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
        private val soft = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40FFFFFF }
        private val accent = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF3D8BFF.toInt() }
        private val r = RectF()
        private val p = Path()

        override fun draw(c: Canvas) {
            val b = bounds
            val s = b.height() / 120f
            c.save()
            c.translate(b.exactCenterX() - 105f * s, b.top.toFloat())
            c.scale(s, s)
            when (kind) {
                WELCOME -> {
                    window(c, 30f, 20f, 70f, 80f); window(c, 110f, 30f, 70f, 60f)
                    c.drawCircle(105f, 110f, 5f, fill)
                }
                HAND -> {
                    hand(c, 105f, 105f, false)
                    for ((x, y) in listOf(80f to 40f, 95f to 28f, 110f to 26f, 125f to 32f, 140f to 55f)) c.drawCircle(x, y, 5f, fill)
                }
                PINCH -> {
                    hand(c, 105f, 112f, true)
                    line.color = 0xFF3D8BFF.toInt()
                    c.drawCircle(120f, 42f, 20f, line)
                    line.color = 0xFFFFFFFF.toInt()
                    c.drawCircle(120f, 42f, 9f, fill)
                }
                MOVE -> {
                    window(c, 20f, 10f, 80f, 70f)
                    soft.alpha = 40; r.set(115f, 10f, 195f, 80f); c.drawRoundRect(r, 8f, 8f, soft)
                    r.set(135f, 88f, 175f, 94f); c.drawRoundRect(r, 3f, 3f, fill)
                    p.reset(); p.moveTo(75f, 104f); p.lineTo(145f, 104f)
                    p.moveTo(135f, 96f); p.lineTo(147f, 104f); p.lineTo(135f, 112f)
                    c.drawPath(p, line)
                }
                RESIZE -> {
                    window(c, 30f, 25f, 70f, 55f)
                    soft.alpha = 40; r.set(30f, 10f, 160f, 100f); c.drawRoundRect(r, 8f, 8f, soft)
                    r.set(70f, 70f, 130f, 110f); c.drawArc(r, 0f, 90f, false, line)
                    p.reset(); p.moveTo(110f, 90f); p.lineTo(165f, 115f)
                    p.moveTo(152f, 116f); p.lineTo(166f, 116f); p.lineTo(162f, 103f)
                    c.drawPath(p, line)
                }
                DONE -> {
                    c.drawCircle(105f, 60f, 45f, accent)
                    p.reset(); p.moveTo(82f, 60f); p.lineTo(98f, 76f); p.lineTo(128f, 44f)
                    line.strokeWidth = 9f; c.drawPath(p, line); line.strokeWidth = 5f
                }
            }
            c.restore()
        }

        private fun window(c: Canvas, x: Float, y: Float, w: Float, h: Float) {
            r.set(x, y, x + w, y + h); c.drawRoundRect(r, 8f, 8f, fill)
            r.set(x + w * 0.3f, y + h + 6f, x + w * 0.7f, y + h + 11f); c.drawRoundRect(r, 3f, 3f, fill)
        }

        private fun hand(c: Canvas, x: Float, y: Float, pinched: Boolean) {
            p.reset()
            p.moveTo(x - 30f, y); p.lineTo(x - 30f, y - 45f)
            p.moveTo(x - 30f, y - 45f); p.quadTo(x - 30f, y - 60f, x - 15f, y - 62f)
            if (pinched) {
                p.lineTo(x + 15f, y - 70f)
                p.moveTo(x - 30f, y - 30f); p.quadTo(x, y - 30f, x + 15f, y - 66f)
            } else {
                p.lineTo(x - 25f, y - 80f)
                p.moveTo(x - 12f, y - 62f); p.lineTo(x - 8f, y - 92f)
                p.moveTo(x + 2f, y - 60f); p.lineTo(x + 8f, y - 90f)
                p.moveTo(x + 14f, y - 55f); p.lineTo(x + 24f, y - 78f)
                p.moveTo(x - 30f, y - 30f); p.quadTo(x + 20f, y - 30f, x + 35f, y - 50f)
            }
            c.drawPath(p, line)
        }

        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

        companion object {
            const val WELCOME = 0
            const val HAND = 1
            const val PINCH = 2
            const val MOVE = 3
            const val RESIZE = 4
            const val DONE = 5
        }
    }

    companion object {
        const val W_DP = 560
        const val H_DP = 560
        const val W_NONE = 0
        const val W_HAND = 1
        const val W_PINCH = 2
        const val W_MOVE = 3
        const val W_RESIZE = 4
        const val W_SCROLL = 5
        const val W_FIST = 6
    }
}

/** الكتابة الصغيرة اللي تطلع فوق المقبض. */
class TipUi(ctx: Context) {
    val root = FrameLayout(ctx)
    private val tv: TextView = Ui.text(ctx, "", 17f, Ui.WHITE, bold = true).apply {
        gravity = Gravity.CENTER
        background = Ui.round(0xE6000000.toInt(), 22f)
        setPadding(Ui.px(16), 0, Ui.px(16), 0)
        maxLines = 1
    }

    init {
        root.addView(tv, FrameLayout.LayoutParams(-2, -1, Gravity.CENTER))
    }

    fun set(text: String) { tv.text = text }

    companion object {
        const val W_DP = 380
        const val H_DP = 48
    }
}
