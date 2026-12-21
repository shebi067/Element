package com.myplayer.app.playback

import androidx.media3.common.Player
import com.myplayer.app.data.local.entity.SongEntity
import com.myplayer.app.data.online.model.OnlineSong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

enum class PlaybackMachineState {
    IDLE,
    RESOLVING,
    PREPARING,
    READY,
    PLAYING,
    BUFFERING,
    RECOVERING,
    FAILED,
    STOPPED
}

@Singleton
class PlaybackStateManager @Inject constructor() {
    private val _currentSong = MutableStateFlow<SongEntity?>(null)
    val currentSong: StateFlow<SongEntity?> = _currentSong.asStateFlow()

    private val _currentOnlineSong = MutableStateFlow<OnlineSong?>(null)
    val currentOnlineSong: StateFlow<OnlineSong?> = _currentOnlineSong.asStateFlow()

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val _playbackMachineState = MutableStateFlow(PlaybackMachineState.IDLE)
    val playbackMachineState: StateFlow<PlaybackMachineState> = _playbackMachineState.asStateFlow()

    private val _isBuffering = MutableStateFlow(false)
    val isBuffering: StateFlow<Boolean> = _isBuffering.asStateFlow()

    private val _currentPosition = MutableStateFlow(0L)
    val currentPosition: StateFlow<Long> = _currentPosition.asStateFlow()

    private val _bufferedPosition = MutableStateFlow(0L)
    val bufferedPosition: StateFlow<Long> = _bufferedPosition.asStateFlow()

    private val _currentDuration = MutableStateFlow(0L)
    val currentDuration: StateFlow<Long> = _currentDuration.asStateFlow()

    private val _isShuffleOn = MutableStateFlow(false)
    val isShuffleOn: StateFlow<Boolean> = _isShuffleOn.asStateFlow()

    private val _repeatMode = MutableStateFlow(Player.REPEAT_MODE_OFF)
    val repeatMode: StateFlow<Int> = _repeatMode.asStateFlow()

    fun updateMachineState(state: PlaybackMachineState) {
        _playbackMachineState.value = state
        _isBuffering.value = state == PlaybackMachineState.RESOLVING ||
            state == PlaybackMachineState.PREPARING ||
            state == PlaybackMachineState.BUFFERING ||
            state == PlaybackMachineState.RECOVERING
    }

    fun clearBuffering() {
        _isBuffering.value = false
        val cur = _playbackMachineState.value
        if (cur == PlaybackMachineState.RESOLVING ||
            cur == PlaybackMachineState.PREPARING ||
            cur == PlaybackMachineState.BUFFERING ||
            cur == PlaybackMachineState.RECOVERING
        ) {
            _playbackMachineState.value = if (_isPlaying.value) PlaybackMachineState.PLAYING else PlaybackMachineState.READY
        }
    }

    fun updateCurrentSong(song: SongEntity?) {
        _currentSong.value = song
        if (song != null) {
            _currentOnlineSong.value = null
        }
    }

    fun updateCurrentOnlineSong(song: OnlineSong?) {
        _currentOnlineSong.value = song
        if (song != null) {
            _currentSong.value = null
        }
    }

    fun updatePlayingState(playing: Boolean) {
        _isPlaying.value = playing
        if (playing) {
            _playbackMachineState.value = PlaybackMachineState.PLAYING
            _isBuffering.value = false
        } else if (_playbackMachineState.value == PlaybackMachineState.PLAYING) {
            _playbackMachineState.value = PlaybackMachineState.READY
        }
    }

    fun updatePosition(pos: Long) {
        _currentPosition.value = pos
    }

    fun updateBufferedPosition(pos: Long) {
        _bufferedPosition.value = pos.coerceAtLeast(0L)
    }

    fun updateDuration(duration: Long) {
        _currentDuration.value = duration
    }

    fun updateShuffle(enabled: Boolean) {
        _isShuffleOn.value = enabled
    }

    fun updateRepeatMode(mode: Int) {
        _repeatMode.value = mode
    }
}
