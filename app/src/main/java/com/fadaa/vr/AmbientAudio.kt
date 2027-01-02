package com.fadaa.vr

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import java.util.Random
import kotlin.math.PI
import kotlin.math.sin

/**
 * أصوات البيئة مولّدة بالحساب: طقطقة النار، المطر، الريح، الطيور.
 * ما نحتاج ملفات صوت، والصوت ما يتكرر بشكل ينلاحظ.
 */
class AmbientAudio {
    private val rate = 22050
    @Volatile private var env = "room"
    @Volatile var volume = 0.6f
    @Volatile private var running = false
    private var thread: Thread? = null
    private val rnd = Random()

    fun setEnvironment(id: String) { env = id }

    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "fadaa-audio").also { it.start() }
    }

    fun stop() {
        running = false
        thread?.join(300)
        thread = null
    }

    private fun loop() {
        val minBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = try {
            AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(rate)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf, 8192))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        } catch (e: Exception) {
            running = false
            return
        }
        track.play()
        val buf = ShortArray(1024)

        var brown = 0f
        var lp1 = 0f; var lp2 = 0f; var hpPrev = 0f; var hpOut = 0f
        var crackleEnv = 0f; var crackleAmp = 0f
        var windPhase = 0.0
        var birdT = 0f; var birdFreq = 0f; var birdLeft = 0; var birdNotes = 0; var birdGap = 0
        var nextBird = rate * 3
        var gain = 0f

        while (running) {
            val e = env
            val target = if (e == "room") 0f else volume
            for (i in buf.indices) {
                gain += (target - gain) * 0.0005f
                val white = rnd.nextFloat() * 2f - 1f
                brown = (brown + 0.02f * white) / 1.02f
                lp1 += 0.08f * (white - lp1)
                lp2 += 0.35f * (white - lp2)
                hpOut = 0.97f * (hpOut + white - hpPrev); hpPrev = white
                var s = 0f
                when (e) {
                    "campfire" -> {
                        s += brown * 2.2f                       // هدير خفيف
                        if (rnd.nextFloat() < 11f / rate) {     // طقطقة
                            crackleEnv = 1f; crackleAmp = 0.25f + rnd.nextFloat() * 0.7f
                        }
                        crackleEnv *= 0.9965f
                        s += hpOut * crackleEnv * crackleAmp
                        if (rnd.nextFloat() < 1.2f / rate) crackleEnv = 1.4f  // فرقعة
                        s += lp2 * 0.05f                        // مطر بعيد
                    }
                    "desert", "snow" -> {
                        windPhase += 2 * PI * 0.07 / rate
                        val lfo = 0.55f + 0.45f * sin(windPhase).toFloat()
                        s += lp1 * 0.9f * lfo + brown * 1.2f
                    }
                    "forest" -> {
                        windPhase += 2 * PI * 0.05 / rate
                        s += lp1 * 0.35f * (0.6f + 0.4f * sin(windPhase).toFloat())
                        nextBird--
                        if (nextBird <= 0 && birdNotes == 0) {
                            birdNotes = 2 + rnd.nextInt(5); birdGap = 0
                            nextBird = rate * (3 + rnd.nextInt(6))
                        }
                        if (birdNotes > 0) {
                            if (birdLeft <= 0) {
                                if (birdGap > 0) birdGap-- else {
                                    birdLeft = (rate * (0.06f + rnd.nextFloat() * 0.07f)).toInt()
                                    birdFreq = 2600f + rnd.nextFloat() * 1800f
                                    birdT = 0f
                                }
                            } else {
                                birdT += 1f / rate
                                birdLeft--
                                val f = birdFreq * (1f + 0.35f * birdT * 10f)
                                val envB = sin(PI.toFloat() * (birdLeft.toFloat() / (rate * 0.1f)).coerceIn(0f, 1f))
                                s += sin(2f * PI.toFloat() * f * birdT) * 0.22f * envB
                                if (birdLeft <= 0) { birdNotes--; birdGap = (rate * 0.05f).toInt() }
                            }
                        }
                    }
                    "fog" -> {
                        s += lp2 * 0.32f + lp1 * 0.15f          // مطر هادئ
                        if (rnd.nextFloat() < 30f / rate) crackleEnv = 0.6f
                        crackleEnv *= 0.992f
                        s += hpOut * crackleEnv * 0.12f
                    }
                }
                val v = (s * gain * 0.6f).coerceIn(-1f, 1f)
                buf[i] = (v * 32000f).toInt().toShort()
            }
            track.write(buf, 0, buf.size)
        }
        try { track.stop() } catch (e: Exception) {}
        track.release()
    }
}
