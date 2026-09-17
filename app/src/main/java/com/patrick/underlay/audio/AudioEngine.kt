package com.patrick.underlay.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Process

/**
 * The mixer. Owns a single streaming [AudioTrack] and a background thread that
 * pulls from the active [Source]s, applies smoothed per-layer and master gain,
 * and writes 16-bit stereo to the media stream.
 *
 * THE DEFINING PROPERTY: this class never requests audio focus and holds no
 * MediaSession. It writes to USAGE_MEDIA and lets the system mixer sum it with
 * whatever else is playing. That is the entire point of the app.
 */
class AudioEngine {

    /** A layer the caller wants playing. [build] is cheap — no decoding here. */
    class Desired(val id: String, val gain: Float, val build: () -> Source)

    private class Active(
        val source: Source,
        val gain: SmoothParam,
        var removing: Boolean,
    )

    private val lock = Any()
    private val actives = LinkedHashMap<String, Active>()

    // Effective master = user gain (fast, tracks the slider) × fade env (slow,
    // 0..1, drives start/stop/sleep fades).
    private val masterUser = SmoothParam(0.7f, 0.04f)
    private val fadeEnv = SmoothParam(0f, 0.4f)

    @Volatile private var running = false
    @Volatile private var stopWhenSilent = false
    private var thread: Thread? = null
    private var track: AudioTrack? = null

    /** Called on the audio thread once a fade-out has fully completed. */
    @Volatile var onStopped: (() -> Unit)? = null

    val isRunning: Boolean get() = running

    fun setMasterGain(g: Float) { masterUser.target = g.coerceIn(0f, 1f) }

    /** Reconcile the active set with [desired], ramping gains, no glitches. */
    fun setLayers(desired: List<Desired>) {
        synchronized(lock) {
            val ids = HashSet<String>(desired.size)
            for (d in desired) ids.add(d.id)
            for ((id, a) in actives) {
                if (id !in ids) { a.removing = true; a.gain.target = 0f }
            }
            for (d in desired) {
                val a = actives[d.id]
                if (a == null) {
                    val g = SmoothParam(0f, 0.04f).apply { target = d.gain }
                    actives[d.id] = Active(d.build(), g, removing = false)
                } else {
                    a.removing = false
                    a.gain.target = d.gain
                }
            }
        }
    }

    /** Begin playback with a fade-in. Safe to call when already running. */
    fun start() {
        if (running) { fadeEnv.target = 1f; stopWhenSilent = false; return }
        track = buildTrack().also { it.play() }
        fadeEnv.target = 1f
        stopWhenSilent = false
        running = true
        thread = Thread({ loop() }, "underlay-mixer").apply {
            priority = Thread.MAX_PRIORITY
            start()
        }
    }

    /**
     * Fade to silence but keep the track and mixer thread alive, so [start] can
     * resume instantly. Used for call auto-pause and the lock-screen Pause.
     * Unlike [stop], onStopped never fires and the service stays foregrounded.
     */
    fun pause() {
        fadeEnv.target = 0f
        stopWhenSilent = false
    }

    /** Fade out, then tear down the track. onStopped fires when silent. */
    fun stop() {
        fadeEnv.target = 0f
        stopWhenSilent = true
    }

    /** Immediate teardown with no fade. Used when the service is destroyed. */
    fun stopNow() {
        running = false
        thread?.join(500)
        thread = null
        finalizeTrack()
    }

    private fun buildTrack(): AudioTrack {
        val attrs = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_UNKNOWN)
            .build()
        val format = AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
            .build()
        val minBuf = AudioTrack.getMinBufferSize(
            SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = maxOf(minBuf, BLOCK * 2 * Short.SIZE_BYTES * 4)
        return AudioTrack.Builder()
            .setAudioAttributes(attrs)
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufSize)
            .setTransferMode(AudioTrack.MODE_STREAM)
            // Power-saving perf mode lets the OS batch buffers -> fewer wakeups
            // over an 8-hour night. We never request audio focus, anywhere.
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_POWER_SAVING)
            .build()
    }

    private fun loop() {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        val fbL = FloatArray(BLOCK)
        val fbR = FloatArray(BLOCK)
        val accL = FloatArray(BLOCK)
        val accR = FloatArray(BLOCK)
        val out = ShortArray(BLOCK * 2)
        val t = track ?: return

        while (running) {
            val snapshot: List<Active>
            synchronized(lock) {
                // Drop layers that have fully faded out.
                val it = actives.entries.iterator()
                while (it.hasNext()) {
                    val a = it.next().value
                    if (a.removing && a.gain.value < 5e-4f) {
                        a.source.release()
                        it.remove()
                    }
                }
                snapshot = ArrayList(actives.values)
            }

            java.util.Arrays.fill(accL, 0f)
            java.util.Arrays.fill(accR, 0f)

            for (a in snapshot) {
                a.source.render(fbL, fbR, BLOCK)
                val g = a.gain
                for (n in 0 until BLOCK) {
                    val gv = g.step()
                    accL[n] += fbL[n] * gv
                    accR[n] += fbR[n] * gv
                }
            }

            var o = 0
            for (n in 0 until BLOCK) {
                val m = masterUser.step() * fadeEnv.step()
                out[o++] = toShort(accL[n] * m)
                out[o++] = toShort(accR[n] * m)
            }

            t.write(out, 0, out.size)

            if (stopWhenSilent && fadeEnv.value < 3e-4f) {
                running = false
            }
        }

        finalizeTrack()
        if (stopWhenSilent) onStopped?.invoke()
    }

    private fun finalizeTrack() {
        track?.let {
            try { it.pause(); it.flush(); it.stop() } catch (_: Throwable) {}
            it.release()
        }
        track = null
        synchronized(lock) {
            for (a in actives.values) a.source.release()
            actives.clear()
        }
    }

    private fun toShort(x: Float): Short {
        val c = if (x > 1f) 1f else if (x < -1f) -1f else x
        return (c * 32767f).toInt().toShort()
    }

    companion object {
        private const val BLOCK = 1024
    }
}
