package com.fadaa.vr

import android.Manifest
import android.annotation.SuppressLint
import android.opengl.GLSurfaceView
import android.os.Bundle
import android.util.DisplayMetrics
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private lateinit var glView: GLSurfaceView
    private lateinit var headTracker: HeadTracker
    private lateinit var renderer: VrRenderer
    private lateinit var thermal: ThermalGovernor
    private lateinit var profile: LensProfile
    private lateinit var camera: CameraPassthrough

    private val panels = mutableListOf<Panel>()

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        goImmersive()

        profile = LensProfile.load(this)
        headTracker = HeadTracker(this)
        camera = CameraPassthrough(this)

        buildPanels()

        renderer = VrRenderer(
            headTracker = headTracker,
            profile = profile,
            panelsProvider = { panels },
            onNeedAttach = { web -> runOnUiThread { web.attach() } },
            requestRender = { if (::glView.isInitialized) glView.requestRender() },
            passthrough = camera,
        )

        // الواقع المختلط يحتاج إذن الكاميرا. نطلبه أول تشغيل،
        // وإذا رفضه المستخدم يبقى التطبيق شغال بخلفية سوداء.
        if (camera.hasPermission) camera.start() else askCamera.launch(Manifest.permission.CAMERA)

        thermal = ThermalGovernor(this)
        thermal.onScaleChanged = { scale -> renderer.qualityScale = scale }

        glView = GLSurfaceView(this).apply {
            setEGLContextClientVersion(3)
            setEGLConfigChooser(8, 8, 8, 8, 24, 0)
            preserveEGLContextOnPause = true
            setRenderer(renderer)
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        setContentView(glView)
    }

    /**
     * النوافذ تنقرأ من panels.json، مو مكتوبة بالكود.
     * الأحجام بالمتر — لوح بعرض 1.1 متر على بعد مترين يملأ
     * حوالي 32 درجة، وهذا مريح للقراءة الطويلة.
     */
    private fun buildPanels() {
        val dm = DisplayMetrics().also { windowManager.defaultDisplay.getRealMetrics(it) }
        val density = dm.densityDpi

        for (s in PanelConfig.load(this)) {
            val panel = Panel(
                yawDeg = s.yaw,
                pitchDeg = s.pitch,
                distanceM = s.distance,
                widthM = s.width,
                heightM = s.height,
                curved = s.curved,
            )
            panel.headLocked = s.headLocked
            panel.web = WebSurface(
                activityContext = this,
                widthPx = s.pixelWidth,
                heightPx = s.pixelHeight,
                densityDpi = density,
                url = s.url,
                textZoom = s.textZoom,
            )
            panels.add(panel)
        }
    }

    private val askCamera =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) camera.start() else renderer.passthroughEnabled = false
        }

    override fun onResume() {
        super.onResume()
        goImmersive()
        headTracker.start()
        if (camera.hasPermission) camera.start()
        thermal.start()
        if (::glView.isInitialized) glView.onResume()
    }

    override fun onPause() {
        super.onPause()
        headTracker.stop()
        thermal.stop()
        camera.stop()
        if (::glView.isInitialized) glView.onPause()
    }

    override fun onDestroy() {
        super.onDestroy()
        camera.release()
        for (p in panels) p.web?.release()
    }

    /**
     * الريموتات الرخيصة تدزّ أكواد مختلفة وما أحد يلتزم بمعيار.
     * نقبل كل اللي ممكن يكون زر اختيار، وشاشة الإعداد تخلي المستخدم
     * يعيّنها بنفسه بالنسخة الجاية.
     */
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_BUTTON_A,
            KeyEvent.KEYCODE_SPACE,
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                renderer.click()
                return true
            }
            KeyEvent.KEYCODE_BACK,
            KeyEvent.KEYCODE_BUTTON_B -> {
                renderer.focusedPanel?.web?.goBack()
                return true
            }
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_BUTTON_Y -> {
                headTracker.recenter()
                return true
            }
            // تبديل بين الغرفة الحقيقية والخلفية السوداء
            KeyEvent.KEYCODE_BUTTON_X,
            KeyEvent.KEYCODE_MENU -> {
                renderer.passthroughEnabled = !renderer.passthroughEnabled
                return true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                renderer.focusedPanel?.web?.scrollBy(-0.25f)
                return true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                renderer.focusedPanel?.web?.scrollBy(0.25f)
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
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
}
