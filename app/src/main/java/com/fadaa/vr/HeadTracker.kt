package com.fadaa.vr

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.opengl.Matrix

/**
 * اتجاه الراس من حساسات الجهاز وحدها — بدون كاميرا وبدون ARCore.
 *
 * نستخدم GAME_ROTATION_VECTOR لأنه يدمج الجايروسكوب والمسرّع بدون
 * البوصلة. البوصلة داخل غرفة فيها حديد تعطي قفزات، وما نحتاج الشمال
 * الحقيقي — نحتاج ثبات.
 *
 * الكلفة على المعالج شبه معدومة مقارنة بدورة SLAM مستمرة.
 */
class HeadTracker(context: Context) : SensorEventListener {

    private val sensorManager =
        context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    private val rotationMatrix = FloatArray(16)
    private val remapped = FloatArray(16)
    private val tilted = FloatArray(16)
    private val raw = FloatArray(16)

    /** مصفوفة النظر: من إحداثيات المشهد إلى إحداثيات العين. */
    private val headView = FloatArray(16)

    /** إزاحة الالتفاف عند إعادة التوسيط. */
    private val recenter = FloatArray(16)
    private val composed = FloatArray(16)

    @Volatile private var hasReading = false

    private val tiltEnuToGl = FloatArray(16)

    init {
        Matrix.setIdentityM(headView, 0)
        Matrix.setIdentityM(recenter, 0)
        Matrix.setIdentityM(composed, 0)
        // إطار الحساس: X شرق، Y شمال، Z فوق.
        // إطار OpenGL: X يمين، Y فوق، Z نحو المستخدم.
        // دوران -90 حول X ينقلنا بينهما.
        Matrix.setRotateM(tiltEnuToGl, 0, -90f, 1f, 0f, 0f)
    }

    val isAvailable: Boolean get() = sensor != null

    fun start() {
        sensor?.let {
            sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME)
        }
    }

    fun stop() {
        sensorManager.unregisterListener(this)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_GAME_ROTATION_VECTOR &&
            event.sensor.type != Sensor.TYPE_ROTATION_VECTOR
        ) return

        SensorManager.getRotationMatrixFromVector(rotationMatrix, event.values)

        // الجهاز بالوضع الأفقي: المحور X الجديد هو Y القديم، و Y الجديد هو -X.
        // إذا طلعت الصورة مقلوبة على صندوقك، بدّل السطر لـ AXIS_MINUS_Y, AXIS_X.
        SensorManager.remapCoordinateSystem(
            rotationMatrix,
            SensorManager.AXIS_Y,
            SensorManager.AXIS_MINUS_X,
            remapped
        )

        // remapped تنقل من إحداثيات الجهاز إلى إطار الحساس.
        // نريد: من إطار المشهد إلى إحداثيات العين، فنركّب الميلان ثم ننقل.
        Matrix.multiplyMM(tilted, 0, tiltEnuToGl, 0, remapped, 0)
        Matrix.transposeM(raw, 0, tilted, 0)

        synchronized(headView) {
            System.arraycopy(raw, 0, headView, 0, 16)
            hasReading = true
        }
    }

    /**
     * يملأ [out] بمصفوفة النظر الحالية. تُستدعى من خيط الرسم بآخر لحظة
     * قبل الرسم — كل ملي ثانية تأخير هنا تُحسّ بالعين.
     */
    fun getHeadView(out: FloatArray) {
        synchronized(headView) {
            if (!hasReading) {
                Matrix.setIdentityM(out, 0)
                return
            }
            Matrix.multiplyMM(composed, 0, headView, 0, recenter, 0)
            System.arraycopy(composed, 0, out, 0, 16)
        }
    }

    /** يخلّي الاتجاه الحالي هو الأمام. */
    fun recenter() {
        synchronized(headView) {
            if (!hasReading) return
            // نأخذ دوران الالتفاف الحالي فقط، حتى لا نميل الأفق.
            val yaw = Math.atan2(
                headView[8].toDouble(), headView[10].toDouble()
            ).toFloat()
            Matrix.setRotateM(recenter, 0, Math.toDegrees(yaw.toDouble()).toFloat(), 0f, 1f, 0f)
        }
    }
}
