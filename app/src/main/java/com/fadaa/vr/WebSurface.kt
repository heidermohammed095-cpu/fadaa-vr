package com.fadaa.vr

import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Display
import android.view.MotionEvent
import android.view.Surface
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import java.util.concurrent.atomic.AtomicBoolean

/**
 * صفحة ويب حقيقية مرسومة على نسيج ثلاثي الأبعاد.
 *
 * الطريقة: نصنع شاشة افتراضية خاصة بالتطبيق، ونعرض عليها WebView
 * داخل Presentation، ومخرج الشاشة الافتراضية هو SurfaceTexture مالتنا.
 *
 * ليش هالطريقة بدل webView.draw(canvas): لأن الفيديو والطبقات
 * المسرّعة بالكرت ما تنطبع بالرسم اليدوي. الشاشة الافتراضية تمرّ
 * من نفس مسار العرض مال النظام، فكل شي يشتغل — فيديو، كانفاس، تمرير.
 */
class WebSurface(
    private val activityContext: Context,
    val widthPx: Int,
    val heightPx: Int,
    private val densityDpi: Int,
    var url: String,
    private val textZoom: Int = 160,
) {
    var textureId = 0; private set
    private var surfaceTexture: SurfaceTexture? = null
    private var surface: Surface? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: WebPresentation? = null

    private val frameAvailable = AtomicBoolean(false)
    private val ui = Handler(Looper.getMainLooper())

    /** يُستدعى من خيط الرسم. */
    fun createGl(onFrame: () -> Unit) {
        textureId = GlUtil.createExternalTexture()
        val st = SurfaceTexture(textureId)
        st.setDefaultBufferSize(widthPx, heightPx)
        st.setOnFrameAvailableListener {
            frameAvailable.set(true)
            onFrame()
        }
        surfaceTexture = st
        surface = Surface(st)
    }

    /** يُستدعى من الخيط الرئيسي بعد createGl. */
    fun attach() {
        val s = surface ?: return
        val dm = activityContext.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        virtualDisplay = dm.createVirtualDisplay(
            "fadaa-panel-${hashCode()}",
            widthPx, heightPx, densityDpi, s,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
        )
        val display = virtualDisplay?.display ?: return
        presentation = WebPresentation(activityContext, display, url, textZoom)
            .also { it.show() }
    }

    /** يُستدعى من خيط الرسم قبل الرسم. */
    fun updateTexture() {
        if (frameAvailable.compareAndSet(true, false)) {
            surfaceTexture?.updateTexImage()
        }
    }

    fun loadUrl(newUrl: String) {
        url = newUrl
        ui.post { presentation?.webView?.loadUrl(newUrl) }
    }

    fun goBack() {
        ui.post {
            presentation?.webView?.let { if (it.canGoBack()) it.goBack() }
        }
    }

    /**
     * يحوّل إحداثي النسيج إلى لمسة داخل الصفحة.
     * u,v بالمدى 0..1، والأصل أسفل اليسار مثل OpenGL.
     */
    fun sendTouch(action: Int, u: Float, v: Float) {
        val x = u * widthPx
        val y = (1f - v) * heightPx
        ui.post {
            val wv = presentation?.webView ?: return@post
            val now = SystemClock.uptimeMillis()
            val ev = MotionEvent.obtain(downTime(action, now), now, action, x, y, 0)
            wv.dispatchTouchEvent(ev)
            ev.recycle()
        }
    }

    private var lastDownTime = 0L
    private fun downTime(action: Int, now: Long): Long {
        if (action == MotionEvent.ACTION_DOWN) lastDownTime = now
        return if (lastDownTime == 0L) now else lastDownTime
    }

    /** تمرير الصفحة بمقدار نسبي من ارتفاعها. */
    fun scrollBy(fraction: Float) {
        ui.post {
            val wv = presentation?.webView ?: return@post
            wv.scrollBy(0, (fraction * heightPx).toInt())
        }
    }

    fun release() {
        ui.post {
            presentation?.dismiss()
            presentation = null
            virtualDisplay?.release()
            virtualDisplay = null
        }
        surface?.release()
        surfaceTexture?.release()
        surface = null
        surfaceTexture = null
    }

    private class WebPresentation(
        context: Context,
        display: Display,
        private val startUrl: String,
        private val textZoomPercent: Int,
    ) : Presentation(context, display) {

        lateinit var webView: WebView

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            webView = WebView(context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
                setBackgroundColor(Color.WHITE)
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    mediaPlaybackRequiresUserGesture = false
                    useWideViewPort = true
                    loadWithOverviewMode = false
                    builtInZoomControls = false
                    cacheMode = WebSettings.LOAD_DEFAULT
                    // طبقة القراءة: نكبّر النص بدون ما نكسر تخطيط الصفحة.
                    textZoom = textZoomPercent
                    // مطلوبة للمختبرات اللي تنشحن من assets وتحمّل ملفاتها.
                    allowFileAccess = true
                    allowContentAccess = true
                }
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(
                        view: WebView?, request: WebResourceRequest?
                    ): Boolean = false

                    override fun onPageFinished(view: WebView?, url: String?) {
                        // عمود قراءة: نحدّ عرض النص حتى ما يمتد على كل اللوح.
                        view?.evaluateJavascript(READING_CSS, null)
                    }
                }
                loadUrl(startUrl)
            }
            setContentView(webView)
        }

        companion object {
            private val READING_CSS = """
                (function() {
                  if (document.getElementById('fadaa-reading')) return;
                  var s = document.createElement('style');
                  s.id = 'fadaa-reading';
                  s.textContent =
                    'html{-webkit-text-size-adjust:100%!important;}' +
                    'body{line-height:1.7!important;}' +
                    '*{text-rendering:optimizeLegibility;}';
                  document.head.appendChild(s);
                })();
            """.trimIndent()
        }
    }
}
