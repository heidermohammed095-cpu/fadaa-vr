package com.fadaa.vr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * تطبيق بالقائمة = موقع يفتح بنافذة.
 * desktop: يفتح بوضع الكمبيوتر (عريض) — واتساب ويب ويوتيوب وكانفا
 * يشتغلون أحسن بهالشكل، مثل اللي بالفيديو.
 */
data class AppInfo(
    val id: String,
    val name: String,
    val url: String,
    val desktop: Boolean,
    val color: Int,
)

object AppCatalog {
    val apps = listOf(
        AppInfo("chatgpt", "ChatGPT", "https://chatgpt.com/", false, 0xFF10A37F.toInt()),
        AppInfo("whatsapp", "واتساب", "https://web.whatsapp.com/", true, 0xFF25D366.toInt()),
        AppInfo("tiktok", "تيك توك", "https://www.tiktok.com/", false, 0xFF111111.toInt()),
        AppInfo("instagram", "انستغرام", "https://www.instagram.com/", false, 0xFFE1306C.toInt()),
        AppInfo("youtube", "يوتيوب", "https://www.youtube.com/", true, 0xFFFF0033.toInt()),
        AppInfo("canva", "Canva", "https://www.canva.com/", true, 0xFF00C4CC.toInt()),
        AppInfo("google", "المتصفح", "https://www.google.com/", false, 0xFF4285F4.toInt()),
        AppInfo("claude", "Claude", "https://claude.ai/", false, 0xFFD97757.toInt()),
        AppInfo("gemini", "Gemini", "https://gemini.google.com/", false, 0xFF7B6CF6.toInt()),
    )

    fun byId(id: String): AppInfo? = apps.firstOrNull { it.id == id }
}

/**
 * أيقونات التطبيقات: نجيب أيقونة الموقع نفسه (مثل ما يسوي أي متصفح
 * بالمفضلة) ونخزنها. أول مرة تحتاج إنترنت، بعدها تشتغل بدونه.
 * لحد ما توصل، دائرة ملوّنة بأول حرف.
 */
class IconLoader(private val context: Context) {
    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())
    private val dir = File(context.filesDir, "icons").also { it.mkdirs() }

    fun load(app: AppInfo, attempt: Int = 0, onLoaded: (Bitmap) -> Unit) {
        pool.execute {
            val f = File(dir, "${app.id}.png")
            var bmp: Bitmap? = if (f.exists()) BitmapFactory.decodeFile(f.path) else null
            if (bmp == null) {
                try {
                    val host = Uri.parse(app.url).host ?: return@execute
                    val u = URL("https://www.google.com/s2/favicons?domain=$host&sz=128")
                    val c = u.openConnection() as HttpURLConnection
                    c.connectTimeout = 6000
                    c.readTimeout = 6000
                    c.instanceFollowRedirects = true
                    val bytes = c.inputStream.use { it.readBytes() }
                    c.disconnect()
                    bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                    // أيقونة 16 بكسل تطلع مشوّشة — نخليها إذا ما أكو غيرها.
                    if (bmp != null) f.writeBytes(bytes)
                } catch (e: Exception) {
                    Log.i("FadaaIcons", "ما وصلت أيقونة ${app.id}: ${e.message}")
                }
            }
            val b = bmp
            if (b == null) {
                // الإنترنت ممكن بعده ما جاهز أول ما يفتح التطبيق — نعيد بعد شوية
                if (attempt < 6) main.postDelayed({ load(app, attempt + 1, onLoaded) }, 4000L * (attempt + 1))
                return@execute
            }
            main.post { onLoaded(b) }
        }
    }
}

/** بديل الأيقونة: دائرة ملوّنة بأول حرف. */
class LetterDrawable(private val letter: String, private val tint: Int) : Drawable() {
    // ملاحظة: داخل apply{} كلمة color تعني لون الفرشاة نفسها، فنستخدم اسم ثاني
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).also { it.color = tint }
    private val fg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = 0xFFFFFFFF.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val r = minOf(b.width(), b.height()) / 2f
        canvas.drawCircle(b.exactCenterX(), b.exactCenterY(), r, bg)
        fg.textSize = r * 1.0f
        val y = b.exactCenterY() - (fg.descent() + fg.ascent()) / 2f
        canvas.drawText(letter, b.exactCenterX(), y, fg)
    }

    override fun setAlpha(alpha: Int) { bg.alpha = alpha; fg.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { bg.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
