package com.patrick.underlay.audio

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin

/** Fixed engine sample rate. Everything downstream assumes 44.1 kHz stereo. */
const val SAMPLE_RATE = 44100

/**
 * Fast, allocation-free pseudo-random source. One instance per noise channel so
 * left and right are decorrelated (that decorrelation is what gives noise its
 * stereo width). Quality is far beyond what white noise needs.
 */
class Xorshift(seed: Long) {
    private var s = if (seed == 0L) 0x9E3779B97F4A7C15uL.toLong() else seed

    /** Uniform white noise in [-1, 1). */
    fun next(): Float {
        var x = s
        x = x xor (x shl 13)
        x = x xor (x ushr 7)
        x = x xor (x shl 17)
        s = x
        // Top 24 bits -> [0,1) -> [-1,1).
        val u = (x ushr 40).toInt() // 24-bit
        return (u / 8_388_608.0f) - 1.0f
    }
}

/** One-pole low-pass. `setCutoff` may be called per-sample (used for sweeps). */
class OnePoleLowPass {
    private var a = 0.0f
    private var z = 0.0f

    fun setCutoff(hz: Float) {
        val fc = hz.coerceIn(1.0f, SAMPLE_RATE / 2.0f - 1.0f)
        a = exp(-2.0 * PI * fc / SAMPLE_RATE).toFloat()
    }

    fun process(x: Float): Float {
        z = (1.0f - a) * x + a * z
        return z
    }
}

/** One-pole high-pass built as input minus its low-passed part. */
class OnePoleHighPass {
    private val lp = OnePoleLowPass()
    fun setCutoff(hz: Float) = lp.setCutoff(hz)
    fun process(x: Float): Float = x - lp.process(x)
}

/**
 * Transposed Direct Form II biquad. Coefficients set once for band-pass use in
 * the rain/fan generators.
 */
class Biquad {
    private var b0 = 1f; private var b1 = 0f; private var b2 = 0f
    private var a1 = 0f; private var a2 = 0f
    private var z1 = 0f; private var z2 = 0f

    /** Constant skirt-gain band-pass centred at [freq] with quality [q]. */
    fun bandPass(freq: Float, q: Float) {
        val w0 = 2.0 * PI * freq / SAMPLE_RATE
        val cw = cos(w0)
        val sw = sin(w0)
        val alpha = (sw / (2.0 * q)).toFloat()
        val a0 = 1.0f + alpha
        b0 = alpha / a0
        b1 = 0.0f
        b2 = -alpha / a0
        a1 = (-2.0 * cw).toFloat() / a0
        a2 = (1.0f - alpha) / a0
    }

    fun process(x: Float): Float {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y
    }
}

/**
 * One-pole exponential smoother for gains. `fast` (~40 ms) tracks slider moves
 * without a laggy feel; the slow variant is used for the start/stop fade.
 */
class SmoothParam(initial: Float, timeConstantSeconds: Float) {
    var target: Float = initial
    var value: Float = initial
        private set
    private val coeff: Float =
        (1.0 - exp(-1.0 / (timeConstantSeconds.toDouble() * SAMPLE_RATE))).toFloat()

    fun step(): Float {
        value += (target - value) * coeff
        return value
    }
}
