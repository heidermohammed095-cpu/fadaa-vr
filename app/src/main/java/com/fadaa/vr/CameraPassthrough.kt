package com.fadaa.vr

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import android.util.Size
import android.view.Surface
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * الواقع المختلط: صورة الكاميرا الخلفية تصير خلفية المشهد،
 * والنوافذ تطوف فوق غرفتك الحقيقية.
 *
 * الكاميرا وحدة، فالصورة مسطحة — نفس الصورة للعينين. تشوف
 * غرفتك بوضوح، بس بدون عمق مجسم حقيقي. هذا حد الموبايل،
 * مو حد البرمجة.
 */
class CameraPassthrough(private val context: Context) {

    var textureId = 0; private set
    private var surfaceTexture: SurfaceTexture? = null
    private var surface: Surface? = null

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null

    private val frameAvailable = AtomicBoolean(false)
    private val texMatrix = FloatArray(16)

    @Volatile var isRunning = false; private set

    val hasPermission: Boolean
        get() = ContextCompat.checkSelfPermission(
            context, Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

    /** يُستدعى من خيط الرسم. */
    fun createGl(onFrame: () -> Unit) {
        if (textureId != 0) return
        textureId = GlUtil.createExternalTexture()
        val st = SurfaceTexture(textureId)
        st.setOnFrameAvailableListener {
            frameAvailable.set(true)
            onFrame()
        }
        surfaceTexture = st
        android.opengl.Matrix.setIdentityM(texMatrix, 0)
    }

    /** يُستدعى من الخيط الرئيسي بعد الحصول على الإذن. */
    fun start(targetWidth: Int = 1280, targetHeight: Int = 720) {
        if (isRunning || !hasPermission) return
        val st = surfaceTexture ?: return

        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = pickBackCamera(manager) ?: run {
            Log.e(TAG, "ما لقيت كاميرا خلفية")
            return
        }

        val size = pickSize(manager, id, targetWidth, targetHeight)
        st.setDefaultBufferSize(size.width, size.height)
        surface = Surface(st)

        thread = HandlerThread("fadaa-cam").also { it.start() }
        handler = Handler(thread!!.looper)

        try {
            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    device = camera
                    startSession(camera)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close(); device = null; isRunning = false
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    Log.e(TAG, "خطأ بالكاميرا: $error")
                    camera.close(); device = null; isRunning = false
                }
            }, handler)
        } catch (e: SecurityException) {
            Log.e(TAG, "ما عندي إذن الكاميرا")
        }
    }

    private fun startSession(camera: CameraDevice) {
        val s = surface ?: return
        try {
            @Suppress("DEPRECATION")
            camera.createCaptureSession(listOf(s), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(cs: CameraCaptureSession) {
                    session = cs
                    val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                        addTarget(s)
                        // تثبيت الصورة يقلل الاهتزاز، والتركيز المستمر يخلي
                        // الغرفة واضحة بدون ما يتدخل المستخدم.
                        set(
                            CaptureRequest.CONTROL_AF_MODE,
                            CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                        )
                        set(
                            CaptureRequest.CONTROL_AE_MODE,
                            CaptureRequest.CONTROL_AE_MODE_ON
                        )
                    }
                    cs.setRepeatingRequest(req.build(), null, handler)
                    isRunning = true
                }

                override fun onConfigureFailed(cs: CameraCaptureSession) {
                    Log.e(TAG, "فشل إعداد جلسة الكاميرا")
                }
            }, handler)
        } catch (e: Exception) {
            Log.e(TAG, "فشل بدء الجلسة: ${e.message}")
        }
    }

    private fun pickBackCamera(manager: CameraManager): String? = try {
        manager.cameraIdList.firstOrNull {
            manager.getCameraCharacteristics(it)
                .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        }
    } catch (e: Exception) { null }

    /**
     * ما نريد أعلى دقة — نريد أقرب دقة للي نرسم بيها.
     * دقة أعلى تعني حرارة أكثر بدون فايدة تنشاف.
     */
    private fun pickSize(manager: CameraManager, id: String, w: Int, h: Int): Size {
        return try {
            val map = manager.getCameraCharacteristics(id)
                .get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val sizes = map?.getOutputSizes(SurfaceTexture::class.java) ?: return Size(w, h)
            val target = w.toLong() * h
            sizes.minByOrNull { abs(it.width.toLong() * it.height - target) } ?: Size(w, h)
        } catch (e: Exception) {
            Size(w, h)
        }
    }

    /** يُستدعى من خيط الرسم قبل الرسم. يرجّع مصفوفة تحويل النسيج. */
    fun updateTexture(): FloatArray {
        if (frameAvailable.compareAndSet(true, false)) {
            surfaceTexture?.let {
                it.updateTexImage()
                it.getTransformMatrix(texMatrix)
            }
        }
        return texMatrix
    }

    fun stop() {
        isRunning = false
        try { session?.close() } catch (e: Exception) {}
        session = null
        try { device?.close() } catch (e: Exception) {}
        device = null
        thread?.quitSafely()
        thread = null
        handler = null
        surface?.release()
        surface = null
    }

    fun release() {
        stop()
        surfaceTexture?.release()
        surfaceTexture = null
    }

    companion object {
        private const val TAG = "FadaaCam"
    }
}
