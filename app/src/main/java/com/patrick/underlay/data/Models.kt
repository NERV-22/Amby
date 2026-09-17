package com.patrick.underlay.data

import android.net.Uri
import com.patrick.underlay.audio.SoundType

/** How a sound is produced: a bundled asset, a user-dropped file, or (legacy)
 *  a synthesized generator. */
sealed interface Ref {
    /** Bundled audio file, e.g. "sounds/Airplane.m4a". */
    data class Asset(val path: String) : Ref
    data class FileUri(val uri: Uri) : Ref
    data class Synth(val type: SoundType) : Ref
}

/** A selectable sound in the library. [id] is stable across launches. */
data class SoundItem(val id: String, val name: String, val ref: Ref)

/** Per-sound UI state: whether it's in the mix and at what gain (0..1). */
data class LayerCfg(val enabled: Boolean, val gain: Float)

/** A named, saved combination of layers + master gain. */
data class Preset(
    val name: String,
    val masterGain: Float,
    /** soundId -> gain, for enabled layers only. */
    val layers: Map<String, Float>,
)

/** The single observable state that drives the UI and the service. */
data class UiState(
    val items: List<SoundItem> = emptyList(),
    val layers: Map<String, LayerCfg> = emptyMap(),
    val masterGain: Float = 0.6f,
    val isPlaying: Boolean = false,  // producing sound right now
    val isPaused: Boolean = false,   // session alive but silenced (resumable)
    val sleepMinutes: Int = 0,       // last chosen duration; 0 = off
    val sleepDeadline: Long = 0L,    // epoch ms the fade-out should begin; 0 = off
    val presets: List<Preset> = emptyList(),
    val hasAudioPermission: Boolean = false,
) {
    /** Layers currently enabled, in library order. */
    val activeIds: List<String>
        get() = items.map { it.id }.filter { layers[it]?.enabled == true }

    /** A session exists (foreground service running): either playing or paused. */
    val isActive: Boolean get() = isPlaying || isPaused

    /** Human-readable summary of the current mix, e.g. "Rain · Ocean Waves". */
    val mixSummary: String
        get() = activeIds.mapNotNull { id -> items.firstOrNull { it.id == id }?.name }
            .joinToString(" · ")
}
