package com.fadaa.vr

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.SystemClock
import android.view.MotionEvent
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.sqrt

class VrRenderer(
    private val headTracker: HeadTracker,
    var profile: LensProfile,
    private val panelsProvider: () -> List<Panel>,
    private val onNeedAttach: (WebSurface) -> Unit,
    private val requestRender: () -> Unit,
    private val passthrough: CameraPassthrough? = null,
) : GLSurfaceView.Renderer {

    private var panelProgram = 0
    private var solidProgram = 0
    private var distortProgram = 0
    private var passProgram = 0
    private var quadVbo = 0

    /** الواقع المختلط: خلفية الكاميرا بدل الأسود. */
    @Volatile var passthroughEnabled = true

    /** تعتيم بسيط لصورة الغرفة حتى يبان النص فوقها. */
    @Volatile var passthroughDim = 0.85f

    private var screenW = 0
    private var screenH = 0

    private val eyeTargets = arrayOfNulls<RenderTarget>(2)
    private val meshes = arrayOfNulls<DistortionMesh>(2)

    private val headView = FloatArray(16)
    private val eyeView = FloatArray(16)
    private val eyeOffset = FloatArray(16)
    private val proj = FloatArray(16)
    private val mvp = FloatArray(16)

    private var reticleVbo = 0

    /** مقياس جودة الرسم — ينزل تلقائيًا لما يسخن الجهاز. */
    @Volatile var qualityScale = 1.0f
    private var builtScale = -1f

    /** اللوح اللي يصوّب عليه المؤشر حاليًا. */
    @Volatile var focusedPanel: Panel? = null
        private set
    @Volatile var focusedU = 0f
        private set
    @Volatile var focusedV = 0f
        private set
    private var hitPoint: Panel.Hit? = null

    /** الضغط بالنظر الثابت — خطة بديلة لمن ما عنده ريموت. */
    var dwellEnabled = true
    private var dwellStart = 0L
    private var dwellU = 0f
    private var dwellV = 0f
    private var dwellFired = false

    @Volatile var profileDirty = false

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        panelProgram = GlUtil.program(Shaders.PANEL_VS, Shaders.PANEL_FS)
        solidProgram = GlUtil.program(Shaders.SOLID_VS, Shaders.SOLID_FS)
        distortProgram = GlUtil.program(Shaders.DISTORT_VS, Shaders.DISTORT_FS)
        passProgram = GlUtil.program(Shaders.PASSTHROUGH_VS, Shaders.PASSTHROUGH_FS)

        quadVbo = makeQuadVbo()
        passthrough?.createGl { requestRender() }

        reticleVbo = makeRingVbo(0.009f, RING_POINTS)

        // نحضّر نسيج كل نافذة هنا، ثم نطلب ربطها بالخيط الرئيسي.
        for (p in panelsProvider()) {
            val w = p.web ?: continue
            if (w.textureId == 0) {
                w.createGl { requestRender() }
                onNeedAttach(w)
            }
            p.markDirty()
        }
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        screenW = width
        screenH = height
        rebuildTargets()
    }

    private fun rebuildTargets() {
        if (screenW == 0 || screenH == 0) return
        val eyeW = ((screenW / 2) * qualityScale).toInt().coerceAtLeast(320)
        val eyeH = (screenH * qualityScale).toInt().coerceAtLeast(240)

        for (i in 0..1) {
            eyeTargets[i]?.release()
            eyeTargets[i] = RenderTarget(eyeW, eyeH).also { it.create() }
            meshes[i]?.release()
            meshes[i] = DistortionMesh(i, profile).also { it.build() }
        }
        builtScale = qualityScale
    }

    override fun onDrawFrame(gl: GL10?) {
        if (profileDirty) {
            profileDirty = false
            for (i in 0..1) {
                meshes[i]?.release()
                meshes[i] = DistortionMesh(i, profile).also { it.build() }
            }
        }
        if (abs(builtScale - qualityScale) > 0.001f) rebuildTargets()

        val panels = panelsProvider()

        // أي نافذة رسمت نفسها من جديد، نسحب صورتها.
        for (p in panels) p.web?.updateTexture()

        // نقرأ وضعية الراس هنا بالذات — بآخر لحظة قبل الرسم.
        headTracker.getHeadView(headView)

        // صورة الغرفة تُسحب مرة وحدة وتُرسم للعينين.
        val showRoom = passthroughEnabled && passthrough != null && passthrough.isRunning
        val texMatrix = if (showRoom) passthrough!!.updateTexture() else null

        for (eye in 0..1) {
            val target = eyeTargets[eye] ?: continue
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.framebuffer)
            GLES30.glViewport(0, 0, target.width, target.height)
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

            if (texMatrix != null) drawRoom(texMatrix, target.width, target.height)

            val fov = profile.eyeFovTan(eye)
            Matrix.frustumM(
                proj, 0,
                fov[0] * NEAR, fov[1] * NEAR,
                fov[2] * NEAR, fov[3] * NEAR,
                NEAR, FAR
            )

            // إزاحة العين: نصف المسافة بين العينين يمين أو يسار.
            val dx = if (eye == LensProfile.EYE_LEFT) profile.ipdM * 0.5f else -profile.ipdM * 0.5f
            Matrix.setIdentityM(eyeOffset, 0)
            Matrix.translateM(eyeOffset, 0, dx, 0f, 0f)
            Matrix.multiplyMM(eyeView, 0, eyeOffset, 0, headView, 0)

            for (p in panels) {
                if (p.headLocked) {
                    Matrix.multiplyMM(mvp, 0, proj, 0, eyeOffset, 0)
                } else {
                    Matrix.multiplyMM(mvp, 0, proj, 0, eyeView, 0)
                }
                p.draw(panelProgram, mvp)
            }

            drawReticle(eye)
        }

        // تمريرة تصحيح العدسات على الشاشة الحقيقية.
        GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
        GLES30.glViewport(0, 0, screenW, screenH)
        GLES30.glClearColor(0f, 0f, 0f, 1f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)

        GLES30.glUseProgram(distortProgram)
        for (eye in 0..1) {
            val target = eyeTargets[eye] ?: continue
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, target.colorTexture)
            GLES30.glUniform1i(GLES30.glGetUniformLocation(distortProgram, "uTex"), 0)
            meshes[eye]?.draw(distortProgram)
        }
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)

        // بعد الرسم نحدّث التصويب للإطار الجاي.
        updatePointer(panels)
    }

    // ---------- المؤشر ----------

    private fun updatePointer(panels: List<Panel>) {
        // اتجاه النظر بإحداثيات المشهد: العمود الثالث من معكوس مصفوفة النظر.
        val fx = -headView[2]
        val fy = -headView[6]
        val fz = -headView[10]

        var best: Panel? = null
        var bestHit: Panel.Hit? = null
        for (p in panels) {
            if (p.headLocked) continue
            val h = p.raycast(0f, 0f, 0f, fx, fy, fz) ?: continue
            if (bestHit == null || h.t < bestHit!!.t) {
                best = p; bestHit = h
            }
        }

        focusedPanel = best
        hitPoint = bestHit
        if (bestHit != null) {
            focusedU = bestHit!!.u
            focusedV = bestHit!!.v
        }

        if (!dwellEnabled) return
        val now = SystemClock.uptimeMillis()
        if (best == null) {
            dwellStart = 0L; dwellFired = false; return
        }
        val moved = sqrt(
            (focusedU - dwellU) * (focusedU - dwellU) +
                (focusedV - dwellV) * (focusedV - dwellV)
        )
        if (dwellStart == 0L || moved > DWELL_TOLERANCE) {
            dwellStart = now; dwellU = focusedU; dwellV = focusedV; dwellFired = false
            return
        }
        if (!dwellFired && now - dwellStart > DWELL_MS) {
            dwellFired = true
            click()
        }
    }

    fun click() {
        val p = focusedPanel ?: return
        val w = p.web ?: return
        w.sendTouch(MotionEvent.ACTION_DOWN, focusedU, focusedV)
        w.sendTouch(MotionEvent.ACTION_UP, focusedU, focusedV)
    }

    /**
     * خلفية الغرفة الحقيقية.
     * نرسمها بدون اختبار عمق حتى تقعد خلف كل شي، ونقصّ الصورة
     * بدل ما نمططها حتى ما تنشوه نسب الغرفة.
     */
    private fun drawRoom(texMatrix: FloatArray, vw: Int, vh: Int) {
        val p = passthrough ?: return
        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthMask(false)
        GLES30.glUseProgram(passProgram)

        GLES30.glUniformMatrix4fv(
            GLES30.glGetUniformLocation(passProgram, "uTexMatrix"), 1, false, texMatrix, 0
        )
        GLES30.glUniform1f(
            GLES30.glGetUniformLocation(passProgram, "uDim"), passthroughDim
        )
        // الكاميرا عريضة والعين شبه مربعة، فنقصّ من العرض.
        val camAspect = 16f / 9f
        val eyeAspect = vw.toFloat() / vh.toFloat()
        val sx: Float
        val sy: Float
        if (eyeAspect < camAspect) {
            sx = eyeAspect / camAspect; sy = 1f
        } else {
            sx = 1f; sy = camAspect / eyeAspect
        }
        GLES30.glUniform2f(GLES30.glGetUniformLocation(passProgram, "uScale"), sx, sy)

        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(android.opengl.GLES11Ext.GL_TEXTURE_EXTERNAL_OES, p.textureId)
        GLES30.glUniform1i(GLES30.glGetUniformLocation(passProgram, "uTex"), 0)

        val stride = 4 * 4
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, quadVbo)
        val aPos = GLES30.glGetAttribLocation(passProgram, "aPos")
        val aUv = GLES30.glGetAttribLocation(passProgram, "aUv")
        GLES30.glEnableVertexAttribArray(aPos)
        GLES30.glVertexAttribPointer(aPos, 2, GLES30.GL_FLOAT, false, stride, 0)
        GLES30.glEnableVertexAttribArray(aUv)
        GLES30.glVertexAttribPointer(aUv, 2, GLES30.GL_FLOAT, false, stride, 2 * 4)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glDisableVertexAttribArray(aPos)
        GLES30.glDisableVertexAttribArray(aUv)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)

        GLES30.glDepthMask(true)
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
    }

    private fun makeQuadVbo(): Int {
        val data = floatArrayOf(
            -1f, -1f, 0f, 0f,
            1f, -1f, 1f, 0f,
            -1f, 1f, 0f, 1f,
            1f, 1f, 1f, 1f,
        )
        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[0])
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER, data.size * 4,
            GlUtil.floatBuffer(data), GLES30.GL_STATIC_DRAW
        )
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        return ids[0]
    }

    private fun drawReticle(eye: Int) {
        GLES30.glUseProgram(solidProgram)
        // المؤشر مربوط بالعين: الإسقاط وحده يكفي.
        GLES30.glUniformMatrix4fv(
            GLES30.glGetUniformLocation(solidProgram, "uMvp"), 1, false, proj, 0
        )
        GLES30.glUniform4f(
            GLES30.glGetUniformLocation(solidProgram, "uColor"), 1f, 1f, 1f, 0.85f
        )
        val aPos = GLES30.glGetAttribLocation(solidProgram, "aPos")
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, reticleVbo)
        GLES30.glEnableVertexAttribArray(aPos)
        GLES30.glVertexAttribPointer(aPos, 3, GLES30.GL_FLOAT, false, 0, 0)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_FAN, 0, RING_POINTS + 2)
        GLES30.glDisableVertexAttribArray(aPos)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun makeRingVbo(radius: Float, points: Int): Int {
        // قرص صغير على بعد ثابت أمام العين.
        val z = -1.4f
        val data = FloatArray((points + 2) * 3)
        data[0] = 0f; data[1] = 0f; data[2] = z
        for (i in 0..points) {
            val a = (i.toFloat() / points) * 2.0 * Math.PI
            data[(i + 1) * 3] = (radius * Math.cos(a)).toFloat()
            data[(i + 1) * 3 + 1] = (radius * Math.sin(a)).toFloat()
            data[(i + 1) * 3 + 2] = z
        }
        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, ids[0])
        GLES30.glBufferData(
            GLES30.GL_ARRAY_BUFFER, data.size * 4,
            GlUtil.floatBuffer(data), GLES30.GL_STATIC_DRAW
        )
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
        return ids[0]
    }

    companion object {
        private const val NEAR = 0.1f
        private const val FAR = 100f
        private const val RING_POINTS = 24
        private const val DWELL_MS = 800L
        private const val DWELL_TOLERANCE = 0.02f
    }
}
