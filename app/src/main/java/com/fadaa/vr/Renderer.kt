package com.fadaa.vr

import android.opengl.GLES11Ext
import android.opengl.GLES30
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.SystemClock
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * الرسم: كل إطار نرسم المشهد مرتين (عين لكل نص) ثم نصحح تشويه
 * العدسات — أو مرة وحدة بوضع الشاشة.
 *
 * الترتيب: الخلفية (الكاميرا أو البيئة)، النوافذ من البعيد للقريب،
 * القائمة، الكيبورد، ثم مؤشرات اليد والنظر فوق كل شي.
 */
class Renderer(
    private val shell: Shell,
    private val settings: Settings,
    private val lens: LensProfile,
    private val head: HeadTracker,
    private val camera: CameraSource,
    private val hands: HandTracker,
    private val pano: Panorama,
    private val ar: ArSource,
    private val displayRotation: Int,
    private val onGlReady: () -> Unit,
) : GLSurfaceView.Renderer {

    private lateinit var pWeb: Prog
    private lateinit var pView: Prog
    private lateinit var pShape: Prog
    private lateinit var pPass: Prog
    private lateinit var pSky: Prog
    private lateinit var pPart: Prog
    private lateinit var pDist: Prog

    private var skyVbo = 0
    private val particles = Particles()

    private val eyeTargets = arrayOfNulls<RenderTarget>(2)
    private val meshes = arrayOfNulls<DistortionMesh>(2)
    @Volatile var lensDirty = false
    @Volatile var qualityScale = 1f
    private var builtScale = 1f

    private var screenW = 1
    private var screenH = 1

    private val headView = FloatArray(16)
    private val invHead = FloatArray(16)
    private val proj = FloatArray(16)
    private val eyeView = FloatArray(16)
    private val eyeOffset = FloatArray(16)
    private val vp = FloatArray(16)
    private val mvp = FloatArray(16)
    private val rotView = FloatArray(16)
    private val invVp = FloatArray(16)
    private val ident = FloatArray(16).also { Matrix.setIdentityM(it, 0) }

    private val passQuad = Placed().apply { headLocked = true; dist = 8f }
    private val glow = Placed().apply { pitch = -90f; dist = 1.15f; offX = 0.9f; offY = 2.0f; width = 1.8f; height = 1.8f }
    private val cursor = Placed()
    private val tmp4 = FloatArray(4)

    private var lastFrame = 0L
    private var camTanH = 0.7f
    private var camTanV = 0.4f
    private val t0 = SystemClock.uptimeMillis()

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        pWeb = Prog(Shaders.MESH_VS, Shaders.WEB_FS)
        pView = Prog(Shaders.MESH_VS, Shaders.VIEW_FS)
        pShape = Prog(Shaders.MESH_VS, Shaders.SHAPE_FS)
        pPass = Prog(Shaders.MESH_VS, Shaders.PASS_FS)
        pSky = Prog(Shaders.SKY_VS, Shaders.SKY_FS)
        pPart = Prog(Shaders.PART_VS, Shaders.PART_FS)
        pDist = Prog(Shaders.DISTORT_VS, Shaders.DISTORT_FS)

        val ids = IntArray(1)
        GLES30.glGenBuffers(1, ids, 0)
        skyVbo = ids[0]
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, skyVbo)
        val q = floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
        GLES30.glBufferData(GLES30.GL_ARRAY_BUFFER, q.size * 4, GlUtil.floatBuffer(q), GLES30.GL_STATIC_DRAW)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)

        camera.createGl { }
        ar.createGl()
        onGlReady()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        screenW = width
        screenH = height
        shell.screenW = width
        shell.screenH = height
        ar.setDisplay(displayRotation, width, height)
        rebuildTargets()
    }

    private fun rebuildTargets() {
        if (screenW <= 1 || screenH <= 1) return
        val eyeW = ((screenW / 2) * qualityScale).toInt().coerceAtLeast(320)
        val eyeH = (screenH * qualityScale).toInt().coerceAtLeast(240)
        for (i in 0..1) {
            eyeTargets[i]?.release()
            eyeTargets[i] = RenderTarget(eyeW, eyeH).also { it.create() }
            meshes[i]?.release()
            meshes[i] = DistortionMesh(i, lens).also { it.build() }
        }
        builtScale = qualityScale
    }

    override fun onDrawFrame(gl: GL10?) {
        val now = SystemClock.uptimeMillis()
        val dt = if (lastFrame == 0L) 0.016f else ((now - lastFrame) / 1000f).coerceIn(0f, 0.1f)
        lastFrame = now
        val time = (now - t0) / 1000f

        if (lensDirty) {
            lensDirty = false
            for (i in 0..1) { meshes[i]?.release(); meshes[i] = DistortionMesh(i, lens).also { it.build() } }
        }
        if (abs(builtScale - qualityScale) > 0.001f) rebuildTargets()

        // ARCore إذا شغال (مكانك + اتجاهك)، وإلا حساس الدوران (اتجاهك بس)
        val arOn = ar.running
        if (arOn) ar.update(hands, settings.handTracking)
        // مرة وحدة يثبّت ARCore نستخدمه دائماً (حتى لو ضاع لحظة نثبت آخر مكان)
        if (arOn && ar.hasPose) {
            ar.getView(headView)
        } else {
            head.getHeadView(headView)
            if (arOn) ar.setAlignTarget(headView)
        }
        Matrix.invertM(invHead, 0, headView, 0)
        shell.handMap = if (arOn && ar.mapReady) ar.imageToView else null
        shell.handAspect = if (arOn) ar.tanH / ar.tanV else 16f / 9f
        System.arraycopy(invHead, 0, shell.invHead, 0, 16)

        val stereo = settings.stereo
        shell.stereo = stereo
        val aspect = screenW.toFloat() / screenH
        val camOn = if (arOn) ar.cornersReady else camera.isRunning && camera.hasFrame
        camTanH = if (arOn) ar.tanH else camera.tanHalfH
        camTanV = if (arOn) ar.tanV else camera.tanHalfV
        shell.monoTanW = if (camOn) camTanH else tan(Math.toRadians(36.0)).toFloat()
        shell.monoTanH = shell.monoTanW / aspect

        // أحداث من برّه، ثم الأنسجة
        shell.processQueue()
        val camMat = camera.updateTexture()
        for (w in shell.windows) { w.web.updateTexture(); w.chrome.uploadIfNeeded() }
        shell.homePanel.uploadIfNeeded()
        shell.kbPanel.uploadIfNeeded()
        shell.homeBtnPanel.uploadIfNeeded()
        shell.tipPanel.uploadIfNeeded()
        shell.tutPanel.uploadIfNeeded()

        shell.updatePointers(hands.latest, camTanH, camTanV, settings.passScale, now)
        shell.layout()

        val env = Environments.byId(settings.environment)
        val room = env.id == "room"
        if (!room) pano.request(env.id)
        val hasPano = !room && pano.ready(env.id)
        particles.setMode(if (room) 0 else env.proc)
        particles.update(dt, time)

        GLES30.glDisable(GLES30.GL_DEPTH_TEST)
        GLES30.glDisable(GLES30.GL_CULL_FACE)
        GLES30.glEnable(GLES30.GL_BLEND)

        if (stereo) {
            for (eye in 0..1) {
                val target = eyeTargets[eye] ?: continue
                GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, target.framebuffer)
                GLES30.glViewport(0, 0, target.width, target.height)
                GLES30.glClearColor(0f, 0f, 0f, 1f)
                GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
                val f = lens.eyeFovTan(eye)
                Matrix.frustumM(proj, 0, f[0] * NEAR, f[1] * NEAR, f[2] * NEAR, f[3] * NEAR, NEAR, FAR)
                val dx = if (eye == LensProfile.EYE_LEFT) lens.ipdM * 0.5f else -lens.ipdM * 0.5f
                Matrix.setIdentityM(eyeOffset, 0)
                Matrix.translateM(eyeOffset, 0, dx, 0f, 0f)
                Matrix.multiplyMM(eyeView, 0, eyeOffset, 0, headView, 0)
                drawScene(room, hasPano, env.proc, camMat, camOn, true, target.height, time)
            }
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, screenW, screenH)
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            GLES30.glDisable(GLES30.GL_BLEND)
            pDist.use()
            for (eye in 0..1) {
                val target = eyeTargets[eye] ?: continue
                GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
                GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, target.colorTexture)
                GLES30.glUniform1i(pDist.u("uTex"), 0)
                meshes[eye]?.draw(pDist.id)
            }
        } else {
            GLES30.glBindFramebuffer(GLES30.GL_FRAMEBUFFER, 0)
            GLES30.glViewport(0, 0, screenW, screenH)
            GLES30.glClearColor(0f, 0f, 0f, 1f)
            GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT)
            val tw = shell.monoTanW
            val th = shell.monoTanH
            Matrix.frustumM(proj, 0, -tw * NEAR, tw * NEAR, -th * NEAR, th * NEAR, NEAR, FAR)
            System.arraycopy(headView, 0, eyeView, 0, 16)
            drawScene(room, hasPano, env.proc, camMat, camOn, false, screenH, time)
        }
    }

    private fun drawScene(
        room: Boolean, hasPano: Boolean, proc: Int, camMat: FloatArray, camOn: Boolean,
        stereo: Boolean, viewportH: Int, time: Float,
    ) {
        Matrix.multiplyMM(vp, 0, proj, 0, eyeView, 0)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        // 1. الخلفية
        if (room) {
            if (camOn) drawPassthrough(camMat, stereo)
        } else {
            drawSky(hasPano, proc, time)
            if (proc == 1) {
                GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE)
                glow.update(invHead)
                val flick = 0.75f + 0.25f * kotlin.math.sin(time * 9f) * kotlin.math.sin(time * 5.3f)
                drawShape(glow, 4, 1f, 0.45f, 0.12f, 0.55f * flick)
            }
            drawParticles(viewportH)
            GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        }

        // 2. النوافذ: البعيدة أول
        val order = shell.windows.filter { it.glReady }.sortedByDescending { it.dist }
        for (w in order) drawWindow(w)

        // 3. القائمة والكيبورد والزر الصغير
        if (shell.home.visible) {
            drawView(shell.home, shell.homePanel, 1f)
            drawShape(shell.homeGrab, 0, 1f, 1f, 1f, if (shell.homeGrabHover) 0.95f else 0.55f, radius = shell.homeGrab.height / 2f)
        }
        if (shell.keyboard.visible) drawView(shell.keyboard, shell.kbPanel, 1f)
        drawView(shell.homeBtn, shell.homeBtnPanel, 0.9f)
        if (shell.tutorial.visible) drawView(shell.tutorial, shell.tutPanel, 1f)

        // 4. يدك الحقيقية فوق النوافذ، ثم نقاط اليد والمؤشرات والكتابة
        if (room && camOn) for (p in shell.handP) if (p.active && p.lm != null) drawHandOverlay(camMat, stereo, p)
        for (p in shell.handP) if (p.active) drawHandDots(p)
        for (p in shell.handP) if (p.active) drawPointer(p, true)
        if (shell.tip.visible) drawView(shell.tip, shell.tipPanel, 1f)
        // النقطة الثابتة بنص النظر: بس إذا تتبع اليد مطفي
        if (shell.gazeP.active && !settings.handTracking) drawPointer(shell.gazeP, false)
    }

    private fun drawWindow(w: AppWindow) {
        val c = w.content
        if (w.web.hasFrame) {
            pWeb.use()
            Matrix.multiplyMM(mvp, 0, vp, 0, c.model, 0)
            GLES30.glUniformMatrix4fv(pWeb.u("uMvp"), 1, false, mvp, 0)
            GLES30.glUniformMatrix4fv(pWeb.u("uTexMat"), 1, false, w.web.texMatrix, 0)
            GLES30.glUniform2f(pWeb.u("uSize"), c.width, c.height)
            GLES30.glUniform1f(pWeb.u("uRadius"), 0.028f * w.scale.coerceIn(0.6f, 2f))
            GLES30.glUniform1f(pWeb.u("uAlpha"), 1f)
            GLES30.glUniform1f(pWeb.u("uBright"), settings.screenBrightness)
            GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
            GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, w.web.textureId)
            GLES30.glUniform1i(pWeb.u("uTex"), 0)
            drawMesh(pWeb, c)
        } else {
            // لحد ما توصل أول صورة: لوح رمادي بنفس الشكل
            drawShape(c, 0, 0.92f, 0.92f, 0.94f, 0.9f, radius = 0.028f)
        }
        // الأقواس مبينة دائماً (مثل الفيديو)، وتضوّي لما تأشر عليها
        val base = if (w.hovered || w === shell.focused) 0.6f else 0.32f
        drawShape(w.cornerL, 3, 1f, 1f, 1f, if (w.cornerHover == -1) 1f else base, quadX = -1f)
        drawShape(w.cornerR, 3, 1f, 1f, 1f, if (w.cornerHover == 1) 1f else base, quadX = 1f)
        drawView(w.bar, w.chrome, 1f)
        drawShape(w.grab, 0, 1f, 1f, 1f, if (w.grabHover) 0.95f else 0.55f, radius = w.grab.height / 2f)
    }

    private fun drawView(p: Placed, panel: ViewPanel, alpha: Float) {
        if (!p.visible || !panel.hasContent) return
        pView.use()
        Matrix.multiplyMM(mvp, 0, vp, 0, p.model, 0)
        GLES30.glUniformMatrix4fv(pView.u("uMvp"), 1, false, mvp, 0)
        GLES30.glUniformMatrix4fv(pView.u("uTexMat"), 1, false, ident, 0)
        GLES30.glUniform1f(pView.u("uAlpha"), alpha)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, panel.textureId)
        GLES30.glUniform1i(pView.u("uTex"), 0)
        drawMesh(pView, p)
    }

    private fun drawShape(
        p: Placed, shape: Int, r: Float, g: Float, b: Float, a: Float,
        radius: Float = 0f, quadX: Float = 1f, progress: Float = 0f,
    ) {
        if (!p.visible) return
        pShape.use()
        Matrix.multiplyMM(mvp, 0, vp, 0, p.model, 0)
        GLES30.glUniformMatrix4fv(pShape.u("uMvp"), 1, false, mvp, 0)
        GLES30.glUniformMatrix4fv(pShape.u("uTexMat"), 1, false, ident, 0)
        GLES30.glUniform1i(pShape.u("uShape"), shape)
        GLES30.glUniform4f(pShape.u("uColor"), r, g, b, a)
        GLES30.glUniform2f(pShape.u("uSize"), p.width, p.height)
        GLES30.glUniform1f(pShape.u("uRadius"), radius)
        GLES30.glUniform2f(pShape.u("uQuad"), quadX, -1f)
        GLES30.glUniform1f(pShape.u("uProgress"), progress)
        drawMesh(pShape, p)
    }

    private fun drawMesh(prog: Prog, p: Placed) {
        val count = p.mesh.bind()
        val aPos = prog.a("aPos")
        val aUv = prog.a("aUv")
        GLES30.glEnableVertexAttribArray(aPos)
        GLES30.glVertexAttribPointer(aPos, 3, GLES30.GL_FLOAT, false, 20, 0)
        if (aUv >= 0) {
            GLES30.glEnableVertexAttribArray(aUv)
            GLES30.glVertexAttribPointer(aUv, 2, GLES30.GL_FLOAT, false, 20, 12)
        }
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, count)
        GLES30.glDisableVertexAttribArray(aPos)
        if (aUv >= 0) GLES30.glDisableVertexAttribArray(aUv)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    /**
     * الغرفة: لوح مثبّت بالراس على بعد 8 أمتار، بنفس زاوية رؤية
     * الكاميرا. بهالشكل الحجم حقيقي (1:1) والنوافذ تثبت بمكانها.
     */
    private fun bindPass(camMat: FloatArray, stereo: Boolean) {
        val s = if (stereo) settings.passScale else 1f
        passQuad.width = 2f * passQuad.dist * camTanH * s
        passQuad.height = 2f * passQuad.dist * camTanV * s
        passQuad.update(invHead)
        pPass.use()
        Matrix.multiplyMM(mvp, 0, vp, 0, passQuad.model, 0)
        GLES30.glUniformMatrix4fv(pPass.u("uMvp"), 1, false, mvp, 0)
        GLES30.glUniformMatrix4fv(pPass.u("uTexMat"), 1, false, ident, 0)
        GLES30.glUniformMatrix4fv(pPass.u("uCamMat"), 1, false, camMat, 0)
        GLES30.glUniform1i(pPass.u("uRot"), 1) // التطبيق أفقي = ROTATION_90
        GLES30.glUniform1i(pPass.u("uCorners"), if (ar.running) 1 else 0)
        if (ar.running) GLES30.glUniform2fv(pPass.u("uC[0]"), 4, ar.corners, 0)
        GLES30.glUniform1f(pPass.u("uDim"), settings.roomBrightness)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, if (ar.running) ar.textureId else camera.textureId)
        GLES30.glUniform1i(pPass.u("uTex"), 0)
    }

    /**
     * الغرفة: لوح مثبّت بالراس على بعد 8 أمتار، بنفس زاوية رؤية
     * الكاميرا. بهالشكل الحجم حقيقي (1:1) والنوافذ تثبت بمكانها.
     */
    private fun drawPassthrough(camMat: FloatArray, stereo: Boolean) {
        bindPass(camMat, stereo)
        GLES30.glUniform1i(pPass.u("uMask"), 0)
        GLES30.glUniform1f(pPass.u("uVignette"), if (stereo) 0.06f else 0.001f)
        GLES30.glDisable(GLES30.GL_BLEND)
        drawMesh(pPass, passQuad)
        GLES30.glEnable(GLES30.GL_BLEND)
    }

    /** يدك الحقيقية فوق النوافذ: نعيد رسم بكسلات اليد بس من صورة الكاميرا. */
    private val maskLm = FloatArray(42)
    private fun drawHandOverlay(camMat: FloatArray, stereo: Boolean, p: Pointer) {
        val lm = p.lm ?: return
        val aspect = camTanH / camTanV
        for (k in 0 until 21) { maskLm[k * 2] = lm[k * 2]; maskLm[k * 2 + 1] = 1f - lm[k * 2 + 1] }
        val palm = kotlin.math.hypot((lm[0] - lm[18]) * aspect, lm[1] - lm[19])
        bindPass(camMat, stereo)
        GLES30.glUniform1i(pPass.u("uMask"), 1)
        GLES30.glUniform2fv(pPass.u("uLm[0]"), 21, maskLm, 0)
        GLES30.glUniform1f(pPass.u("uAspect"), aspect)
        GLES30.glUniform1f(pPass.u("uRadius"), palm * 0.13f)
        GLES30.glBlendFunc(GLES30.GL_ONE, GLES30.GL_ONE_MINUS_SRC_ALPHA)
        drawMesh(pPass, passQuad)
    }

    private fun drawSky(hasPano: Boolean, proc: Int, time: Float) {
        System.arraycopy(eyeView, 0, rotView, 0, 16)
        rotView[12] = 0f; rotView[13] = 0f; rotView[14] = 0f
        Matrix.multiplyMM(mvp, 0, proj, 0, rotView, 0)
        Matrix.invertM(invVp, 0, mvp, 0)
        pSky.use()
        GLES30.glUniformMatrix4fv(pSky.u("uInvVP"), 1, false, invVp, 0)
        GLES30.glUniform1i(pSky.u("uHasPano"), if (hasPano) 1 else 0)
        GLES30.glUniform1i(pSky.u("uEnv"), proc)
        GLES30.glUniform1f(pSky.u("uTime"), time)
        GLES30.glUniform1f(pSky.u("uBright"), 1f)
        GLES30.glActiveTexture(GLES30.GL_TEXTURE0)
        GLES30.glBindTexture(GLES30.GL_TEXTURE_2D, if (hasPano) pano.textureId else 0)
        GLES30.glUniform1i(pSky.u("uPano"), 0)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, skyVbo)
        val a = pSky.a("aPos")
        GLES30.glEnableVertexAttribArray(a)
        GLES30.glVertexAttribPointer(a, 2, GLES30.GL_FLOAT, false, 8, 0)
        GLES30.glDisable(GLES30.GL_BLEND)
        GLES30.glDrawArrays(GLES30.GL_TRIANGLE_STRIP, 0, 4)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glDisableVertexAttribArray(a)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    private fun drawParticles(viewportH: Int) {
        if (!particles.bind()) return
        pPart.use()
        GLES30.glUniformMatrix4fv(pPart.u("uVP"), 1, false, vp, 0)
        GLES30.glUniform1f(pPart.u("uScale"), viewportH * 0.5f * proj[5])
        val aPos = pPart.a("aPos"); val aCol = pPart.a("aCol"); val aSize = pPart.a("aSize")
        GLES30.glEnableVertexAttribArray(aPos)
        GLES30.glVertexAttribPointer(aPos, 3, GLES30.GL_FLOAT, false, 32, 0)
        GLES30.glEnableVertexAttribArray(aCol)
        GLES30.glVertexAttribPointer(aCol, 4, GLES30.GL_FLOAT, false, 32, 12)
        GLES30.glEnableVertexAttribArray(aSize)
        GLES30.glVertexAttribPointer(aSize, 1, GLES30.GL_FLOAT, false, 32, 28)
        GLES30.glBlendFunc(GLES30.GL_ONE, if (particles.additive) GLES30.GL_ONE else GLES30.GL_ONE_MINUS_SRC_ALPHA)
        GLES30.glDrawArrays(GLES30.GL_POINTS, 0, particles.count)
        GLES30.glDisableVertexAttribArray(aPos)
        GLES30.glDisableVertexAttribArray(aCol)
        GLES30.glDisableVertexAttribArray(aSize)
        GLES30.glBindBuffer(GLES30.GL_ARRAY_BUFFER, 0)
    }

    /**
     * المؤشر: حلقة على السطح اللي تأشر عليه. تصغر كل ما تقرّب الإبهام
     * من السبابة، وتمتلي لما تنضغط — فتعرف متى راح تنضغط بالضبط.
     */
    private fun drawPointer(p: Pointer, hand: Boolean) {
        val r = p.ray ?: return
        val h = if (p.pressed) p.cap else p.hover
        val d = h?.t?.minus(0.01f) ?: if (hand) 1.1f else 2.0f
        cursor.cx = r.ox; cursor.cy = r.oy; cursor.cz = r.oz
        cursor.yaw = r.yawDeg
        cursor.pitch = r.pitchDeg
        cursor.dist = d
        val closeness = if (hand) ((p.pinch - Shell.PINCH_ON) / 0.45f).coerceIn(0f, 1f) else 1f
        val base = (if (hand) 0.034f else 0.022f) * d.coerceIn(0.5f, 3f)
        val size = base * (0.45f + 0.55f * closeness)
        cursor.width = size; cursor.height = size
        cursor.update(invHead)
        val handle = h != null && (h.type == Shell.T_GRAB || h.type == Shell.T_HOME_GRAB ||
            h.type == Shell.T_CORNER_L || h.type == Shell.T_CORNER_R)
        // لون المؤشر يقول أي حركة شايفها: سبابة أزرق، وسطى أخضر، ثلاث برتقالي، قبضة بنفسجي
        val pose = if (hand && p.lm != null) p.rec.pose else HandPose.OPEN
        val (cr, cg, cb) = when {
            pose == HandPose.TI -> Triple(0.35f, 0.62f, 1f)
            pose == HandPose.TM -> Triple(0.30f, 0.85f, 0.45f)
            pose == HandPose.TRI -> Triple(1f, 0.62f, 0.2f)
            pose == HandPose.FIST -> Triple(0.72f, 0.45f, 1f)
            handle || p.mode == Shell.M_MOVE || p.mode == Shell.M_RESIZE || p.mode == Shell.M_TWOHAND -> Triple(0.35f, 0.62f, 1f)
            else -> Triple(1f, 1f, 1f)
        }
        val alpha = if (h != null || p.pressed) 1f else 0.5f
        val progress = if (p.holdProgress > 0f) p.holdProgress else p.dwellProgress
        if ((p.pressed || pose != HandPose.OPEN) && progress <= 0f) {
            drawShape(cursor, 2, cr, cg, cb, 0.95f)
        } else {
            drawShape(cursor, 1, cr, cg, cb, alpha, progress = progress)
        }
    }

    /** 21 نقطة على مفاصل اليد، بنفس عمق صورة الكاميرا حتى تنطبق على يدك بالعينين. */
    private val dot = Placed()
    private fun drawHandDots(p: Pointer) {
        val lm = p.lm ?: return
        val sc = shell.camScale
        val tanH = shell.camTanH * sc
        val tanV = shell.camTanV * sc
        val depth = passQuad.dist - 0.2f
        for (k in 0 until 21) {
            val u = lm[k * 2]; val v = lm[k * 2 + 1]
            val ray = Ray.fromEye(invHead, (2f * u - 1f) * tanH, -(2f * v - 1f) * tanV, -1f)
            dot.cx = ray.ox; dot.cy = ray.oy; dot.cz = ray.oz
            dot.yaw = ray.yawDeg; dot.pitch = ray.pitchDeg; dot.dist = depth
            // أطراف الأصابع المستخدمة بالحركات ملوّنة: إبهام أبيض، سبابة أزرق، وسطى أخضر
            val tip = k == 4 || k == 8 || k == 12
            val sz = depth * (if (tip) 0.014f else 0.008f)
            dot.width = sz; dot.height = sz
            dot.update(invHead)
            when (k) {
                8 -> drawShape(dot, 2, 0.35f, 0.62f, 1f, 0.95f)
                12 -> drawShape(dot, 2, 0.30f, 0.85f, 0.45f, 0.95f)
                4 -> drawShape(dot, 2, 1f, 1f, 1f, 1f)
                else -> drawShape(dot, 2, 1f, 1f, 1f, 0.7f)
            }
        }
    }

    companion object {
        private const val NEAR = 0.05f
        private const val FAR = 100f
    }
}
