Amby
A native Android ambient-sound mixer that layers multiple tracks at independent volumes and plays them as underneath audio instead of being in focus and interrupting other media audio sources.

Kotlin, Jetpack Compose UI, custom real-time audio engine on AudioTrack.

Architecture
  Software mixer - one streaming AudioTrack + a high-priority thread that sums all active layers sample by       sample, and applies per-layer master then writes 16-bit stereo.
  Procedural sound - Built-in sounds (rain, ocean, airplane, fireplace, white noise, etc.) are synthesized in     real time via DSP - no audio files
  File Sources - Recorded sounds loop seamlessly in order to keep the file small and avoid audio discrepancy     (dead-air trim + equal power crossfade).
  Plays under other audio - writes to USAGE_MEDIA and does not request audio focus; the OS mixes it beneath         whatever else is playing and does not interfere with other media sources — This is the core design           decision.
  Smoothed gains - Per-sample volume to prevent clicks and pops on track changes.
  Persistence - Last mix + presets saved as JSON in SharedPreferences

Features
  Layer multiple sounds simultaneously with per-track volume
  Master volume, per-track volume, save/load preset mixes
  Sleep timer, foreground playback service, lockdown controls, activity page controls.
