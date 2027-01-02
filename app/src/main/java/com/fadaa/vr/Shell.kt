package com.fadaa.vr

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * نافذة مفتوحة: موقع + شريطها + خط السحب + قوسين للتكبير.
 * تنخلق على خيط الواجهة، وبعدها كل تعديل عليها يصير بخيط الرسم.
 */
class AppWindow(
    val app: AppInfo,
    val web: WebWindow,
    val chromeUi: ChromeUi,
    val chrome: ViewPanel,
) {
    var yaw = 0f
    var pitch = 0f
    var dist = 1.5f
    var scale = 1f
    var glReady = false
    var closed = false
    /** مكان ثابت بالغرفة تدور حوله النافذة. */
    var cx = 0f
    var cy = 0f
    var cz = 0f

    val content = Placed()
    val bar = Placed()
    val grab = Placed()
    val cornerL = Placed()
    val cornerR = Placed()

    var hovered = false
    var grabHover = false
    var cornerHover = 0

    val baseW: Float get() = if (web.desktop) 1.15f else 0.46f
    val baseH: Float get() = baseW * web.pxH / web.pxW

    fun layout(curve: Float) {
        val w = baseW * scale
        val h = baseH * scale
        for (p in arrayOf(content, bar, grab, cornerL, cornerR)) {
            p.yaw = yaw; p.pitch = pitch; p.dist = dist; p.offX = 0f; p.offZ = 0f
            p.cx = cx; p.cy = cy; p.cz = cz
        }
        content.width = w; content.height = h; content.curve = curve; content.offY = 0f

        val cs = scale.coerceIn(0.8f, 1.4f)
        bar.width = 0.30f * cs
        bar.height = bar.width * ChromeUi.H_DP / ChromeUi.W_DP
        bar.curve = 0f
        bar.offY = -h / 2f - 0.024f * cs - bar.height / 2f

        grab.width = 0.16f * cs
        grab.height = 0.018f * cs
        grab.curve = 0f
        grab.offY = bar.offY - bar.height / 2f - 0.022f * cs - grab.height / 2f

        // زوايا النافذة تنحني ويّاها، فنحسب مكان الحافة على الأسطوانة.
        val r = dist.coerceAtLeast(0.3f)
        val phi = (w / 2f) / r
        val edgeX = w / 2f + (r * sin(phi) - w / 2f) * curve
        val edgeZ = r * (1f - cos(phi)) * curve
        val c = 0.12f * cs
        for ((p, sx) in listOf(cornerL to -1f, cornerR to 1f)) {
            p.width = c; p.height = c; p.curve = 0f
            p.offX = sx * edgeX; p.offY = -h / 2f; p.offZ = edgeZ
        }
    }
}

class Hit(
    val type: Int,
    val t: Float,
    val u: Float,
    val v: Float,
    val win: AppWindow?,
    val panel: ViewPanel?,
    val placed: Placed,
    val lx: Float,
    val ly: Float,
)

/** نافذة انغلقت — نحفظها حتى "إبهام + وسطى مرتين" يرجّعها. */
class Closed(val appId: String, val url: String, val yaw: Float, val pitch: Float,
             val dist: Float, val scale: Float, val desktop: Boolean)

/** مؤشر واحد: يد، أو نظرة، أو إصبع على الشاشة. */
class Pointer(val kind: Int) {
    var active = false
    var pressed = false
    var mode = 0
    var hover: Hit? = null
    var cap: Hit? = null
    var ray: Ray? = null
    var downRay: Ray? = null
    var downTime = 0L
    var frozen = false
    var downU = 0f
    var downV = 0f
    var offYaw = 0f
    var offPitch = 0f
    var r0 = 1f
    var s0 = 1f

    /** الضغطة معلّقة: ننتظر نعرف هي نقرة لو سحب لو مسك للتحريك. */
    var pendingDown = false
    /** تقدّم "اثبت حتى تمسك النافذة" من 0 إلى 1. */
    var holdProgress = 0f

    // اليد: مميّز الحركات وحالة الضغط المستمر
    val rec = GestureRecognizer()
    var holdHit: Hit? = null
    var holdS0 = 1f
    var holdWin: AppWindow? = null
    var holdHome = false
    var flash = ""
    var flashUntil = 0L
    var pinch = 1f
    var lm: FloatArray? = null
    var onFrames = 0
    var u = 0.5f
    var v = 0.5f
    var lastSeen = 0L
    val fu = OneEuro()
    val fv = OneEuro()

    // التحديق
    var dwellStart = 0L
    var dwellRay: Ray? = null
    var dwellProgress = 0f
    var dwellArmed = true
}

/**
 * "نظام التشغيل" داخل النظارة: النوافذ، القائمة، الكيبورد، ومنطق
 * الضغط والسحب والتكبير. يشتغل كله على خيط الرسم حتى ما تصير سباقات
 * بين الخيوط — أي شي جاي من برّه ينحط بطابور ويتنفذ أول كل إطار.
 */
class Shell(
    private val settings: Settings,
    private val host: Host,
) {
    /** أحداث للشرح التفاعلي — تُستدعى من خيط الرسم. */
    interface Listener {
        fun onHandSeen()
        fun onPinch()
        fun onMoved()
        fun onResized()
        fun onScrolled()
        fun onFist()
    }
    var listener: Listener? = null

    /** اللي يحتاجه المنطق من النشاط — على خيط الواجهة. */
    interface Host {
        fun setTip(text: String)
        fun recenterView()
        fun reopen(c: Closed)
        fun createWindowUi(app: AppInfo, desktop: Boolean, url: String, onReady: (AppWindow) -> Unit)
        fun destroyWindowUi(w: AppWindow)
        fun attachWeb(w: AppWindow)
        fun requestRender()
        fun exitApp()
    }

    val windows = ArrayList<AppWindow>()
    var focused: AppWindow? = null; private set
    @Volatile var focusedWeb: WebWindow? = null; private set

    lateinit var homePanel: ViewPanel
    lateinit var kbPanel: ViewPanel
    lateinit var homeBtnPanel: ViewPanel
    lateinit var tipPanel: ViewPanel
    lateinit var tutPanel: ViewPanel

    /** كتابة صغيرة تطلع فوق المقبض اللي تأشر عليه: "اسحب للتحريك". */
    val tip = Placed().apply { visible = false }
    private var lastTip = ""
    val tutorial = Placed().apply { visible = false }

    // التكبير بيدين
    private var thWin: AppWindow? = null
    private var thA: Pointer? = null
    private var thB: Pointer? = null
    private var thAngle0 = 1f
    private var thS0 = 1f
    private var thOffYaw = 0f
    private var thOffPitch = 0f

    // آخر قيم الكاميرا — نحتاجها للاختبار الآلي ولرسم نقاط اليد
    var camTanH = 0.7f; private set
    var camTanV = 0.4f; private set
    var camScale = 1f; private set

    val home = Placed().apply { dist = 1.25f; pitch = -6f }
    val homeGrab = Placed()
    val keyboard = Placed().apply { visible = false }
    val homeBtn = Placed().apply { headLocked = true; yaw = -24f; pitch = -26f; dist = 1.0f }
    var homeGrabHover = false

    private val queue = ConcurrentLinkedQueue<() -> Unit>()
    private val ui = Handler(Looper.getMainLooper())

    val touchP = Pointer(K_TOUCH)
    val gazeP = Pointer(K_GAZE)
    val handP = arrayOf(Pointer(K_HAND), Pointer(K_HAND))

    private var kbTarget: AppWindow? = null
    private var kbAuto = false
    private var kbHideAt = 0L

    // المنظر الحالي — نحتاجه لتحويل اللمس لأشعة.
    val invHead = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }
    var monoTanW = 0.7f
    var monoTanH = 0.35f
    var screenW = 1
    var screenH = 1
    var stereo = true

    // للمسة بإصبعين: تكبير النافذة
    private var pinchWin: AppWindow? = null
    private var pinchD0 = 1f
    private var pinchS0 = 1f

    fun post(f: () -> Unit) { queue.add(f) }

    fun processQueue() {
        while (true) {
            val r = queue.poll() ?: break
            try { r() } catch (e: Exception) { android.util.Log.e("FadaaShell", "حدث: ${e.message}", e) }
        }
    }

    // ---------- النوافذ ----------

    fun addWindow(w: AppWindow, yaw: Float?, pitch: Float?, dist: Float?, scale: Float?) {
        val gy = gazeYaw()
        w.yaw = yaw ?: if (home.visible) home.yaw else freeYawNear(gy)
        w.pitch = pitch ?: if (home.visible) (home.pitch + 4f) else 0f
        w.dist = dist ?: (settings.distance * (if (stereo) 1f else 0.9f))
        w.scale = scale ?: 1f
        anchorHere(w)
        w.web.createGl { host.requestRender() }
        w.glReady = true
        windows.add(w)
        setFocus(w)
        if (yaw == null) home.visible = false
        ui.post { host.attachWeb(w) }
        w.web.onEditFocus = { on -> post { onEditFocus(w, on) } }
        save()
    }

    private val closedStack = ArrayList<Closed>()

    fun reopenLast(): Boolean {
        val c = closedStack.removeLastOrNull() ?: return false
        ui.post { host.reopen(c) }
        return true
    }

    fun closeWindow(w: AppWindow) {
        if (w.closed) return
        closedStack.add(Closed(w.app.id, w.web.url, w.yaw, w.pitch, w.dist, w.scale, w.web.desktop))
        if (closedStack.size > 10) closedStack.removeAt(0)
        w.closed = true
        windows.remove(w)
        if (focused === w) setFocus(windows.lastOrNull())
        if (kbTarget === w) { keyboard.visible = false; kbTarget = null }
        w.web.releaseGl()
        w.chrome.releaseGl()
        w.content.mesh.release(); w.bar.mesh.release(); w.grab.mesh.release()
        w.cornerL.mesh.release(); w.cornerR.mesh.release()
        ui.post { host.destroyWindowUi(w) }
        save()
    }

    private fun setFocus(w: AppWindow?) {
        focused = w
        focusedWeb = w?.web
        // المركّزة تنرسم آخر شي فتطلع فوق اللي يمها
        if (w != null) { windows.remove(w); windows.add(w) }
    }

    private fun freeYawNear(center: Float): Float {
        var best = center
        for (k in 0 until 10) {
            val cand = center + (if (k % 2 == 0) 1 else -1) * ((k + 1) / 2) * 34f
            if (windows.none { abs(Geo.wrapDeg(it.yaw - cand)) < 22f }) { best = cand; break }
        }
        return best
    }

    fun gazeYaw(): Float = gazeRay().yawDeg

    /** مكان راسك بالغرفة (صفر إذا نتتبع الاتجاه بس). */
    fun headX() = invHead[12]
    fun headY() = invHead[13]
    fun headZ() = invHead[14]

    private fun anchorHere(p: Placed) { p.cx = headX(); p.cy = headY(); p.cz = headZ() }
    private fun anchorHere(w: AppWindow) { w.cx = headX(); w.cy = headY(); w.cz = headZ() }

    /**
     * نعيد تعريف النافذة حوالين مكانك الحالي بدون ما تتحرك بالغرفة —
     * حتى السحب يمشي طبيعي حتى لو انت مشيت من وين ما حطيتها.
     */
    private fun reanchor(w: AppWindow) {
        val o = FloatArray(4)
        w.content.worldPoint(0f, 0f, 0f, o)
        val dx = o[0] - headX(); val dy = o[1] - headY(); val dz = o[2] - headZ()
        val d = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz).coerceAtLeast(0.3f)
        val r = Ray(0f, 0f, 0f, dx, dy, dz)
        anchorHere(w)
        w.yaw = r.yawDeg; w.pitch = r.pitchDeg; w.dist = d
    }

    /** تحويل من صورة الكاميرا لإحداثيات الشاشة (ARCore)، أو null = نفس الصورة. */
    @Volatile var handMap: FloatArray? = null
    @Volatile var handAspect = 16f / 9f

    fun gazeRay(): Ray = Ray.fromEye(invHead, 0f, 0f, -1f)

    // ---------- أوامر من الواجهة ----------

    fun zoom(f: Float) {
        val targets = focused?.let { listOf(it) } ?: windows
        for (w in targets) w.scale = (w.scale * f).coerceIn(0.35f, 3f)
        save()
    }

    /** رتّب أمامي: كل النوافذ صف واحد حوالين اتجاه نظرك. */
    fun arrangeInFront() {
        if (windows.isEmpty()) return
        val center = gazeYaw()
        val d = settings.distance
        val sorted = windows.sortedBy { Geo.wrapDeg(it.yaw - center) }
        val gap = 4f
        val widths = sorted.map { Geo.angularWidth(it.baseW * it.scale, d) }
        var total = widths.sum() + gap * (sorted.size - 1)
        // إذا صارت أعرض من نظرك، نصغّرهن شوية
        if (total > 150f) {
            val k = 150f / total
            for (w in sorted) w.scale *= k
            total = 150f
        }
        var x = center - total / 2f
        for (w in sorted) {
            anchorHere(w)
            val aw = Geo.angularWidth(w.baseW * w.scale, d)
            w.yaw = x + aw / 2f
            w.pitch = 0f
            w.dist = d
            x += aw + gap
        }
        home.visible = false
        save()
    }

    fun toggleHome() {
        if (home.visible) { home.visible = false; return }
        showHome()
    }

    fun showHome() {
        anchorHere(home)
        home.yaw = gazeYaw()
        home.pitch = if (stereo) -6f else 0f
        home.dist = if (stereo) 1.25f else 1.05f
        home.visible = true
    }

    private var lastStereo: Boolean? = null

    fun showTutorial(on: Boolean) {
        tutorial.visible = on
        if (on) {
            anchorHere(tutorial)
            tutorial.yaw = gazeYaw()
            tutorial.pitch = if (stereo) 2f else 0f
            tutorial.dist = if (stereo) 1.15f else 0.95f
            home.visible = false
        }
    }

    fun applyDistance() {
        for (w in windows) w.dist = settings.distance
        save()
    }

    fun chrome(w: AppWindow, action: Int) {
        if (w.closed) return
        setFocus(w)
        when (action) {
            C_BACK -> w.web.goBack()
            C_FORWARD -> w.web.goForward()
            C_RELOAD -> w.web.reload()
            C_SMALLER -> { w.scale = (w.scale * 0.87f).coerceIn(0.35f, 3f); save() }
            C_BIGGER -> { w.scale = (w.scale * 1.15f).coerceIn(0.35f, 3f); save() }
            C_KEYBOARD -> {
                if (keyboard.visible && kbTarget === w) keyboard.visible = false
                else { kbAuto = false; showKeyboardFor(w) }
            }
            C_ROTATE -> { w.web.setDesktop(!w.web.desktop); save() }
            C_CLOSE -> closeWindow(w)
        }
    }

    fun hideKeyboard() { keyboard.visible = false; kbTarget = null }

    private fun onEditFocus(w: AppWindow, on: Boolean) {
        if (w.closed) return
        if (on) {
            kbHideAt = 0L
            if (!keyboard.visible || kbTarget !== w) { kbAuto = true; showKeyboardFor(w) }
        } else if (kbAuto && kbTarget === w) {
            // مهلة صغيرة: الضغط على الكيبورد نفسه يطلّع التركيز لحظة
            kbHideAt = SystemClock.uptimeMillis() + 900
        }
    }

    private fun showKeyboardFor(w: AppWindow) {
        setFocus(w)
        kbTarget = w
        keyboard.visible = true
    }

    // ---------- الحفظ والاسترجاع ----------

    fun save() {
        val arr = JSONArray()
        for (w in windows) {
            arr.put(JSONObject().apply {
                put("app", w.app.id)
                put("url", w.web.url)
                put("yaw", w.yaw.toDouble())
                put("pitch", w.pitch.toDouble())
                put("dist", w.dist.toDouble())
                put("scale", w.scale.toDouble())
                put("desktop", w.web.desktop)
            })
        }
        settings.windowsJson = arr.toString()
    }

    // ---------- كل إطار ----------

    fun layout() {
        // تبديل النظارة ⇄ الشاشة: مجال الرؤية يتغير، فنرجّع القائمة لمكان يبين
        if (lastStereo != stereo) {
            if (lastStereo != null && home.visible) showHome()
            else if (lastStereo == null) { home.dist = if (stereo) 1.25f else 1.05f; home.pitch = if (stereo) -6f else 0f }
            lastStereo = stereo
        }
        val curve = settings.curvature
        for (w in windows) {
            w.layout(curve)
            w.content.update(invHead); w.bar.update(invHead); w.grab.update(invHead)
            w.cornerL.update(invHead); w.cornerR.update(invHead)
        }
        home.width = 0.72f
        home.height = home.width * HomeUi.H_DP / HomeUi.W_DP
        home.update(invHead)
        homeGrab.visible = home.visible
        homeGrab.yaw = home.yaw; homeGrab.pitch = home.pitch; homeGrab.dist = home.dist
        homeGrab.cx = home.cx; homeGrab.cy = home.cy; homeGrab.cz = home.cz
        homeGrab.width = 0.12f; homeGrab.height = 0.014f
        homeGrab.offY = -home.height / 2f - 0.03f
        homeGrab.update(invHead)

        val kt = kbTarget
        if (keyboard.visible && kt != null) {
            val h = kt.baseH * kt.scale
            val bottom = kt.pitch - Math.toDegrees(atan((h / 2f / kt.dist).toDouble())).toFloat()
            keyboard.cx = kt.cx; keyboard.cy = kt.cy; keyboard.cz = kt.cz
            keyboard.yaw = kt.yaw
            val lowest = if (stereo) -58f else
                -Math.toDegrees(atan(monoTanH.toDouble())).toFloat() * 0.45f
            keyboard.pitch = (bottom - 15f).coerceAtLeast(lowest)
            keyboard.dist = (kt.dist * 0.75f).coerceIn(0.7f, 1.2f)
        }
        keyboard.width = 0.62f
        keyboard.height = keyboard.width * KeyboardUi.H_DP / KeyboardUi.W_DP
        keyboard.update(invHead)
        if (kbHideAt != 0L && SystemClock.uptimeMillis() > kbHideAt) {
            kbHideAt = 0L
            if (kbAuto) keyboard.visible = false
        }

        // زر القائمة: زاوية تحت يسار، داخل مجال الرؤية بالوضعين
        if (stereo) { homeBtn.yaw = -24f; homeBtn.pitch = -26f }
        else {
            homeBtn.yaw = -Math.toDegrees(atan(monoTanW.toDouble())).toFloat() * 0.8f
            homeBtn.pitch = -Math.toDegrees(atan(monoTanH.toDouble())).toFloat() * 0.72f
        }
        homeBtn.width = 0.075f; homeBtn.height = 0.075f
        homeBtn.update(invHead)

        tutorial.width = 0.62f
        tutorial.height = tutorial.width * TutorialUi.H_DP / TutorialUi.W_DP
        tutorial.update(invHead)
        // حجم ثابت بالنظر مهما كانت المسافة (تقريباً 11 درجة عرض)
        tip.width = 0.27f * tip.dist
        tip.height = tip.width * TipUi.H_DP / TipUi.W_DP
        tip.update(invHead)
    }

    /** أقرب شي يضربه الشعاع. الأولوية للمقابض الصغيرة إذا تداخلت. */
    fun raycast(r: Ray): Hit? {
        var best: Hit? = null
        var bestScore = Float.MAX_VALUE
        fun consider(type: Int, p: Placed, win: AppWindow?, panel: ViewPanel?, bias: Float) {
            val h = p.raycast(r) ?: return
            if (type == T_CORNER_L || type == T_CORNER_R) {
                // بس الربع اللي برّه زاوية النافذة
                val sx = if (type == T_CORNER_R) 1f else -1f
                if (h.lx * sx < -0.1f * p.width || h.ly > 0.1f * p.height) return
            }
            val score = h.t - bias
            if (score < bestScore) {
                bestScore = score
                best = Hit(type, h.t, h.u, h.v, win, panel, p, h.lx, h.ly)
            }
        }
        /** المقابض الرفيعة: نقبل الضغطة حتى لو جاية قريبة منها شوية. */
        fun considerPadded(type: Int, p: Placed, win: AppWindow?, padX: Float, padY: Float, bias: Float) {
            if (!p.visible) return
            val h = p.project(r) ?: return
            if (kotlin.math.abs(h.lx) > p.width * 0.5f * padX || kotlin.math.abs(h.ly) > p.height * 0.5f * padY) return
            val score = h.t - bias
            if (score < bestScore) {
                bestScore = score
                best = Hit(type, h.t, h.u.coerceIn(0f, 1f), h.v.coerceIn(0f, 1f), win, null, p, h.lx, h.ly)
            }
        }
        if (tutorial.visible) consider(T_PANEL, tutorial, null, tutPanel, 0.6f)
        if (homeBtn.visible) consider(T_PANEL, homeBtn, null, homeBtnPanel, 0.5f)
        if (keyboard.visible) consider(T_PANEL, keyboard, null, kbPanel, 0.2f)
        if (home.visible) {
            consider(T_PANEL, home, null, homePanel, 0.1f)
            considerPadded(T_HOME_GRAB, homeGrab, null, 1.6f, 4f, 0.12f)
        }
        for (w in windows) {
            if (!w.glReady) continue
            consider(T_CONTENT, w.content, w, null, 0f)
            consider(T_PANEL, w.bar, w, w.chrome, 0.02f)
            considerPadded(T_GRAB, w.grab, w, 1.5f, 4.5f, 0.03f)
            consider(T_CORNER_L, w.cornerL, w, null, 0.04f)
            consider(T_CORNER_R, w.cornerR, w, null, 0.04f)
        }
        return best
    }

    // ---------- الضغط والسحب ----------

    /** كم درجة لازم يتحرك المؤشر حتى الضغطة تصير سحب أو تمرير. */
    private fun slop(p: Pointer) = when (p.kind) { K_HAND -> 2.4f; K_GAZE -> 1.6f; else -> 0.8f }

    fun press(p: Pointer, r: Ray, now: Long) {
        p.pressed = true
        p.ray = r
        p.downRay = r
        p.downTime = now
        p.holdProgress = 0f
        p.pendingDown = false
        // اليد الثانية وهي الأولى ماسكة نافذة = تكبير وتحريك بيدين
        if (p.kind == K_HAND) {
            val other = handP.firstOrNull { it !== p && it.pressed && it.mode != M_NONE }
            val ow = other?.cap?.win
            if (other != null && ow != null && !ow.closed) {
                startTwoHand(other, p, ow)
                return
            }
        }
        val h = raycast(r)
        p.cap = h
        p.mode = M_NONE
        if (h == null) return
        h.win?.let { setFocus(it) }
        when (h.type) {
            T_CONTENT -> { p.mode = M_CONTENT; p.pendingDown = true; p.downU = h.u; p.downV = h.v }
            T_PANEL -> { p.mode = M_PANEL; p.pendingDown = true; p.downU = h.u; p.downV = h.v }
            T_GRAB -> beginMove(p, r, h.win!!)
            T_HOME_GRAB -> beginHomeMove(p, r)
            T_CORNER_L, T_CORNER_R -> beginResize(p, r, h.win!!)
        }
    }

    private fun beginMove(p: Pointer, r: Ray, w: AppWindow) {
        reanchor(w)
        p.mode = M_MOVE
        p.offYaw = Geo.wrapDeg(w.yaw - r.yawDeg)
        p.offPitch = w.pitch - r.pitchDeg
        setFocus(w)
    }

    private fun beginHomeMove(p: Pointer, r: Ray) {
        p.mode = M_HOME_MOVE
        p.offYaw = Geo.wrapDeg(home.yaw - r.yawDeg)
        p.offPitch = home.pitch - r.pitchDeg
    }

    private fun beginResize(p: Pointer, r: Ray, w: AppWindow) {
        val pr = w.content.project(r)
        p.mode = M_RESIZE
        p.r0 = if (pr != null) hypot(pr.lx, pr.ly).coerceAtLeast(0.05f) else 0.3f
        p.s0 = w.scale
        setFocus(w)
    }

    private fun send(h: Hit, action: Int, u: Float, v: Float) {
        if (h.type == T_CONTENT) h.win!!.web.touch(action, u, v)
        else panelTouch(h.panel!!, action, u, v)
    }

    fun drag(p: Pointer, r: Ray, now: Long) {
        p.ray = r
        if (p.mode == M_TWOHAND) return
        val h = p.cap ?: return
        when (p.mode) {
            M_CONTENT, M_PANEL -> {
                if (p.pendingDown) {
                    val moved = p.downRay?.let { r.angleTo(it) } ?: 0f
                    if (moved < slop(p)) {
                        // ماسك بمكانه: بعد نص ثانية النافذة تنمسك وتمشي ويّا يدك
                        val movable = h.win != null || h.panel === homePanel
                        if (movable && h.panel !== kbPanel) {
                            val held = (now - p.downTime).toFloat()
                            p.holdProgress = ((held - 150f) / (HOLD_MS - 150f)).coerceIn(0f, 1f)
                            if (held >= HOLD_MS) {
                                p.pendingDown = false
                                p.holdProgress = 0f
                                if (h.panel === homePanel) beginHomeMove(p, r) else beginMove(p, r, h.win!!)
                            }
                        }
                        return
                    }
                    // صار سحب: نبدي الضغطة من مكانها الأصلي ثم نكمل
                    p.pendingDown = false
                    p.holdProgress = 0f
                    send(h, MotionEvent.ACTION_DOWN, p.downU, p.downV)
                }
                val pr = h.placed.project(r) ?: return
                send(h, MotionEvent.ACTION_MOVE, pr.u, pr.v)
            }
            M_MOVE -> {
                val w = h.win!!
                w.yaw = r.yawDeg + p.offYaw
                w.pitch = (r.pitchDeg + p.offPitch).coerceIn(-65f, 65f)
            }
            M_HOME_MOVE -> {
                home.yaw = r.yawDeg + p.offYaw
                home.pitch = (r.pitchDeg + p.offPitch).coerceIn(-65f, 65f)
            }
            M_RESIZE -> {
                val w = h.win!!
                val pr = w.content.project(r) ?: return
                val rr = hypot(pr.lx, pr.ly)
                w.scale = (p.s0 * rr / p.r0).coerceIn(0.35f, 3f)
            }
        }
    }

    fun release(p: Pointer, r: Ray?, now: Long) {
        if (p.mode == M_TWOHAND) {
            endTwoHand()
        } else {
            val h = p.cap
            if (h != null) {
                when (p.mode) {
                    M_CONTENT, M_PANEL -> {
                        if (p.pendingDown) {
                            // نقرة سريعة بمكانها
                            send(h, MotionEvent.ACTION_DOWN, p.downU, p.downV)
                            send(h, MotionEvent.ACTION_UP, p.downU, p.downV)
                        } else {
                            var u = p.downU; var v = p.downV
                            if (r != null) h.placed.project(r)?.let { u = it.u; v = it.v }
                            send(h, MotionEvent.ACTION_UP, u, v)
                        }
                    }
                    M_MOVE -> { save(); listener?.onMoved(); logWin("تحريك", h.win) }
                    M_HOME_MOVE -> { save(); listener?.onMoved() }
                    M_RESIZE -> { save(); listener?.onResized(); logWin("تكبير بالزاوية", h.win) }
                }
            }
        }
        p.pressed = false
        p.cap = null
        p.mode = M_NONE
        p.pendingDown = false
        p.holdProgress = 0f
    }

    private fun cancel(p: Pointer) {
        val h = p.cap
        if (h != null && (p.mode == M_CONTENT || p.mode == M_PANEL) && !p.pendingDown) {
            send(h, MotionEvent.ACTION_CANCEL, p.downU, p.downV)
        }
        p.pressed = false; p.cap = null; p.mode = M_NONE; p.pendingDown = false; p.holdProgress = 0f
    }

    private fun logWin(what: String, w: AppWindow?) {
        if (w == null) return
        android.util.Log.i("FadaaShell", "$what: yaw=%.1f pitch=%.1f scale=%.2f".format(w.yaw, w.pitch, w.scale))
    }

    // ---------- بيدين ----------

    private fun midRay(a: Ray, b: Ray) = Ray(0f, 0f, 0f, a.dx + b.dx, a.dy + b.dy, a.dz + b.dz)

    private fun startTwoHand(a: Pointer, b: Pointer, w: AppWindow) {
        val ca = a.cap
        if (ca != null && (a.mode == M_CONTENT || a.mode == M_PANEL) && !a.pendingDown) {
            send(ca, MotionEvent.ACTION_CANCEL, a.downU, a.downV)
        }
        a.pendingDown = false; a.holdProgress = 0f
        a.mode = M_TWOHAND; b.mode = M_TWOHAND
        b.cap = a.cap
        thWin = w; thA = a; thB = b
        val ra = a.ray ?: return
        val rb = b.ray ?: return
        thAngle0 = ra.angleTo(rb).coerceAtLeast(2f)
        thS0 = w.scale
        val m = midRay(ra, rb)
        thOffYaw = Geo.wrapDeg(w.yaw - m.yawDeg)
        thOffPitch = w.pitch - m.pitchDeg
        setFocus(w)
    }

    private fun updateTwoHand() {
        val w = thWin ?: return
        val ra = thA?.ray ?: return
        val rb = thB?.ray ?: return
        val ang = ra.angleTo(rb)
        w.scale = (thS0 * ang / thAngle0).coerceIn(0.35f, 3f)
        val m = midRay(ra, rb)
        w.yaw = m.yawDeg + thOffYaw
        w.pitch = (m.pitchDeg + thOffPitch).coerceIn(-65f, 65f)
    }

    private fun endTwoHand() {
        if (thWin != null) { save(); listener?.onResized(); logWin("تكبير بيدين", thWin) }
        // اليد اللي بعدها قارصة ما تسوي شي لين تفتح
        for (q in listOfNotNull(thA, thB)) { if (q.mode == M_TWOHAND) { q.mode = M_NONE; q.cap = null } }
        thWin = null; thA = null; thB = null
    }

    private fun panelTouch(panel: ViewPanel, action: Int, u: Float, v: Float) {
        val x = u.coerceIn(0f, 1f) * panel.pxW
        val y = (1f - v.coerceIn(0f, 1f)) * panel.pxH
        ui.post { panel.dispatchTouch(action, x, y) }
    }

    // ---------- اللمس على الشاشة ----------

    /** من النشاط: أحداث اللمس منسوخة أرقام (الحدث نفسه ينعاد تدويره). */
    fun onTouch(action: Int, count: Int, x0: Float, y0: Float, x1: Float, y1: Float) {
        val now = SystemClock.uptimeMillis()
        if (stereo) {
            // بالنظارة: أي لمسة = زر، والضغط على اللي تباوع عليه
            when (action) {
                MotionEvent.ACTION_DOWN -> if (settings.gazeControl) press(gazeP, gazeRay(), now)
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (gazeP.pressed) release(gazeP, gazeRay(), now)
            }
            return
        }
        val r = screenRay(x0, y0)
        when (action) {
            MotionEvent.ACTION_DOWN -> {
                touchP.active = true
                press(touchP, r, now)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (count >= 2) {
                    // إصبعين على نافذة = تكبير وتصغير
                    val mid = screenRay((x0 + x1) / 2f, (y0 + y1) / 2f)
                    val w = touchP.cap?.win ?: raycast(mid)?.win
                    if (w != null) {
                        cancel(touchP)
                        pinchWin = w
                        pinchD0 = hypot(x1 - x0, y1 - y0).coerceAtLeast(10f)
                        pinchS0 = w.scale
                        setFocus(w)
                    }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val pw = pinchWin
                if (pw != null && count >= 2) {
                    val d = hypot(x1 - x0, y1 - y0)
                    pw.scale = (pinchS0 * d / pinchD0).coerceIn(0.35f, 3f)
                } else if (touchP.pressed) {
                    drag(touchP, r, now)
                }
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (pinchWin != null && count <= 2) { pinchWin = null; save() }
            }
            MotionEvent.ACTION_UP -> {
                if (pinchWin != null) { pinchWin = null; save() }
                else if (touchP.pressed) release(touchP, r, now)
                touchP.active = false
            }
            MotionEvent.ACTION_CANCEL -> {
                pinchWin = null
                cancel(touchP)
                touchP.active = false
            }
        }
        touchP.ray = r
    }

    fun screenRay(x: Float, y: Float): Ray {
        val nx = x / screenW * 2f - 1f
        val ny = 1f - y / screenH * 2f
        return Ray.fromEye(invHead, nx * monoTanW, ny * monoTanH, -1f)
    }

    // ---------- الأزرار (ريموت، زر الصوت، زر النظارة) ----------

    fun button(down: Boolean) {
        val now = SystemClock.uptimeMillis()
        if (down) { if (!gazeP.pressed) press(gazeP, gazeRay(), now) }
        else if (gazeP.pressed) release(gazeP, gazeRay(), now)
    }

    // ---------- اليد والنظر كل إطار ----------

    fun updatePointers(hands: HandFrame?, camTanH: Float, camTanV: Float, passScale: Float, now: Long) {
        this.camTanH = camTanH; this.camTanV = camTanV; this.camScale = if (stereo) passScale else 1f
        // النظر
        val g = gazeRay()
        gazeP.ray = g
        gazeP.active = stereo && settings.gazeControl
        if (gazeP.pressed) drag(gazeP, g, now)
        // إصبع ثابت على الشاشة ما يرسل أحداث — نفحص "المسك المطوّل" كل إطار
        if (touchP.pressed && touchP.pendingDown) touchP.ray?.let { drag(touchP, it, now) }
        gazeP.hover = if (gazeP.active) raycast(g) else null
        updateDwell(now)

        // اليدين: كل إطار من التتبع بالترتيب وبوقته هو
        while (true) {
            val f = handQueue.poll() ?: break
            if (settings.handTracking) processHandFrame(f)
        }
        for (p in handP) {
            if (p.active && now - p.lastSeen > 250) {
                if (p.pressed) release(p, p.ray, now)
                p.rec.lost(sinkFor(p))
                p.active = false; p.hover = null; p.lm = null
                p.fu.reset(); p.fv.reset()
            }
        }
        for (p in handP) p.rec.tick(now, sinkFor(p))
        // المؤشر يتبع الراس حتى بين إطارات التتبع
        for (p in handP) if (p.active) { p.ray = camRay(p.u, p.v); if (p.holdHit == null) p.hover = raycast(p.ray!!) }

        // المرور فوق النوافذ: نحدّث شكل المقابض
        for (w in windows) { w.hovered = false; w.grabHover = false; w.cornerHover = 0 }
        homeGrabHover = false
        for (p in listOf(gazeP, handP[0], handP[1], touchP)) {
            val h = (if (p.pressed) p.cap else p.hover) ?: continue
            if (!p.active && !p.pressed) continue
            h.win?.hovered = true
            when (h.type) {
                T_GRAB -> h.win!!.grabHover = true
                T_CORNER_L -> h.win!!.cornerHover = -1
                T_CORNER_R -> h.win!!.cornerHover = 1
                T_HOME_GRAB -> homeGrabHover = true
            }
        }
        if (thWin != null) updateTwoHand()
        updateTip()
    }

    /** الكتابة الصغيرة فوق المقبض: تشرح شنو يسوي قبل ما تضغط. */
    private fun updateTip() {
        var text = ""
        var at: Hit? = null
        var atRay: Ray? = null
        val nowT = SystemClock.uptimeMillis()
        for (p in handP) {
            if (!p.active || p.lm == null) continue
            val rec = p.rec
            val t = when {
                nowT < p.flashUntil -> p.flash
                rec.holding && rec.pose == HandPose.TI -> "ارفع يدك = أكبر، نزّلها = أصغر"
                rec.holding && rec.pose == HandPose.TM -> "تتحرك ويّا يدك — افتح أصابعك حتى تتركها"
                rec.holding && rec.pose == HandPose.TRI -> "حرّك يدك فوق وجوّه = تمرير"
                rec.pendingTap == HandPose.TI -> "مرة… (مرة ثانية = ضغطة)"
                rec.pendingTap == HandPose.TM -> "مرة… (مرة ثانية = ترجيع نافذة)"
                rec.pendingTap == HandPose.FIST -> "قبضة… (مرة ثانية = رتّب أمامي)"
                rec.pendingTap == HandPose.TRI -> "مرة… (مرة ثانية = كيبورد)"
                else -> ""
            }
            if (t.isNotEmpty()) {
                text = t
                val r = p.ray
                at = p.hover ?: r?.let { Hit(T_PANEL, 1.2f, 0f, 0f, null, null, home, 0f, 0f) }
                atRay = r
                break
            }
        }
        if (text.isEmpty()) for (p in listOf(gazeP, touchP)) {
            if (!p.active && !p.pressed) continue
            val h = (if (p.pressed) p.cap else p.hover) ?: continue
            val t = when {
                p.mode == M_TWOHAND -> "بعّد يدينك = تكبير، قرّبهن = تصغير"
                p.mode == M_MOVE || p.mode == M_HOME_MOVE -> "تتحرك ويّا يدك — افتح أصابعك حتى تتركها"
                p.mode == M_RESIZE -> "اسحب لبرّه = أكبر، لجوّه = أصغر"
                p.holdProgress > 0.05f -> "اثبت… حتى تمسك النافذة"
                h.type == T_GRAB || h.type == T_HOME_GRAB -> "اقرص واسحب للتحريك"
                h.type == T_CORNER_L || h.type == T_CORNER_R -> "اقرص واسحب للتكبير والتصغير"
                else -> ""
            }
            if (t.isNotEmpty()) { text = t; at = h; atRay = p.ray; break }
        }
        if (text != lastTip) {
            lastTip = text
            val tt = text
            ui.post { host.setTip(tt) }
        }
        val h = at; val r = atRay
        if (text.isEmpty() || h == null || r == null) { tip.visible = false; return }
        tip.visible = true
        tip.cx = r.ox; tip.cy = r.oy; tip.cz = r.oz
        tip.yaw = r.yawDeg
        tip.pitch = r.pitchDeg + 3.2f
        tip.dist = (h.t - 0.03f).coerceAtLeast(0.4f)
    }

    // ---------- للاختبار الآلي ----------

    /** نقطة بالعالم → إحداثيات صورة الكاميرا، حتى نحرّك يد وهمية عليها. */
    fun worldToCam(x: Float, y: Float, z: Float): FloatArray? {
        val head = FloatArray(16)
        android.opengl.Matrix.invertM(head, 0, invHead, 0)
        val e = FloatArray(4)
        android.opengl.Matrix.multiplyMV(e, 0, head, 0, floatArrayOf(x, y, z, 1f), 0)
        if (e[2] > -0.01f) return null
        val u = (e[0] / -e[2] / (camTanH * camScale) + 1f) / 2f
        val v = (1f - e[1] / -e[2] / (camTanV * camScale)) / 2f
        return floatArrayOf(u, v)
    }

    private fun worldOf(p: Placed, lx: Float = 0f, ly: Float = 0f): FloatArray? {
        val o = FloatArray(4)
        p.worldPoint(lx, ly, 0f, o)
        return worldToCam(o[0], o[1], o[2])
    }

    /**
     * حركات بيد وهمية كاملة (21 مفصل) حسب الجدول:
     * click, close, reopen, resize, move, scroll, fist
     */
    fun gestureScript(kind: String): List<List<HandSample>> {
        val w = focused ?: windows.lastOrNull()
        val target = (if (w != null) worldOf(w.content) else worldOf(home)) ?: floatArrayOf(0.5f, 0.5f)
        val u = target[0]; val v = target[1]
        val out = ArrayList<List<HandSample>>()
        fun f(pose: HandPose, n: Int, du: Float = 0f, dv: Float = 0f, fromU: Float = u, fromV: Float = v) {
            for (i in 0 until n) {
                val k = if (n > 1) i / (n - 1f) else 0f
                val cu = fromU + du * k; val cv = fromV + dv * k
                out.add(listOf(HandSample(cu, cv, 1f, HandSynth.make(cu, cv, pose))))
            }
        }
        when (kind) {
            "click" -> { f(HandPose.OPEN, 12); f(HandPose.TI, 4); f(HandPose.OPEN, 4); f(HandPose.TI, 4); f(HandPose.OPEN, 20) }
            "close" -> { f(HandPose.OPEN, 12); f(HandPose.TI, 4); f(HandPose.OPEN, 30) }
            "reopen" -> { f(HandPose.OPEN, 12); f(HandPose.TM, 4); f(HandPose.OPEN, 4); f(HandPose.TM, 4); f(HandPose.OPEN, 20) }
            "resize" -> { f(HandPose.OPEN, 12); f(HandPose.TI, 15); f(HandPose.TI, 40, 0f, -0.18f); f(HandPose.OPEN, 12, fromV = v - 0.18f) }
            "move" -> { f(HandPose.OPEN, 12); f(HandPose.TM, 15); f(HandPose.TM, 40, -0.18f, 0f); f(HandPose.OPEN, 12, fromU = u - 0.18f) }
            "scroll" -> { f(HandPose.OPEN, 12); f(HandPose.TRI, 15); f(HandPose.TRI, 35, 0f, -0.12f); f(HandPose.OPEN, 12, fromV = v - 0.12f) }
            "fist" -> { f(HandPose.OPEN, 12); f(HandPose.FIST, 5); f(HandPose.OPEN, 30) }
        }
        return out
    }

    /** يبني حركة يد وهمية: سحب الخط، سحب الزاوية، مسك مطوّل، أو يدين. */
    fun testScript(kind: String): List<List<HandSample>> {
        val w = focused ?: windows.lastOrNull() ?: return emptyList()
        val out = ArrayList<List<HandSample>>()
        fun seg(n: Int, u0: Float, v0: Float, u1: Float, v1: Float, pinch: Float) {
            for (i in 0 until n) {
                val k = if (n > 1) i / (n - 1f) else 0f
                out.add(listOf(HandSample(u0 + (u1 - u0) * k, v0 + (v1 - v0) * k, pinch)))
            }
        }
        when (kind) {
            "drag", "resize", "hold" -> {
                val target = when (kind) {
                    "drag" -> worldOf(w.grab)
                    "resize" -> worldOf(w.cornerR, w.cornerR.width * 0.2f, -w.cornerR.height * 0.2f)
                    else -> worldOf(w.content)
                } ?: return emptyList()
                val (u, v) = target[0] to target[1]
                val du = if (kind == "resize") 0.10f else -0.16f
                val dv = if (kind == "resize") 0.08f else 0.04f
                seg(15, u, v, u, v, 1.0f)
                if (kind == "hold") seg(28, u, v, u, v, 0.08f)
                seg(45, u, v, u + du, v + dv, 0.08f)
                seg(12, u + du, v + dv, u + du, v + dv, 1.0f)
            }
            "twohand" -> {
                val c = worldOf(w.content) ?: return emptyList()
                val a0 = c[0] - 0.05f; val b0 = c[0] + 0.05f; val y = c[1]
                for (i in 0 until 10) out.add(listOf(HandSample(a0, y, 1f), HandSample(b0, y, 1f)))
                for (i in 0 until 8) out.add(listOf(HandSample(a0, y, 0.08f), HandSample(b0, y, 1f)))
                for (i in 0 until 45) {
                    val k = i / 44f
                    out.add(listOf(HandSample(a0 - 0.10f * k, y, 0.08f), HandSample(b0 + 0.10f * k, y, 0.08f)))
                }
                for (i in 0 until 12) out.add(listOf(HandSample(a0 - 0.1f, y, 1f), HandSample(b0 + 0.1f, y, 1f)))
            }
        }
        return out
    }

    private val handQueue = ConcurrentLinkedQueue<HandFrame>()

    /** من خيط التتبع. */
    fun pushHands(f: HandFrame) {
        handQueue.add(f)
        while (handQueue.size > 40) handQueue.poll()
    }

    private fun mapSample(s: HandSample, m: FloatArray): HandSample {
        fun mx(x: Float, y: Float) = m[0] * x + m[1] * y + m[2]
        fun my(x: Float, y: Float) = m[3] * x + m[4] * y + m[5]
        val lm = s.lm?.let { src ->
            FloatArray(src.size).also { o ->
                for (k in 0 until src.size / 2) {
                    val x = src[k * 2]; val y = src[k * 2 + 1]
                    o[k * 2] = mx(x, y); o[k * 2 + 1] = my(x, y)
                }
            }
        }
        return HandSample(mx(s.u, s.v), my(s.u, s.v), s.pinch, lm)
    }

    private fun processHandFrame(f: HandFrame) {
        val now = f.timeMs
        val m = handMap
        val samples = if (m != null && !f.synthetic) f.hands.map { mapSample(it, m) } else f.hands
        val used = BooleanArray(samples.size)
        for (p in handP) {
            if (!p.active) continue
            var bi = -1; var bd = 0.25f
            for ((i, s) in samples.withIndex()) {
                if (used[i]) continue
                val su = s.lm?.get(16) ?: s.u
                val sv = s.lm?.get(17) ?: s.v
                val d = hypot(su - p.u, sv - p.v)
                if (d < bd) { bd = d; bi = i }
            }
            if (bi >= 0) { used[bi] = true; feedHand(p, samples[bi], camTanH, camTanV, camScale, now) }
        }
        for ((i, s) in samples.withIndex()) {
            if (used[i]) continue
            val p = handP.firstOrNull { !it.active } ?: break
            p.active = true
            p.onFrames = 0
            p.rec.reset()
            p.fu.reset(); p.fv.reset()
            listener?.onHandSeen()
            feedHand(p, s, camTanH, camTanV, camScale, now)
        }
    }

    private fun feedHand(p: Pointer, s: HandSample, tanH: Float, tanV: Float, scale: Float, now: Long) {
        p.lastSeen = now
        val lm = s.lm
        if (lm == null) {
            // يد بدون مفاصل (اختبار قديم): نقطة بس
            p.u = s.u; p.v = s.v; p.pinch = 1f; p.lm = null
        } else {
            p.lm = lm
            p.rec.update(lm, handAspect, now, sinkFor(p))
            p.u = p.rec.cursorU
            p.v = p.rec.cursorV
            p.pinch = p.rec.closeness
        }
        val r = camRay(p.u, p.v)
        p.ray = r
        p.hover = p.holdHit ?: raycast(r)
    }

    fun camRay(u: Float, v: Float): Ray {
        val sc = camScale
        return Ray.fromEye(invHead, (2f * u - 1f) * camTanH * sc, -(2f * v - 1f) * camTanV * sc, -1f)
    }

    // ---------- أفعال الحركات ----------

    private val sinks = HashMap<Pointer, GestureSink>()
    private fun sinkFor(p: Pointer): GestureSink = sinks.getOrPut(p) { HandActions(p) }

    private fun flash(p: Pointer, text: String) {
        p.flash = text
        p.flashUntil = SystemClock.uptimeMillis() + 1300
        android.util.Log.i("FadaaGesture", text)
    }

    /** ضغطة حقيقية (نزول + صعود) بمكان المؤشر. */
    private fun clickAt(h: Hit) {
        when (h.type) {
            T_CONTENT -> { h.win!!.web.touch(MotionEvent.ACTION_DOWN, h.u, h.v); h.win.web.touch(MotionEvent.ACTION_UP, h.u, h.v) }
            T_PANEL -> { panelTouch(h.panel!!, MotionEvent.ACTION_DOWN, h.u, h.v); panelTouch(h.panel, MotionEvent.ACTION_UP, h.u, h.v) }
        }
    }

    private inner class HandActions(val p: Pointer) : GestureSink {
        private fun target(u: Float, v: Float): Hit? = raycast(camRay(u, v))
        private fun targetWin(h: Hit?): AppWindow? = h?.win ?: focused

        override fun onFirstTap(pose: HandPose, u: Float, v: Float): Boolean {
            // الكيبورد: نقرة وحدة تكفي للحرف، حتى الكتابة ما تصير بطيئة
            if (pose == HandPose.TI) {
                val h = target(u, v)
                if (h != null && h.panel === kbPanel) { clickAt(h); flash(p, "حرف ✓"); return true }
            }
            return false
        }

        override fun onTap(pose: HandPose, count: Int, u: Float, v: Float) {
            val h = target(u, v)
            when (pose) {
                HandPose.TI -> if (count >= 2) {
                    if (h != null) { clickAt(h); h.win?.let { setFocus(it) }; flash(p, "ضغطة ✓"); listener?.onPinch() }
                } else {
                    when {
                        h?.win != null -> { closeWindow(h.win); flash(p, "انغلقت — إبهام ووسطى مرتين ترجّعها") }
                        h?.panel === homePanel -> { home.visible = false; flash(p, "سكّرت القائمة") }
                        h?.panel === kbPanel -> hideKeyboard()
                        else -> flash(p, "مرة = إغلاق، مرتين = ضغطة")
                    }
                }
                HandPose.TM -> if (count >= 2) {
                    flash(p, if (reopenLast()) "رجّعت آخر نافذة ✓" else "ماكو نافذة مغلقة")
                } else {
                    targetWin(h)?.let { it.web.goBack(); flash(p, "رجوع ✓") }
                }
                HandPose.TRI -> {
                    val w = targetWin(h) ?: return
                    if (count >= 2) { chrome(w, C_KEYBOARD); flash(p, "الكيبورد") }
                    else { w.web.reload(); flash(p, "تحديث ✓") }
                }
                HandPose.FIST -> if (count >= 2) {
                    arrangeInFront(); flash(p, "رتّبتها أمامك ✓")
                } else {
                    toggleHome(); flash(p, if (home.visible) "القائمة" else "سكّرت القائمة"); listener?.onFist()
                }
                HandPose.OPEN -> Unit
            }
        }

        override fun onHoldStart(pose: HandPose, u: Float, v: Float) {
            val r = camRay(u, v)
            val h = raycast(r)
            p.holdHit = h
            p.holdWin = null; p.holdHome = false
            when (pose) {
                HandPose.TI -> {
                    val w = targetWin(h) ?: return
                    p.holdWin = w; p.holdS0 = w.scale; setFocus(w)
                    p.mode = M_RESIZE
                }
                HandPose.TM -> {
                    if (h?.panel === homePanel || h?.type == T_HOME_GRAB) {
                        p.holdHome = true
                        p.offYaw = Geo.wrapDeg(home.yaw - r.yawDeg); p.offPitch = home.pitch - r.pitchDeg
                    } else {
                        val w = targetWin(h) ?: return
                        p.holdWin = w; setFocus(w)
                        reanchor(w)
                        p.offYaw = Geo.wrapDeg(w.yaw - r.yawDeg); p.offPitch = w.pitch - r.pitchDeg
                    }
                    p.mode = M_MOVE
                }
                HandPose.TRI -> {
                    // تمرير: نضغط بمكان المؤشر ونسحب — مثل إصبعك على الشاشة
                    if (h != null && (h.type == T_CONTENT || h.type == T_PANEL)) {
                        p.cap = h; p.downU = h.u; p.downV = h.v
                        send(h, MotionEvent.ACTION_DOWN, h.u, h.v)
                        p.mode = M_CONTENT
                    }
                }
                HandPose.FIST -> { ui.post { host.recenterView() }; flash(p, "توسيط المنظر ✓") }
                HandPose.OPEN -> Unit
            }
        }

        override fun onHoldMove(pose: HandPose, du: Float, dv: Float) {
            when (pose) {
                HandPose.TI -> {
                    // ارفع يدك = أكبر، نزّلها = أصغر (ثلث الصورة = ضعف الحجم)
                    val w = p.holdWin ?: return
                    w.scale = (p.holdS0 * kotlin.math.exp(-dv * 2.3f)).coerceIn(0.35f, 3f)
                }
                HandPose.TM -> {
                    val r = p.ray ?: return
                    if (p.holdHome) {
                        home.yaw = r.yawDeg + p.offYaw; home.pitch = (r.pitchDeg + p.offPitch).coerceIn(-65f, 65f)
                    } else {
                        val w = p.holdWin ?: return
                        w.yaw = r.yawDeg + p.offYaw; w.pitch = (r.pitchDeg + p.offPitch).coerceIn(-65f, 65f)
                    }
                }
                HandPose.TRI -> {
                    val h = p.cap ?: return
                    // نضخّم الحركة حتى التمرير ما يحتاج تحريك يد كبير
                    val pr = h.placed.project(camRay(p.u + du * 1.5f, p.v + dv * 2.5f)) ?: return
                    send(h, MotionEvent.ACTION_MOVE, pr.u, pr.v)
                }
                else -> Unit
            }
        }

        override fun onHoldEnd(pose: HandPose) {
            when (pose) {
                HandPose.TI -> if (p.holdWin != null) { save(); listener?.onResized(); logWin("تكبير بالسبابة", p.holdWin) }
                HandPose.TM -> { save(); listener?.onMoved(); logWin("تحريك بالوسطى", p.holdWin) }
                HandPose.TRI -> {
                    val h = p.cap
                    if (h != null) {
                        val pr = h.placed.project(p.ray ?: camRay(p.u, p.v))
                        send(h, MotionEvent.ACTION_UP, pr?.u ?: p.downU, pr?.v ?: p.downV)
                        listener?.onScrolled()
                        android.util.Log.i("FadaaGesture", "تمرير ✓")
                    }
                }
                else -> Unit
            }
            p.holdHit = null; p.holdWin = null; p.holdHome = false
            p.cap = null; p.mode = M_NONE
        }
    }

    private fun updateDwell(now: Long) {
        val p = gazeP
        p.dwellProgress = 0f
        if (!settings.dwellClick || !p.active || p.pressed) { p.dwellStart = 0L; return }
        val h = p.hover
        val r = p.ray ?: return
        val clickable = h != null && (h.type == T_PANEL || h.type == T_CONTENT)
        val anchor = p.dwellRay
        if (!clickable || anchor == null || r.angleTo(anchor) > 1.4f) {
            if (anchor == null || r.angleTo(anchor) > 3f) p.dwellArmed = true
            p.dwellRay = r
            p.dwellStart = now
            return
        }
        if (!p.dwellArmed) return
        p.dwellProgress = ((now - p.dwellStart) / DWELL_MS.toFloat()).coerceIn(0f, 1f)
        if (p.dwellProgress >= 1f) {
            press(p, anchor, now)
            release(p, anchor, now)
            p.dwellArmed = false
            p.dwellProgress = 0f
        }
    }

    companion object {
        const val K_TOUCH = 0
        const val K_GAZE = 1
        const val K_HAND = 2

        const val T_CONTENT = 1
        const val T_PANEL = 2
        const val T_GRAB = 3
        const val T_CORNER_L = 4
        const val T_CORNER_R = 5
        const val T_HOME_GRAB = 6

        const val M_NONE = 0
        const val M_CONTENT = 1
        const val M_PANEL = 2
        const val M_MOVE = 3
        const val M_RESIZE = 4
        const val M_HOME_MOVE = 5
        const val M_TWOHAND = 6
        const val HOLD_MS = 600L

        const val C_BACK = 1
        const val C_FORWARD = 2
        const val C_RELOAD = 3
        const val C_SMALLER = 4
        const val C_BIGGER = 5
        const val C_KEYBOARD = 6
        const val C_ROTATE = 7
        const val C_CLOSE = 8

        const val PINCH_ON = 0.26f
        const val PINCH_OFF = 0.42f
        const val DWELL_MS = 1200L
    }
}
