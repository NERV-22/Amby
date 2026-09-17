package com.patrick.underlay.audio

/**
 * A cloud of short, exponentially-decaying noise bursts — the "drops" in rain
 * and the "crackles" in a fire. Round-robins across [slots] envelopes so bursts
 * can overlap. [density] is the per-sample trigger probability.
 */
class GrainCloud(
    private val slots: Int,
    private val density: Float,
    private val decayCoeff: Float,
    seed: Long,
) {
    private val rng = Xorshift(seed)
    private val env = FloatArray(slots)
    private val amp = FloatArray(slots)
    private var rr = 0

    /** One sample of summed grain noise, pre-filtering. */
    fun process(): Float {
        if (rng.next() > 1f - 2f * density) {
            rr = (rr + 1) % slots
            env[rr] = 1f
            amp[rr] = 0.5f + 0.5f * ((rng.next() + 1f) * 0.5f)
        }
        var s = 0f
        for (i in 0 until slots) {
            val e = env[i]
            if (e > 1e-4f) {
                s += rng.next() * e * amp[i]
                env[i] = e * decayCoeff
            }
        }
        return s
    }
}
