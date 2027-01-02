package com.fadaa.vr

import kotlin.math.hypot

/** وضع اليد الحالي. */
enum class HandPose { OPEN, TI, TM, TRI, FIST }

/**
 * اللي يستقبل الحركات المفهومة. كل الإحداثيات بصورة الكاميرا (0..1).
 */
interface GestureSink {
    /** أول نقرة خلصت. ترجع true إذا استهلكتها فوراً (مثل حرف بالكيبورد). */
    fun onFirstTap(pose: HandPose, u: Float, v: Float): Boolean
    fun onTap(pose: HandPose, count: Int, u: Float, v: Float)
    fun onHoldStart(pose: HandPose, u: Float, v: Float)
    /** du,dv = حركة الكف من بداية الضغط المستمر. */
    fun onHoldMove(pose: HandPose, du: Float, dv: Float)
    fun onHoldEnd(pose: HandPose)
}

/**
 * يفهم حركات اليد حسب الجدول اللي اتفقنا عليه:
 *
 *   إبهام+سبابة (TI)      مرة / مرتين / مستمر
 *   إبهام+وسطى (TM)       مرة / مرتين / مستمر
 *   إبهام+سبابة+وسطى (TRI) مرة / مرتين / مستمر
 *   قبضة (FIST)            مرة / مرتين / مستمر
 *
 * المؤشر = طرف السبابة. وقت الحركة نثبّت المؤشر بمكانه قبل ما تبدي
 * الأصابع تتسكر (السبابة تتحرك لما تقرص، فبدون هذا الضغطة تنزاح).
 */
class GestureRecognizer {
    var pose = HandPose.OPEN; private set
    var holding = false; private set
    /** نقرة وحدة خلصت وننتظر هل تجي الثانية. */
    var pendingTap: HandPose? = null; private set

    /** المؤشر المعروض (صورة الكاميرا). */
    var cursorU = 0.5f; private set
    var cursorV = 0.5f; private set
    /** أقرب إصبعين للإبهام ÷ الكف — الدائرة تصغر كل ما يقل. */
    var closeness = 1f; private set

    private val fu = OneEuro(1.2f, 5f)
    private val fv = OneEuro(1.2f, 5f)

    private var candidate = HandPose.OPEN
    private var candFrames = 0
    private var ti = false
    private var tm = false

    private var poseStart = 0L
    private var anchorU = 0f
    private var anchorV = 0f
    private var palmU0 = 0f
    private var palmV0 = 0f
    private var palmU = 0f
    private var palmV = 0f

    private var tapPose = HandPose.OPEN
    private var tapCount = 0
    private var tapEnd = 0L
    private var tapU = 0f
    private var tapV = 0f

    // تاريخ المؤشر: نرجع ~120 ملي ثانية حتى نلقى مكانه قبل ما تتسكر الأصابع
    private val histT = LongArray(16)
    private val histU = FloatArray(16)
    private val histV = FloatArray(16)
    private var histN = 0

    fun reset() {
        fu.reset(); fv.reset()
        candidate = HandPose.OPEN; candFrames = 0
        ti = false; tm = false
        histN = 0
    }

    /** اليد اختفت: ننهي أي ضغط مستمر. */
    fun lost(sink: GestureSink) {
        if (pose != HandPose.OPEN && holding) sink.onHoldEnd(pose)
        pose = HandPose.OPEN
        holding = false
        reset()
    }

    fun update(lm: FloatArray, aspect: Float, now: Long, sink: GestureSink) {
        fun d(a: Int, b: Int) = hypot((lm[a * 2] - lm[b * 2]) * aspect, lm[a * 2 + 1] - lm[b * 2 + 1])
        val palm = d(0, 9).coerceAtLeast(1e-3f)

        // مركز الكف: ما يتحرك لما تقرص، فنستخدمه للسحب والتكبير
        palmU = (lm[0] + lm[10] + lm[18] + lm[26] + lm[34]) / 5f
        palmV = (lm[1] + lm[11] + lm[19] + lm[27] + lm[35]) / 5f

        val rTI = d(4, 8) / palm
        val rTM = d(4, 12) / palm
        closeness = minOf(rTI, rTM)
        ti = if (ti) rTI < OFF else rTI < ON
        tm = if (tm) rTM < OFF else rTM < ON
        fun curled(tip: Int) = d(tip, 0) / palm < CURL
        val fist = curled(8) && curled(12) && curled(16) && curled(20)

        val raw = when {
            fist -> HandPose.FIST
            ti && tm -> HandPose.TRI
            ti -> HandPose.TI
            tm -> HandPose.TM
            else -> HandPose.OPEN
        }

        // المؤشر = طرف السبابة (مُنعّم)
        val cu = fu.filter(lm[16], now)
        val cv = fv.filter(lm[17], now)
        pushHist(now, cu, cv)

        // إطارين متتاليين بنفس الوضع حتى نصدّقه
        if (raw == candidate) candFrames++ else { candidate = raw; candFrames = 1 }
        if (candidate != pose && candFrames >= 2) changePose(candidate, now, sink)

        if (pose == HandPose.OPEN) {
            cursorU = cu; cursorV = cv
        } else {
            // وقت الحركة: المؤشر ثابت بمكانه + حركة الكف
            cursorU = anchorU + (palmU - palmU0)
            cursorV = anchorV + (palmV - palmV0)
            if (!holding && now - poseStart >= HOLD_MS) {
                holding = true
                // نقرة وحدة ثم ضغط مستمر = ضغط مستمر بس (مو إغلاق ثم تكبير)
                if (tapCount > 0 && tapPose == pose) { tapCount = 0; pendingTap = null }
                else if (tapCount > 0) flushTap(sink)
                sink.onHoldStart(pose, anchorU, anchorV)
            }
            if (holding) sink.onHoldMove(pose, palmU - palmU0, palmV - palmV0)
        }
    }

    /** كل إطار حتى لو ماكو يد: النقرة الوحدة تنطلق بعد ما يخلص وقت انتظار الثانية. */
    fun tick(now: Long, sink: GestureSink) {
        if (tapCount == 1 && pose == HandPose.OPEN && now - tapEnd > DOUBLE_MS) flushTap(sink)
    }

    private fun flushTap(sink: GestureSink) {
        val c = tapCount
        tapCount = 0
        pendingTap = null
        if (c > 0) sink.onTap(tapPose, c, tapU, tapV)
    }

    private fun changePose(next: HandPose, now: Long, sink: GestureSink) {
        val prev = pose
        if (prev != HandPose.OPEN) {
            if (holding) {
                sink.onHoldEnd(prev)
            } else if (now - poseStart < HOLD_MS) {
                // نقرة
                if (tapCount == 1 && tapPose == prev && now - tapEnd < DOUBLE_MS + 250) {
                    tapCount = 2
                    tapEnd = now
                    flushTap(sink)
                } else {
                    if (tapCount > 0) flushTap(sink)
                    tapPose = prev
                    tapU = anchorU; tapV = anchorV
                    tapEnd = now
                    if (sink.onFirstTap(prev, tapU, tapV)) {
                        tapCount = 0; pendingTap = null
                    } else {
                        tapCount = 1; pendingTap = prev
                    }
                }
            }
        }
        holding = false
        pose = next
        if (next != HandPose.OPEN) {
            poseStart = now
            val (au, av) = anchorAt(now - 120)
            anchorU = au; anchorV = av
            palmU0 = palmU; palmV0 = palmV
            // إذا بدت حركة ثانية بنفس النوع ونحن ننتظر، نخليها تكمل العدّ
            if (tapCount > 0 && tapPose != next) flushTap(sink)
        }
    }

    private fun pushHist(t: Long, u: Float, v: Float) {
        System.arraycopy(histT, 0, histT, 1, histT.size - 1)
        System.arraycopy(histU, 0, histU, 1, histU.size - 1)
        System.arraycopy(histV, 0, histV, 1, histV.size - 1)
        histT[0] = t; histU[0] = u; histV[0] = v
        if (histN < histT.size) histN++
    }

    private fun anchorAt(t: Long): Pair<Float, Float> {
        for (i in 0 until histN) if (histT[i] <= t) return histU[i] to histV[i]
        return if (histN > 0) histU[histN - 1] to histV[histN - 1] else cursorU to cursorV
    }

    companion object {
        /** إصبعين متلامسين: المسافة ÷ طول الكف. */
        const val ON = 0.30f
        const val OFF = 0.46f
        /** إصبع مثني إذا طرفه قريب من المعصم. */
        const val CURL = 1.15f
        const val HOLD_MS = 380L
        const val DOUBLE_MS = 420L
    }
}

/**
 * يد وهمية بـ21 مفصل للاختبار الآلي. الشكل تقريبي بس المسافات
 * مضبوطة حتى المميّز يشوفها مثل اليد الحقيقية.
 *
 * (cu, cv) = مكان طرف السبابة، s = طول الكف بإحداثيات الصورة.
 */
object HandSynth {
    fun make(cu: Float, cv: Float, pose: HandPose, aspect: Float = 16f / 9f, s: Float = 0.13f): FloatArray {
        val cx = cu + 0.30f * s / aspect
        val cy = cv + 0.75f * s
        val lm = FloatArray(42)
        fun set(i: Int, ox: Float, oy: Float) { lm[i * 2] = cx + ox * s / aspect; lm[i * 2 + 1] = cy + oy * s }
        set(0, 0f, 1f)
        val bases = floatArrayOf(-0.30f, 0.05f, 0f, 0f, 0.28f, 0.05f, 0.52f, 0.15f)
        for (f in 0 until 4) set(5 + f * 4, bases[f * 2], bases[f * 2 + 1])
        // الإبهام مفتوح
        set(1, -0.45f, 0.75f); set(2, -0.70f, 0.50f); set(3, -0.85f, 0.30f); set(4, -0.95f, 0.10f)
        fun finger(f: Int, tx: Float, ty: Float) {
            val bx = bases[f * 2]; val by = bases[f * 2 + 1]
            for (k in 1..3) set(5 + f * 4 + k, bx + (tx - bx) * k / 3f, by + (ty - by) * k / 3f)
        }
        fun extended(f: Int) = finger(f, bases[f * 2], bases[f * 2 + 1] - 0.80f)
        fun curled(f: Int) = finger(f, bases[f * 2] * 0.8f, bases[f * 2 + 1] + 0.30f)
        when (pose) {
            HandPose.OPEN -> for (f in 0 until 4) extended(f)
            HandPose.TI -> {
                finger(0, -0.55f, -0.35f); extended(1); extended(2); extended(3)
                set(4, -0.53f, -0.35f); set(3, -0.70f, -0.05f)
            }
            HandPose.TM -> {
                finger(0, -0.60f, -0.80f); finger(1, -0.25f, -0.35f); extended(2); extended(3)
                set(4, -0.23f, -0.33f); set(3, -0.60f, 0.0f)
            }
            HandPose.TRI -> {
                finger(0, -0.40f, -0.36f); finger(1, -0.30f, -0.34f); extended(2); extended(3)
                set(4, -0.35f, -0.32f); set(3, -0.65f, -0.02f)
            }
            HandPose.FIST -> {
                for (f in 0 until 4) curled(f)
                set(4, -0.20f, 0.25f); set(3, -0.45f, 0.40f)
            }
        }
        // طرف السبابة بمكان المؤشر المطلوب إذا اليد مفتوحة
        return lm
    }
}
