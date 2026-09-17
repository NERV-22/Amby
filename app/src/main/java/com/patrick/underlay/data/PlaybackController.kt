package com.patrick.underlay.data

import android.content.Context
import android.content.Intent
import com.patrick.underlay.service.PlaybackService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Process-wide single source of truth. The Activity (UI), the foreground
 * service, and the Quick Settings tile all read [state] and call these methods.
 * The service observes [state] and drives the audio engine off it.
 */
object PlaybackController {

    private lateinit var app: Context
    private lateinit var store: Persistence

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        store = Persistence(app)

        val items = loadItems()
        val saved = store.loadMix()
        _state.update {
            it.copy(
                items = items,
                masterGain = saved?.first ?: it.masterGain,
                layers = saved?.second ?: defaultLayers(items),
                presets = store.loadPresets(),
            )
        }
    }

    /** Re-scan bundled + user-folder sounds, preserving existing configs. */
    fun refreshLibrary() {
        val items = loadItems()
        _state.update { s ->
            val merged = HashMap(s.layers)
            for (item in items) {
                if (item.id !in merged) merged[item.id] = LayerCfg(enabled = false, gain = 0.6f)
            }
            s.copy(items = items, layers = merged)
        }
    }

    private fun loadItems(): List<SoundItem> =
        SoundLibrary.bundled(app) + SoundLibrary.scanUserFolder(app)

    fun setAudioPermission(granted: Boolean) {
        _state.update { it.copy(hasAudioPermission = granted) }
        if (granted) refreshLibrary()
    }

    // ---- Mix mutations -----------------------------------------------------

    fun toggleSound(id: String) {
        _state.update { s ->
            val cur = s.layers[id] ?: LayerCfg(false, 0.6f)
            s.copy(layers = s.layers + (id to cur.copy(enabled = !cur.enabled)))
        }
        persistMix()
    }

    fun setGain(id: String, gain: Float) {
        _state.update { s ->
            val cur = s.layers[id] ?: LayerCfg(true, gain)
            s.copy(layers = s.layers + (id to cur.copy(gain = gain.coerceIn(0f, 1f))))
        }
        persistMix()
    }

    fun setMasterGain(gain: Float) {
        _state.update { it.copy(masterGain = gain.coerceIn(0f, 1f)) }
        persistMix()
    }

    // ---- Transport ---------------------------------------------------------

    /** Start from stopped, or resume from paused. Either way we end up playing. */
    fun play() {
        _state.update { it.copy(isPlaying = true, isPaused = false) }
        send(PlaybackService.ACTION_START, foreground = true)
    }

    /** Silence but keep the session/notification alive; resumable via [play]. */
    fun pause() {
        if (!_state.value.isActive) return
        _state.update { it.copy(isPlaying = false, isPaused = true) }
        send(PlaybackService.ACTION_PAUSE, foreground = false)
    }

    fun stop() {
        _state.update {
            it.copy(isPlaying = false, isPaused = false, sleepMinutes = 0, sleepDeadline = 0L)
        }
        send(PlaybackService.ACTION_STOP, foreground = false)
    }

    // State-only updates for when the notification / lock-screen buttons drive
    // the service directly (their PendingIntents hit the service, not here). These
    // do NOT re-send an action, so they keep the app UI + tile in sync with the
    // engine without looping back into the service.
    fun markPlaying() {
        _state.update { it.copy(isPlaying = true, isPaused = false) }
    }

    fun markPaused() {
        _state.update { it.copy(isPlaying = false, isPaused = true) }
    }

    fun markStopped() {
        _state.update {
            it.copy(isPlaying = false, isPaused = false, sleepMinutes = 0, sleepDeadline = 0L)
        }
    }

    /** Play/Pause button semantics: playing → pause, otherwise → play/resume. */
    fun playPauseToggle() {
        if (_state.value.isPlaying) pause() else play()
    }

    /** Quick Settings tile semantics: any active session → stop, else start. */
    fun tileToggle() {
        if (_state.value.isActive) stop() else play()
    }

    fun setSleepTimer(minutes: Int) {
        if (minutes <= 0) {
            _state.update { it.copy(sleepMinutes = 0, sleepDeadline = 0L) }
        } else {
            val deadline = System.currentTimeMillis() + minutes * 60_000L
            _state.update { it.copy(sleepMinutes = minutes, sleepDeadline = deadline) }
            if (!_state.value.isPlaying) play()
        }
    }

    // ---- Presets -----------------------------------------------------------

    fun savePreset(name: String) {
        val s = _state.value
        val layers = s.activeIds.associateWith { (s.layers[it]?.gain ?: 0.6f) }
        val preset = Preset(name.trim().ifEmpty { "Preset ${s.presets.size + 1}" }, s.masterGain, layers)
        _state.update { it.copy(presets = it.presets.filterNot { p -> p.name == preset.name } + preset) }
        store.savePresets(_state.value.presets)
    }

    fun loadPreset(preset: Preset) {
        _state.update { s ->
            val newLayers = HashMap(s.layers)
            for (id in newLayers.keys.toList()) {
                val g = preset.layers[id]
                newLayers[id] = if (g != null) LayerCfg(true, g) else LayerCfg(false, newLayers[id]?.gain ?: 0.6f)
            }
            s.copy(layers = newLayers, masterGain = preset.masterGain)
        }
        persistMix()
    }

    fun deletePreset(preset: Preset) {
        _state.update { it.copy(presets = it.presets.filterNot { p -> p.name == preset.name }) }
        store.savePresets(_state.value.presets)
    }

    // ---- internals ---------------------------------------------------------

    private fun persistMix() {
        store.saveMix(_state.value.masterGain, _state.value.layers)
    }

    private fun send(action: String, foreground: Boolean) {
        val intent = Intent(app, PlaybackService::class.java).setAction(action)
        try {
            if (foreground) app.startForegroundService(intent) else app.startService(intent)
        } catch (_: Throwable) {
            // Background-start restriction; the running service (if any) still
            // observes state, so this is best-effort.
        }
    }

    private fun defaultLayers(items: List<SoundItem>): Map<String, LayerCfg> {
        // Arm one sound by default (prefer Airplane) so the first tile press does
        // the primary use case immediately.
        val defaultId = items.firstOrNull { it.name.contains("Airplane", ignoreCase = true) }?.id
            ?: items.firstOrNull()?.id
        return items.associate { item ->
            val enabled = item.id == defaultId
            item.id to LayerCfg(enabled, if (enabled) 0.5f else 0.6f)
        }
    }
}
