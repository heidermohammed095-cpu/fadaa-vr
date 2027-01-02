package com.fadaa.vr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.opengl.GLES30
import android.opengl.GLUtils
import android.util.Log
import java.util.Random
import kotlin.math.cos
import kotlin.math.sin

/**
 * بيئة: صورة 360 (إذا انضافت وقت البناء) أو سماء مرسومة بالشيدر،
 * مع جزيئات (نار، ثلج) وصوت.
 */
class EnvInfo(
    val id: String,
    val name: String,
    /** رقم البيئة بشيدر السماء. */
    val proc: Int,
    val top: Int,
    val bottom: Int,
)

object Environments {
    val all = listOf(
        EnvInfo("room", "الغرفة", 0, 0xFF6B7A8F.toInt(), 0xFF2C333D.toInt()),
        EnvInfo("campfire", "ليل ونار", 1, 0xFF0B1230.toInt(), 0xFF7A2A08.toInt()),
        EnvInfo("desert", "صحراء", 2, 0xFF4B3A78.toInt(), 0xFFE0874A.toInt()),
        EnvInfo("snow", "ثلج", 3, 0xFFB8C4D2.toInt(), 0xFFF2F5F8.toInt()),
        EnvInfo("forest", "غابة", 4, 0xFF9FC6D6.toInt(), 0xFF2F5A2B.toInt()),
        EnvInfo("fog", "غابة ضباب", 5, 0xFFA7AEB0.toInt(), 0xFF3C4A3A.toInt()),
    )

    fun byId(id: String) = all.firstOrNull { it.id == id } ?: all[0]
}

/** صورة 360 من assets/env/<id>.jpg إذا موجودة. */
class Panorama(private val context: Context) {
    var textureId = 0; private set
    var loadedId: String? = null; private set

    @Volatile private var pending: Bitmap? = null
    @Volatile private var pendingId: String? = null
    private var requested: String? = null

    /** من خيط الرسم: يطلب صورة البيئة (تنقرأ بخيط ثاني). */
    fun request(id: String) {
        if (id == requested) return
        requested = id
        if (id == "room") return
        Thread {
            val bmp = try {
                context.assets.open("env/$id.jpg").use { BitmapFactory.decodeStream(it) }
            } catch (e: Exception) {
                null
            }
            if (bmp != null) { pending = bmp; pendingId = id } else {
                Log.i("FadaaEnv", "ما أكو صورة لـ $id — نستخدم السماء المرسومة")
            }
        }.start()
    }

    /** true إذا عندنا صورة مرفوعة للبيئة الحالية. */
    fun ready(id: String): Boolean {
        val p = pending
        if (p != null && pendingId == requested) {
            if (textureId == 0) {
                val ids = IntArray(1)
                GLES30.glGenTextures(1, ids, 0)
                textureId = ids[0]
            }
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, textureId)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MIN_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_MAG_FILTER, GLES30.GL_LINEAR)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_S, GLES30.GL_REPEAT)
            GLES30.glTexParameteri(GLES30.GL_TEXTURE_2D, GLES30.GL_TEXTURE_WRAP_T, GLES30.GL_CLAMP_TO_EDGE)
            GLUtils.texImage2D(GLES30.GL_TEXTURE_2D, 0, p, 0)
            p.recycle()
            loadedId = pendingId
            pending = null
        }
        return loadedId == id && textureId != 0
    }
}

/**
 * جزيئات: نار المخيم وشراراتها، أو ثلج نازل حوالينك.
 * كل جزيء: موقع (3) + لون (4) + حجم (1).
 */
class Particles {
    private val rnd = Random(7)
    private val n = 260
    private val px = FloatArray(n); private val py = FloatArray(n); private val pz = FloatArray(n)
    private val vx = FloatArray(n); private val vy = FloatArray(n); private val vz = FloatArray(n)
    private val age = FloatArray(n); private val life = FloatArray(n)
    private val kind = IntArray(n)
    private val data = FloatArray(n * 8)
    private var vbo = 0
    var count = 0; private set
    var additive = true; private set
    private var mode = -1

    // مكان النار: يمينك شوية وقدامك، على مستوى الأرض (الراس على ارتفاع 1.2 م تقريباً).
    val fireX = 0.9f; val fireY = -1.15f; val fireZ = -2.0f

    fun setMode(proc: Int) {
        if (proc == mode) return
        mode = proc
        for (i in 0 until n) spawn(i, true)
    }

    private fun spawn(i: Int, initial: Boolean) {
        when (mode) {
            1 -> {
                val ember = i % 7 == 0
                kind[i] = if (ember) 1 else 0
                val a = rnd.nextFloat() * 6.283f
                val r = rnd.nextFloat() * 0.16f
                px[i] = fireX + cos(a) * r; pz[i] = fireZ + sin(a) * r; py[i] = fireY + 0.02f
                vx[i] = (rnd.nextFloat() - 0.5f) * 0.08f
                vz[i] = (rnd.nextFloat() - 0.5f) * 0.08f
                vy[i] = if (ember) 0.5f + rnd.nextFloat() * 0.6f else 0.35f + rnd.nextFloat() * 0.35f
                life[i] = if (ember) 1.6f + rnd.nextFloat() * 1.4f else 0.5f + rnd.nextFloat() * 0.5f
                age[i] = if (initial) rnd.nextFloat() * life[i] else 0f
            }
            3 -> {
                kind[i] = 2
                val a = rnd.nextFloat() * 6.283f
                val r = 0.8f + rnd.nextFloat() * 6f
                px[i] = cos(a) * r; pz[i] = sin(a) * r
                py[i] = if (initial) -1.2f + rnd.nextFloat() * 5f else 3.8f
                vx[i] = (rnd.nextFloat() - 0.5f) * 0.15f; vz[i] = (rnd.nextFloat() - 0.5f) * 0.15f
                vy[i] = -(0.25f + rnd.nextFloat() * 0.3f)
                life[i] = 30f; age[i] = 0f
            }
            else -> { life[i] = 0f }
        }
    }

    fun update(dt: Float, timeS: Float) {
        if (mode != 1 && mode != 3) { count = 0; return }
        additive = mode == 1
        var p = 0
        for (i in 0 until n) {
            age[i] += dt
            if (mode == 3) {
                px[i] += (vx[i] + sin(timeS * 0.7f + i) * 0.05f) * dt
                py[i] += vy[i] * dt
                pz[i] += vz[i] * dt
                if (py[i] < -1.25f) spawn(i, false)
            } else {
                if (age[i] > life[i]) spawn(i, false)
                val sway = sin(timeS * 3f + i * 1.7f) * 0.12f
                px[i] += (vx[i] + sway * (if (kind[i] == 1) 1.5f else 0.5f)) * dt
                py[i] += vy[i] * dt
                pz[i] += vz[i] * dt
            }
            val t = (age[i] / life[i]).coerceIn(0f, 1f)
            data[p++] = px[i]; data[p++] = py[i]; data[p++] = pz[i]
            when (kind[i]) {
                0 -> { // لهب: أصفر → برتقالي → أحمر، يصغر ويختفي
                    val r = 1f; val g = 0.85f - 0.6f * t; val b = 0.35f - 0.33f * t
                    val a = (if (t < 0.15f) t / 0.15f else 1f - (t - 0.15f) / 0.85f) * 0.55f
                    data[p++] = r; data[p++] = g; data[p++] = b; data[p++] = a
                    data[p++] = 0.22f * (1f - 0.6f * t)
                }
                1 -> { // شرارة
                    data[p++] = 1f; data[p++] = 0.55f; data[p++] = 0.15f; data[p++] = (1f - t) * 0.9f
                    data[p++] = 0.025f
                }
                else -> { // ثلج
                    data[p++] = 1f; data[p++] = 1f; data[p++] = 1f; data[p++] = 0.85f
                    data[p++] = 0.035f
                }
            }
        }
        count = n
        if (vbo == 0) {
            val ids = IntArray(1); GLES30.glGenBuffers(1, ids, 0); vbo = ids[0]
        }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, data.size * 4, GlUtil.floatBuffer(data), GLES30.GL_STREAM_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    fun bind(): Boolean {
        if (vbo == 0 || count == 0) return false
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        return true
    }
}
