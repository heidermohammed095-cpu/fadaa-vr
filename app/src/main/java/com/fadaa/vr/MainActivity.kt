package com.fadaa.vr

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.opengl.GLSurfaceView
import android.os.BatteryManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Choreographer
import android.view.Gravity
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import java.util.concurrent.CopyOnWriteArrayList

class MainActivity : Activity(), HomeActions, KeyboardActions, Shell.Host, TutorialActions, Shell.Listener {

    private lateinit var settings: Settings
    private lateinit var lens: LensProfile
    private lateinit var head: HeadTracker
    private lateinit var camera: CameraSource
    private lateinit var hands: HandTracker
    private lateinit var audio: AmbientAudio
    private lateinit var thermal: ThermalGovernor
    private lateinit var shell: Shell
    private lateinit var renderer: Renderer
    private lateinit var glView: GLSurfaceView
    private lateinit var offscreen: OffscreenHost
    private lateinit var uiCtx: android.content.Context
    private lateinit var home: HomeUi
    private lateinit var modeHint: TextView
    private lateinit var tipUi: TipUi
    private lateinit var ar: ArSource
    private var arSupported = false
    private var arFailures = 0
    private var lastArStatus = ""
    private lateinit var tutorialUi: TutorialUi

    private val uiPanels = CopyOnWriteArrayList<ViewPanel>()
    private val main = Handler(Looper.getMainLooper())
    private var resumed = false
    private var lastDistance = 0f
    private var volUpLong = false
    private var pendingCmd: String? = null
    private var glReady = false

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        goImmersive()

        settings = Settings(this)
        lens = LensProfile.load(this)
        lastDistance = settings.distance
        @Suppress("DEPRECATION")
        val rotation = windowManager.defaultDisplay.rotation
        head = HeadTracker(this, rotation)
        camera = CameraSource(this).apply { useWide = settings.wideCamera && settings.stereo }
        hands = HandTracker(this)
        audio = AmbientAudio().apply {
            volume = settings.ambientVolume
            setEnvironment(settings.environment)
        }
        thermal = ThermalGovernor(this)

        uiCtx = Ui.context(this)
        offscreen = OffscreenHost(this).apply { visibility = View.INVISIBLE }

        shell = Shell(settings, this)

        // القائمة الرئيسية
        home = HomeUi(uiCtx, settings, lens, IconLoader(this), this)
        shell.homePanel = addPanel(home.root, HomeUi.W_DP, HomeUi.H_DP)
        // الكيبورد
        val kb = KeyboardUi(uiCtx, this)
        shell.kbPanel = addPanel(kb.root, KeyboardUi.W_DP, KeyboardUi.H_DP)
        // زر القائمة الصغير اللي يتبع نظرك
        shell.homeBtnPanel = addPanel(buildHomeButton(), 64, 64)
        // الكتابة فوق المقابض، والشرح التفاعلي
        tipUi = TipUi(uiCtx)
        shell.tipPanel = addPanel(tipUi.root, TipUi.W_DP, TipUi.H_DP)
        tutorialUi = TutorialUi(uiCtx, this)
        shell.tutPanel = addPanel(tutorialUi.root, TutorialUi.W_DP, TutorialUi.H_DP)
        shell.listener = this

        ar = ArSource(this)
        arSupported = ar.isSupported()
        Log.i(TAG, "ARCore مدعوم؟ $arSupported")
        renderer = Renderer(shell, settings, lens, head, camera, hands, Panorama(this), ar, rotation) {
            main.post { onGlReady() }
        }
        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setEGLConfigChooser(8, 8, 8, 8, 0, 0)
            preserveEGLContextOnPause = true
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        glView.setOnTouchListener { _, e -> onSceneTouch(e); true }

        val root = FrameLayout(this)
        root.addView(offscreen, FrameLayout.LayoutParams(-1, -1))
        root.addView(glView, FrameLayout.LayoutParams(-1, -1))
        modeHint = buildModeToggle()
        root.addView(modeHint, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
            bottomMargin = 18
        })
        setContentView(root)

        hands.onFrame = { f -> shell.pushHands(f) }
        camera.onAnalysisImage = { img ->
            hands.submit(img, camera.analysisRotation, settings.handTracking)
        }
        hands.init()
        thermal.onScaleChanged = { s -> renderer.qualityScale = s }

        if (!camera.hasPermission) requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)

        pendingCmd = intent?.getStringExtra("cmd")
        startUiLoop()
        tickStatus()
    }

    private fun addPanel(v: View, wDp: Int, hDp: Int): ViewPanel {
        val w = Ui.px(wDp); val h = Ui.px(hDp)
        offscreen.addPanel(v, w, h)
        val p = ViewPanel(v, w, h)
        uiPanels.add(p)
        return p
    }

    private fun buildHomeButton(): View {
        val f = FrameLayout(uiCtx)
        val b = Ui.iconButton(uiCtx, IconDrawable.GRID, 60, Ui.GLASS) { shell.post { shell.toggleHome() } }
        b.background = Ui.pressable(Ui.GLASS, 0xFF4A4A52.toInt(), 0f, oval = true)
        f.addView(b, FrameLayout.LayoutParams(Ui.px(60), Ui.px(60), Gravity.CENTER))
        return f
    }

    /** زر صغير على الشاشة نفسها (مو بالفضاء): ضغطة طويلة تبدّل نظارة ⇄ شاشة. */
    private fun buildModeToggle(): TextView {
        val t = TextView(this).apply {
            text = "اضغط مطوّلاً هنا: نظارة ⇄ شاشة"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 12f
            background = Ui.round(0x99000000.toInt(), 14f)
            setPadding(28, 12, 28, 12)
        }
        t.setOnLongClickListener {
            setStereo(!settings.stereo)
            Toast.makeText(this, if (settings.stereo) "وضع النظارة" else "وضع الشاشة", Toast.LENGTH_SHORT).show()
            true
        }
        main.postDelayed({ t.alpha = 0.35f; t.text = "⇄" }, 8000)
        return t
    }

    private fun onGlReady() {
        glReady = true
        restoreWindows()
        if (!settings.tutorialDone) showTutorial()
        pendingCmd?.let { runCommands(it) }
        pendingCmd = null
        updateCameraWanted()
    }

    // ---------- الدورة ----------

    override fun onResume() {
        super.onResume()
        resumed = true
        goImmersive()
        head.start()
        thermal.start()
        audio.volume = settings.ambientVolume
        audio.start()
        updateCameraWanted()
        glView.onResume()
    }

    override fun onPause() {
        super.onPause()
        resumed = false
        // الرسم يوقف أول، بعدين ARCore — حتى ما ينطلب إطار من جلسة موقوفة
        glView.onPause()
        ar.pause()
        head.stop()
        thermal.stop()
        audio.stop()
        camera.setWanted(false)
        shell.post { shell.save() }
        settings.save()
    }

    override fun onDestroy() {
        super.onDestroy()
        ar.close()
        camera.release()
        hands.close()
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        intent?.getStringExtra("cmd")?.let { if (glReady) runCommands(it) else pendingCmd = it }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) goImmersive()
    }

    /**
     * منو يمسك الكاميرا: ARCore إذا الموبايل يدعمه (الشاشات تثبت بالغرفة)،
     * وإلا Camera2 مع حساس الدوران. ما يشتغلون الاثنين سوا أبداً.
     */
    private fun updateCameraWanted() {
        val need = resumed && (settings.environment == "room" || settings.handTracking) && camera.hasPermission
        val wantAr = need && settings.useAr && arSupported && arFailures < 3
        if (wantAr) {
            camera.setWanted(false)
            if (!ar.running && ar.ensureSession()) {
                // Camera2 يسكّر بخيطه — ننتظر لحظة قبل ما ARCore ياخذ الكاميرا
                main.postDelayed({
                    if (!resumed || ar.running) return@postDelayed
                    if (!ar.resume()) {
                        arFailures++
                        Log.w(TAG, "ARCore ما اشتغل (${ar.status}) — محاولة $arFailures")
                        main.postDelayed({ updateCameraWanted() }, 800)
                    } else {
                        Log.i(TAG, "ARCore شغال: الشاشات مثبّتة بالغرفة")
                    }
                }, 350)
            }
        } else {
            if (ar.running) ar.pause()
            camera.setWanted(need)
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_CAMERA) return
        if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) {
            camera.tryStart()
        } else {
            Toast.makeText(this, "بدون الكاميرا ما أكو واقع مختلط ولا تتبع يد. حطيتك بالليل ويّا النار.", Toast.LENGTH_LONG).show()
            setEnvironment("campfire")
            home.refreshEnv()
        }
    }

    /** خيط الواجهة يرسم الواجهات اللي تغيّرت، ويّا كل إطار من الشاشة. */
    private fun startUiLoop() {
        val ch = Choreographer.getInstance()
        val cb = object : Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                val now = android.os.SystemClock.uptimeMillis()
                for (p in uiPanels) {
                    try { p.renderIfNeeded(now) } catch (e: Exception) { Log.w(TAG, "رسم واجهة: ${e.message}") }
                }
                ch.postFrameCallback(this)
            }
        }
        ch.postFrameCallback(cb)
    }

    private fun tickStatus() {
        val bi = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (bi != null) {
            val level = bi.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = bi.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val status = bi.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
            if (level >= 0) home.setBattery(level * 100 / scale.coerceAtLeast(1), charging)
        }
        val camState = when {
            !camera.hasPermission -> "الكاميرا بدون إذن"
            camera.lastError != null -> camera.lastError!!
            camera.isRunning -> "الكاميرا شغالة"
            else -> "الكاميرا متوقفة"
        }
        // حماية: إذا ARCore شغال بس ما يوصل صورة 4 ثواني، نرجع للطريقة القديمة
        if (ar.running) {
            val now = android.os.SystemClock.uptimeMillis()
            val stale = if (ar.lastFrameAt == 0L) now - ar.resumedAt > 4000 else now - ar.lastFrameAt > 4000
            if (stale) {
                Log.w(TAG, "ARCore ما يعطي صورة — نرجع لحساس الدوران")
                arFailures = 3
                ar.pause()
                updateCameraWanted()
                Toast.makeText(this, "تثبيت الشاشات بالغرفة ما اشتغل على هالجهاز — رجعت للطريقة العادية", Toast.LENGTH_LONG).show()
            }
        }
        if (ar.running && ar.status != lastArStatus) {
            lastArStatus = ar.status
            Log.i(TAG, "ARCore: ${ar.status} — زاوية ${"%.2f".format(ar.tanH)}×${"%.2f".format(ar.tanV)}")
        }
        val arState = if (ar.running) "ARCore: ${ar.status}" else if (arSupported) "ARCore متوقف" else "بدون ARCore (اتجاه بس)"
        home.setHandStatus("${hands.status} — ${if (ar.running) arState else camState}")
        main.postDelayed({ tickStatus() }, 2000)
    }

    // ---------- اللمس والأزرار ----------

    private fun onSceneTouch(e: MotionEvent) {
        val action = e.actionMasked
        val count = e.pointerCount
        val x0 = e.getX(0); val y0 = e.getY(0)
        val x1 = if (count > 1) e.getX(1) else x0
        val y1 = if (count > 1) e.getY(1) else y0
        shell.post { shell.onTouch(action, count, x0, y0, x1, y1) }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val code = event.keyCode
        val down = event.action == KeyEvent.ACTION_DOWN
        val up = event.action == KeyEvent.ACTION_UP
        val alphabetic = event.device?.keyboardType == InputDevice.KEYBOARD_TYPE_ALPHABETIC
        when (code) {
            KeyEvent.KEYCODE_VOLUME_DOWN, KeyEvent.KEYCODE_BUTTON_A, KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_BUTTON_R1, KeyEvent.KEYCODE_BUTTON_L1, KeyEvent.KEYCODE_BUTTON_R2 -> {
                if (down && event.repeatCount == 0) shell.post { shell.button(true) }
                if (up) shell.post { shell.button(false) }
                return true
            }
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_BUTTON_Y -> {
                // ضغطة = القائمة، ضغطة طويلة = توسيط المنظر
                if (down && event.repeatCount == 0) volUpLong = false
                if (down && event.repeatCount >= 8 && !volUpLong) {
                    volUpLong = true
                    recenter()
                }
                if (up && !volUpLong) shell.post { shell.toggleHome() }
                return true
            }
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_BUTTON_B -> {
                if (up) shell.focusedWeb?.goBack()
                return true
            }
            KeyEvent.KEYCODE_ENTER -> if (!alphabetic) {
                if (down && event.repeatCount == 0) shell.post { shell.button(true) }
                if (up) shell.post { shell.button(false) }
                return true
            }
        }
        val web = shell.focusedWeb
        if (alphabetic && web != null) {
            web.forwardKey(KeyEvent(event))
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    // ---------- Shell.Host ----------

    override fun createWindowUi(app: AppInfo, desktop: Boolean, url: String, onReady: (AppWindow) -> Unit) {
        val holder = arrayOfNulls<AppWindow>(1)
        fun act(c: Int) { holder[0]?.let { w -> shell.post { shell.chrome(w, c) } } }
        val chromeUi = ChromeUi(uiCtx, object : ChromeActions {
            override fun back() = act(Shell.C_BACK)
            override fun forward() = act(Shell.C_FORWARD)
            override fun reload() = act(Shell.C_RELOAD)
            override fun smaller() = act(Shell.C_SMALLER)
            override fun bigger() = act(Shell.C_BIGGER)
            override fun keyboard() = act(Shell.C_KEYBOARD)
            override fun rotate() = act(Shell.C_ROTATE)
            override fun close() = act(Shell.C_CLOSE)
        })
        val panel = addPanel(chromeUi.root, ChromeUi.W_DP, ChromeUi.H_DP)
        val w = AppWindow(app, WebWindow(this, url, desktop), chromeUi, panel)
        holder[0] = w
        onReady(w)
    }

    override fun destroyWindowUi(w: AppWindow) {
        uiPanels.remove(w.chrome)
        offscreen.removeView(w.chromeUi.root)
        w.web.release()
    }

    override fun attachWeb(w: AppWindow) = w.web.attach()

    override fun requestRender() = Unit

    private fun restoreWindows() {
        val json = settings.windowsJson
        if (json.isBlank()) return
        try {
            val arr = JSONArray(json)
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val app = AppCatalog.byId(o.optString("app")) ?: continue
                createWindowUi(app, o.optBoolean("desktop", app.desktop), o.optString("url", app.url)) { w ->
                    val y = o.optDouble("yaw", 0.0).toFloat()
                    val p = o.optDouble("pitch", 0.0).toFloat()
                    val d = o.optDouble("dist", settings.distance.toDouble()).toFloat()
                    val s = o.optDouble("scale", 1.0).toFloat()
                    shell.post { shell.addWindow(w, y, p, d, s) }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "استرجاع النوافذ: ${e.message}")
        }
    }

    // ---------- HomeActions ----------

    override fun openApp(app: AppInfo) {
        createWindowUi(app, app.desktop, app.url) { w -> shell.post { shell.addWindow(w, null, null, null, null) } }
    }

    override fun exitApp() {
        shell.post { shell.save() }
        main.postDelayed({ finishAndRemoveTask() }, 150)
    }

    override fun zoom(factor: Float) = shell.post { shell.zoom(factor) }

    override fun arrangeInFront() = shell.post { shell.arrangeInFront() }

    override fun setEnvironment(id: String) {
        settings.environment = id
        settings.save()
        audio.setEnvironment(id)
        updateCameraWanted()
    }

    override fun settingsChanged(cameraRestart: Boolean) {
        settings.save()
        audio.volume = settings.ambientVolume
        if (settings.distance != lastDistance) {
            lastDistance = settings.distance
            shell.post { shell.applyDistance() }
        }
        if (cameraRestart) restartCamera()
        updateCameraWanted()
    }

    override fun setStereo(on: Boolean) {
        val changed = settings.stereo != on
        settings.stereo = on
        settings.save()
        home.refreshMode()
        // العدسة العريضة بالنظارة بس: بالشاشة تصغّر كل شي
        if (changed) restartCamera()
    }

    private fun restartCamera() {
        camera.useWide = settings.wideCamera && settings.stereo
        camera.setWanted(false)
        main.postDelayed({ updateCameraWanted() }, 300)
    }

    override fun recenter() {
        if (ar.running) ar.recenter() else head.recenter()
        shell.post { shell.showHome() }
    }

    override fun lensChanged() {
        lens.save(this)
        renderer.lensDirty = true
    }

    override fun hideHome() = shell.post { shell.home.visible = false }

    override fun showTutorial() {
        tutorialUi.start()
        shell.post { shell.showTutorial(true) }
    }

    // ---------- الشرح ----------

    override fun tutorialOpenDemoWindow() {
        shell.post {
            if (shell.windows.isEmpty()) main.post { AppCatalog.byId("google")?.let { openApp(it) } }
        }
    }

    override fun tutorialDone() {
        settings.tutorialDone = true
        shell.post { shell.showTutorial(false); shell.showHome() }
    }

    // أحداث التتبع (من خيط الرسم) → الشرح (خيط الواجهة)
    override fun onHandSeen() { main.post { tutorialUi.event(TutorialUi.W_HAND) } }
    override fun onPinch() = Unit
    override fun onMoved() { main.post { tutorialUi.event(TutorialUi.W_MOVE) } }
    override fun onScrolled() { main.post { tutorialUi.event(TutorialUi.W_SCROLL) } }
    override fun onFist() { main.post { tutorialUi.event(TutorialUi.W_FIST) } }
    override fun recenterView() { if (ar.running) ar.recenter() else head.recenter() }
    override fun reopen(c: Closed) {
        val app = AppCatalog.byId(c.appId) ?: return
        createWindowUi(app, c.desktop, c.url) { w -> shell.post { shell.addWindow(w, c.yaw, c.pitch, c.dist, c.scale) } }
    }
    override fun onResized() { main.post { tutorialUi.event(TutorialUi.W_RESIZE) } }

    override fun setTip(text: String) { tipUi.set(text) }

    // ---------- KeyboardActions ----------

    override fun text(s: String) { shell.focusedWeb?.insertText(s) }
    override fun key(code: Int) { shell.focusedWeb?.key(code) }
    override fun hideKeyboard() = shell.post { shell.hideKeyboard() }

    // ---------- أوامر الاختبار الآلي ----------

    /**
     * مثال: adb shell am start -n com.fadaa.vr/.MainActivity --es cmd "mono;open:youtube"
     * نستخدمها بالمحاكي حتى نصوّر كل حالة ونتأكد منها قبل ما توصل للموبايل.
     */
    private fun runCommands(cmds: String) {
        for (c in cmds.split(";").map { it.trim() }.filter { it.isNotEmpty() }) {
            val (k, v) = if (":" in c) c.substringBefore(":") to c.substringAfter(":") else c to ""
            when (k) {
                "mono" -> setStereo(false)
                "stereo" -> setStereo(true)
                "fixedpose" -> head.fixedPose = true
                "open" -> AppCatalog.byId(v)?.let { openApp(it) }
                "env" -> { setEnvironment(v); home.refreshEnv() }
                "home" -> shell.post { if (v == "hide") shell.home.visible = false else shell.showHome() }
                "tab" -> home.showTab(
                    when (v) {
                        "env" -> HomeUi.TAB_ENV; "screens" -> HomeUi.TAB_SCREENS
                        "controls" -> HomeUi.TAB_CONTROLS; "mode" -> HomeUi.TAB_MODE
                        else -> HomeUi.TAB_APPS
                    }
                )
                "arrange" -> arrangeInFront()
                "scale" -> v.toFloatOrNull()?.let { f -> shell.post { shell.focused?.scale = f } }
                "kb" -> shell.post { shell.focused?.let { shell.chrome(it, Shell.C_KEYBOARD) } }
                "closeall" -> shell.post { for (w in shell.windows.toList()) shell.closeWindow(w) }
                "tutorial" -> if (v == "off") tutorialDone() else showTutorial()
                "g" -> shell.post {
                    // حركة يد وهمية كاملة: click / close / reopen / resize / move / scroll / fist
                    val script = shell.gestureScript(v)
                    if (script.isNotEmpty()) hands.injectScript(script)
                }
                "hand" -> shell.post {
                    // حركة يد وهمية: drag / resize / hold / twohand
                    val script = shell.testScript(v)
                    if (script.isNotEmpty()) hands.injectScript(script)
                }
                "handtest" -> shell.post {
                    // يد وهمية بنص الصورة: نتأكد إن المؤشر ينرسم بمكانه
                    hands.injectForTest(v.toFloatOrNull() ?: 0.5f)
                }
            }
        }
    }

    private fun goImmersive() {
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = (
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_FULLSCREEN
            )
    }

    companion object {
        private const val TAG = "Fadaa"
        private const val REQ_CAMERA = 7
    }
}
