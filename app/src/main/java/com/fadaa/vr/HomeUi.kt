package com.fadaa.vr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

interface HomeActions {
    fun openApp(app: AppInfo)
    fun exitApp()
    fun zoom(factor: Float)
    fun arrangeInFront()
    fun setEnvironment(id: String)
    fun settingsChanged(cameraRestart: Boolean = false)
    fun setStereo(on: Boolean)
    fun recenter()
    fun lensChanged()
    fun hideHome()
    fun showTutorial()
}

/**
 * الواجهة الرئيسية — نفس ترتيب الفيديو:
 *  - شريط علوي داكن: البطارية، النظارة، الشاشات، التحكم، البيئة، التطبيقات
 *  - تحته صفّين أيقونات دائرية بأسمائها
 *  - وتحتها: خروج، تصغير، تكبير، رتّب أمامي
 */
class HomeUi(
    private val ctx: Context,
    private val settings: Settings,
    private val lens: LensProfile,
    private val icons: IconLoader,
    private val actions: HomeActions,
) {
    val root = FrameLayout(ctx)
    private val pages = FrameLayout(ctx)
    private val tabs = LinearLayout(ctx)
    private val tabButtons = ArrayList<View>()
    private val pageViews = ArrayList<View>()
    private val batteryIcon = IconDrawable(IconDrawable.BATTERY, Ui.WHITE, 1f)
    private val batteryText = Ui.text(ctx, "", 15f, Ui.WHITE, bold = true)
    private val envCards = HashMap<String, View>()
    private var handStatus: TextView? = null
    private var modeCards = ArrayList<View>()

    init {
        // مثل الفيديو: سهم على اليسار، الأيقونات بالنص، وعمود الأزرار على اليمين
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        val arrow = Ui.iconButton(ctx, IconDrawable.FORWARD, 44, Ui.GLASS) { showTab(TAB_APPS) }
        arrow.background = Ui.pressable(0x66000000, 0x553A3A40, 0f, oval = true)
        col.addView(arrow, LinearLayout.LayoutParams(Ui.px(44), Ui.px(44)).apply { rightMargin = Ui.px(8) })
        col.addView(pages, LinearLayout.LayoutParams(0, -1, 1f))
        col.addView(buildToolbar(), LinearLayout.LayoutParams(Ui.px(76), -2).apply { leftMargin = Ui.px(10) })

        addPage(buildApps())
        addPage(buildEnv())
        addPage(buildScreens())
        addPage(buildControls())
        addPage(buildMode())
        showTab(TAB_APPS)

        root.addView(col, FrameLayout.LayoutParams(-1, -1))
    }

    private fun addPage(v: View) {
        pageViews.add(v)
        pages.addView(v, FrameLayout.LayoutParams(-1, -1))
    }

    fun showTab(i: Int) {
        for ((k, v) in pageViews.withIndex()) v.visibility = if (k == i) View.VISIBLE else View.GONE
        // الأزرار من فوق: التطبيقات، البيئة، الشاشات، التحكم، النظارة
        val order = intArrayOf(TAB_APPS, TAB_ENV, TAB_SCREENS, TAB_CONTROLS, TAB_MODE)
        for ((k, b) in tabButtons.withIndex()) Ui.setTabSelected(b, order[k] == i)
    }

    fun setBattery(pct: Int, charging: Boolean) {
        batteryIcon.level = pct / 100f
        batteryIcon.invalidateSelf()
        batteryText.text = if (charging) "⚡$pct%" else "$pct%"
    }

    fun setHandStatus(s: String) { handStatus?.text = "حالة تتبع اليد: $s" }

    fun refreshEnv() {
        for ((id, v) in envCards) v.isSelected = id == settings.environment
        for (v in envCards.values) v.invalidate()
    }

    // ---------- الشريط العلوي ----------

    private fun buildToolbar(): View {
        tabs.orientation = LinearLayout.VERTICAL
        tabs.gravity = Gravity.CENTER_HORIZONTAL
        tabs.background = Ui.round(Ui.GLASS, 38f)
        tabs.setPadding(0, Ui.px(10), 0, Ui.px(10))

        val defs = listOf(
            IconDrawable.GRID to TAB_APPS,
            IconDrawable.MOUNTAIN to TAB_ENV,
            IconDrawable.SUN to TAB_SCREENS,
            IconDrawable.HAND to TAB_CONTROLS,
            IconDrawable.GLASSES to TAB_MODE,
        )
        for ((icon, tab) in defs) {
            val b = Ui.iconButton(ctx, icon, 56) { showTab(tab) }
            tabButtons.add(b)
            tabs.addView(b, LinearLayout.LayoutParams(Ui.px(56), Ui.px(56)).apply {
                topMargin = Ui.px(3); bottomMargin = Ui.px(3)
            })
        }
        val help = Ui.iconButton(ctx, IconDrawable.HELP, 56) { actions.showTutorial() }
        tabs.addView(help, LinearLayout.LayoutParams(Ui.px(56), Ui.px(56)).apply { topMargin = Ui.px(3) })

        val bat = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, Ui.px(8), 0, 0)
        }
        bat.addView(ImageView(ctx).apply { setImageDrawable(batteryIcon) }, LinearLayout.LayoutParams(Ui.px(30), Ui.px(26)))
        batteryText.textSize = 12f
        bat.addView(batteryText)
        tabs.addView(bat)
        return tabs
    }

    // ---------- التطبيقات ----------

    private fun buildApps(): View {
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        val apps = AppCatalog.apps
        val rows = listOf(apps.subList(0, 5), apps.subList(5, apps.size))
        for (row in rows) {
            val r = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutDirection = View.LAYOUT_DIRECTION_LTR
            }
            for (a in row) r.addView(tile(a), LinearLayout.LayoutParams(Ui.px(106), -2))
            col.addView(r, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = Ui.px(14) })
        }

        // نقاط الصفحات
        val dots = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        for (i in 0 until 3) {
            dots.addView(View(ctx).apply { background = Ui.circle(if (i == 0) Ui.WHITE else 0x66FFFFFF) },
                LinearLayout.LayoutParams(Ui.px(8), Ui.px(8)).apply { leftMargin = Ui.px(4); rightMargin = Ui.px(4) })
        }
        col.addView(dots, LinearLayout.LayoutParams(-1, -2).apply { topMargin = Ui.px(2); bottomMargin = Ui.px(16) })

        val bar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            layoutDirection = View.LAYOUT_DIRECTION_LTR
        }
        bar.addView(pillButton(IconDrawable.EXIT, "خروج") { actions.exitApp() })
        bar.addView(roundButton(IconDrawable.ZOOM_OUT) { actions.zoom(0.85f) })
        bar.addView(roundButton(IconDrawable.ZOOM_IN) { actions.zoom(1.18f) })
        bar.addView(pillButton(IconDrawable.ARRANGE, "رتّب أمامي") { actions.arrangeInFront() })
        col.addView(bar)
        return col
    }

    private fun tile(app: AppInfo): View {
        val t = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val circle = FrameLayout(ctx).apply {
            background = Ui.pressable(Ui.WHITE, 0xFFCFCFD4.toInt(), 0f, oval = true)
            isClickable = true
            setOnClickListener { actions.openApp(app) }
        }
        val iv = ImageView(ctx).apply {
            setImageDrawable(LetterDrawable(app.name.take(1), app.color))
            scaleType = ImageView.ScaleType.FIT_CENTER
        }
        circle.addView(iv, FrameLayout.LayoutParams(Ui.px(60), Ui.px(60), Gravity.CENTER))
        t.addView(circle, LinearLayout.LayoutParams(Ui.px(76), Ui.px(76)))
        val label = Ui.shadowed(Ui.text(ctx, app.name, 15f, Ui.WHITE, bold = true)).apply {
            maxLines = 1
            gravity = Gravity.CENTER
        }
        t.addView(label, LinearLayout.LayoutParams(-2, -2).apply { topMargin = Ui.px(8) })
        icons.load(app) { b: Bitmap -> iv.setImageBitmap(b) }
        return t
    }

    private fun pillButton(icon: Int, label: String, onClick: () -> Unit): View {
        val b = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = Ui.pressable(Ui.GLASS, 0xFF3A3A40.toInt(), 26f)
            setPadding(Ui.px(18), 0, Ui.px(20), 0)
            isClickable = true
            setOnClickListener { onClick() }
        }
        b.addView(ImageView(ctx).apply { setImageDrawable(IconDrawable(icon, Ui.WHITE)) },
            LinearLayout.LayoutParams(Ui.px(24), Ui.px(24)))
        b.addView(Ui.text(ctx, label, 15f, Ui.WHITE, bold = true),
            LinearLayout.LayoutParams(-2, -2).apply { leftMargin = Ui.px(8) })
        b.layoutParams = LinearLayout.LayoutParams(-2, Ui.px(52)).apply { leftMargin = Ui.px(6); rightMargin = Ui.px(6) }
        return b
    }

    private fun roundButton(icon: Int, onClick: () -> Unit): View {
        val b = Ui.iconButton(ctx, icon, 52, Ui.GLASS, onClick)
        b.background = Ui.pressable(Ui.GLASS, 0xFF3A3A40.toInt(), 0f, oval = true)
        b.layoutParams = LinearLayout.LayoutParams(Ui.px(52), Ui.px(52)).apply { leftMargin = Ui.px(6); rightMargin = Ui.px(6) }
        return b
    }

    // ---------- البيئة ----------

    private fun buildEnv(): View {
        val c = Ui.card(ctx)
        c.addView(Ui.text(ctx, "البيئة", 22f, Ui.WHITE, bold = true))
        c.addView(Ui.text(ctx, "وين تريد تكون؟ الغرفة تعرض مكانك الحقيقي بالكاميرا.", 14f, Ui.DIM)
            .apply { setPadding(0, Ui.px(4), 0, Ui.px(12)) })
        val envs = Environments.all
        for (r in 0 until 2) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for (k in 0 until 3) {
                val e = envs.getOrNull(r * 3 + k) ?: continue
                row.addView(envCard(e), LinearLayout.LayoutParams(0, Ui.px(104), 1f).apply {
                    leftMargin = Ui.px(5); rightMargin = Ui.px(5); bottomMargin = Ui.px(10)
                })
            }
            c.addView(row)
        }
        c.addView(Ui.slider(ctx, "صوت البيئة", 0f, 1f, settings.ambientVolume, { "${(it * 100).toInt()}%" }) {
            settings.ambientVolume = it; actions.settingsChanged()
        })
        refreshEnv()
        return wrap(c)
    }

    private fun envCard(e: EnvInfo): View {
        val f = FrameLayout(ctx)
        val bg = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(e.top, e.bottom)).apply {
            cornerRadius = Ui.px(20).toFloat()
        }
        val sel = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(e.top, e.bottom)).apply {
            cornerRadius = Ui.px(20).toFloat()
            setStroke(Ui.px(4), Ui.WHITE)
        }
        f.background = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_selected), sel)
            addState(intArrayOf(), bg)
        }
        val label = Ui.shadowed(Ui.text(ctx, e.name, 17f, Ui.WHITE, bold = true))
        f.addView(label, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = Ui.px(12)
        })
        f.isClickable = true
        f.setOnClickListener { actions.setEnvironment(e.id); refreshEnv() }
        envCards[e.id] = f
        return f
    }

    // ---------- الشاشات ----------

    private fun buildScreens(): View {
        val c = Ui.card(ctx)
        c.addView(Ui.text(ctx, "الشاشات", 22f, Ui.WHITE, bold = true).apply { setPadding(0, 0, 0, Ui.px(6)) })
        c.addView(Ui.slider(ctx, "إضاءة الشاشات", 0.4f, 1.3f, settings.screenBrightness, { "${(it * 100).toInt()}%" }) {
            settings.screenBrightness = it; actions.settingsChanged()
        })
        c.addView(Ui.slider(ctx, "إضاءة الغرفة", 0.2f, 1.0f, settings.roomBrightness, { "${(it * 100).toInt()}%" }) {
            settings.roomBrightness = it; actions.settingsChanged()
        })
        c.addView(Ui.slider(ctx, "المسافة", 0.8f, 3.0f, settings.distance, { String.format("%.1f م", it) }) {
            settings.distance = it; actions.settingsChanged()
        })
        c.addView(Ui.slider(ctx, "الانحناء", 0f, 1f, settings.curvature, { if (it < 0.02f) "مسطحة" else "${(it * 100).toInt()}%" }) {
            settings.curvature = it; actions.settingsChanged()
        })
        c.addView(Ui.slider(ctx, "حجم الغرفة", 0.8f, 2.0f, settings.passScale, { "${(it * 100).toInt()}%" }) {
            settings.passScale = it; actions.settingsChanged()
        })
        return wrap(c)
    }

    // ---------- التحكم ----------

    private fun buildControls(): View {
        val c = Ui.card(ctx)
        c.addView(Ui.text(ctx, "أوضاع التحكم", 22f, Ui.WHITE, bold = true).apply { setPadding(0, 0, 0, Ui.px(6)) })
        c.addView(Ui.switchRow(ctx, "تتبع اليد", null, settings.handTracking) {
            settings.handTracking = it; actions.settingsChanged()
        })
        c.addView(Ui.switchRow(ctx, "النظر والزر", null, settings.gazeControl) {
            settings.gazeControl = it; actions.settingsChanged()
        })
        c.addView(Ui.switchRow(ctx, "الضغط بالتحديق", null, settings.dwellClick) {
            settings.dwellClick = it; actions.settingsChanged()
        })
        c.addView(Ui.switchRow(ctx, "تثبيت الشاشات بالغرفة", null, settings.useAr) {
            settings.useAr = it; actions.settingsChanged(cameraRestart = true)
        })
        c.addView(Ui.switchRow(ctx, "الكاميرا العريضة", null, settings.wideCamera) {
            settings.wideCamera = it; actions.settingsChanged(cameraRestart = true)
        })
        c.addView(Ui.text(ctx, GESTURES, 13f, 0xE6FFFFFF.toInt()).apply {
            setPadding(0, Ui.px(8), 0, 0); setLineSpacing(0f, 1.25f)
        })
        val st = Ui.text(ctx, "", 13f, Ui.DIM).apply { setPadding(0, Ui.px(8), 0, 0) }
        handStatus = st
        c.addView(st)
        return wrap(c)
    }

    // ---------- النظارة ----------

    private fun buildMode(): View {
        val c = Ui.card(ctx)
        c.addView(Ui.text(ctx, "طريقة العرض", 22f, Ui.WHITE, bold = true).apply { setPadding(0, 0, 0, Ui.px(10)) })
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val vr = modeCard(IconDrawable.GLASSES, "النظارة", "نص لكل عين") { actions.setStereo(true); refreshMode() }
        val flat = modeCard(IconDrawable.PHONE, "الشاشة", "تمسكه بيدك") { actions.setStereo(false); refreshMode() }
        modeCards = arrayListOf(vr, flat)
        row.addView(vr, LinearLayout.LayoutParams(0, Ui.px(96), 1f).apply { rightMargin = Ui.px(6) })
        row.addView(flat, LinearLayout.LayoutParams(0, Ui.px(96), 1f).apply { leftMargin = Ui.px(6) })
        c.addView(row)
        c.addView(Ui.slider(ctx, "المسافة بين العينين", 0.054f, 0.074f, lens.ipdM, { "${(it * 1000).toInt()} ملم" }) {
            lens.ipdM = it; actions.lensChanged()
        })
        c.addView(Ui.slider(ctx, "تصحيح العدسة", 0f, 0.7f, lens.k1, { String.format("%.2f", it) }) {
            lens.k1 = it; actions.lensChanged()
        })
        c.addView(pillButton(IconDrawable.CENTER, "توسيط المنظر") { actions.recenter() }.apply {
            (layoutParams as LinearLayout.LayoutParams).apply { topMargin = Ui.px(8); gravity = Gravity.CENTER_HORIZONTAL }
        })
        refreshMode()
        return wrap(c)
    }

    private fun modeCard(icon: Int, title: String, sub: String, onClick: () -> Unit): View {
        val v = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_selected), Ui.round(0x33FFFFFF, 22f, Ui.WHITE, 2.5f))
                addState(intArrayOf(), Ui.round(0x1AFFFFFF, 22f))
            }
            isClickable = true
            setOnClickListener { onClick() }
        }
        v.addView(ImageView(ctx).apply { setImageDrawable(IconDrawable(icon, Ui.WHITE)) }, LinearLayout.LayoutParams(Ui.px(34), Ui.px(34)))
        v.addView(Ui.text(ctx, title, 17f, Ui.WHITE, bold = true).apply { setPadding(0, Ui.px(4), 0, 0) })
        v.addView(Ui.text(ctx, sub, 13f, Ui.DIM))
        return v
    }

    fun refreshMode() {
        if (modeCards.size == 2) {
            modeCards[0].isSelected = settings.stereo
            modeCards[1].isSelected = !settings.stereo
        }
    }

    private fun wrap(card: View): View {
        val f = FrameLayout(ctx)
        f.addView(card, FrameLayout.LayoutParams(Ui.px(560), -2, Gravity.CENTER))
        return f
    }

    companion object {
        const val GESTURES =
            "إبهام+سبابة:  مرة إغلاق · مرتين ضغطة · اثبت تكبير\n" +
            "إبهام+وسطى:  مرة رجوع · مرتين ترجيع نافذة · اثبت تحريك\n" +
            "الثلاثة:  مرة تحديث · مرتين كيبورد · اثبت تمرير\n" +
            "قبضة:  مرة القائمة · مرتين رتّب أمامي · اثبت توسيط"
        const val W_DP = 740
        const val H_DP = 500
        const val TAB_APPS = 0
        const val TAB_ENV = 1
        const val TAB_SCREENS = 2
        const val TAB_CONTROLS = 3
        const val TAB_MODE = 4
    }
}
