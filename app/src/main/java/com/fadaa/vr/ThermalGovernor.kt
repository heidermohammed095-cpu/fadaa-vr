package com.fadaa.vr

import android.content.Context
import android.os.Build
import android.os.PowerManager

/**
 * ننزل الجودة قبل ما يختنق الجهاز، مو بعده.
 *
 * الاختناق المفاجئ يسوي تقطيع، والتقطيع هو اللي يسبب الدوخة.
 * التخفيض التدريجي ما ينلاحظ تقريبًا.
 */
class ThermalGovernor(context: Context) {

    private val power = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    private var listener: PowerManager.OnThermalStatusChangedListener? = null

    /** يُستدعى بمقياس جودة جديد بين 0.6 و 1.0 */
    var onScaleChanged: ((Float) -> Unit)? = null

    fun start() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        val l = PowerManager.OnThermalStatusChangedListener { status ->
            onScaleChanged?.invoke(scaleFor(status))
        }
        listener = l
        power.addThermalStatusListener(l)
        onScaleChanged?.invoke(scaleFor(power.currentThermalStatus))
    }

    fun stop() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return
        listener?.let { power.removeThermalStatusListener(it) }
        listener = null
    }

    private fun scaleFor(status: Int): Float = when (status) {
        PowerManager.THERMAL_STATUS_NONE,
        PowerManager.THERMAL_STATUS_LIGHT -> 1.0f
        PowerManager.THERMAL_STATUS_MODERATE -> 0.85f
        PowerManager.THERMAL_STATUS_SEVERE -> 0.72f
        else -> 0.6f
    }
}
