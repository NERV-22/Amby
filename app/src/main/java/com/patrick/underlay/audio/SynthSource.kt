package com.patrick.underlay.audio

import kotlin.math.PI
import kotlin.math.sin

/**
 * Real-time generator for every built-in sound. One instance per active layer.
 * Left and right run independent noise/filter state (for width) but share the
 * slow LFO phase (so amplitude/cutoff sweeps move coherently across the field).
 */
class SynthSource(private val type: SoundType, seed: Long = System.nanoTime()) : Source {

    private val left = Channel(seed)
    private val right = Channel(seed xor 0x5DEECE66DL)

    // Shared slow modulators, advanced once per frame.
    private var t = 0.0 // seconds

    override fun render(outL: FloatArray, outR: FloatArray, frames: Int) {
        val dt = 1.0 / SAMPLE_RATE
        for (i in 0 until frames) {
            // Modulators shared by both channels.
            val ampLfo: Float
            val cutoff: Float
            when (type) {
                SoundType.AIRPLANE -> {
                    ampLfo = 0.85f + 0.15f * sin(2.0 * PI * 0.05 * t).toFloat()
                    cutoff = 0f
                }
                SoundType.OCEAN -> {
                    val lfo = sin(2.0 * PI * 0.08 * t).toFloat() // -1..1
                    cutoff = 350f + 500f * (lfo * 0.5f + 0.5f)   // 350..850 Hz
                    ampLfo = 0.45f + 0.55f * (lfo * 0.5f + 0.5f)  // crest = louder+brighter
                }
                SoundType.FAN -> {
                    ampLfo = 0.92f + 0.08f * sin(2.0 * PI * 11.0 * t).toFloat()
                    cutoff = 0f
                }
                else -> { ampLfo = 1f; cutoff = 0f }
            }
            outL[i] = left.sample(ampLfo, cutoff)
            outR[i] = right.sample(ampLfo, cutoff)
            t += dt
        }
    }

    /** Per-channel DSP state and the actual sample synthesis. */
    private inner class Channel(seed: Long) {
        private val rng = Xorshift(seed)

        // Pink (Paul Kellet) state.
        private var b0 = 0f; private var b1 = 0f; private var b2 = 0f
        private var b3 = 0f; private var b4 = 0f; private var b5 = 0f; private var b6 = 0f

        // Brown state.
        private var brown = 0f

        private val lpf = OnePoleLowPass().apply { setCutoff(500f) }
        private val bp = Biquad()
        private val grainHp = OnePoleHighPass()
        private val grains: GrainCloud? = when (type) {
            SoundType.RAIN -> GrainCloud(slots = 6, density = 0.018f, decayCoeff = 0.9955f, seed = seed * 7 + 1)
            SoundType.FIREPLACE -> GrainCloud(slots = 4, density = 0.0008f, decayCoeff = 0.9887f, seed = seed * 11 + 3)
            else -> null
        }

        init {
            when (type) {
                SoundType.RAIN -> { bp.bandPass(2200f, 0.7f); grainHp.setCutoff(1500f) }
                SoundType.FAN -> bp.bandPass(700f, 0.8f)
                SoundType.FIREPLACE -> grainHp.setCutoff(2000f)
                else -> {}
            }
        }

        private fun white(): Float = rng.next()

        private fun pink(w: Float): Float {
            b0 = 0.99886f * b0 + w * 0.0555179f
            b1 = 0.99332f * b1 + w * 0.0750759f
            b2 = 0.96900f * b2 + w * 0.1538520f
            b3 = 0.86650f * b3 + w * 0.3104856f
            b4 = 0.55000f * b4 + w * 0.5329522f
            b5 = -0.7616f * b5 - w * 0.0168980f
            val out = b0 + b1 + b2 + b3 + b4 + b5 + b6 + w * 0.5362f
            b6 = w * 0.115926f
            return out * 0.11f
        }

        private fun brown(w: Float): Float {
            brown = (brown + 0.02f * w) / 1.02f
            return brown * 3.5f
        }

        fun sample(ampLfo: Float, cutoff: Float): Float {
            val w = white()
            return when (type) {
                SoundType.WHITE -> w * 0.6f
                SoundType.PINK -> pink(w)
                SoundType.BROWN -> brown(w)

                SoundType.AIRPLANE -> {
                    val br = brown(w)
                    val rumble = lpf.process(br)          // low, engine-y
                    (rumble * 0.9f + br * 0.12f) * ampLfo
                }

                SoundType.RAIN -> {
                    val hiss = bp.process(w) * 0.5f       // steady wet hiss
                    val drops = grainHp.process(grains!!.process()) * 1.4f
                    hiss + drops
                }

                SoundType.OCEAN -> {
                    lpf.setCutoff(cutoff)
                    val body = lpf.process(pink(w))
                    body * 2.2f * ampLfo
                }

                SoundType.FAN -> {
                    val air = bp.process(w) * 1.1f
                    val rumble = brown(w) * 0.25f
                    (air + rumble) * ampLfo
                }

                SoundType.FIREPLACE -> {
                    val bed = brown(w) * 0.5f             // low roar
                    val crackle = grainHp.process(grains!!.process()) * 1.6f
                    bed + crackle
                }
            }
        }
    }
}
