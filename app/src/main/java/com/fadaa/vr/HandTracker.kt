package com.fadaa.vr

import android.content.Context
import android.graphics.Bitmap
import android.media.Image
import android.os.SystemClock
import android.util.Log
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.framework.image.MPImage
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.core.Delegate
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarkerResult
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.hypot

/** يد وحدة بإحداثيات صورة الكاميرا (0..1، u يمين، v تحت). */
class HandSample(
    val u: Float,
    val v: Float,
    /** المسافة بين الإبهام والسبابة مقسومة على حجم الكف. أصغر = قرصة. */
    val pinch: Float,
    /** نقاط اليد الـ21 (u,v) حتى نرسمها فوق يدك — تعرف إن التتبع شايفك. */
    val lm: FloatArray? = null,
)

class HandFrame(val hands: List<HandSample>, val timeMs: Long, val synthetic: Boolean = false)

/**
 * تتبع اليد بالكاميرا الخلفية — نفس اللي بالفيديو: تمد يدك قدام
 * الموبايل، وقرصة الإبهام ويّا السبابة تضغط.
 *
 * النموذج من MediaPipe يشتغل على المعالج بالكامل بدون إنترنت.
 * إذا النموذج مو موجود أو الجهاز ما يدعمه، التتبع يطفى بهدوء
 * وباقي التطبيق يشتغل بالنظر والزر واللمس.
 */
class HandTracker(private val context: Context) {

    @Volatile var available = false; private set
    @Volatile var status = "يجهّز…"; private set
    @Volatile var latest: HandFrame? = null; private set

    /** كل إطار يد يوصل هنا بالترتيب — حتى ما يضيع إطار ولا ينحسب مرتين. */
    @Volatile var onFrame: ((HandFrame) -> Unit)? = null

    private fun publish(f: HandFrame) {
        latest = f
        onFrame?.invoke(f)
    }

    private var landmarker: HandLandmarker? = null
    private val busy = AtomicBoolean(false)
    private val worker = Executors.newSingleThreadExecutor()

    private var bitmap: Bitmap? = null
    private var pixels = IntArray(0)
    private var lastTs = 0L
    @Volatile private var busySince = 0L

    fun init() {
        worker.execute {
            try {
                val bytes = context.assets.open(MODEL).use { it.readBytes() }
                val buf = ByteBuffer.allocateDirect(bytes.size).order(ByteOrder.nativeOrder())
                buf.put(bytes)
                buf.rewind()
                landmarker = try {
                    build(buf, Delegate.GPU).also { status = "جاهز (كرت الشاشة)" }
                } catch (t: Throwable) {
                    Log.i(TAG, "كرت الشاشة ما يدعم التتبع، نستخدم المعالج: ${t.message}")
                    buf.rewind()
                    build(buf, Delegate.CPU).also { status = "جاهز (المعالج)" }
                }
                available = true
                Log.i(TAG, "تتبع اليد جاهز: $status")
            } catch (t: Throwable) {
                available = false
                status = "غير متوفر: ${t.javaClass.simpleName}"
                Log.w(TAG, "تتبع اليد غير متوفر", t)
            }
        }
    }

    private fun build(buf: ByteBuffer, delegate: Delegate): HandLandmarker {
                val base = BaseOptions.builder()
                    .setModelAssetBuffer(buf)
                    .setDelegate(delegate)
                    .build()
                val opts = HandLandmarker.HandLandmarkerOptions.builder()
                    .setBaseOptions(base)
                    .setNumHands(1)
                    .setMinHandDetectionConfidence(0.5f)
                    .setMinHandPresenceConfidence(0.5f)
                    .setMinTrackingConfidence(0.5f)
                    .setRunningMode(RunningMode.LIVE_STREAM)
                    .setResultListener { result: HandLandmarkerResult, _: MPImage -> onResult(result) }
                    .setErrorListener { e: RuntimeException ->
                        Log.w(TAG, "خطأ بالتتبع: ${e.message}")
                        busy.set(false)
                    }
                    .build()
                return HandLandmarker.createFromOptions(context, opts)
    }

    val isBusy: Boolean get() = busy.get()
    private var lastSubmit = 0L

    /** صورة من ARCore: التحويل بخيط التتبع حتى ما يوقف الرسم. */
    fun submitAsync(image: Image, rotation: Int) {
        worker.execute { submit(image, rotation, true) }
    }

    /** من خيط الكاميرا. يسكّر الصورة دائماً. */
    fun submit(image: Image, rotation: Int, enabled: Boolean) {
        // حد أقصى 25 إطار بالثانية: أكثر من هيج ما يفرق بالإحساس بس يحمّي الموبايل
        if (SystemClock.uptimeMillis() - lastSubmit < 38) { image.close(); return }
        val lm = landmarker
        // حماية: إذا ضاعت نتيجة لأي سبب، ما نبقى عالقين للأبد.
        if (busy.get() && SystemClock.uptimeMillis() - busySince > 600) busy.set(false)
        if (!enabled || lm == null || !busy.compareAndSet(false, true)) {
            image.close()
            return
        }
        busySince = SystemClock.uptimeMillis()
        lastSubmit = busySince
        val w = image.width
        val h = image.height
        try {
            if (bitmap == null || bitmap!!.width != w || bitmap!!.height != h) {
                bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                pixels = IntArray(w * h)
            }
            yuvToArgb(image, pixels, w, h, rotation == 180)
        } catch (e: Exception) {
            busy.set(false)
            return
        } finally {
            image.close()
        }
        val bmp = bitmap!!
        bmp.setPixels(pixels, 0, w, 0, 0, w, h)
        var ts = SystemClock.uptimeMillis()
        if (ts <= lastTs) ts = lastTs + 1
        lastTs = ts
        try {
            lm.detectAsync(BitmapImageBuilder(bmp).build(), ts)
        } catch (e: Exception) {
            busy.set(false)
        }
    }

    private fun onResult(r: HandLandmarkerResult) {
        val out = ArrayList<HandSample>(2)
        val aspect = (bitmap?.let { it.width.toFloat() / it.height }) ?: (16f / 9f)
        for (hand in r.landmarks()) {
            if (hand.size < 21) continue
            val wrist = hand[0]
            val thumb = hand[4]
            val index = hand[8]
            val middleMcp = hand[9]
            // نصحح النسبة لأن الإحداثيات موحّدة على العرض والارتفاع بشكل منفصل.
            val palm = hypot((wrist.x() - middleMcp.x()) * aspect, wrist.y() - middleMcp.y())
                .coerceAtLeast(1e-3f)
            // العمق (z) يفرق لما اليد مايلة جانبياً: بدونه الأصابع تبين ملتصقة وهي مو
            val dx = (thumb.x() - index.x()) * aspect
            val dy = thumb.y() - index.y()
            val dz = (thumb.z() - index.z()) * aspect
            val gap = kotlin.math.sqrt(dx * dx + dy * dy + dz * dz)
            val lm = FloatArray(42)
            for (k in 0 until 21) { lm[k * 2] = hand[k].x(); lm[k * 2 + 1] = hand[k].y() }
            out.add(
                HandSample(
                    u = (thumb.x() + index.x()) * 0.5f,
                    v = (thumb.y() + index.y()) * 0.5f,
                    pinch = gap / palm,
                    lm = lm,
                )
            )
        }
        publish(HandFrame(out, SystemClock.uptimeMillis()))
        busy.set(false)
    }

    /**
     * للاختبار: تسلسل إطارات يد وهمية (كل إطار قائمة أيادي). نجرّب بيه
     * السحب والتكبير على المحاكي اللي ما بيه يد حقيقية.
     */
    fun injectScript(frames: List<List<HandSample>>, stepMs: Long = 33) {
        Thread {
            for (f in frames) {
                publish(HandFrame(f, SystemClock.uptimeMillis(), synthetic = true))
                Thread.sleep(stepMs)
            }
        }.start()
    }

    /** للاختبار على المحاكي (ما بيه يد): يد وهمية ثابتة لمدة 20 ثانية. */
    fun injectForTest(u: Float) {
        Thread {
            val end = SystemClock.uptimeMillis() + 20000
            while (SystemClock.uptimeMillis() < end) {
                publish(HandFrame(listOf(HandSample(u, 0.5f, 1f)), SystemClock.uptimeMillis()))
                Thread.sleep(40)
            }
        }.start()
    }

    fun close() {
        worker.execute {
            try { landmarker?.close() } catch (e: Exception) {}
            landmarker = null
            available = false
        }
    }

    companion object {
        private const val TAG = "FadaaHand"
        const val MODEL = "hand_landmarker.task"

        /** YUV_420_888 → ARGB. الصورة صغيرة (640×360) فالحلقة البسيطة تكفي. */
        fun yuvToArgb(image: Image, out: IntArray, w: Int, h: Int, rotate180: Boolean) {
            val yP = image.planes[0]
            val uP = image.planes[1]
            val vP = image.planes[2]
            val yB = yP.buffer
            val uB = uP.buffer
            val vB = vP.buffer
            val yRow = yP.rowStride
            val yPix = yP.pixelStride
            val uvRow = uP.rowStride
            val uvPix = uP.pixelStride
            val yLim = yB.limit()
            val uLim = uB.limit()
            val vLim = vB.limit()
            for (j in 0 until h) {
                val yOff = j * yRow
                val uvOff = (j shr 1) * uvRow
                for (i in 0 until w) {
                    val yi = yOff + i * yPix
                    val ci = uvOff + (i shr 1) * uvPix
                    val y = if (yi < yLim) (yB.get(yi).toInt() and 0xff) else 0
                    val u = (if (ci < uLim) (uB.get(ci).toInt() and 0xff) else 128) - 128
                    val v = (if (ci < vLim) (vB.get(ci).toInt() and 0xff) else 128) - 128
                    var r = y + ((1436 * v) shr 10)
                    var g = y - ((352 * u + 731 * v) shr 10)
                    var b = y + ((1815 * u) shr 10)
                    r = if (r < 0) 0 else if (r > 255) 255 else r
                    g = if (g < 0) 0 else if (g > 255) 255 else g
                    b = if (b < 0) 0 else if (b > 255) 255 else b
                    val idx = if (rotate180) (h - 1 - j) * w + (w - 1 - i) else j * w + i
                    out[idx] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
                }
            }
        }
    }
}

/**
 * مرشّح One Euro: يهدّي الرجفة بالحركة البطيئة، ويلحق بسرعة بالحركة
 * السريعة. بدونه المؤشر يرجف ويصعب تضغط على زر صغير.
 */
class OneEuro(private val minCutoff: Float = 1.0f, private val beta: Float = 6f) {
    private var x = 0f
    private var dx = 0f
    private var t = 0L
    private var init = false

    fun reset() { init = false }

    fun filter(value: Float, timeMs: Long): Float {
        if (!init) {
            init = true; x = value; dx = 0f; t = timeMs
            return value
        }
        val dt = ((timeMs - t).coerceAtLeast(1L)) / 1000f
        t = timeMs
        val rawDx = (value - x) / dt
        val aD = alpha(1.0f, dt)
        dx += aD * (rawDx - dx)
        val cutoff = minCutoff + beta * kotlin.math.abs(dx)
        val a = alpha(cutoff, dt)
        x += a * (value - x)
        return x
    }

    private fun alpha(cutoff: Float, dt: Float): Float {
        val tau = 1f / (2f * Math.PI.toFloat() * cutoff)
        return 1f / (1f + tau / dt)
    }
}
