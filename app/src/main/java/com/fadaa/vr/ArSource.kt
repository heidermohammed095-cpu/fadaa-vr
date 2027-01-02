package com.fadaa.vr

import android.app.Activity
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.opengl.Matrix
import android.os.SystemClock
import android.util.Log
import com.google.ar.core.ArCoreApk
import com.google.ar.core.CameraConfig
import com.google.ar.core.CameraConfigFilter
import com.google.ar.core.Config
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Session
import com.google.ar.core.TrackingState
import java.util.EnumSet
import kotlin.math.atan2

/**
 * ARCore: يعرف مكانك واتجاهك بالغرفة (6 درجات حرية). النوافذ تثبت
 * بمكانها مثل أي شي حقيقي — تمشي، تقرّب، تلف حواليها، وهي بمكانها.
 *
 * نفس صورة الكاميرا تروح للخلفية ولتتبع اليد، فالكاميرا تشتغل مرة وحدة.
 * إذا الموبايل ما يدعم ARCore، التطبيق يرجع لحساس الدوران القديم.
 */
class ArSource(private val activity: Activity) {

    var session: Session? = null; private set
    @Volatile var running = false; private set
    @Volatile var tracking = false; private set
    @Volatile var status = "ما بدأ"; private set
    /** آخر مرة وصل إطار كاميرا من ARCore. */
    @Volatile var lastFrameAt = 0L; private set
    /** ARCore ثبّت مكانك مرة على الأقل (فعندنا مصفوفة نظر صالحة). */
    @Volatile var hasPose = false; private set
    /** للمطابقة: المنظر من حساس الدوران لحظة ما يبدي ARCore. */
    private val alignTo = FloatArray(16)
    @Volatile private var alignPending = true
    private var loggedImage = false
    @Volatile var resumedAt = 0L; private set

    var textureId = 0; private set
    private var textureBound = false

    /** من المشهد إلى العين، بالأمتار (يشمل مكانك). */
    val view = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private val rawView = FloatArray(16)
    private val recenter = FloatArray(16).also { Matrix.setIdentityM(it, 0) }
    private val proj = FloatArray(16)

    @Volatile var tanH = 0.7f; private set
    @Volatile var tanV = 0.35f; private set

    /** إحداثيات النسيج لزوايا الشاشة: أسفل يسار، أسفل يمين، أعلى يسار، أعلى يمين. */
    val corners = FloatArray(8)
    @Volatile var cornersReady = false; private set

    /** تحويل من صورة الكاميرا (CPU) إلى إحداثيات الشاشة — لنقاط اليد. */
    val imageToView = FloatArray(6)
    @Volatile var mapReady = false; private set

    private var installRequested = false
    private var lastHandSubmit = 0L
    private var sensorOrientation = 90

    fun isSupported(): Boolean = try {
        val a = ArCoreApk.getInstance().checkAvailability(activity)
        a.isSupported || a.isTransient
    } catch (t: Throwable) {
        false
    }

    /**
     * من onResume: يتأكد إن ARCore منصّب (يطلب تنصيبه من المتجر أول مرة)
     * ويخلق الجلسة. يرجع true إذا الجلسة جاهزة.
     */
    fun ensureSession(): Boolean {
        if (session != null) return true
        return try {
            val st = ArCoreApk.getInstance().requestInstall(activity, !installRequested)
            Log.i(TAG, "حالة التنصيب: $st")
            when (st) {
                ArCoreApk.InstallStatus.INSTALL_REQUESTED -> {
                    installRequested = true
                    status = "ينصّب خدمات الواقع المعزز…"
                    false
                }
                ArCoreApk.InstallStatus.INSTALLED -> {
                    val s = Session(activity)
                    configure(s)
                    session = s
                    textureBound = false
                    dispApplied = false
                    status = "جاهز"
                    true
                }
                else -> false
            }
        } catch (t: Throwable) {
            status = "غير متوفر: ${t.javaClass.simpleName}"
            Log.w(TAG, "ARCore غير متوفر", t)
            false
        }
    }

    private fun configure(s: Session) {
        // أقل إعداد يكفينا: بدون سطوح ولا إضاءة ولا عمق — كلها تحمّي الموبايل
        val filter = CameraConfigFilter(s)
            .setTargetFps(EnumSet.of(CameraConfig.TargetFps.TARGET_FPS_30))
            .setDepthSensorUsage(EnumSet.of(CameraConfig.DepthSensorUsage.DO_NOT_USE))
        val configs = s.getSupportedCameraConfigs(filter)
        // أصغر صورة CPU تكفي لتتبع اليد (ARCore يعطي عادة 640×480)
        val cfg = configs.minByOrNull { it.imageSize.width * it.imageSize.height } ?: configs.firstOrNull()
        if (cfg != null) {
            s.setCameraConfig(cfg)
            try {
                val cm = activity.getSystemService(CameraManager::class.java)
                sensorOrientation = cm.getCameraCharacteristics(cfg.cameraId)
                    .get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 90
            } catch (e: Exception) {}
        }
        val c = Config(s)
        c.setFocusMode(Config.FocusMode.AUTO)
        c.setUpdateMode(Config.UpdateMode.LATEST_CAMERA_IMAGE)
        c.setPlaneFindingMode(Config.PlaneFindingMode.DISABLED)
        c.setLightEstimationMode(Config.LightEstimationMode.DISABLED)
        c.setDepthMode(Config.DepthMode.DISABLED)
        s.configure(c)
    }

    fun resume(): Boolean {
        val s = session ?: return false
        return try {
            s.resume()
            resumedAt = SystemClock.uptimeMillis()
            alignPending = !hasPose
            lastFrameAt = 0L
            running = true
            true
        } catch (t: Throwable) {
            status = "الكاميرا مشغولة: ${t.message}"
            running = false
            false
        }
    }

    fun pause() {
        running = false
        tracking = false
        try { session?.pause() } catch (t: Throwable) {}
    }

    fun close() {
        pause()
        try { session?.close() } catch (t: Throwable) {}
        session = null
    }

    // ---------- خيط الرسم ----------

    fun createGl() {
        if (textureId == 0) textureId = GlUtil.createExternalTexture()
        textureBound = false
    }

    private var dispRot = 0
    private var dispW = 0
    private var dispH = 0
    private var dispApplied = false

    /**
     * حجم الشاشة. الجلسة ممكن تنخلق بعد الشاشة، فنحفظه ونطبّقه أول ما
     * الجلسة تصير موجودة — بدونه ARCore ما يعرف شلون يقص الصورة ولا
     * زاوية الرؤية، والخلفية تطلع سوداء.
     */
    fun setDisplay(rotation: Int, w: Int, h: Int) {
        dispRot = rotation; dispW = w; dispH = h
        dispApplied = false
        cornersReady = false
    }

    /** كل إطار. يرجع true إذا عندنا مكان الراس هالإطار. */
    fun update(hands: HandTracker, handsWanted: Boolean): Boolean {
        val s = session ?: return false
        if (!running || textureId == 0) return false
        if (!textureBound) {
            s.setCameraTextureName(textureId)
            textureBound = true
        }
        if (!dispApplied && dispW > 0) {
            s.setDisplayGeometry(dispRot, dispW, dispH)
            dispApplied = true
            cornersReady = false
        }
        val frame = try { s.update() } catch (t: Throwable) {
            status = "خطأ بالإطار: ${t.javaClass.simpleName}"
            return false
        }
        if (frame.timestamp != 0L) lastFrameAt = SystemClock.uptimeMillis()
        if (!cornersReady || frame.hasDisplayGeometryChanged()) {
            frame.transformCoordinates2d(
                Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES,
                floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f),
                Coordinates2d.TEXTURE_NORMALIZED, corners
            )
            val out = FloatArray(6)
            frame.transformCoordinates2d(
                Coordinates2d.IMAGE_NORMALIZED, floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f),
                Coordinates2d.VIEW_NORMALIZED, out
            )
            imageToView[0] = out[2] - out[0]; imageToView[1] = out[4] - out[0]; imageToView[2] = out[0]
            imageToView[3] = out[3] - out[1]; imageToView[4] = out[5] - out[1]; imageToView[5] = out[1]
            cornersReady = true
            mapReady = true
            Log.i(TAG, "زوايا النسيج: ${corners.joinToString { "%.2f".format(it) }}")
        }
        val cam = frame.camera
        // زاوية الرؤية من ARCore حتى لو بعده ما ثبّت مكانك
        cam.getProjectionMatrix(proj, 0, 0.05f, 100f)
        if (proj[0] > 0.1f && proj[5] > 0.1f) { tanH = 1f / proj[0]; tanV = 1f / proj[5] }
        tracking = cam.trackingState == TrackingState.TRACKING
        status = when (cam.trackingState) {
            TrackingState.TRACKING -> "مثبّت بالغرفة"
            TrackingState.PAUSED -> "يدوّر على الغرفة… حرّك الموبايل شوية"
            else -> "متوقف"
        }
        if (tracking) {
            cam.getViewMatrix(rawView, 0)
            synchronized(view) {
                if (alignPending) {
                    // أول ما يثبّت: نخلي منظره = المنظر الحالي بالضبط، حتى ما تنط النوافذ
                    val inv = FloatArray(16)
                    Matrix.invertM(inv, 0, rawView, 0)
                    Matrix.multiplyMM(recenter, 0, inv, 0, alignTo, 0)
                    alignPending = false
                    Log.i(TAG, "ثبّت بالغرفة — طابقت المنظر")
                }
                Matrix.multiplyMM(view, 0, rawView, 0, recenter, 0)
            }
            hasPose = true
        }
        // صورة لتتبع اليد: بحد أقصى 25 بالثانية حتى ما يحمى الموبايل
        val now = SystemClock.uptimeMillis()
        if (handsWanted && hands.available && !hands.isBusy && now - lastHandSubmit >= 40) {
            try {
                val img = frame.acquireCameraImage()
                lastHandSubmit = now
                if (!loggedImage) {
                    loggedImage = true
                    val y = img.planes[0].buffer
                    var sum = 0L; var n = 0
                    var i = 0
                    while (i < y.limit()) { sum += (y.get(i).toInt() and 0xff); n++; i += 97 }
                    Log.i(TAG, "صورة الكاميرا ${img.width}×${img.height} — إضاءة متوسطة ${if (n > 0) sum / n else -1}")
                }
                hands.submitAsync(img, if (sensorOrientation == 270) 180 else 0)
            } catch (t: Throwable) {
                // الصورة بعدها ما جاهزة — الإطار الجاي
            }
        }
        return tracking
    }

    /** يخلّي اتجاه نظرك الحالي هو القدّام. */
    fun recenter() {
        synchronized(view) {
            val fx = -view[2]; val fz = -view[10]
            val yaw = Math.toDegrees(atan2(fx.toDouble(), (-fz).toDouble())).toFloat()
            val r = FloatArray(16)
            Matrix.setRotateM(r, 0, -yaw, 0f, 1f, 0f)
            val t = recenter.copyOf()
            Matrix.multiplyMM(recenter, 0, t, 0, r, 0)
        }
    }

    fun getView(out: FloatArray) = synchronized(view) { System.arraycopy(view, 0, out, 0, 16) }

    /** المنظر الحالي (من الحساس) — ARCore يطابق عليه أول ما يثبّت. */
    fun setAlignTarget(v: FloatArray) = synchronized(view) { if (alignPending) System.arraycopy(v, 0, alignTo, 0, 16) }

    companion object {
        private const val TAG = "FadaaAR"
    }
}
