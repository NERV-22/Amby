package com.patrick.underlay.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.IBinder
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.patrick.underlay.R
import com.patrick.underlay.audio.AudioEngine
import com.patrick.underlay.audio.DecodedPcm
import com.patrick.underlay.audio.FileSource
import com.patrick.underlay.audio.PcmDecoder
import com.patrick.underlay.audio.SynthSource
import com.patrick.underlay.data.PlaybackController
import com.patrick.underlay.data.Ref
import com.patrick.underlay.data.UiState
import com.patrick.underlay.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Foreground service that hosts the [AudioEngine].
 *
 * It posts a fully CUSTOM notification card (Play/Pause + Stop always visible),
 * deliberately NOT a MediaStyle/MediaSession one, so it looks and behaves exactly
 * like Babel's timer card and never turns the lock-screen pill gold. It still
 * never requests audio focus, so the ambient bed keeps playing under an audiobook
 * without ducking it.
 *
 * The card is a priority channel that bypasses Do Not Disturb (once the user
 * grants DND access) and re-posts itself if swiped, so it stays put until the
 * sound is stopped. It also auto-pauses for phone/VoIP calls (via the audio-mode
 * listener, no READ_PHONE_STATE) and when headphones are unplugged.
 */
class PlaybackService : Service() {

    private val engine = AudioEngine()
    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())

    // Decoded user files, cached so we never decode on the audio thread.
    private val pcmCache = ConcurrentHashMap<String, DecodedPcm>()
    private val decoding = ConcurrentHashMap.newKeySet<String>()

    private var sleepJob: Job? = null

    // True while a pause was caused by a call, so we know to auto-resume after.
    @Volatile private var pausedByCall = false

    private val audioManager: AudioManager by lazy {
        getSystemService(Context.AUDIO_SERVICE) as AudioManager
    }

    private val modeListener = AudioManager.OnModeChangedListener { mode -> onAudioModeChanged(mode) }

    // Headphones unplugged / Bluetooth disconnected -> pause, like any media app.
    private val becomingNoisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY &&
                PlaybackController.state.value.isPlaying
            ) {
                pausedByCall = false // user-style pause; don't auto-resume later
                PlaybackController.pause()
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()

        engine.onStopped = {
            // Fade-out finished: leave the foreground and stop.
            stopForegroundCompat()
            stopSelf()
        }

        // Keep engine in sync with state for as long as the service lives.
        scope.launch {
            PlaybackController.state.collect { s ->
                engine.setMasterGain(s.masterGain)
                if (engine.isRunning) applyLayers(s)
                scheduleSleep(s.sleepDeadline)
                if (s.isActive) updateNotification(s.isPlaying)
            }
        }

        audioManager.addOnModeChangedListener(mainExecutor, modeListener)
        ContextCompat.registerReceiver(
            this,
            becomingNoisy,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                PlaybackController.markPlaying() // keep app UI/tile in sync
                startForegroundPlaying()
                engine.start()
                applyLayers(PlaybackController.state.value)
            }
            ACTION_PAUSE -> {
                PlaybackController.markPaused()
                engine.pause()
                updateNotification(playing = false)
            }
            ACTION_STOP -> {
                PlaybackController.markStopped()
                engine.stop() // fades out; onStopped stops the service
            }
            ACTION_REPOST -> {
                // Swiped/cleared while still active: put it straight back.
                val s = PlaybackController.state.value
                if (s.isActive) updateNotification(s.isPlaying)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runCatching { audioManager.removeOnModeChangedListener(modeListener) }
        runCatching { unregisterReceiver(becomingNoisy) }
        engine.stopNow()
        scope.cancel()
        super.onDestroy()
    }

    // ---- call / audio-mode handling ---------------------------------------

    private fun onAudioModeChanged(mode: Int) {
        val inCall = mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION ||
            mode == AudioManager.MODE_RINGTONE
        val s = PlaybackController.state.value
        if (inCall) {
            if (s.isPlaying) {
                pausedByCall = true
                PlaybackController.pause()
            }
        } else {
            // Call ended (mode back to normal): resume only if we paused for it.
            if (pausedByCall && PlaybackController.state.value.isPaused) {
                PlaybackController.play()
            }
            pausedByCall = false
        }
    }

    // ---- layer reconciliation ---------------------------------------------

    private fun applyLayers(s: UiState) {
        val desired = ArrayList<AudioEngine.Desired>()
        for (id in s.activeIds) {
            val item = s.items.firstOrNull { it.id == id } ?: continue
            val gain = s.layers[id]?.gain ?: 0.6f
            when (val ref = item.ref) {
                is Ref.Synth -> desired.add(
                    AudioEngine.Desired(id, gain) { SynthSource(ref.type) }
                )
                is Ref.Asset, is Ref.FileUri -> {
                    val pcm = pcmCache[id]
                    if (pcm != null) {
                        desired.add(AudioEngine.Desired(id, gain) { FileSource(pcm) })
                    } else {
                        decodeThenReapply(id, ref)
                    }
                }
            }
        }
        engine.setLayers(desired)
    }

    /** Decode a file/asset layer off the audio thread, cache it, then re-apply. */
    private fun decodeThenReapply(id: String, ref: Ref) {
        if (!decoding.add(id)) return // already in flight
        scope.launch(Dispatchers.IO) {
            val pcm = when (ref) {
                is Ref.Asset -> PcmDecoder.decodeAsset(this@PlaybackService, ref.path)
                is Ref.FileUri -> PcmDecoder.decode(this@PlaybackService, ref.uri)
                else -> null
            }
            android.util.Log.i("Amby", "decode $id success=${pcm != null} frames=${pcm?.left?.size ?: -1}")
            if (pcm != null) pcmCache[id] = pcm
            decoding.remove(id)
            if (pcm != null && engine.isRunning) applyLayers(PlaybackController.state.value)
        }
    }

    private fun scheduleSleep(deadline: Long) {
        sleepJob?.cancel()
        if (deadline <= 0L) return
        val delayMs = deadline - System.currentTimeMillis()
        sleepJob = scope.launch {
            if (delayMs > 0) delay(delayMs)
            PlaybackController.stop()
        }
    }

    // ---- notification ------------------------------------------------------

    private fun startForegroundPlaying() {
        startForeground(
            NOTIF_ID,
            buildNotification(playing = true),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        )
    }

    private fun updateNotification(playing: Boolean) {
        getSystemService(NotificationManager::class.java)
            .notify(NOTIF_ID, buildNotification(playing))
    }

    private fun stopForegroundCompat() {
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun buildNotification(playing: Boolean): Notification {
        val contentIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )
        ensureChannel(this)
        return NotificationCompat.Builder(this, channelId(this))
            .setSmallIcon(R.drawable.ic_underlay)
            .setContentIntent(contentIntent)
            // Re-post if swiped/cleared while active, so it can't be dismissed
            // until the sound is stopped.
            .setDeleteIntent(pendingService(9, ACTION_REPOST))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            // Fully custom black card (black & gold brand).
            .setColorized(true)
            .setColor(0xFF000000.toInt())
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setStyle(androidx.core.app.NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(buildCard(playing))
            .setCustomBigContentView(buildCard(playing))
            .build()
    }

    private fun buildCard(playing: Boolean): RemoteViews {
        val accent = 0xFFC2A878.toInt()
        val rv = RemoteViews(packageName, R.layout.notification_card)
        rv.setTextViewText(R.id.nc_title, getString(R.string.notif_title))
        rv.setTextColor(R.id.nc_sub, accent)
        rv.setInt(R.id.nc_toggle, "setColorFilter", accent)
        rv.setInt(R.id.nc_stop, "setColorFilter", accent)

        if (playing) {
            val mix = PlaybackController.state.value.mixSummary.ifEmpty {
                getString(R.string.notif_text_playing)
            }
            rv.setTextViewText(R.id.nc_sub, mix)
            rv.setImageViewResource(R.id.nc_toggle, R.drawable.ic_pause)
            rv.setOnClickPendingIntent(R.id.nc_toggle, pendingService(2, ACTION_PAUSE))
        } else {
            rv.setTextViewText(R.id.nc_sub, getString(R.string.notif_text_paused))
            rv.setImageViewResource(R.id.nc_toggle, R.drawable.ic_play)
            rv.setOnClickPendingIntent(R.id.nc_toggle, pendingService(3, ACTION_START))
        }
        rv.setOnClickPendingIntent(R.id.nc_stop, pendingService(1, ACTION_STOP))
        return rv
    }

    private fun pendingService(requestCode: Int, action: String): PendingIntent =
        PendingIntent.getService(
            this, requestCode,
            Intent(this, PlaybackService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE
        )

    companion object {
        const val ACTION_START = "com.patrick.underlay.START"
        const val ACTION_PAUSE = "com.patrick.underlay.PAUSE"
        const val ACTION_STOP = "com.patrick.underlay.STOP"
        const val ACTION_REPOST = "com.patrick.underlay.REPOST"
        private const val CHANNEL_PLAIN = "ambient_v3"
        private const val CHANNEL_DND = "ambient_v3_dnd"
        private const val NOTIF_ID = 1001

        private fun dndGranted(context: Context): Boolean =
            context.getSystemService(NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true

        /** Post on a DND-bypassing channel once the user has granted DND access. */
        fun channelId(context: Context): String =
            if (dndGranted(context)) CHANNEL_DND else CHANNEL_PLAIN

        /**
         * Create the channel for the current DND-access state. The bypass flag
         * can't be changed on an existing channel, so we keep two ids and only
         * ever create the bypassing one while access is actually granted — that
         * way its flag always sticks.
         */
        fun ensureChannel(context: Context) {
            val mgr = context.getSystemService(NotificationManager::class.java)
            listOf("ambient_playback", "ambient_playback_v2").forEach {
                runCatching { mgr.deleteNotificationChannel(it) }
            }
            val granted = dndGranted(context)
            val channel = NotificationChannel(
                if (granted) CHANNEL_DND else CHANNEL_PLAIN,
                context.getString(R.string.notif_channel_name),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
                setSound(null, null)
                setBypassDnd(granted)
            }
            mgr.createNotificationChannel(channel)
        }
    }
}
