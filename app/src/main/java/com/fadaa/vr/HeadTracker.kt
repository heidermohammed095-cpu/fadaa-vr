package com.fadaa.vr

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.opengl.Matrix
import android.view.Surface
import kotlin.math.atan2

/**
 * اتجاه الراس من حساسات الجهاز.
 *
 * نسخة أولى كانت تركّب المصفوفات بالترتيب الغلط — العالم كان يطلع
 * خلفك ومقلوب. هذي النسخة متحقق منها رقمياً (checks/head_math.py):
 *
 *   V = A · C
 *   A = مصفوفة الحساس بعد إعادة ترتيب المحاور، مقروءة بترتيب OpenGL
 *       = من إحداثيات الأرض (شرق، شمال، فوق) إلى إحداثيات الجهاز
 *   C = دوران +90 حول X = من إحداثيات المشهد (Y فوق، ‎-Z قدّام) إلى الأرض
 */
class HeadTracker(context: Context, private val displayRotation: Int) : SensorEventListener {

    private val sensorManager =
        context.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val sensor: Sensor? =
        sensorManager.getDefaultSensor(Sensor.TYPE_GAME_ROTATION_VECTOR)
            ?: sensorManager.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)

    private val rot = FloatArray(16)
    private val remapped = FloatArray(16)
    private val sceneToEnu = FloatArray(16)
    private val view = FloatArray(16)
    private val recenter = FloatArray(16)
    private val composed = FloatArray(16)
    private val vec4 = FloatArray(4)
    private val tmp = FloatArray(16)

    @Volatile private var hasReading = false

    /** للاختبار الآلي على المحاكي: منظر ثابت بدون حساسات. */
    @Volatile var fixedPose = false

    init {
        Matrix.setIdentityM(view, 0)
        Matrix.setIdentityM(recenter, 0)
        Matrix.setRotateM(sceneToEnu, 0, 90f, 1f, 0f, 0f)
    }

    val isAvailable: Boolean get() = sensor != null

    fun start() {
        sensor?.let { sensorManager.registerListener(this, it, SensorManager.SENSOR_DELAY_GAME) }
    }

    fun stop() {
        sensorManager.unregisterListener(this)
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onSensorChanged(event: SensorEvent) {
        // بعض أجهزة سامسونج ترجع خمس قيم وتكسر الدالة — نكتفي بأربع.
        if (event.values.size > 4) {
            System.arraycopy(event.values, 0, vec4, 0, 4)
            SensorManager.getRotationMatrixFromVector(rot, vec4)
        } else {
            SensorManager.getRotationMatrixFromVector(rot, event.values)
        }

        val (ax, ay) = when (displayRotation) {
            Surface.ROTATION_90 -> SensorManager.AXIS_Y to SensorManager.AXIS_MINUS_X
            Surface.ROTATION_180 -> SensorManager.AXIS_MINUS_X to SensorManager.AXIS_MINUS_Y
            Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Y to SensorManager.AXIS_X
            else -> SensorManager.AXIS_X to SensorManager.AXIS_Y
        }
        SensorManager.remapCoordinateSystem(rot, ax, ay, remapped)

        synchronized(view) {
            Matrix.multiplyMM(view, 0, remapped, 0, sceneToEnu, 0)
            hasReading = true
        }
    }

    /** مصفوفة النظر الحالية (من المشهد إلى العين). */
    fun getHeadView(out: FloatArray) {
        if (fixedPose) {
            Matrix.setIdentityM(out, 0)
            return
        }
        synchronized(view) {
            if (!hasReading) {
                Matrix.setIdentityM(out, 0)
                return
            }
            Matrix.multiplyMM(composed, 0, view, 0, recenter, 0)
            System.arraycopy(composed, 0, out, 0, 16)
        }
    }

    /** يخلّي اتجاه النظر الحالي هو القدّام، بدون ما يميل الأفق. */
    fun recenter() {
        synchronized(view) {
            if (!hasReading) return
            Matrix.multiplyMM(composed, 0, view, 0, recenter, 0)
            // اتجاه النظر بالعالم = سالب الصف الثالث من مصفوفة النظر.
            val fx = -composed[2]
            val fz = -composed[10]
            val yaw = Math.toDegrees(atan2(fx.toDouble(), (-fz).toDouble())).toFloat()
            Matrix.setRotateM(tmp, 0, -yaw, 0f, 1f, 0f)
            System.arraycopy(recenter, 0, composed, 0, 16)
            Matrix.multiplyMM(recenter, 0, composed, 0, tmp, 0)
        }
    }
}
