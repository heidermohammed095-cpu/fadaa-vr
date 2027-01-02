package com.fadaa.vr

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.media.ImageReader
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Log
import android.util.Size
import android.view.Surface
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.atan

/**
 * الكاميرا الخلفية: مخرجين من نفس الجلسة.
 *
 *  1. SurfaceTexture → نسيج على كرت الشاشة → خلفية الغرفة الحقيقية
 *  2. ImageReader صغير → تتبع اليد
 *
 * النسخة الأولى كانت تشغّل الكاميرا قبل ما ينخلق النسيج، فترجع بصمت
 * وتبقى الشاشة سوداء. هنا الكاميرا تنتظر ثلاث شروط مع بعض:
 * الإذن، والنسيج جاهز، والتطبيق قدّام المستخدم. أي واحد يتحقق
 * آخر شي هو اللي يشغّلها.
 */
class CameraSource(private val context: Context) {

    var textureId = 0; private set
    private var surfaceTexture: SurfaceTexture? = null
    private var previewSurface: Surface? = null
    private var reader: ImageReader? = null

    private var device: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var thread: HandlerThread? = null
    private var handler: Handler? = null
    private val main = Handler(Looper.getMainLooper())

    private val frameAvailable = AtomicBoolean(false)
    private val texMatrix = FloatArray(16).also { android.opengl.Matrix.setIdentityM(it, 0) }

    @Volatile private var glReady = false
    @Volatile private var wanted = false
    @Volatile private var opening = false
    @Volatile var isRunning = false; private set
    @Volatile var hasFrame = false; private set

    /** ظل نصف زاوية الرؤية الأفقية والعمودية للصورة الخارجة فعلاً. */
    @Volatile var tanHalfH = 0.70f; private set
    @Volatile var tanHalfV = 0.40f; private set

    /** كم درجة لازم ندوّر صورة التحليل حتى تصير مستقيمة على الشاشة. */
    @Volatile var analysisRotation = 0; private set
    var analysisSize = Size(640, 360); private set

    var useWide = true
    var lastError: String? = null; private set

    /** تُستدعى من خيط الكاميرا بكل صورة تحليل. لازم تسكّر الصورة. */
    var onAnalysisImage: ((android.media.Image) -> Unit)? = null

    val hasPermission: Boolean
        get() = context.checkSelfPermission(Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED

    // ---------- خيط الرسم ----------

    fun createGl(onFrame: () -> Unit) {
        if (textureId != 0) return
        textureId = GlUtil.createExternalTexture()
        val st = SurfaceTexture(textureId)
        st.setOnFrameAvailableListener {
            frameAvailable.set(true)
            onFrame()
        }
        surfaceTexture = st
        glReady = true
        main.post { tryStart() }
    }

    /** يسحب آخر صورة. يرجع مصفوفة تحويل النسيج. */
    fun updateTexture(): FloatArray {
        if (frameAvailable.compareAndSet(true, false)) {
            surfaceTexture?.let {
                try {
                    it.updateTexImage()
                    it.getTransformMatrix(texMatrix)
                    hasFrame = true
                } catch (e: Exception) {
                    Log.w(TAG, "updateTexImage: ${e.message}")
                }
            }
        }
        return texMatrix
    }

    // ---------- الخيط الرئيسي ----------

    fun setWanted(w: Boolean) {
        wanted = w
        if (w) tryStart() else stop()
    }

    fun tryStart() {
        if (!wanted || !glReady || !hasPermission || opening || isRunning) return
        val st = surfaceTexture ?: return
        opening = true
        lastError = null

        val manager = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager
        val id = pickBackCamera(manager)
        if (id == null) {
            fail("ما لقيت كاميرا خلفية")
            return
        }
        try {
            val ch = manager.getCameraCharacteristics(id)
            val map = ch.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
            val previewSizes = map?.getOutputSizes(SurfaceTexture::class.java) ?: arrayOf(Size(1280, 720))
            val preview = pickSize(previewSizes, 1280, 720)
            val yuvSizes = map?.getOutputSizes(ImageFormat.YUV_420_888) ?: arrayOf(Size(640, 480))
            val analysis = pickSize(yuvSizes, 640, (640f * preview.height / preview.width).toInt())
            analysisSize = analysis

            val zoom = pickZoom(ch)
            computeFov(ch, preview, zoom)
            val sensorOrientation = ch.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            // التطبيق أفقي دائماً (ROTATION_90). صورة الحساس مستقيمة إذا اتجاهه 90.
            analysisRotation = (sensorOrientation - 90 + 360) % 360

            st.setDefaultBufferSize(preview.width, preview.height)
            previewSurface?.release()
            previewSurface = Surface(st)

            thread = HandlerThread("fadaa-cam").also { it.start() }
            handler = Handler(thread!!.looper)

            reader?.close()
            reader = ImageReader.newInstance(analysis.width, analysis.height, ImageFormat.YUV_420_888, 2).also { r ->
                r.setOnImageAvailableListener({ rr ->
                    val img = try { rr.acquireLatestImage() } catch (e: Exception) { null }
                        ?: return@setOnImageAvailableListener
                    val cb = onAnalysisImage
                    if (cb == null) img.close() else cb(img)
                }, handler)
            }

            manager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(camera: CameraDevice) {
                    if (!wanted) { camera.close(); opening = false; return }
                    device = camera
                    startSession(camera, zoom)
                }

                override fun onDisconnected(camera: CameraDevice) {
                    camera.close()
                    device = null
                    isRunning = false
                    opening = false
                }

                override fun onError(camera: CameraDevice, error: Int) {
                    camera.close()
                    device = null
                    fail("خطأ بالكاميرا رقم $error")
                    retryLater()
                }
            }, handler)
        } catch (e: SecurityException) {
            fail("ما عندي إذن الكاميرا")
        } catch (e: Exception) {
            fail("فشل فتح الكاميرا: ${e.message}")
            retryLater()
        }
    }

    private fun startSession(camera: CameraDevice, zoom: Float) {
        val p = previewSurface ?: return fail("السطح غير جاهز")
        val r = reader?.surface ?: return fail("قارئ الصور غير جاهز")
        try {
            @Suppress("DEPRECATION")
            camera.createCaptureSession(listOf(p, r), object : CameraCaptureSession.StateCallback() {
                override fun onConfigured(cs: CameraCaptureSession) {
                    session = cs
                    try {
                        val req = camera.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply {
                            addTarget(p)
                            addTarget(r)
                            set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                            set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && zoom != 1f) {
                                set(CaptureRequest.CONTROL_ZOOM_RATIO, zoom)
                            }
                        }
                        cs.setRepeatingRequest(req.build(), null, handler)
                        isRunning = true
                        opening = false
                        Log.i(TAG, "الكاميرا شغالة: زوم $zoom، رؤية ${tanHalfH}x${tanHalfV}")
                    } catch (e: Exception) {
                        fail("فشل الطلب: ${e.message}")
                    }
                }

                override fun onConfigureFailed(cs: CameraCaptureSession) {
                    fail("فشل إعداد جلسة الكاميرا")
                    retryLater()
                }
            }, handler)
        } catch (e: Exception) {
            fail("فشل بدء الجلسة: ${e.message}")
        }
    }

    private fun fail(msg: String) {
        Log.e(TAG, msg)
        lastError = msg
        opening = false
        isRunning = false
    }

    private fun retryLater() {
        main.postDelayed({ if (wanted && !isRunning) { stop(); tryStart() } }, 1500)
    }

    /**
     * الكاميرا العريضة: نطلب زوم أقل من واحد حتى النظام يحوّل للعدسة
     * العريضة. الغرفة تملأ مجال العين بدل ما تطلع شباك صغير.
     */
    private fun pickZoom(ch: CameraCharacteristics): Float {
        if (!useWide || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return 1f
        val range = ch.get(CameraCharacteristics.CONTROL_ZOOM_RATIO_RANGE) ?: return 1f
        val lower = range.lower
        return if (lower < 0.99f) lower.coerceAtLeast(0.6f) else 1f
    }

    private fun computeFov(ch: CameraCharacteristics, out: Size, zoom: Float) {
        val phys = ch.get(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
        val focal = ch.get(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()
        val active = ch.get(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
        if (phys == null || focal == null || focal <= 0f) {
            tanHalfH = 0.70f / zoom
            tanHalfV = tanHalfH * out.height / out.width
            return
        }
        val sensorAspect = if (active != null && active.height() > 0)
            active.width().toFloat() / active.height() else phys.width / phys.height
        val outAspect = out.width.toFloat() / out.height
        val tanSensorH = (phys.width / (2f * focal)) / zoom
        val tanSensorV = (phys.height / (2f * focal)) / zoom
        if (outAspect >= sensorAspect) {
            tanHalfH = tanSensorH
            tanHalfV = tanSensorH / outAspect
        } else {
            tanHalfV = tanSensorV
            tanHalfH = tanSensorV * outAspect
        }
        Log.i(TAG, "زاوية الرؤية الأفقية ≈ ${Math.toDegrees(2.0 * atan(tanHalfH.toDouble())).toInt()}°")
    }

    /**
     * الإيقاف يصير على خيط الكاميرا نفسه، بعد ما تخلص أي صورة جاي
     * تنقرأ. النسخة السابقة كانت تسكّر قارئ الصور من الخيط الرئيسي
     * والصورة بنص القراءة — فالذاكرة تنحرر تحت إيده والتطبيق يطيح.
     */
    fun stop() {
        isRunning = false
        opening = false
        val s = session; val d = device; val r = reader; val t = thread; val h = handler
        session = null; device = null; reader = null; thread = null; handler = null
        val teardown = Runnable {
            try { s?.close() } catch (e: Exception) {}
            try { d?.close() } catch (e: Exception) {}
            try { r?.setOnImageAvailableListener(null, null) } catch (e: Exception) {}
            try { r?.close() } catch (e: Exception) {}
            t?.quitSafely()
        }
        if (h == null || !h.post(teardown)) teardown.run()
    }

    fun release() {
        stop()
        previewSurface?.release()
        previewSurface = null
        surfaceTexture?.release()
        surfaceTexture = null
        glReady = false
    }

    private fun pickBackCamera(manager: CameraManager): String? = try {
        manager.cameraIdList.firstOrNull {
            manager.getCameraCharacteristics(it)
                .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: manager.cameraIdList.firstOrNull()
    } catch (e: Exception) {
        null
    }

    /** أقرب دقة بنفس النسبة. دقة أعلى = حرارة أكثر بدون فايدة تنشاف. */
    private fun pickSize(sizes: Array<Size>, w: Int, h: Int): Size {
        val aspect = w.toFloat() / h
        val sameAspect = sizes.filter { abs(it.width.toFloat() / it.height - aspect) < 0.02f }
        val pool = sameAspect.ifEmpty { sizes.toList() }
        val target = w.toLong() * h
        return pool.minByOrNull { abs(it.width.toLong() * it.height - target) } ?: Size(w, h)
    }

    companion object {
        private const val TAG = "FadaaCam"
    }
}
