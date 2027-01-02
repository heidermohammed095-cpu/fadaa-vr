package com.fadaa.vr

import android.opengl.GLES30
import android.opengl.Matrix
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * شعاع من راس المستخدم (الأصل) باتجاه معيّن.
 * كل الأشعة تبدي من الأصل لأننا نتتبع دوران الراس فقط، مو مكانه.
 */
class Ray(
    val ox: Float, val oy: Float, val oz: Float,
    dxIn: Float, dyIn: Float, dzIn: Float,
) {
    val dx: Float
    val dy: Float
    val dz: Float

    init {
        val l = sqrt(dxIn * dxIn + dyIn * dyIn + dzIn * dzIn).coerceAtLeast(1e-6f)
        dx = dxIn / l; dy = dyIn / l; dz = dzIn / l
    }

    /** الالتفاف بالدرجات: موجب = يمين. */
    val yawDeg: Float get() = Math.toDegrees(atan2(dx.toDouble(), (-dz).toDouble())).toFloat()

    /** الميلان بالدرجات: موجب = فوق. */
    val pitchDeg: Float
        get() = Math.toDegrees(atan2(dy.toDouble(), sqrt((dx * dx + dz * dz).toDouble()))).toFloat()

    fun angleTo(o: Ray): Float {
        val d = (dx * o.dx + dy * o.dy + dz * o.dz).coerceIn(-1f, 1f)
        return Math.toDegrees(kotlin.math.acos(d).toDouble()).toFloat()
    }

    companion object {
        /** شعاع من اتجاه بإحداثيات العين، محوّل للعالم بمعكوس مصفوفة النظر. */
        fun fromEye(invView: FloatArray, ex: Float, ey: Float, ez: Float): Ray {
            val v = floatArrayOf(ex, ey, ez, 0f)
            val w = FloatArray(4)
            Matrix.multiplyMV(w, 0, invView, 0, v, 0)
            // الأصل = مكان الراس بالغرفة (صفر إذا نتتبع الاتجاه بس)
            return Ray(invView[12], invView[13], invView[14], w[0], w[1], w[2])
        }
    }
}

/** نتيجة تقاطع: المسافة على الشعاع، وإحداثيات السطح (u يمين، v فوق). */
class SurfaceHit(val t: Float, val u: Float, val v: Float, val lx: Float, val ly: Float)

/**
 * شبكة سطح بإحداثيات محلية: المركز عند الأصل، الوجه باتجاه +Z (نحو المستخدم).
 *
 * الانحناء: صفر = مسطّح، واحد = قطعة من أسطوانة مركزها المستخدم، فكل
 * نقطة من النافذة تبعد نفس المسافة عن العين.
 */
class PanelMesh {
    private var vbo = 0
    private var cols = 1
    private var bw = -1f
    private var bh = -1f
    private var bc = -1f
    private var br = -1f
    private var dirty = true

    /** نسخة على المعالج حتى نحسب التقاطع بدون ما نقرأ من كرت الشاشة. */
    private var xs = FloatArray(0)
    private var zs = FloatArray(0)

    var width = 1f; private set
    var height = 1f; private set

    fun set(w: Float, h: Float, curve: Float, radius: Float) {
        if (abs(w - bw) < 1e-4f && abs(h - bh) < 1e-4f &&
            abs(curve - bc) < 1e-3f && abs(radius - br) < 1e-3f
        ) return
        bw = w; bh = h; bc = curve; br = radius
        width = w; height = h
        cols = if (curve < 0.01f) 1 else 32
        xs = FloatArray(cols + 1)
        zs = FloatArray(cols + 1)
        val r = radius.coerceAtLeast(0.3f)
        for (i in 0..cols) {
            val s = i.toFloat() / cols - 0.5f
            val phi = s * w / r
            val xc = r * sin(phi)
            val zc = r * (1f - cos(phi))
            xs[i] = s * w + (xc - s * w) * curve
            zs[i] = zc * curve
        }
        dirty = true
    }

    /** يرفع الرؤوس لكرت الشاشة إذا تغيّر الشكل. خيط الرسم فقط. */
    fun bind(): Int {
        if (vbo == 0) {
            val ids = IntArray(1)
            GLES30.glGenBuffers(1, ids, 0)
            vbo = ids[0]
        }
        if (dirty) {
            dirty = false
            val data = FloatArray((cols + 1) * 2 * 5)
            var p = 0
            for (i in 0..cols) {
                val u = i.toFloat() / cols
                // الأسفل ثم الأعلى — شريط مثلثات.
                data[p++] = xs[i]; data[p++] = -bh * 0.5f; data[p++] = zs[i]; data[p++] = u; data[p++] = 0f
                data[p++] = xs[i]; data[p++] = bh * 0.5f; data[p++] = zs[i]; data[p++] = u; data[p++] = 1f
            }
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
            GLES30.glBufferData(
                GLES30.GL_ARRAY_BUFFER, data.size * 4,
                GlUtil.floatBuffer(data), GLES30.GL_DYNAMIC_DRAW
            )
        } else {
            GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        }
        return (cols + 1) * 2
    }

    fun release() {
        if (vbo != 0) GLES30.glDeleteBuffers(1, intArrayOf(vbo), 0)
        vbo = 0
        dirty = true
    }

    /** تقاطع شعاع محلي مع السطح. */
    fun raycastLocal(o: FloatArray, d: FloatArray): SurfaceHit? {
        if (cols == 1) {
            if (abs(d[2]) < 1e-6f) return null
            val t = -o[2] / d[2]
            if (t <= 0f) return null
            val x = o[0] + d[0] * t
            val y = o[1] + d[1] * t
            val u = x / bw + 0.5f
            val v = y / bh + 0.5f
            if (u < 0f || u > 1f || v < 0f || v > 1f) return null
            return SurfaceHit(t, u, v, x, y)
        }
        var best: SurfaceHit? = null
        for (i in 0 until cols) {
            // كل عمود مستطيل عمودي: نقطعه كمستوى بين الحافتين.
            val x0 = xs[i]; val z0 = zs[i]; val x1 = xs[i + 1]; val z1 = zs[i + 1]
            // العمود: P = A + s*(B-A) + y*Y ، s∈[0,1]
            val ex = x1 - x0; val ez = z1 - z0
            // نحل: o + t d = (x0 + s ex, y, z0 + s ez)
            // من x و z: t*dx - s*ex = x0 - ox ; t*dz - s*ez = z0 - oz
            val det = d[0] * (-ez) - (-ex) * d[2]
            if (abs(det) < 1e-9f) continue
            val rx = x0 - o[0]; val rz = z0 - o[2]
            val t = (rx * (-ez) - (-ex) * rz) / det
            val s = (d[0] * rz - d[2] * rx) / det
            if (t <= 0f || s < 0f || s > 1f) continue
            val y = o[1] + d[1] * t
            val v = y / bh + 0.5f
            if (v < 0f || v > 1f) continue
            if (best == null || t < best.t) {
                val u = (i + s) / cols
                best = SurfaceHit(t, u, v, x0 + s * ex, y)
            }
        }
        return best
    }

    /**
     * إسقاط على مستوى السطح حتى لو الشعاع طلع برّاه — نحتاجه للسحب،
     * لأن الإصبع يطلع من حافة النافذة وهو بعده ضاغط.
     */
    fun projectLocal(o: FloatArray, d: FloatArray): SurfaceHit? {
        if (abs(d[2]) < 1e-6f) return null
        val t = -o[2] / d[2]
        if (t <= 0f) return null
        val x = o[0] + d[0] * t
        val y = o[1] + d[1] * t
        return SurfaceHit(t, x / bw + 0.5f, y / bh + 0.5f, x, y)
    }
}

/**
 * سطح موضوع حول المستخدم: التفاف، ميلان، مسافة، وإزاحة محلية.
 * كل شي بالعالم — النوافذ، أشرطتها، القائمة، الكيبورد — ينوصف بهذا.
 */
class Placed {
    var yaw = 0f
    var pitch = 0f
    var dist = 1.6f
    var offX = 0f
    var offY = 0f
    var offZ = 0f
    var width = 1f
    var height = 1f
    var curve = 0f
    var visible = true

    /** مركز الدوران بالغرفة (مكان راسك وقت ما انحطت النافذة). */
    var cx = 0f
    var cy = 0f
    var cz = 0f

    /** مثبّت بالراس: يتحرك ويّا النظر، مثل زر القائمة الصغير. */
    var headLocked = false

    val model = FloatArray(16)
    private val inv = FloatArray(16)
    val mesh = PanelMesh()

    private val tmpA = FloatArray(16)
    private val tmpB = FloatArray(16)
    private val o4 = FloatArray(4)
    private val d4 = FloatArray(4)
    private val lo = FloatArray(4)
    private val ld = FloatArray(4)

    fun update(invHead: FloatArray) {
        mesh.set(width, height, curve, dist)
        Matrix.setIdentityM(tmpA, 0)
        Matrix.translateM(tmpA, 0, cx, cy, cz)
        Matrix.rotateM(tmpA, 0, -yaw, 0f, 1f, 0f)
        Matrix.setRotateM(tmpB, 0, pitch, 1f, 0f, 0f)
        Matrix.multiplyMM(model, 0, tmpA, 0, tmpB, 0)
        Matrix.translateM(model, 0, offX, offY, -dist + offZ)
        if (headLocked) {
            System.arraycopy(model, 0, tmpA, 0, 16)
            Matrix.multiplyMM(model, 0, invHead, 0, tmpA, 0)
        }
        Matrix.invertM(inv, 0, model, 0)
    }

    private fun toLocal(r: Ray) {
        o4[0] = r.ox; o4[1] = r.oy; o4[2] = r.oz; o4[3] = 1f
        d4[0] = r.dx; d4[1] = r.dy; d4[2] = r.dz; d4[3] = 0f
        Matrix.multiplyMV(lo, 0, inv, 0, o4, 0)
        Matrix.multiplyMV(ld, 0, inv, 0, d4, 0)
    }

    fun raycast(r: Ray): SurfaceHit? {
        if (!visible) return null
        toLocal(r)
        return mesh.raycastLocal(lo, ld)
    }

    fun project(r: Ray): SurfaceHit? {
        toLocal(r)
        return mesh.projectLocal(lo, ld)
    }

    /** نقطة بالعالم من إحداثيات محلية — نستخدمها لرسم المؤشر على السطح. */
    fun worldPoint(lx: Float, ly: Float, lz: Float, out: FloatArray) {
        val p = floatArrayOf(lx, ly, lz, 1f)
        Matrix.multiplyMV(out, 0, model, 0, p, 0)
    }
}

object Geo {
    /** زاوية عرض سطح بالدرجات من مسافة معيّنة. */
    fun angularWidth(w: Float, d: Float): Float =
        Math.toDegrees(2.0 * atan2((w * 0.5f).toDouble(), d.toDouble())).toFloat()

    fun wrapDeg(a: Float): Float {
        var x = a
        while (x > 180f) x -= 360f
        while (x < -180f) x += 360f
        return x
    }
}
