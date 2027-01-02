package com.fadaa.vr

import android.annotation.SuppressLint
import android.app.Presentation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.graphics.drawable.ColorDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.Surface
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

/**
 * موقع حقيقي مرسوم على سطح ثلاثي الأبعاد.
 *
 * نعرض WebView على شاشة افتراضية خاصة بالتطبيق، ومخرج الشاشة
 * الافتراضية نسيج OpenGL. بهالطريقة الفيديو واليوتيوب والرسوم كلها
 * تنرسم — بعكس الرسم اليدوي اللي يفوّت الطبقات المسرّعة.
 */
class WebWindow(
    private val activity: Context,
    var url: String,
    desktop: Boolean,
) {
    var desktop = desktop; private set
    var pxW = 0; private set
    var pxH = 0; private set
    var dpi = 0; private set

    var textureId = 0; private set
    private var surfaceTexture: SurfaceTexture? = null
    private var surface: Surface? = null
    private var display: VirtualDisplay? = null
    private var presentation: WebPresentation? = null
    private val frameAvailable = AtomicBoolean(false)
    private val ui = Handler(Looper.getMainLooper())
    val texMatrix = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }

    @Volatile var hasFrame = false; private set
    @Volatile var title: String = ""; private set

    /** تُستدعى (من أي خيط) لما المستخدم يضغط على حقل كتابة أو يطلع منه. */
    var onEditFocus: ((Boolean) -> Unit)? = null

    init {
        applyLayout(desktop)
    }

    private fun applyLayout(d: Boolean) {
        desktop = d
        // وضع الكمبيوتر: عرض 1280 بكسل CSS مثل لابتوب. وضع الموبايل: 412 مثل موبايل كبير.
        if (d) { pxW = 1600; pxH = 1000; dpi = 200 } else { pxW = 824; pxH = 1720; dpi = 320 }
    }

    // ---------- خيط الرسم ----------

    fun createGl(onFrame: () -> Unit) {
        textureId = GlUtil.createExternalTexture()
        val st = SurfaceTexture(textureId)
        st.setDefaultBufferSize(pxW, pxH)
        st.setOnFrameAvailableListener {
            frameAvailable.set(true)
            onFrame()
        }
        surfaceTexture = st
        surface = Surface(st)
    }

    fun updateTexture() {
        if (frameAvailable.compareAndSet(true, false)) {
            try {
                surfaceTexture?.updateTexImage()
                surfaceTexture?.getTransformMatrix(texMatrix)
                hasFrame = true
            } catch (e: Exception) {
                Log.w(TAG, "updateTexImage: ${e.message}")
            }
        }
    }

    fun releaseGl() {
        surface?.release()
        surfaceTexture?.release()
        surface = null
        surfaceTexture = null
        if (textureId != 0) android.opengl.GLES30.glDeleteTextures(1, intArrayOf(textureId), 0)
        textureId = 0
    }

    // ---------- الخيط الرئيسي ----------

    fun attach() {
        val s = surface ?: return
        val dm = activity.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        display = dm.createVirtualDisplay(
            "fadaa-web-${System.identityHashCode(this)}",
            pxW, pxH, dpi, s,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
        )
        val d = display?.display ?: return
        presentation = WebPresentation(activity, d, this).also {
            try {
                it.show()
            } catch (e: Exception) {
                Log.e(TAG, "فشل عرض النافذة: ${e.message}")
            }
        }
    }

    /** تبديل موبايل ↔ كمبيوتر: يغيّر الأبعاد وهوية المتصفح ويعيد التحميل. */
    fun setDesktop(d: Boolean) {
        if (d == desktop) return
        applyLayout(d)
        surfaceTexture?.setDefaultBufferSize(pxW, pxH)
        ui.post {
            display?.resize(pxW, pxH, dpi)
            presentation?.web?.let { w ->
                w.settings.userAgentString = if (d) DESKTOP_UA else null
                w.reload()
            }
        }
    }

    private var downTime = 0L

    /** u,v بالمدى 0..1 والأصل أسفل اليسار. */
    fun touch(action: Int, u: Float, v: Float) {
        val x = (u.coerceIn(0f, 1f)) * pxW
        val y = (1f - v.coerceIn(0f, 1f)) * pxH
        ui.post {
            val wv = presentation?.web ?: return@post
            val now = SystemClock.uptimeMillis()
            if (action == MotionEvent.ACTION_DOWN) {
                downTime = now
                if (!wv.hasFocus()) wv.requestFocus()
                // الشاشة الافتراضية ما تاخذ تركيز النظام، فنبلّغ الصفحة بنفسنا
                // إنها بالواجهة — بدونه حقول الكتابة ما تقبل نص.
                wv.dispatchWindowFocusChanged(true)
            }
            val ev = MotionEvent.obtain(if (downTime == 0L) now else downTime, now, action, x, y, 0)
            ev.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            wv.dispatchTouchEvent(ev)
            ev.recycle()
        }
    }

    fun insertText(text: String) {
        val js = """
            (function(s){
              var e=document.activeElement; if(!e) return 'none';
              var ok=false;
              try{ ok=document.execCommand('insertText', false, s); }catch(x){}
              if(!ok && (e.tagName=='INPUT'||e.tagName=='TEXTAREA')){
                var st=e.selectionStart==null?e.value.length:e.selectionStart;
                var en=e.selectionEnd==null?st:e.selectionEnd;
                var proto=e.tagName=='INPUT'?HTMLInputElement.prototype:HTMLTextAreaElement.prototype;
                var setter=Object.getOwnPropertyDescriptor(proto,'value').set;
                setter.call(e, e.value.slice(0,st)+s+e.value.slice(en));
                try{ e.selectionStart=e.selectionEnd=st+s.length; }catch(x){}
                e.dispatchEvent(new Event('input',{bubbles:true}));
                ok=true;
              }
              return ok?'ok':'fail';
            })(${JSONObject.quote(text)});
        """.trimIndent()
        ui.post { presentation?.web?.evaluateJavascript(js, null) }
    }

    fun key(keyCode: Int) {
        ui.post {
            val wv = presentation?.web ?: return@post
            val now = SystemClock.uptimeMillis()
            wv.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0))
            wv.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, keyCode, 0))
        }
    }

    /** مفتاح من كيبورد بلوتوث حقيقي — نمرّره كما هو. */
    fun forwardKey(e: KeyEvent) {
        ui.post { presentation?.web?.dispatchKeyEvent(e) }
    }

    fun goBack() = ui.post { presentation?.web?.let { if (it.canGoBack()) it.goBack() } }
    fun goForward() = ui.post { presentation?.web?.let { if (it.canGoForward()) it.goForward() } }
    fun reload() = ui.post { presentation?.web?.reload() }

    /** تكبير محتوى الصفحة نفسها (مو حجم النافذة). */
    fun zoomText(delta: Int) = ui.post {
        presentation?.web?.settings?.let { it.textZoom = (it.textZoom + delta).coerceIn(60, 250) }
    }

    fun release() {
        ui.post {
            try { presentation?.web?.destroy() } catch (e: Exception) {}
            try { presentation?.dismiss() } catch (e: Exception) {}
            presentation = null
            display?.release()
            display = null
        }
    }

    internal fun setTitle(t: String) { title = t }

    private class Bridge(private val owner: WebWindow) {
        @JavascriptInterface
        fun editFocus(on: Boolean) {
            owner.onEditFocus?.invoke(on)
        }
    }

    private class WebPresentation(
        context: Context,
        display: Display,
        private val owner: WebWindow,
    ) : Presentation(context, display) {

        var web: WebView? = null

        @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            window?.let { w ->
                w.setBackgroundDrawable(ColorDrawable(Color.WHITE))
                // نمنع كيبورد النظام يطلع على شاشة الموبايل ويخرّب المنظر.
                // الكتابة تصير من الكيبورد العائم داخل التطبيق.
                w.addFlags(WindowManager.LayoutParams.FLAG_ALT_FOCUSABLE_IM)
            }
            val wv = WebView(context)
            wv.layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT
            )
            wv.setBackgroundColor(Color.WHITE)
            wv.isFocusable = true
            wv.isFocusableInTouchMode = true
            wv.settings.apply {
                javaScriptEnabled = true
                domStorageEnabled = true
                databaseEnabled = true
                mediaPlaybackRequiresUserGesture = false
                useWideViewPort = true
                loadWithOverviewMode = true
                builtInZoomControls = false
                displayZoomControls = false
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically = false
                cacheMode = WebSettings.LOAD_DEFAULT
                if (owner.desktop) userAgentString = DESKTOP_UA
            }
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true)
            wv.addJavascriptInterface(Bridge(owner), "FadaaBridge")
            wv.webChromeClient = object : WebChromeClient() {
                override fun onReceivedTitle(view: WebView?, title: String?) {
                    owner.setTitle(title ?: "")
                }
            }
            wv.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                    val scheme = request?.url?.scheme ?: return false
                    // روابط التطبيقات (intent:, whatsapp:) ما تفتح هنا.
                    return scheme != "http" && scheme != "https"
                }

                override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                    view?.evaluateJavascript(FOCUS_JS, null)
                }

                override fun onPageFinished(view: WebView?, url: String?) {
                    if (url != null) owner.url = url
                    view?.evaluateJavascript(FOCUS_JS, null)
                }
            }
            setContentView(wv)
            web = wv
            wv.loadUrl(owner.url)
        }
    }

    companion object {
        private const val TAG = "FadaaWeb"

        const val DESKTOP_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

        /** نراقب التركيز على حقول الكتابة حتى نطلّع الكيبورد العائم لحاله. */
        private val FOCUS_JS = """
            (function(){
              if (window.__fadaaFocus) return; window.__fadaaFocus = 1;
              function ed(e){
                if(!e) return false;
                var t=(e.tagName||'').toLowerCase();
                if(t=='textarea') return true;
                if(t=='input'){
                  var ty=(e.type||'text').toLowerCase();
                  return ['text','search','email','url','tel','password','number'].indexOf(ty)>=0;
                }
                return !!e.isContentEditable;
              }
              document.addEventListener('focusin', function(e){
                if(ed(e.target) && window.FadaaBridge) FadaaBridge.editFocus(true);
              }, true);
              document.addEventListener('focusout', function(){
                setTimeout(function(){
                  if(window.FadaaBridge) FadaaBridge.editFocus(ed(document.activeElement));
                }, 80);
              }, true);
            })();
        """.trimIndent()
    }
}
