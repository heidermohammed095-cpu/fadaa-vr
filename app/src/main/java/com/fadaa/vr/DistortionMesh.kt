package com.fadaa.vr

import android.opengl.GLES30
import kotlin.math.sqrt

/**
 * شبكة تصحيح العدسات لعين واحدة.
 *
 * نمشي على مواقع الشاشة (اللي العين تشوفها عبر العدسة) ونحسب لكل
 * موقع أي نقطة من الصورة المرسومة لازم تنطبع هناك. يعني نفك التشويه،
 * مو نطبّقه — ولهذا نحتاج المعكوس العددي بـLensProfile.
 *
 * تُبنى مرة وحدة عند المعايرة، ثم ما تكلف شي بكل إطار.
 */
class DistortionMesh(private val eye: Int, private val profile: LensProfile) {

    private var vbo = 0
    private var ibo = 0
    private var indexCount = 0

    fun build() {
        release()

        val n = GRID
        val (cx, cy) = profile.lensCenterM(eye)
        val fov = profile.eyeFovTan(eye)
        val tanL = fov[0]; val tanR = fov[1]; val tanB = fov[2]; val tanT = fov[3]

        val halfW = profile.screenWidthM * 0.5f
        val vx0 = if (eye == LensProfile.EYE_LEFT) 0f else halfW

        // موقع (2) + ثلاث إحداثيات نسيج (6) = ثمانية عوامات للرأس.
        val verts = FloatArray((n + 1) * (n + 1) * 8)
        var p = 0

        val kScales = floatArrayOf(1f - profile.chroma, 1f, 1f + profile.chroma)

        for (j in 0..n) {
            val fy = j.toFloat() / n
            val sy = fy * profile.screenHeightM
            for (i in 0..n) {
                val fx = i.toFloat() / n
                val sx = vx0 + fx * halfW

                // إحداثيات ظل الزاوية كما تراها العين عبر العدسة.
                val dx = (sx - cx) / profile.screenToLensM
                val dy = (sy - cy) / profile.screenToLensM
                val rd = sqrt(dx * dx + dy * dy)

                // موقع الرأس بإحداثيات الجهاز الموحّدة لنصف الشاشة.
                verts[p++] = (sx / profile.screenWidthM) * 2f - 1f
                verts[p++] = (sy / profile.screenHeightM) * 2f - 1f

                for (k in kScales) {
                    val scale = if (rd < 1e-6f) 1f else profile.distortInverse(rd, k) / rd
                    val ux = dx * scale
                    val uy = dy * scale
                    verts[p++] = (ux - tanL) / (tanR - tanL)
                    verts[p++] = (uy - tanB) / (tanT - tanB)
                }
            }
        }

        val idx = ShortArray(n * n * 6)
        var q = 0
        for (j in 0 until n) {
            for (i in 0 until n) {
                val a = (j * (n + 1) + i).toShort()
                val b = (j * (n + 1) + i + 1).toShort()
                val c = ((j + 1) * (n + 1) + i).toShort()
                val d = ((j + 1) * (n + 1) + i + 1).toShort()
                idx[q++] = a; idx[q++] = c; idx[q++] = b
                idx[q++] = b; idx[q++] = c; idx[q++] = d
            }
        }
        indexCount = idx.size

        val ids = IntArray(2)
        GLES30.glGenBuffers(2, ids, 0)
        vbo = ids[0]; ibo = ids[1]

        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER, verts.size * 4,
            GlUtil.floatBuffer(verts), GLES30.GL_STATIC_DRAW
        )
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo)
        GLES30.glBufferData(
            GLES30.GL_ELEMENT_ARRAY_BUFFER, idx.size * 2,
            GlUtil.shortBuffer(idx), GLES30.GL_STATIC_DRAW
        )
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    fun draw(program: Int) {
        val stride = 8 * 4
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, vbo)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, ibo)

        val aPos = GLES30.glGetAttribLocation(program, "aPos")
        val aUvR = GLES30.glGetAttribLocation(program, "aUvR")
        val aUvG = GLES30.glGetAttribLocation(program, "aUvG")
        val aUvB = GLES30.glGetAttribLocation(program, "aUvB")

        GLES30.glEnableVertexAttribArray(aPos)
        GLES30.glVertexAttribPointer(aPos, 2, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(aUvR)
        GLES30.glVertexAttribPointer(aUvR, 2, GLES30.GL_FLOAT, false, stride, 2 * 4)
        GLES30.glEnableVertexAttribArray(aUvG)
        GLES30.glVertexAttribPointer(aUvG, 2, GLES30.GL_FLOAT, false, stride, 4 * 4)
        GLES30.glEnableVertexAttribArray(aUvB)
        GLES30.glVertexAttribPointer(aUvB, 2, GLES30.GL_FLOAT, false, stride, 6 * 4)

        GLES30.glDrawElements(GLES30.GL_TRIANGLES, indexCount, GLES30.GL_UNSIGNED_SHORT, 0)

        GLES30.glDisableVertexAttribArray(aPos)
        GLES30.glDisableVertexAttribArray(aUvR)
        GLES30.glDisableVertexAttribArray(aUvG)
        GLES30.glDisableVertexAttribArray(aUvB)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        GLES30.glBindBuffer(GLES30.GL_ELEMENT_ARRAY_BUFFER, 0)
    }

    fun release() {
        if (vbo != 0) GLES30.glDeleteBuffers(1, intArrayOf(vbo), 0)
        if (ibo != 0) GLES30.glDeleteBuffers(1, intArrayOf(ibo), 0)
        vbo = 0; ibo = 0; indexCount = 0
    }

    companion object {
        /** 40×40 أكثر من كافية — الفرق فوقها ما ينشاف. */
        private const val GRID = 40
    }
}
