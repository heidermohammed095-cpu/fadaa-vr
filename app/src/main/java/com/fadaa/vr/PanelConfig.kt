package com.fadaa.vr

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File

/**
 * ترتيب النوافذ يجي من ملف، مو من الكود.
 *
 * هذا اللي يخلّي نفس التطبيق يخدم النسخ الثلاث: تغيّر الملف
 * وتتغيّر المختبرات والكتب، بدون ما تعيد بناء شي.
 *
 * الترتيب بالبحث:
 *   1. ملف خارجي بمجلد التطبيق — تعدّله بدون إعادة بناء
 *   2. assets/panels.json المشحون مع التطبيق
 *   3. ترتيب افتراضي مكتوب بالكود إذا فشل كل شي
 */
object PanelConfig {

    private const val TAG = "FadaaConfig"
    const val EXTERNAL_NAME = "panels.json"

    data class Spec(
        val title: String,
        val url: String,
        val yaw: Float,
        val pitch: Float,
        val distance: Float,
        val width: Float,
        val height: Float,
        val curved: Boolean,
        val pixelWidth: Int,
        val pixelHeight: Int,
        val textZoom: Int,
        val headLocked: Boolean,
    )

    /** المجلد اللي يقدر المستخدم يحط بيه ملفه عن طريق كيبل USB. */
    fun externalFile(ctx: Context): File? {
        val dir = ctx.getExternalFilesDir(null) ?: return null
        return File(dir, EXTERNAL_NAME)
    }

    fun load(ctx: Context): List<Spec> {
        readExternal(ctx)?.let { return it }
        readAsset(ctx)?.let { return it }
        Log.w(TAG, "ما لقيت ملف إعداد، أستخدم الافتراضي")
        return fallback()
    }

    private fun readExternal(ctx: Context): List<Spec>? = try {
        val f = externalFile(ctx)
        if (f != null && f.isFile) parse(f.readText()) else null
    } catch (e: Exception) {
        Log.e(TAG, "فشلت قراءة الملف الخارجي: ${e.message}")
        null
    }

    private fun readAsset(ctx: Context): List<Spec>? = try {
        ctx.assets.open("panels.json").bufferedReader().use { parse(it.readText()) }
    } catch (e: Exception) {
        Log.e(TAG, "فشلت قراءة assets/panels.json: ${e.message}")
        null
    }

    private fun parse(text: String): List<Spec>? {
        val arr = JSONObject(text).optJSONArray("panels") ?: return null
        val out = ArrayList<Spec>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val url = o.optString("url").trim()
            if (url.isEmpty()) continue
            out.add(
                Spec(
                    title = o.optString("title", "نافذة ${i + 1}"),
                    url = url,
                    yaw = o.optDouble("yaw", 0.0).toFloat(),
                    pitch = o.optDouble("pitch", 0.0).toFloat(),
                    distance = o.optDouble("distance", 2.0).toFloat().coerceIn(0.5f, 12f),
                    width = o.optDouble("width", 1.1).toFloat().coerceIn(0.2f, 8f),
                    height = o.optDouble("height", 1.6).toFloat().coerceIn(0.2f, 8f),
                    curved = o.optBoolean("curved", true),
                    pixelWidth = o.optInt("pixelWidth", 900).coerceIn(240, 2400),
                    pixelHeight = o.optInt("pixelHeight", 1300).coerceIn(240, 2400),
                    textZoom = o.optInt("textZoom", 160).coerceIn(80, 400),
                    headLocked = o.optBoolean("headLocked", false),
                )
            )
        }
        return if (out.isEmpty()) null else out
    }

    private fun fallback(): List<Spec> {
        val home = "file:///android_asset/home.html"
        return listOf(
            Spec("يسار", home, -38f, 0f, 2f, 1.05f, 1.52f, true, 900, 1300, 160, false),
            Spec("وسط", home, 0f, 0f, 2f, 1.25f, 1.80f, true, 900, 1300, 160, false),
            Spec("يمين", home, 38f, 0f, 2f, 1.05f, 1.52f, true, 900, 1300, 160, false),
        )
    }
}
