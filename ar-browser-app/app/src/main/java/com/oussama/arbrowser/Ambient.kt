package com.oussama.arbrowser

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin

/**
 * Background sounds made on the fly (no files to download): sea waves, rain, wind, a fire, a night
 * with crickets. Each is shaped noise, slowly changing so it never sounds like a loop.
 */
class Ambient {
    companion object {
        const val OFF = 0; const val WAVES = 1; const val RAIN = 2; const val WIND = 3; const val FIRE = 4; const val NIGHT = 5
        val names = listOf("بدون صوت", "موج البحر", "مطر", "ريح", "نار المخيّم", "ليل وصراصير")
    }

    @Volatile var kind = OFF
        private set
    @Volatile var volume = 0.6f
    @Volatile private var running = false
    private var thread: Thread? = null

    fun play(k: Int) {
        kind = k
        if (k == OFF) stop() else if (!running) {
            running = true
            thread = Thread { loop() }.apply { start() }
        }
    }

    fun pause() { if (running) { running = false; thread?.join(400); thread = null } }
    fun resume() { if (kind != OFF) play(kind) }
    fun stop() { pause() }

    private fun loop() {
        val sr = 44100
        val min = AudioTrack.getMinBufferSize(sr, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(sr).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
            .setBufferSizeInBytes(maxOf(min, 16384))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track.play()
        val buf = ShortArray(4096)
        val rnd = java.util.Random()
        var t = 0.0
        val dt = 1.0 / sr
        // per-channel filter state (left, right) so the sound is wide, not mono
        val brown = DoubleArray(2); val lp = DoubleArray(2); val lp2 = DoubleArray(2)
        var drop = 0.0; var crack = 0.0
        while (running) {
            val k = kind
            for (i in buf.indices step 2) {
                t += dt
                for (c in 0..1) {
                    val w = rnd.nextDouble() * 2 - 1
                    brown[c] = (brown[c] + w * 0.02) * 0.998
                    var out: Double
                    when (k) {
                        WAVES -> {
                            val phase = 2 * PI * t / 8.5 + sin(t * 0.21) * 1.3 + c * 0.4
                            val env = 0.12 + 0.88 * (0.5 + 0.5 * sin(phase)).pow(3.0)
                            lp[c] += (w - lp[c]) * 0.08
                            out = brown[c] * 2.6 * env + (w - lp[c]) * 0.10 * env * env
                        }
                        RAIN -> {
                            lp[c] += (w - lp[c]) * 0.25
                            out = (w - lp[c]) * 0.22 + lp[c] * 0.05
                            if (c == 0 && rnd.nextDouble() < 0.0007) drop = 0.4 + rnd.nextDouble() * 0.5
                            out += drop * (rnd.nextDouble() * 2 - 1) * (if (c == 0) 1.0 else 0.6)
                        }
                        WIND -> {
                            val a = 0.006 + 0.03 * (0.5 + 0.5 * sin(2 * PI * t / 11 + c))
                            lp[c] += (w - lp[c]) * a
                            lp2[c] += (lp[c] - lp2[c]) * a
                            out = lp2[c] * 9 * (0.45 + 0.55 * (0.5 + 0.5 * sin(2 * PI * t / 6.5 + 1 + c * 0.7)))
                        }
                        FIRE -> {
                            out = brown[c] * 1.4
                            if (c == 0 && rnd.nextDouble() < 0.0005) crack = 0.5 + rnd.nextDouble() * 0.5
                            lp[c] += (w - lp[c]) * 0.5
                            out += crack * lp[c] * 1.2
                        }
                        NIGHT -> {
                            lp[c] += (w - lp[c]) * 0.01
                            val gate = if ((t * 32) % 1.0 < 0.5 && ((t + c * 0.37) / 1.3) % 1.0 < 0.3) 1.0 else 0.0
                            out = lp[c] * 3 + sin(2 * PI * (4300 + c * 180) * t) * 0.06 * gate
                        }
                        else -> out = 0.0
                    }
                    val v = (out * volume).coerceIn(-1.0, 1.0)
                    buf[i + c] = (v * 32000).toInt().toShort()
                }
                drop *= 0.9965; crack *= 0.993
            }
            track.write(buf, 0, buf.size)
        }
        track.stop()
        track.release()
    }
}
