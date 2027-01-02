package com.fadaa.vr

import android.content.Context

/** كل إعدادات المستخدم. تنحفظ وترجع بعد ما تسكّر التطبيق. */
class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("fadaa_settings", Context.MODE_PRIVATE)

    /** وضع النظارة (نص لكل عين) أو وضع الشاشة (صورة وحدة، تمسك الموبايل بيدك). */
    @Volatile var stereo = prefs.getBoolean("stereo", true)
    @Volatile var environment: String = prefs.getString("environment", "room") ?: "room"

    @Volatile var screenBrightness = prefs.getFloat("screenBrightness", 1.0f)
    @Volatile var roomBrightness = prefs.getFloat("roomBrightness", 0.9f)
    @Volatile var distance = prefs.getFloat("distance", 1.5f)
    @Volatile var curvature = prefs.getFloat("curvature", 0.25f)
    @Volatile var passScale = prefs.getFloat("passScale", 1.0f)
    @Volatile var wideCamera = prefs.getBoolean("wideCamera", true)
    /** تثبيت الشاشات بالغرفة بـ ARCore (يعرف مكانك مو بس اتجاهك). */
    @Volatile var useAr = prefs.getBoolean("useAr", true)

    @Volatile var handTracking = prefs.getBoolean("handTracking", true)
    @Volatile var gazeControl = prefs.getBoolean("gazeControl", true)
    @Volatile var dwellClick = prefs.getBoolean("dwellClick", false)

    @Volatile var ambientVolume = prefs.getFloat("ambientVolume", 0.6f)

    var tutorialDone: Boolean
        get() = prefs.getBoolean("tutorialDone", false)
        set(v) { prefs.edit().putBoolean("tutorialDone", v).apply() }

    var windowsJson: String
        get() = prefs.getString("windows", "") ?: ""
        set(v) { prefs.edit().putString("windows", v).apply() }

    fun save() {
        prefs.edit()
            .putBoolean("stereo", stereo)
            .putString("environment", environment)
            .putFloat("screenBrightness", screenBrightness)
            .putFloat("roomBrightness", roomBrightness)
            .putFloat("distance", distance)
            .putFloat("curvature", curvature)
            .putFloat("passScale", passScale)
            .putBoolean("wideCamera", wideCamera)
            .putBoolean("useAr", useAr)
            .putBoolean("handTracking", handTracking)
            .putBoolean("gazeControl", gazeControl)
            .putBoolean("dwellClick", dwellClick)
            .putFloat("ambientVolume", ambientVolume)
            .apply()
    }
}
