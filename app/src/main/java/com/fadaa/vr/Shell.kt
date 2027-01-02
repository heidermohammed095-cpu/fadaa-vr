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
        }
        content.width = w; content.height = h; content.curve = curve; content.offY = 0f

        val cs = scale.coerceIn(0.8f, 1.4f)
        bar.width = 0.30f * cs
        bar.height = bar.width * ChromeUi.H_DP / ChromeUi.W_DP
        bar.curve = 0f
        bar.offY = -h / 2f - 0.024f * cs - bar.height / 2f

        grab.width = 0.11f * cs
        grab.height = 0.013f * cs
        grab.curve = 0f
        grab.offY = bar.offY - bar.height / 2f - 0.022f * cs - grab.height / 2f

        // زوايا النافذة تنحني ويّاها، فنحسب مكان الحافة على الأسطوانة.
        val r = dist.coerceAtLeast(0.3f)
        val phi = (w / 2f) / r
        val edgeX = w / 2f + (r * sin(phi) - w / 2f) * curve
        val edgeZ = r * (1f - cos(phi)) * curve
        val c = 0.09f * cs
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

    // اليد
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
    /** اللي يحتاجه المنطق من النشاط — على خيط الواجهة. */
    interface Host {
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
        w.web.createGl { host.requestRender() }
        w.glReady = true
        windows.add(w)
        setFocus(w)
        if (yaw == null) home.visible = false
        ui.post { host.attachWeb(w) }
        w.web.onEditFocus = { on -> post { onEditFocus(w, on) } }
        save()
    }

    fun closeWindow(w: AppWindow) {
        if (w.closed) return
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
        home.yaw = gazeYaw()
        home.pitch = if (stereo) -6f else 0f
        home.dist = if (stereo) 1.25f else 1.05f
        home.visible = true
    }

    private var lastStereo: Boolean? = null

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
        homeGrab.width = 0.12f; homeGrab.height = 0.014f
        homeGrab.offY = -home.height / 2f - 0.03f
        homeGrab.update(invHead)

        val kt = kbTarget
        if (keyboard.visible && kt != null) {
            val h = kt.baseH * kt.scale
            val bottom = kt.pitch - Math.toDegrees(atan((h / 2f / kt.dist).toDouble())).toFloat()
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
        if (homeBtn.visible) consider(T_PANEL, homeBtn, null, homeBtnPanel, 0.5f)
        if (keyboard.visible) consider(T_PANEL, keyboard, null, kbPanel, 0.2f)
        if (home.visible) {
            consider(T_PANEL, home, null, homePanel, 0.1f)
            consider(T_HOME_GRAB, homeGrab, null, null, 0.12f)
        }
        for (w in windows) {
            if (!w.glReady) continue
            consider(T_CONTENT, w.content, w, null, 0f)
            consider(T_PANEL, w.bar, w, w.chrome, 0.02f)
            consider(T_GRAB, w.grab, w, null, 0.03f)
            if (w.hovered || w === focused) {
                consider(T_CORNER_L, w.cornerL, w, null, 0.04f)
                consider(T_CORNER_R, w.cornerR, w, null, 0.04f)
            }
        }
        return best
    }

    // ---------- الضغط والسحب ----------

    fun press(p: Pointer, r: Ray, now: Long) {
        p.pressed = true
        p.ray = r
        p.downRay = r
        p.downTime = now
        val h = raycast(r)
        p.cap = h
        p.mode = M_NONE
        if (h == null) return
        h.win?.let { setFocus(it) }
        when (h.type) {
            T_CONTENT -> {
                p.mode = M_CONTENT
                p.frozen = p.kind != K_TOUCH
                p.downU = h.u; p.downV = h.v
                h.win!!.web.touch(MotionEvent.ACTION_DOWN, h.u, h.v)
            }
            T_PANEL -> {
                p.mode = M_PANEL
                p.frozen = p.kind != K_TOUCH
                p.downU = h.u; p.downV = h.v
                panelTouch(h.panel!!, MotionEvent.ACTION_DOWN, h.u, h.v)
            }
            T_GRAB -> {
                p.mode = M_MOVE
                p.offYaw = Geo.wrapDeg(h.win!!.yaw - r.yawDeg)
                p.offPitch = h.win.pitch - r.pitchDeg
            }
            T_HOME_GRAB -> {
                p.mode = M_HOME_MOVE
                p.offYaw = Geo.wrapDeg(home.yaw - r.yawDeg)
                p.offPitch = home.pitch - r.pitchDeg
            }
            T_CORNER_L, T_CORNER_R -> {
                val w = h.win!!
                val pr = w.content.project(r)
                p.mode = M_RESIZE
                p.r0 = if (pr != null) hypot(pr.lx, pr.ly).coerceAtLeast(0.05f) else 0.3f
                p.s0 = w.scale
            }
        }
    }

    fun drag(p: Pointer, r: Ray, now: Long) {
        p.ray = r
        val h = p.cap ?: return
        when (p.mode) {
            M_CONTENT, M_PANEL -> {
                if (p.frozen) {
                    // التثبيت: أول لحظات القرصة ما نحرّك، حتى الرجفة ما تتحول لسحب
                    val moved = p.downRay?.let { r.angleTo(it) } ?: 0f
                    if (moved < 1.6f && now - p.downTime < 450) return
                    p.frozen = false
                }
                val pr = h.placed.project(r) ?: return
                if (p.mode == M_CONTENT) h.win!!.web.touch(MotionEvent.ACTION_MOVE, pr.u, pr.v)
                else panelTouch(h.panel!!, MotionEvent.ACTION_MOVE, pr.u, pr.v)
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
        val h = p.cap
        if (h != null) {
            when (p.mode) {
                M_CONTENT, M_PANEL -> {
                    var u = p.downU; var v = p.downV
                    if (!p.frozen && r != null) h.placed.project(r)?.let { u = it.u; v = it.v }
                    if (p.mode == M_CONTENT) h.win!!.web.touch(MotionEvent.ACTION_UP, u, v)
                    else panelTouch(h.panel!!, MotionEvent.ACTION_UP, u, v)
                }
                M_MOVE, M_RESIZE, M_HOME_MOVE -> save()
            }
        }
        p.pressed = false
        p.cap = null
        p.mode = M_NONE
        p.frozen = false
    }

    private fun cancel(p: Pointer) {
        val h = p.cap
        if (h != null && p.mode == M_CONTENT) h.win!!.web.touch(MotionEvent.ACTION_CANCEL, p.downU, p.downV)
        if (h != null && p.mode == M_PANEL) panelTouch(h.panel!!, MotionEvent.ACTION_CANCEL, p.downU, p.downV)
        p.pressed = false; p.cap = null; p.mode = M_NONE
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
        // النظر
        val g = gazeRay()
        gazeP.ray = g
        gazeP.active = stereo && settings.gazeControl
        if (gazeP.pressed) drag(gazeP, g, now)
        gazeP.hover = if (gazeP.active) raycast(g) else null
        updateDwell(now)

        // اليدين
        val fresh = hands != null && now - hands.timeMs < 300 && settings.handTracking
        val samples = if (fresh) hands!!.hands else emptyList()
        val used = BooleanArray(samples.size)
        for (p in handP) {
            if (!p.active) continue
            var bi = -1; var bd = 0.25f
            for ((i, s) in samples.withIndex()) {
                if (used[i]) continue
                val d = hypot(s.u - p.u, s.v - p.v)
                if (d < bd) { bd = d; bi = i }
            }
            if (bi >= 0) { used[bi] = true; feedHand(p, samples[bi], camTanH, camTanV, passScale, now) }
            else if (now - p.lastSeen > 220) {
                if (p.pressed) release(p, p.ray, now)
                p.active = false; p.hover = null
                p.fu.reset(); p.fv.reset()
            }
        }
        for ((i, s) in samples.withIndex()) {
            if (used[i]) continue
            val p = handP.firstOrNull { !it.active } ?: break
            p.active = true
            p.fu.reset(); p.fv.reset()
            feedHand(p, s, camTanH, camTanV, passScale, now)
        }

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
    }

    private fun feedHand(p: Pointer, s: HandSample, tanH: Float, tanV: Float, scale: Float, now: Long) {
        p.lastSeen = now
        p.u = p.fu.filter(s.u, now)
        p.v = p.fv.filter(s.v, now)
        val sc = if (stereo) scale else 1f
        val r = Ray.fromEye(invHead, (2f * p.u - 1f) * tanH * sc, -(2f * p.v - 1f) * tanV * sc, -1f)
        p.ray = r
        if (!p.pressed && s.pinch < PINCH_ON) press(p, r, now)
        else if (p.pressed && s.pinch > PINCH_OFF) release(p, r, now)
        else if (p.pressed) drag(p, r, now)
        p.hover = if (p.pressed) p.cap else raycast(r)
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

        const val C_BACK = 1
        const val C_FORWARD = 2
        const val C_RELOAD = 3
        const val C_SMALLER = 4
        const val C_BIGGER = 5
        const val C_KEYBOARD = 6
        const val C_ROTATE = 7
        const val C_CLOSE = 8

        const val PINCH_ON = 0.24f
        const val PINCH_OFF = 0.38f
        const val DWELL_MS = 1200L
    }
}
