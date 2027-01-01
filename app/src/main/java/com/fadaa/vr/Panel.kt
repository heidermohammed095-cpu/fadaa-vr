package com.fadaa.vr

import android.opengl.GLES30
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * لوح نافذة داخل المشهد.
 *
 * المستخدم بالمركز دائمًا — ما عدنا تتبع موقع، فاللوح ينوضع بزاوية
 * التفاف وميلان وبعد. اللوح المنحني يخلّي كل نقطة على نفس البعد من
 * العين، وهذا اللي يخلّي النص واضح بالحواف مثل المركز.
 */
class Panel(
    var yawDeg: Float,
    var pitchDeg: Float,
    var distanceM: Float,
    var widthM: Float,
    var heightM: Float,
    var curved: Boolean = true,
) {
    /** 0 = مثبّتة بالفضاء، 1 = مربوطة بالراس. */
    var headLocked: Boolean = false

    var brightness: Float = 1.0f
    var contrast: Float = 1.0f

    /** محتوى الويب — يُربط من PanelManager. */
    var web: WebSurface? = null

    private var positions = FloatArray(0)
    private var uvs = FloatArray(0)
    private var indices = ShortArray(0)

    private var vbo = 0
    private var ibo = 0
    private var indexCount = 0
    private var dirty = true

    private val mvp = FloatArray(16)

    fun markDirty() { dirty = true }

    /** يبني هندسة اللوح بإحداثيات المشهد. */
    private fun rebuildGeometry() {
        val cols = if (curved) SEGMENTS else 1
        val rows = 1
        val vertCount = (cols + 1) * (rows + 1)

        positions = FloatArray(vertCount * 3)
        uvs = FloatArray(vertCount * 2)

        val yaw0 = Math.toRadians(yawDeg.toDouble()).toFloat()
        val pitch0 = Math.toRadians(pitchDeg.toDouble()).toFloat()
        val angularWidth = widthM / distanceM

        var p = 0
        var t = 0
        for (j in 0..rows) {
            val v = j.toFloat() / rows
            val hy = (v - 0.5f) * heightM
            for (i in 0..cols) {
                val u = i.toFloat() / cols

                val x: Float
                val y: Float
                val z: Float
                if (curved) {
                    val phi = yaw0 + (u - 0.5f) * angularWidth
                    x = distanceM * sin(phi)
                    y = hy
                    z = -distanceM * cos(phi)
                } else {
                    val hx = (u - 0.5f) * widthM
                    x = distanceM * sin(yaw0) + hx * cos(yaw0)
                    y = hy
                    z = -distanceM * cos(yaw0) + hx * sin(yaw0)
                }

                // ميلان حول محور X.
                val cy = cos(pitch0); val sy = sin(pitch0)
                val ry = y * cy - z * sy
                val rz = y * sy + z * cy

                positions[p++] = x
                positions[p++] = ry
                positions[p++] = rz

                // النسيج جاي من SurfaceTexture، أصله أعلى اليسار، فنقلب V.
                uvs[t++] = u
                uvs[t++] = 1f - v
            }
        }

        val idx = ShortArray(cols * rows * 6)
        var q = 0
        for (j in 0 until rows) {
            for (i in 0 until cols) {
                val a = (j * (cols + 1) + i).toShort()
                val b = (j * (cols + 1) + i + 1).toShort()
                val c = ((j + 1) * (cols + 1) + i).toShort()
                val d = ((j + 1) * (cols + 1) + i + 1).toShort()
                idx[q++] = a; idx[q++] = c; idx[q++] = b
                idx[q++] = b; idx[q++] = c; idx[q++] = d
            }
        }
        indices = idx
        indexCount = idx.size

        // رفع البيانات: موقع ثلاثي + إحداثي نسيج = خمسة عوامات.
        val interleaved = FloatArray(vertCount * 5)
        for (k in 0 until vertCount) {
            interleaved[k * 5] = positions[k * 3]
            interleaved[k * 5 + 1] = positions[k * 3 + 1]
            interleaved[k * 5 + 2] = positions[k * 3 + 2]
            interleaved[k * 5 + 3] = uvs[k * 2]
            interleaved[k * 5 + 4] = uvs[k * 2 + 1]
        }

        if (vbo == 0) {
            val ids = IntArray(2)
            GLES30.glGenBuffers(2, ids, 0)
            vbo = ids[0]; ibo = ids[1]
        }
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER, interleaved.size * 4,
            GlUtil.floatBuffer(interleaved), GLES30.GL_STATIC_DRAW
        )
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo)
        GLES30.glBufferData(
            GLES30.GL_ELEMENT_ARRAY_BUFFER, idx.size * 2,
            GlUtil.shortBuffer(idx), GLES30.GL_STATIC_DRAW
        )
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)

        dirty = false
    }

    /**
     * [mvp] تُحسب بالراسم: للّوح المثبّت بالفضاء = إسقاط × نظر،
     * وللّوح المربوط بالراس = إسقاط × إزاحة العين فقط.
     */
    fun draw(program: Int, mvpIn: FloatArray) {
        if (dirty) rebuildGeometry()
        val w = web ?: return
        System.arraycopy(mvpIn, 0, mvp, 0, 16)

        GLES30.glUseProgram(program)
        GLES30.glUniformMatrix4fv(
            GLES30.glGetUniformLocation(program, "uMvp"), 1, false, mvp, 0
        )
        GLES30.glUniform1f(
            GLES30.glGetUniformLocation(program, "uBrightness"), brightness
        )
        GLES30.glUniform1f(
            GLES30.glGetUniformLocation(program, "uContrast"), contrast
        )

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES, w.textureId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(program, "uTex"), 0)

        val stride = 5 * 4
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo)
        val aPos = GLES30.glGetAttribLocation(program, "aPos")
        val aUv = GLES30.glGetAttribLocation(program, "aUv")
        GLES30.glEnableVertexAttribArray(aPos)
        GLES30.glVertexAttribPointer(aPos, 3, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(aUv)
        GLES30.glVertexAttribPointer(aUv, 2, GLES30.GL_FLOAT, false, stride, 3 * 4)

        GLES30.glDrawElements(GLES30.GL_TRIANGLES, indexCount, GLES30.GL_UNSIGNED_SHORT, 0)

        GLES30.glDisableVertexAttribArray(aPos)
        GLES30.glDisableVertexAttribArray(aUv)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    /**
     * تقاطع شعاع المؤشر مع اللوح.
     * نرجّع إحداثي النسيج ونقطة الاصطدام، أو null إذا ما ضرب.
     */
    fun raycast(ox: Float, oy: Float, oz: Float, dx: Float, dy: Float, dz: Float): Hit? {
        if (dirty) return null
        var best: Hit? = null
        var i = 0
        while (i < indices.size) {
            val i0 = indices[i].toInt(); val i1 = indices[i + 1].toInt(); val i2 = indices[i + 2].toInt()
            val h = triangleHit(ox, oy, oz, dx, dy, dz, i0, i1, i2)
            if (h != null && (best == null || h.t < best!!.t)) best = h
            i += 3
        }
        return best
    }

    private fun triangleHit(
        ox: Float, oy: Float, oz: Float,
        dx: Float, dy: Float, dz: Float,
        i0: Int, i1: Int, i2: Int,
    ): Hit? {
        val ax = positions[i0 * 3]; val ay = positions[i0 * 3 + 1]; val az = positions[i0 * 3 + 2]
        val bx = positions[i1 * 3]; val by = positions[i1 * 3 + 1]; val bz = positions[i1 * 3 + 2]
        val cx = positions[i2 * 3]; val cy = positions[i2 * 3 + 1]; val cz = positions[i2 * 3 + 2]

        val e1x = bx - ax; val e1y = by - ay; val e1z = bz - az
        val e2x = cx - ax; val e2y = cy - ay; val e2z = cz - az

        val px = dy * e2z - dz * e2y
        val py = dz * e2x - dx * e2z
        val pz = dx * e2y - dy * e2x
        val det = e1x * px + e1y * py + e1z * pz
        if (det > -1e-7f && det < 1e-7f) return null
        val inv = 1f / det

        val tx = ox - ax; val ty = oy - ay; val tz = oz - az
        val u = (tx * px + ty * py + tz * pz) * inv
        if (u < 0f || u > 1f) return null

        val qx = ty * e1z - tz * e1y
        val qy = tz * e1x - tx * e1z
        val qz = tx * e1y - ty * e1x
        val v = (dx * qx + dy * qy + dz * qz) * inv
        if (v < 0f || u + v > 1f) return null

        val t = (e2x * qx + e2y * qy + e2z * qz) * inv
        if (t <= 0f) return null

        val w = 1f - u - v
        val su = w * uvs[i0 * 2] + u * uvs[i1 * 2] + v * uvs[i2 * 2]
        val sv = w * uvs[i0 * 2 + 1] + u * uvs[i1 * 2 + 1] + v * uvs[i2 * 2 + 1]
        return Hit(t, su, sv, ox + dx * t, oy + dy * t, oz + dz * t)
    }

    fun release() {
        if (vbo != 0) GLES30.glDeleteBuffers(1, intArrayOf(vbo), 0)
        if (ibo != 0) GLES30.glDeleteBuffers(1, intArrayOf(ibo), 0)
        vbo = 0; ibo = 0
    }

    data class Hit(
        val t: Float,
        val u: Float,
        val v: Float,
        val x: Float,
        val y: Float,
        val z: Float,
    )

    companion object {
        private const val SEGMENTS = 24

        fun distance(x: Float, y: Float, z: Float) = sqrt(x * x + y * y + z * z)
    }
}
