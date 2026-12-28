// Taken from the "Live Translate" project (Apache License 2.0, see /LICENSE-APACHE.txt); package renamed.
package com.livetranslate.pro

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Light clean-up of captured movie audio before it is sent for translation:
 * a high-pass filter against rumble, then automatic gain that raises quiet audio and lowers loud audio.
 * Works on 16-bit little-endian mono PCM. Not thread-safe.
 */
class SpeechEnhancer(sampleRate: Int) {
    private val b0: Double
    private val b1: Double
    private val b2: Double
    private val a1: Double
    private val a2: Double
    private var x1 = 0.0
    private var x2 = 0.0
    private var y1 = 0.0
    private var y2 = 0.0
    private var gain = 1.0

    init {
        // Second-order Butterworth high-pass
        val w = 2.0 * Math.PI * CUTOFF_HZ / sampleRate
        val alpha = sin(w) / sqrt(2.0)
        val cosW = cos(w)
        val a0 = 1.0 + alpha
        b0 = (1.0 + cosW) / 2.0 / a0
        b1 = -(1.0 + cosW) / a0
        b2 = b0
        a1 = -2.0 * cosW / a0
        a2 = (1.0 - alpha) / a0
    }

    fun process(pcm: ByteArray): ByteArray {
        val count = pcm.size / 2
        if (count == 0) return pcm

        val samples = DoubleArray(count)
        var sum = 0.0
        var peak = 0.0
        for (i in 0 until count) {
            val x = ((pcm[i * 2].toInt() and 0xFF) or (pcm[i * 2 + 1].toInt() shl 8)).toDouble()
            val y = b0 * x + b1 * x1 + b2 * x2 - a1 * y1 - a2 * y2
            x2 = x1
            x1 = x
            y2 = y1
            y1 = y
            samples[i] = y
            sum += y * y
            peak = max(peak, abs(y))
        }

        val rms = sqrt(sum / count)
        // Near silence: drift back to 1 so background hiss is not boosted.
        val wanted = if (rms < SILENCE_RMS) 1.0 else (TARGET_RMS / rms).coerceIn(MIN_GAIN, MAX_GAIN)
        val speed = if (wanted < gain) 0.5 else 0.2
        var next = gain + (wanted - gain) * speed
        // Never push this chunk into clipping.
        val ceiling = if (peak > 0) PEAK_LIMIT / peak else MAX_GAIN
        next = min(next, ceiling)
        val start = min(gain, ceiling)

        val out = pcm.copyOf()
        for (i in 0 until count) {
            val g = start + (next - start) * (i + 1) / count
            val v = (samples[i] * g).roundToInt().coerceIn(-32768, 32767)
            out[i * 2] = (v and 0xFF).toByte()
            out[i * 2 + 1] = ((v shr 8) and 0xFF).toByte()
        }
        gain = next
        return out
    }

    private companion object {
        const val CUTOFF_HZ = 100.0
        const val TARGET_RMS = 3000.0
        const val SILENCE_RMS = 50.0
        const val MIN_GAIN = 0.3
        const val MAX_GAIN = 5.0
        const val PEAK_LIMIT = 30000.0
    }
}
