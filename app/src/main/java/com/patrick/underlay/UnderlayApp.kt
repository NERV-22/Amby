package com.patrick.underlay

import android.app.Application
import com.patrick.underlay.data.PlaybackController
import com.patrick.underlay.service.PlaybackService

/**
 * Runs for ANY entry point into the app — launcher, tile tap, or a service
 * restart — so the controller and notification channel are always ready before
 * playback can be requested.
 */
class UnderlayApp : Application() {
    override fun onCreate() {
        super.onCreate()
        PlaybackController.init(this)
        PlaybackService.ensureChannel(this)
    }
}
