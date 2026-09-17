package com.patrick.underlay.audio

/**
 * A single audio layer. Implementations write [frames] samples of stereo audio,
 * roughly in [-1, 1], into [outL]/[outR]. They must NOT apply their own layer
 * gain or fade — the engine owns mixing. State (filter memory, phase) persists
 * between calls so looping/synthesis stays continuous.
 */
interface Source {
    fun render(outL: FloatArray, outR: FloatArray, frames: Int)

    /** Release any decoded buffers. Synth sources can no-op. */
    fun release() {}
}
