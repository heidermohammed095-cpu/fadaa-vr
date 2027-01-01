package com.fadaa.vr

import android.content.Context
import kotlin.math.abs
import kotlin.math.max

/**
 * كل صندوق VR يختلف. هذي الأرقام تُقاس مرة واحدة للصندوق الفعلي،
 * ثم تُحفظ. شاشة المعايرة داخل التطبيق تغيّرها مباشرة.
 *
 * كل المسافات بالمتر.
 */
data class LensProfile(
    /** العرض الفيزيائي للشاشة بالوضع الأفقي (الحافة الطويلة). */
    var screenWidthM: Float = 0.1636f,
    /** الارتفاع الفيزيائي للشاشة بالوضع الأفقي (الحافة القصيرة). */
    var screenHeightM: Float = 0.0781f,
    /** المسافة بين مركزي العدستين. */
    var lensSeparationM: Float = 0.064f,
    /** المسافة بين سطح الشاشة ومستوى العدسة. */
    var screenToLensM: Float = 0.042f,
    /** إزاحة مركز العدسة عموديًا عن منتصف الشاشة (+ لفوق). */
    var verticalLensOffsetM: Float = 0.0f,
    /** معاملا التشويه الشعاعي للعدسة. */
    var k1: Float = 0.34f,
    var k2: Float = 0.055f,
    /**
     * فرق التشويه بين القنوات اللونية. العدسة ترّكز الأحمر والأزرق
     * بمقدارين مختلفين قليلاً، فنصحّحه بالشيدر. صفر = إطفاء التصحيح.
     */
    var chroma: Float = 0.016f,
    /** المسافة بين عيني المستخدم. تختلف عن المسافة بين العدستين. */
    var ipdM: Float = 0.064f,
) {

    /** r_distorted = r * (1 + k1 r^2 + k2 r^4)، بوحدات ظل الزاوية. */
    fun distort(r: Float, kScale: Float): Float {
        val k1s = k1 * kScale
        val k2s = k2 * kScale
        val r2 = r * r
        return r * (1f + k1s * r2 + k2s * r2 * r2)
    }

    /**
     * العكس: عندنا نصف قطر على الشاشة، نريد نصف القطر قبل ما تشوّهه العدسة.
     * نحلّها بنيوتن — تتقارب بأقل من عشر دورات لهذا النوع من المعاملات.
     */
    fun distortInverse(rd: Float, kScale: Float): Float {
        if (rd < 1e-6f) return 0f
        var r = rd
        repeat(12) {
            val k1s = k1 * kScale
            val k2s = k2 * kScale
            val r2 = r * r
            val f = r * (1f + k1s * r2 + k2s * r2 * r2) - rd
            val df = 1f + 3f * k1s * r2 + 5f * k2s * r2 * r2
            if (abs(df) < 1e-9f) return r
            val step = f / df
            r -= step
            if (abs(step) < 1e-7f) return r
        }
        return r
    }

    /** مركز عدسة العين داخل إحداثيات الشاشة بالمتر، الأصل أسفل اليسار. */
    fun lensCenterM(eye: Int): Pair<Float, Float> {
        val half = lensSeparationM * 0.5f
        val x = screenWidthM * 0.5f + if (eye == EYE_LEFT) -half else half
        val y = screenHeightM * 0.5f + verticalLensOffsetM
        return x to y
    }

    /**
     * حدود مخروط الرؤية لعين واحدة بوحدات ظل الزاوية، بعد فك التشويه.
     * ليست متماثلة، لأن مركز العدسة ليس بمنتصف نصف الشاشة.
     * الترتيب: left, right, bottom, top
     */
    fun eyeFovTan(eye: Int): FloatArray {
        val (cx, cy) = lensCenterM(eye)
        val vx0 = if (eye == EYE_LEFT) 0f else screenWidthM * 0.5f
        val vx1 = vx0 + screenWidthM * 0.5f
        val vy0 = 0f
        val vy1 = screenHeightM

        // أركان النافذة بوحدات ظل الزاوية كما تراها العدسة (مشوّهة).
        val l = (vx0 - cx) / screenToLensM
        val r = (vx1 - cx) / screenToLensM
        val b = (vy0 - cy) / screenToLensM
        val t = (vy1 - cy) / screenToLensM

        // نفك التشويه عن كل حافة على محورها.
        return floatArrayOf(
            -distortInverse(abs(l), 1f),
            distortInverse(abs(r), 1f),
            -distortInverse(abs(b), 1f),
            distortInverse(abs(t), 1f),
        )
    }

    fun maxFovTan(): Float {
        var m = 0f
        for (eye in intArrayOf(EYE_LEFT, EYE_RIGHT)) {
            for (v in eyeFovTan(eye)) m = max(m, abs(v))
        }
        return m
    }

    fun save(ctx: Context) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().apply {
            putFloat("screenWidthM", screenWidthM)
            putFloat("screenHeightM", screenHeightM)
            putFloat("lensSeparationM", lensSeparationM)
            putFloat("screenToLensM", screenToLensM)
            putFloat("verticalLensOffsetM", verticalLensOffsetM)
            putFloat("k1", k1)
            putFloat("k2", k2)
            putFloat("chroma", chroma)
            putFloat("ipdM", ipdM)
        }.apply()
    }

    companion object {
        const val EYE_LEFT = 0
        const val EYE_RIGHT = 1
        private const val PREFS = "lens_profile"

        fun load(ctx: Context): LensProfile {
            val p = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val d = LensProfile()
            if (!p.contains("k1")) return d
            return LensProfile(
                screenWidthM = p.getFloat("screenWidthM", d.screenWidthM),
                screenHeightM = p.getFloat("screenHeightM", d.screenHeightM),
                lensSeparationM = p.getFloat("lensSeparationM", d.lensSeparationM),
                screenToLensM = p.getFloat("screenToLensM", d.screenToLensM),
                verticalLensOffsetM = p.getFloat("verticalLensOffsetM", d.verticalLensOffsetM),
                k1 = p.getFloat("k1", d.k1),
                k2 = p.getFloat("k2", d.k2),
                chroma = p.getFloat("chroma", d.chroma),
                ipdM = p.getFloat("ipdM", d.ipdM),
            )
        }
    }
}
