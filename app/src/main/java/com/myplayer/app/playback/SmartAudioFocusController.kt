package com.myplayer.app.playback

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log

/**
 * Manages system AudioFocus and external playback/call monitoring across all active and
 * crossfaded ExoPlayer decks in [MusicService].
 *
 * Behavior:
 * 1. Phone / VoIP Calls (SIM, WhatsApp, Instagram, Telegram, etc.):
 *    Pauses immediately on ringtone or call connect and automatically resumes when the call ends.
 * 2. Voice Messages (WhatsApp, Instagram, Telegram — both speaker and earpiece modes):
 *    Pauses completely (even when the other app requests ducking instead of full transient loss)
 *    so music never bleeds under a voice note, and automatically resumes when the voice note ends.
 * 3. Other Media Apps (Instagram Reels/Stories, YouTube, Spotify, Browser/Gallery video):
 *    Pauses immediately on permanent [AudioManager.AUDIOFOCUS_LOSS] and monitors active
 *    [AudioPlaybackConfiguration] streams + [AudioManager.getMode] with a 750ms debounce
 *    (absorbing Reel-to-Reel scroll gaps and speaker-to-earpiece switches) to automatically
 *    resume playback once the other app stops playing.
 * 4. Respects manual user pause/stop: never auto-resumes if Element was not playing before
 *    the interruption or if the user manually tapped Pause/Stop.
 */
class SmartAudioFocusController(
    context: Context,
    private val shouldIgnoreAudioFocus: () -> Boolean,
    private val isElementPlayingOrBuffering: () -> Boolean,
    private val isElementActivelyPlaying: () -> Boolean,
    private val onPauseForExternalAudio: () -> Unit,
    private val onResumeAfterExternalAudio: () -> Unit,
    private val onSetDuckVolume: (Float) -> Unit
) {
    companion object {
        private const val TAG = "SmartAudioFocus"
        private const val POST_PAUSE_SETTLE_MS = 450L
        private const val INITIAL_EXTERNAL_START_GRACE_MS = 2200L
        private const val RESUME_DEBOUNCE_MS = 750L
        private const val WATCHER_POLL_INTERVAL_MS = 1000L
        private const val MAX_AUTO_RESUME_WINDOW_MS = 2L * 60L * 60L * 1000L // 2 hours
    }

    private val audioManager = context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private var hasAudioFocus = false
    private var pausedByExternalInterruption = false
    private var waitingForExternalStop = false
    private var sawExternalAudioActive = false
    private var isDucked = false
    private var interruptedAtRealtimeMs = 0L
    private var playbackCallbackRegistered = false

    @Volatile
    var isPerformingInternalPauseOrResume: Boolean = false
        private set

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        if (shouldIgnoreAudioFocus()) return@OnAudioFocusChangeListener
        handleFocusChange(focusChange)
    }

    private val audioFocusRequest: AudioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
        )
        .setWillPauseWhenDucked(true)
        .setAcceptsDelayedFocusGain(true)
        .setOnAudioFocusChangeListener(focusChangeListener, mainHandler)
        .build()

    private val playbackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
            if (!pausedByExternalInterruption || !waitingForExternalStop) return
            evaluateExternalAudioAndMaybeScheduleResume()
        }
    }

    private val periodicWatcherRunnable = object : Runnable {
        override fun run() {
            if (!pausedByExternalInterruption || !waitingForExternalStop) return
            val elapsed = SystemClock.elapsedRealtime() - interruptedAtRealtimeMs
            if (elapsed > MAX_AUTO_RESUME_WINDOW_MS) {
                Log.d(TAG, "Auto-resume window expired after 2h; clearing external pause state")
                clearInterruptionState()
                return
            }
            evaluateExternalAudioAndMaybeScheduleResume()
            if (pausedByExternalInterruption && waitingForExternalStop) {
                mainHandler.postDelayed(this, WATCHER_POLL_INTERVAL_MS)
            }
        }
    }

    private val debouncedResumeRunnable = Runnable {
        if (!pausedByExternalInterruption || !waitingForExternalStop) return@Runnable
        if (isExternalAudioOrCallActive()) {
            sawExternalAudioActive = true
            return@Runnable
        }
        resumeFromInterruption()
    }

    private val duckRecheckRunnable = Runnable {
        if (!isDucked) return@Runnable
        if (isVoiceOrMediaOrCallActive()) {
            // Upgraded from notification duck to full pause (e.g. WhatsApp/Insta voice message)
            restoreDuckVolumeIfNeeded()
            triggerExternalPause(keepFocusRequestAlive = true)
        }
    }

    /**
     * Called right before starting or resuming Element playback.
     * Returns true if playback is allowed right now, or false if an active call/interruption
     * requires deferring playback until the interruption ends.
     */
    fun onPlayRequested(isUserOrTrackAction: Boolean): Boolean {
        if (shouldIgnoreAudioFocus()) return true

        if (isUserOrTrackAction && !isPerformingInternalPauseOrResume) {
            mainHandler.removeCallbacks(debouncedResumeRunnable)
            waitingForExternalStop = false
            pausedByExternalInterruption = false
        }

        // Only hard-block before focus request when an actual phone call/ringtone is active.
        // Some OEMs/Bluetooth devices leave AudioManager.mode stuck in MODE_IN_COMMUNICATION;
        // if Android itself grants AUDIOFOCUS_REQUEST_GRANTED for a user play tap, allow playback!
        val mode = runCatching { audioManager.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        val isHardCallActive = mode == AudioManager.MODE_RINGTONE ||
            mode == AudioManager.MODE_IN_CALL ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && mode == AudioManager.MODE_CALL_SCREENING)

        if (isHardCallActive) {
            Log.d(TAG, "Active phone call/ringtone during play request; deferring until call ends")
            requestSystemAudioFocus()
            pausedByExternalInterruption = true
            waitingForExternalStop = true
            sawExternalAudioActive = true
            interruptedAtRealtimeMs = SystemClock.elapsedRealtime()
            startExternalWatcher()
            return false
        }

        val granted = requestSystemAudioFocus()
        if (!granted && isCallOrCommunicationModeActive()) {
            Log.d(TAG, "Focus denied while communication mode active; deferring until call ends")
            pausedByExternalInterruption = true
            waitingForExternalStop = true
            sawExternalAudioActive = true
            interruptedAtRealtimeMs = SystemClock.elapsedRealtime()
            startExternalWatcher()
            return false
        }
        restoreDuckVolumeIfNeeded()
        return true
    }

    /**
     * Called when the user explicitly pauses or stops playback (not an internal focus pause
     * and not an internal stream-resolving transition).
     */
    fun onUserManualPauseOrStop() {
        if (isPerformingInternalPauseOrResume) return
        Log.d(TAG, "Manual pause/stop — clearing external auto-resume state and abandoning focus")
        clearInterruptionState()
        restoreDuckVolumeIfNeeded()
        abandonSystemAudioFocus()
    }

    private fun requestSystemAudioFocus(): Boolean {
        if (hasAudioFocus) return true
        val res = runCatching {
            audioManager.requestAudioFocus(audioFocusRequest)
        }.getOrDefault(AudioManager.AUDIOFOCUS_REQUEST_FAILED)

        return when (res) {
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED -> {
                hasAudioFocus = true
                true
            }
            AudioManager.AUDIOFOCUS_REQUEST_DELAYED -> {
                hasAudioFocus = false
                false
            }
            else -> {
                hasAudioFocus = false
                false
            }
        }
    }

    private fun abandonSystemAudioFocus() {
        hasAudioFocus = false
        runCatching {
            audioManager.abandonAudioFocusRequest(audioFocusRequest)
        }
    }

    private fun handleFocusChange(focusChange: Int) {
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                Log.d(TAG, "AUDIOFOCUS_LOSS — another media/voice app took permanent audio focus")
                hasAudioFocus = false
                restoreDuckVolumeIfNeeded()
                val shouldAutoResume = pausedByExternalInterruption || isElementPlayingOrBuffering()
                // Cleanly release our stale focus entry; external watcher will re-request when other app stops
                abandonSystemAudioFocus()
                if (shouldAutoResume) {
                    triggerExternalPause(keepFocusRequestAlive = false)
                }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                Log.d(TAG, "AUDIOFOCUS_LOSS_TRANSIENT — call or voice message started")
                hasAudioFocus = false
                restoreDuckVolumeIfNeeded()
                if (pausedByExternalInterruption || isElementPlayingOrBuffering()) {
                    triggerExternalPause(keepFocusRequestAlive = true)
                }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                Log.d(TAG, "AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK — checking if voice message/media vs notification ding")
                if (pausedByExternalInterruption || isElementPlayingOrBuffering()) {
                    if (isVoiceOrMediaOrCallActive()) {
                        restoreDuckVolumeIfNeeded()
                        triggerExternalPause(keepFocusRequestAlive = true)
                    } else {
                        // Likely a short notification chime; duck briefly and re-verify in 180ms
                        isDucked = true
                        onSetDuckVolume(0.25f)
                        mainHandler.removeCallbacks(duckRecheckRunnable)
                        mainHandler.postDelayed(duckRecheckRunnable, 180L)
                    }
                }
            }

            AudioManager.AUDIOFOCUS_GAIN -> {
                Log.d(TAG, "AUDIOFOCUS_GAIN — system returned audio focus to Element")
                hasAudioFocus = true
                restoreDuckVolumeIfNeeded()
                if (pausedByExternalInterruption) {
                    if (isCallOrCommunicationModeActive()) {
                        // Call mode still settling back to MODE_NORMAL; watcher will resume shortly
                        waitingForExternalStop = true
                        startExternalWatcher()
                    } else {
                        mainHandler.removeCallbacks(debouncedResumeRunnable)
                        mainHandler.postDelayed(debouncedResumeRunnable, 300L)
                    }
                }
            }
        }
    }

    private fun triggerExternalPause(keepFocusRequestAlive: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!pausedByExternalInterruption) {
            interruptedAtRealtimeMs = now
            sawExternalAudioActive = isCallOrCommunicationModeActive()
        }
        pausedByExternalInterruption = true
        waitingForExternalStop = true
        if (!keepFocusRequestAlive) {
            hasAudioFocus = false
        }

        if (isElementActivelyPlaying() || isElementPlayingOrBuffering()) {
            isPerformingInternalPauseOrResume = true
            try {
                onPauseForExternalAudio()
            } finally {
                isPerformingInternalPauseOrResume = false
            }
        }
        startExternalWatcher()
    }

    private fun resumeFromInterruption() {
        if (!pausedByExternalInterruption) return
        if (shouldIgnoreAudioFocus()) {
            clearInterruptionState()
            return
        }
        val granted = requestSystemAudioFocus()
        if (!granted && isExternalAudioOrCallActive()) {
            Log.d(TAG, "Focus re-request denied while external audio still active; continuing to wait")
            return
        }
        Log.d(TAG, "External audio/call ended — auto-resuming Element playback")
        clearInterruptionState()
        restoreDuckVolumeIfNeeded()
        isPerformingInternalPauseOrResume = true
        try {
            onResumeAfterExternalAudio()
        } finally {
            isPerformingInternalPauseOrResume = false
        }
    }

    private fun evaluateExternalAudioAndMaybeScheduleResume() {
        if (!pausedByExternalInterruption || !waitingForExternalStop) return

        val elapsedSincePause = SystemClock.elapsedRealtime() - interruptedAtRealtimeMs
        if (elapsedSincePause < POST_PAUSE_SETTLE_MS) {
            return
        }

        val externalActive = isExternalAudioOrCallActive()
        if (externalActive) {
            sawExternalAudioActive = true
            mainHandler.removeCallbacks(debouncedResumeRunnable)
            return
        }

        // Wait either until we've actually observed the external audio/call active and then stop,
        // or until the initial startup grace window has elapsed (in case the other app aborted early).
        if (!sawExternalAudioActive && elapsedSincePause < INITIAL_EXTERNAL_START_GRACE_MS) {
            return
        }

        mainHandler.removeCallbacks(debouncedResumeRunnable)
        mainHandler.postDelayed(debouncedResumeRunnable, RESUME_DEBOUNCE_MS)
    }

    private fun isCallOrCommunicationModeActive(): Boolean {
        val mode = runCatching { audioManager.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        if (mode == AudioManager.MODE_RINGTONE ||
            mode == AudioManager.MODE_IN_CALL ||
            mode == AudioManager.MODE_IN_COMMUNICATION
        ) {
            return true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && mode == AudioManager.MODE_CALL_SCREENING) {
            return true
        }
        return false
    }

    /**
     * Distinguishes voice messages, media apps, games, and calls from a 0.3s notification ding.
     */
    private fun isVoiceOrMediaOrCallActive(): Boolean {
        if (isCallOrCommunicationModeActive()) return true
        val configs = runCatching { audioManager.activePlaybackConfigurations }.getOrDefault(emptyList())
        val myPlaying = isElementActivelyPlaying()
        var relevantCount = 0
        for (cfg in configs) {
            val usage = cfg.audioAttributes?.usage ?: AudioAttributes.USAGE_UNKNOWN
            val isMediaOrVoice = usage == AudioAttributes.USAGE_MEDIA ||
                usage == AudioAttributes.USAGE_VOICE_COMMUNICATION ||
                usage == AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING ||
                usage == AudioAttributes.USAGE_GAME ||
                usage == AudioAttributes.USAGE_ASSISTANT ||
                usage == AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE ||
                usage == AudioAttributes.USAGE_NOTIFICATION_RINGTONE ||
                usage == AudioAttributes.USAGE_UNKNOWN
            if (isMediaOrVoice) {
                relevantCount++
            }
        }
        return if (myPlaying) relevantCount >= 2 else relevantCount >= 1
    }

    /**
     * Called while Element itself is already paused (`!isElementActivelyPlaying()`).
     * Returns true if any call, VoIP call, voice message, or other media app is playing audio.
     */
    private fun isExternalAudioOrCallActive(): Boolean {
        if (isCallOrCommunicationModeActive()) return true
        if (isElementActivelyPlaying()) return false

        val configs = runCatching { audioManager.activePlaybackConfigurations }.getOrDefault(emptyList())
        for (cfg in configs) {
            val usage = cfg.audioAttributes?.usage ?: AudioAttributes.USAGE_UNKNOWN
            val isBlockingUsage = usage == AudioAttributes.USAGE_MEDIA ||
                usage == AudioAttributes.USAGE_VOICE_COMMUNICATION ||
                usage == AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING ||
                usage == AudioAttributes.USAGE_GAME ||
                usage == AudioAttributes.USAGE_ASSISTANT ||
                usage == AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE ||
                usage == AudioAttributes.USAGE_NOTIFICATION_RINGTONE ||
                usage == AudioAttributes.USAGE_UNKNOWN
            if (isBlockingUsage) {
                return true
            }
        }

        return runCatching { audioManager.isMusicActive }.getOrDefault(false)
    }

    private fun restoreDuckVolumeIfNeeded() {
        mainHandler.removeCallbacks(duckRecheckRunnable)
        if (isDucked) {
            isDucked = false
            onSetDuckVolume(1.0f)
        }
    }

    private fun startExternalWatcher() {
        if (!playbackCallbackRegistered) {
            runCatching {
                audioManager.registerAudioPlaybackCallback(playbackCallback, mainHandler)
                playbackCallbackRegistered = true
            }
        }
        mainHandler.removeCallbacks(periodicWatcherRunnable)
        mainHandler.postDelayed(periodicWatcherRunnable, WATCHER_POLL_INTERVAL_MS)
    }

    private fun stopExternalWatcher() {
        mainHandler.removeCallbacks(periodicWatcherRunnable)
        mainHandler.removeCallbacks(debouncedResumeRunnable)
        if (playbackCallbackRegistered) {
            runCatching {
                audioManager.unregisterAudioPlaybackCallback(playbackCallback)
            }
            playbackCallbackRegistered = false
        }
    }

    private fun clearInterruptionState() {
        pausedByExternalInterruption = false
        waitingForExternalStop = false
        sawExternalAudioActive = false
        stopExternalWatcher()
    }

    fun release() {
        clearInterruptionState()
        restoreDuckVolumeIfNeeded()
        abandonSystemAudioFocus()
    }
}
