package com.patrick.underlay.audio

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Loops decoded PCM (16-bit shorts) seamlessly, even when the source has
 * leading/trailing silence or doesn't loop cleanly. Two steps, done once:
 *
 *   1. Trim dead air from the very start and end (padding only — quiet passages
 *      *inside* the sound are preserved).
 *   2. Equal-power cross-fade the tail into the head over ~200 ms.
 *
 * After that, playback is a plain index wrap. Samples are converted to float in
 * [render] so the mixer sees the same [-1, 1] range as every other source.
 */
class FileSource(pcm: DecodedPcm) : Source {

    private val loopL: ShortArray
    private val loopR: ShortArray
    private val length: Int
    private var idx = 0

    init {
        val srcL = pcm.left
        val srcR = pcm.right
        val (start, end) = trimBounds(srcL, srcR)
        val n = end - start + 1
        val xf = minOf(CROSSFADE_FRAMES, n / 3) // ~200 ms, never over a third
        val loopLen = (n - xf).coerceAtLeast(1)

        val outL = ShortArray(loopLen)
        val outR = ShortArray(loopLen)
        System.arraycopy(srcL, start, outL, 0, loopLen)
        System.arraycopy(srcR, start, outR, 0, loopLen)
        // Overlap-add the trailing xf samples onto the head, equal-power.
        for (i in 0 until xf) {
            val t = i.toFloat() / xf
            val fadeIn = sin(t * (PI.toFloat() / 2f))
            val fadeOut = cos(t * (PI.toFloat() / 2f))
            val tail = start + loopLen + i
            outL[i] = (outL[i] * fadeIn + srcL[tail] * fadeOut).toInt().toShort()
            outR[i] = (outR[i] * fadeIn + srcR[tail] * fadeOut).toInt().toShort()
        }
        loopL = outL
        loopR = outR
        length = loopLen
    }

    override fun render(outL: FloatArray, outR: FloatArray, frames: Int) {
        var i = idx
        for (f in 0 until frames) {
            outL[f] = loopL[i] * INV
            outR[f] = loopR[i] * INV
            i++
            if (i >= length) i = 0
        }
        idx = i
    }

    private companion object {
        const val INV = 1f / 32768f
        val CROSSFADE_FRAMES = SAMPLE_RATE / 5      // ~200 ms
        const val SILENCE_FLOOR = 3                 // ~ -80 dBFS in short units
        const val SILENCE_REL = 0.02f               // 2% of peak
        val GUARD_FRAMES = SAMPLE_RATE / 200        // keep ~5 ms of the ramp

        /** First/last non-silent frame (inclusive). Falls back to the full span
         *  if trimming would remove essentially everything. */
        fun trimBounds(l: ShortArray, r: ShortArray): Pair<Int, Int> {
            val n = l.size
            if (n == 0) return 0 to 0

            var peak = 0
            for (i in 0 until n) peak = max(peak, max(abs(l[i].toInt()), abs(r[i].toInt())))
            if (peak <= SILENCE_FLOOR) return 0 to (n - 1)

            val thr = max(SILENCE_FLOOR, (peak * SILENCE_REL).toInt())

            var start = 0
            while (start < n && max(abs(l[start].toInt()), abs(r[start].toInt())) < thr) start++
            var end = n - 1
            while (end > start && max(abs(l[end].toInt()), abs(r[end].toInt())) < thr) end--

            start = (start - GUARD_FRAMES).coerceAtLeast(0)
            end = (end + GUARD_FRAMES).coerceAtMost(n - 1)

            if (end - start + 1 < n / 10) return 0 to (n - 1) // detection looks wrong
            return start to end
        }
    }
}
