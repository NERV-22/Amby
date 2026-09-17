package com.patrick.underlay.service

import android.graphics.drawable.Icon
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.patrick.underlay.R
import com.patrick.underlay.data.PlaybackController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * The Quick Settings tile. Tapping it toggles the last-used mix. This is the
 * primary way to control the app, since it intentionally stays out of the media
 * panel. The FGS is started from the tap (a user interaction), which is the
 * exemption the whole design leans on — verify on-device (see README).
 */
class AmbientTileService : TileService() {

    private var scope: CoroutineScope? = null
    private var collectJob: Job? = null

    override fun onStartListening() {
        super.onStartListening()
        val s = CoroutineScope(Dispatchers.Main + SupervisorJob())
        scope = s
        collectJob = s.launch {
            PlaybackController.state.collect { render(it) }
        }
    }

    override fun onStopListening() {
        collectJob?.cancel()
        scope?.cancel()
        scope = null
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        PlaybackController.tileToggle()
        // Optimistic immediate feedback; the collector will confirm.
        render(PlaybackController.state.value)
    }

    private fun render(s: com.patrick.underlay.data.UiState) {
        val tile = qsTile ?: return
        tile.state = if (s.isActive) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.tile_label)
        tile.icon = Icon.createWithResource(this, R.drawable.ic_underlay)
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                s.isPaused -> "Paused"
                s.isPlaying -> "Playing"
                else -> "Off"
            }
        }
        tile.updateTile()
    }
}
