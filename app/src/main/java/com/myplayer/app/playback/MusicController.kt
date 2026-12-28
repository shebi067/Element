package com.myplayer.app.playback

import android.content.ComponentName
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.C
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.myplayer.app.data.local.dao.DownloadedSongDao
import com.myplayer.app.data.local.dao.PlayedSongHistoryDao
import com.myplayer.app.data.local.entity.PlayedSongHistoryEntity
import com.myplayer.app.playback.PlaybackCompletionGuard
import com.myplayer.app.data.local.entity.DownloadedSongEntity
import com.myplayer.app.data.local.entity.SongEntity
import com.myplayer.app.data.local.datastore.SettingsDataStore
import com.myplayer.app.data.online.model.OnlineSong
import com.myplayer.app.data.repository.MusicRepository
import com.myplayer.app.data.repository.PlayableSong
import kotlinx.coroutines.flow.firstOrNull
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject
import javax.inject.Singleton

interface SyncPlaybackInterceptor {
    fun onPlayRequested(song: SongEntity, startIndex: Int): Boolean
    fun onPauseRequested(): Boolean = false
    fun onResumeRequested(): Boolean = false
    fun onSeekRequested(positionMs: Long): Boolean = false
    fun onTrackSkipRequested(isNext: Boolean): Boolean = false
    fun onPlayerIsPlayingChanged(isPlaying: Boolean, positionMs: Long) {}
}

@Singleton
class MusicController @Inject constructor(
    @ApplicationContext private val context: Context,
    private val musicRepository: MusicRepository,
    private val settingsDataStore: SettingsDataStore,
    private val playbackCompletionGuard: PlaybackCompletionGuard,
    private val sleepTimerManager: SleepTimerManager,
    private val playbackErrorHandler: PlaybackErrorHandler,
    private val playbackStateManager: PlaybackStateManager,
    private val playbackRouter: PlaybackRouter,
    private val playbackEventBus: PlaybackEventBus,
    private val downloadedSongDao: DownloadedSongDao,
    private val playedSongHistoryDao: PlayedSongHistoryDao,
    private val playbackSourceResolver: PlaybackSourceResolver,
    private val mediaItemFactory: MediaItemFactory,
    private val audioFeatureManagers: AudioFeatureManagers
) : PlaybackRouterDelegate {
    // IMPORTANT: MediaController.verifyApplicationThread() enforces that ALL MediaController
    // API calls (currentPosition, duration, seekTo, play, pause, setMediaItem, etc.) must
    // be made from the application (Main) thread. This scope must stay on Dispatchers.Main.
    // Heavy background work (DB, network) inside coroutines uses withContext(Dispatchers.IO).
    private val scope = CoroutineScope(Dispatchers.Main + SupervisorJob())

    private var mediaControllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null
    @Volatile private var isConnectingController: Boolean = false
    @Volatile private var pendingControllerAction: ((MediaController) -> Unit)? = null

    // Keep a local copy of the queue so we can map MediaItem → SongEntity
    private val _songQueue: MutableList<SongEntity> = java.util.Collections.synchronizedList(mutableListOf<SongEntity>())
    private var originalUnshuffledQueue: List<SongEntity>? = null
    private val _playbackQueue = MutableStateFlow<List<SongEntity>>(emptyList())
    val playbackQueue: StateFlow<List<SongEntity>> = _playbackQueue.asStateFlow()

    @Volatile var syncPlaybackInterceptor: SyncPlaybackInterceptor? = null

    // Playback history stack (Phase R9/R10)
    private val playbackHistory = java.util.Stack<Int>()
    private var isNavigatingHistory = false
    private var lastIndex = C.INDEX_UNSET
    @Volatile private var currentQueueIndex: Int = 0
    @Volatile private var userQueuedUpNextCount: Int = 0
    @Volatile private var pendingResumeSeekMs: Long = 0L
    @Volatile private var pendingPlayOnConnect: Boolean = false
    private var lastPersistedPosRealtimeMs: Long = 0L
    @Volatile private var lastSkipToNextEventMs: Long = 0L
    @Volatile private var lastSkipToNextMediaId: String? = null

    // Online playback recovery & bounded retry state
    private val onlineRetryCount = java.util.concurrent.ConcurrentHashMap<String, Int>()
    private var activeRecoveryJob: Job? = null
    private var currentRecoveryToken: Long = 0L
    private var isCurrentTrackAutoplayRecommendation: Boolean = false

    val currentSong: StateFlow<SongEntity?> = playbackStateManager.currentSong
    val currentOnlineSong: StateFlow<OnlineSong?> = playbackStateManager.currentOnlineSong
    val isPlaying: StateFlow<Boolean> = playbackStateManager.isPlaying
    val isBuffering: StateFlow<Boolean> = playbackStateManager.isBuffering
    val playbackError: StateFlow<String?> = playbackErrorHandler.playbackError
    val currentPosition: StateFlow<Long> = playbackStateManager.currentPosition
    val bufferedPosition: StateFlow<Long> = playbackStateManager.bufferedPosition
    val currentDuration: StateFlow<Long> = playbackStateManager.currentDuration
    val isShuffleOn: StateFlow<Boolean> = playbackStateManager.isShuffleOn
    val repeatMode: StateFlow<Int> = playbackStateManager.repeatMode
    val sleepTimerRemainingSeconds: StateFlow<Long> = sleepTimerManager.sleepTimerRemainingSeconds
    val currentAudioQuality: StateFlow<AudioQualityInfo> = playbackRouter.currentAudioQuality

    private var positionJob: Job? = null

    private val playbackPrefs by lazy {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private fun getPersistedRepeatMode(): Int =
        playbackPrefs.getInt(KEY_REPEAT_MODE, Player.REPEAT_MODE_OFF)

    private fun saveRepeatMode(mode: Int) {
        playbackPrefs.edit().putInt(KEY_REPEAT_MODE, mode).apply()
    }

    private fun getPersistedShuffleMode(): Boolean =
        playbackPrefs.getBoolean(KEY_SHUFFLE_MODE, false)

    private fun saveShuffleMode(enabled: Boolean) {
        playbackPrefs.edit().putBoolean(KEY_SHUFFLE_MODE, enabled).apply()
    }

    private fun isLocalFilePath(path: String): Boolean =
        path.startsWith("/") || path.startsWith("content://") || path.startsWith("file://")

    private fun normalizePersistedSong(song: SongEntity): SongEntity {
        if (isLocalFilePath(song.path) || song.path.startsWith("online://")) return song
        val vid = song.videoId?.takeIf { it.isNotBlank() } ?: song.id
        return if (vid.isNotBlank()) song.copy(path = "online://$vid") else song
    }

    private fun saveLastPlayedSong(song: SongEntity?, positionMs: Long = 0L) {
        if (song == null) return
        val clean = normalizePersistedSong(song)
        playbackPrefs.edit().apply {
            putString(KEY_LAST_SONG_ID, clean.id)
            putString(KEY_LAST_SONG_TITLE, clean.title)
            putString(KEY_LAST_SONG_ARTIST, clean.artist)
            putString(KEY_LAST_SONG_ALBUM, clean.album)
            putLong(KEY_LAST_SONG_DURATION, clean.duration)
            putString(KEY_LAST_SONG_PATH, clean.path)
            putString(KEY_LAST_SONG_ART, clean.albumArt)
            putString(KEY_LAST_SONG_VIDEO_ID, clean.videoId)
            putLong(KEY_LAST_SONG_POS, positionMs)
            putInt(KEY_LAST_QUEUE_INDEX, currentQueueIndex)
            apply()
        }
    }

    private fun persistQueueSnapshot() {
        val snapshot = synchronized(_songQueue) { _songQueue.toList() }
        val activeIdx = currentQueueIndex.coerceIn(0, (snapshot.size - 1).coerceAtLeast(0))
        scope.launch(Dispatchers.IO) {
            try {
                if (snapshot.isEmpty()) return@launch
                // Cap persisted queue window around activeIdx to max 250 tracks for fast startup
                val maxItems = 250
                val startOffset = if (snapshot.size <= maxItems) 0 else (activeIdx - 50).coerceIn(0, snapshot.size - maxItems)
                val endExclusive = (startOffset + maxItems).coerceAtMost(snapshot.size)
                val sub = snapshot.subList(startOffset, endExclusive)
                val savedIdx = (activeIdx - startOffset).coerceIn(0, sub.lastIndex)

                val arr = org.json.JSONArray()
                for (s in sub) {
                    val clean = normalizePersistedSong(s)
                    val obj = org.json.JSONObject().apply {
                        put("id", clean.id)
                        put("title", clean.title)
                        put("artist", clean.artist)
                        put("album", clean.album)
                        put("duration", clean.duration)
                        put("path", clean.path)
                        put("albumArt", clean.albumArt ?: "")
                        put("dateAdded", clean.dateAdded)
                        put("videoId", clean.videoId ?: "")
                    }
                    arr.put(obj)
                }
                val activeSong = normalizePersistedSong(sub[savedIdx])
                playbackPrefs.edit().apply {
                    putString(KEY_LAST_QUEUE_JSON, arr.toString())
                    putInt(KEY_LAST_QUEUE_INDEX, savedIdx)
                    putString(KEY_LAST_SONG_ID, activeSong.id)
                    putString(KEY_LAST_SONG_TITLE, activeSong.title)
                    putString(KEY_LAST_SONG_ARTIST, activeSong.artist)
                    putString(KEY_LAST_SONG_ALBUM, activeSong.album)
                    putLong(KEY_LAST_SONG_DURATION, activeSong.duration)
                    putString(KEY_LAST_SONG_PATH, activeSong.path)
                    putString(KEY_LAST_SONG_ART, activeSong.albumArt)
                    putString(KEY_LAST_SONG_VIDEO_ID, activeSong.videoId)
                    apply()
                }
            } catch (e: Exception) {
                Log.w("MusicController", "Failed to persist queue snapshot", e)
            }
        }
    }

    private fun restorePersistedQueue(): Pair<List<SongEntity>, Int>? {
        val rawJson = playbackPrefs.getString(KEY_LAST_QUEUE_JSON, null)
        if (!rawJson.isNullOrBlank()) {
            try {
                val arr = org.json.JSONArray(rawJson)
                val list = ArrayList<SongEntity>(arr.length())
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val id = obj.optString("id", "")
                    val title = obj.optString("title", "")
                    if (id.isBlank() || title.isBlank()) continue
                    val song = SongEntity(
                        id = id,
                        title = title,
                        artist = obj.optString("artist", ""),
                        album = obj.optString("album", ""),
                        duration = obj.optLong("duration", 0L),
                        path = obj.optString("path", ""),
                        albumArt = obj.optString("albumArt", "").takeIf { it.isNotBlank() },
                        dateAdded = obj.optLong("dateAdded", 0L),
                        videoId = obj.optString("videoId", "").takeIf { it.isNotBlank() }
                    )
                    list.add(normalizePersistedSong(song))
                }
                if (list.isNotEmpty()) {
                    val idx = playbackPrefs.getInt(KEY_LAST_QUEUE_INDEX, 0).coerceIn(0, list.lastIndex)
                    return list to idx
                }
            } catch (e: Exception) {
                Log.w("MusicController", "Failed to parse persisted queue JSON", e)
            }
        }
        val lastSongId = playbackPrefs.getString(KEY_LAST_SONG_ID, null)
        val lastSongTitle = playbackPrefs.getString(KEY_LAST_SONG_TITLE, null)
        if (!lastSongId.isNullOrBlank() && !lastSongTitle.isNullOrBlank()) {
            val restoredSong = normalizePersistedSong(
                SongEntity(
                    id = lastSongId,
                    title = lastSongTitle,
                    artist = playbackPrefs.getString(KEY_LAST_SONG_ARTIST, "").orEmpty(),
                    album = playbackPrefs.getString(KEY_LAST_SONG_ALBUM, "").orEmpty(),
                    duration = playbackPrefs.getLong(KEY_LAST_SONG_DURATION, 0L),
                    path = playbackPrefs.getString(KEY_LAST_SONG_PATH, "").orEmpty(),
                    albumArt = playbackPrefs.getString(KEY_LAST_SONG_ART, null),
                    dateAdded = 0L,
                    videoId = playbackPrefs.getString(KEY_LAST_SONG_VIDEO_ID, null)
                )
            )
            return listOf(restoredSong) to 0
        }
        return null
    }

    init {
        // Restore persisted repeat and shuffle states immediately for UI/state flows
        val savedRepeat = getPersistedRepeatMode()
        val savedShuffle = getPersistedShuffleMode()
        playbackStateManager.updateRepeatMode(savedRepeat)
        playbackStateManager.updateShuffle(savedShuffle)

        // Restore full queue + active track + exact playback position when app is closed and reopened
        restorePersistedQueue()?.let { (restoredQueue, restoredIdx) ->
            val activeSong = restoredQueue[restoredIdx]
            val savedPos = playbackPrefs.getLong(KEY_LAST_SONG_POS, 0L).coerceAtLeast(0L)
            currentQueueIndex = restoredIdx
            _songQueue.clear()
            _songQueue.addAll(restoredQueue)
            _playbackQueue.value = restoredQueue
            playbackStateManager.updateCurrentSong(activeSong)
            if (!isLocalFilePath(activeSong.path)) {
                val vid = activeSong.videoId ?: activeSong.path.removePrefix("online://").ifBlank { activeSong.id }
                playbackStateManager.updateCurrentOnlineSong(
                    OnlineSong(
                        videoId = vid,
                        title = activeSong.title,
                        artist = activeSong.artist,
                        thumbnailUrl = activeSong.albumArt ?: "https://img.youtube.com/vi/$vid/hqdefault.jpg",
                        durationMs = activeSong.duration,
                        streamUrl = "online://$vid"
                    )
                )
            }
            playbackStateManager.updatePosition(savedPos)
            playbackStateManager.updateDuration(activeSong.duration)
            playbackStateManager.updatePlayingState(false)
        }

        initializeMediaController()

        scope.launch {
            playbackEventBus.events.collect { event ->
                if (event is PlaybackEvent.PlayRequestReady) {
                    cancelActiveRecovery("Received PlayRequestReady")
                    Log.d("MusicController", "Received PlayRequestReady event: playing ${event.requests.size} items")
                    val targetReq = event.requests.getOrNull(event.startIndex)
                    if (targetReq != null) {
                        isCurrentTrackAutoplayRecommendation = (targetReq.playbackSource == PlaybackSourceType.RECOMMENDATION)
                        val artUrl = targetReq.albumArt?.ifBlank { "https://img.youtube.com/vi/${targetReq.songId}/hqdefault.jpg" }
                            ?: "https://img.youtube.com/vi/${targetReq.songId}/hqdefault.jpg"
                        val newEntity = SongEntity(
                            id = targetReq.songId,
                            title = targetReq.title,
                            artist = targetReq.artist,
                            album = if (targetReq.playbackSource == PlaybackSourceType.RECOMMENDATION) "Recommended" else "Online",
                            duration = 0L,
                            path = targetReq.streamUrl ?: targetReq.localUri ?: "online://${targetReq.songId}",
                            albumArt = artUrl,
                            dateAdded = System.currentTimeMillis(),
                            videoId = targetReq.songId
                        )
                        val playIndex = if (_songQueue.isNotEmpty() &&
                            (_songQueue.last().id == newEntity.id || _songQueue.last().videoId == newEntity.videoId)
                        ) {
                            _songQueue[_songQueue.lastIndex] = newEntity
                            _songQueue.lastIndex
                        } else {
                            _songQueue.add(newEntity)
                            _songQueue.lastIndex
                        }
                        _playbackQueue.value = _songQueue.toList()
                        playOnlineQueueIndex(playIndex)
                    }
                } else if (event is PlaybackEvent.SkipToNextRequested) {
                    val activeMediaId = mediaController?.currentMediaItem?.mediaId
                    val nowMs = android.os.SystemClock.elapsedRealtime()
                    val isDuplicateForSameTrack = !activeMediaId.isNullOrBlank() &&
                        activeMediaId == lastSkipToNextMediaId &&
                        (nowMs - lastSkipToNextEventMs) < 2_500L
                    if (isDuplicateForSameTrack || audioFeatureManagers.isCrossfading) {
                        Log.d("MusicController", "Ignoring duplicate/in-progress SkipToNextRequested for $activeMediaId")
                    } else {
                        lastSkipToNextMediaId = activeMediaId
                        lastSkipToNextEventMs = nowMs
                        if (!activeMediaId.isNullOrBlank()) {
                            playbackCompletionGuard.isAlreadyHandled(activeMediaId)
                        }
                        skipToNext(fromAutoCrossfade = audioFeatureManagers.awaitingOnlineCrossfadeNext)
                    }
                } else if (event is PlaybackEvent.SkipToPreviousRequested) {
                    skipToPrevious()
                }
            }
        }
    }

    private fun initializeMediaController() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post {
                initializeMediaController()
            }
            return
        }
        if (isConnectingController || mediaController?.isConnected == true) return
        isConnectingController = true

        try {
            context.startService(android.content.Intent(context, MusicService::class.java))
        } catch (_: Exception) {}

        val sessionToken = SessionToken(context, ComponentName(context, MusicService::class.java))
        val future = MediaController.Builder(context, sessionToken)
            .setApplicationLooper(Looper.getMainLooper())
            .setListener(object : MediaController.Listener {
                override fun onDisconnected(controller: MediaController) {
                    Log.w("MusicController", "MediaController disconnected from MusicService session. Rebuilding connection...")
                    mediaController = null
                    isConnectingController = false
                    scope.launch(Dispatchers.Main.immediate) {
                        delay(500)
                        initializeMediaController()
                    }
                }
            })
            .buildAsync()

        mediaControllerFuture = future
        future.addListener({
            isConnectingController = false
            try {
                mediaController = future.get()
                setupController()
                Log.d("MusicController", "MediaController successfully connected to MusicService on thread ${Thread.currentThread().name}")
                pendingControllerAction?.let { action ->
                    pendingControllerAction = null
                    mediaController?.takeIf { it.isConnected }?.let { action(it) }
                }
            } catch (e: Exception) {
                Log.e("MusicController", "Failed to connect MediaController", e)
            }
        }, ContextCompat.getMainExecutor(context))
    }

    private fun setupController() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { setupController() }
            return
        }
        val controller = mediaController ?: return
        val savedRepeat = getPersistedRepeatMode()
        val savedShuffle = getPersistedShuffleMode()
        val effectiveSavedRepeat = if (controller.mediaItemCount <= 1 && savedRepeat == Player.REPEAT_MODE_ALL) {
            Player.REPEAT_MODE_OFF
        } else {
            savedRepeat
        }
        controller.repeatMode = effectiveSavedRepeat
        // Always keep ExoPlayer's internal shuffleModeEnabled = false so _songQueue / _playbackQueue
        // is the single source of truth for playback order and Queue UI sync!
        controller.shuffleModeEnabled = false
        playbackStateManager.updateRepeatMode(savedRepeat)
        playbackStateManager.updateShuffle(savedShuffle)
        updateCurrentSong()

        controller.addListener(object : Player.Listener {
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                super.onMediaItemTransition(mediaItem, reason)
                val controller = mediaController
                if (controller != null) {
                    val mediaId = mediaItem?.mediaId
                    val resolvedQueueIdx = _songQueue.indexOfFirst {
                        !mediaId.isNullOrBlank() && (it.id == mediaId || it.videoId == mediaId)
                    }.takeIf { it != -1 } ?: currentQueueIndex

                    Log.d("MusicController", "[TRANSITION] reason=$reason queueIdx=$resolvedQueueIdx mediaId=$mediaId")

                    if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT) {
                        // Only allow single-item repeat when user explicitly selected REPEAT_MODE_ONE
                        if (controller.mediaItemCount <= 1 && playbackStateManager.repeatMode.value != Player.REPEAT_MODE_ONE) {
                            Log.d("MusicController", "Single track repeat intercepted - advancing queue")
                            handlePlaybackEnded()
                            return
                        }
                    }

                    if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED && !audioFeatureManagers.isCrossfading) {
                        playbackHistory.clear()
                        lastIndex = resolvedQueueIdx
                        isNavigatingHistory = false
                    } else {
                        if (lastIndex != C.INDEX_UNSET && lastIndex != resolvedQueueIdx) {
                            if (!isNavigatingHistory) {
                                playbackHistory.push(lastIndex)
                            }
                        }
                        lastIndex = resolvedQueueIdx
                        isNavigatingHistory = false
                    }

                    currentQueueIndex = resolvedQueueIdx
                    persistQueueSnapshot()
                    playbackRouter.onTrackTransition(scope, this@MusicController, resolvedQueueIdx)
                }

                updateCurrentSong()
                playbackStateManager.updatePosition(0L)
                playbackStateManager.updateDuration(0L)
                playbackCompletionGuard.reset()

                mediaItem?.let { item ->
                    val vId = extractVideoId(item.mediaId, item.localConfiguration?.uri?.toString())
                    if (vId != null) {
                        onlineRetryCount.remove(vId)
                    }
                    val isOnline = isOnlineTrack(item.mediaId, item.localConfiguration?.uri?.toString())
                    val songId = item.mediaId
                    val queueEntity = _songQueue.firstOrNull { it.id == songId || it.videoId == songId }
                    val title = item.mediaMetadata.title?.toString()?.takeIf { it.isNotBlank() }
                        ?: queueEntity?.title
                        ?: ""
                    val artist = item.mediaMetadata.artist?.toString()?.takeIf { it.isNotBlank() }
                        ?: queueEntity?.artist
                        ?: ""
                    val art = item.mediaMetadata.artworkUri?.toString()
                        ?: queueEntity?.albumArt
                        ?: if (isOnline && !songId.isNullOrBlank()) "https://img.youtube.com/vi/$songId/hqdefault.jpg" else null
                    val dur = queueEntity?.duration?.takeIf { it > 0L }
                        ?: controller?.duration?.coerceAtLeast(0L)
                        ?: 0L

                    playbackEventBus.emit(
                        PlaybackEvent.SongStarted(
                            songId = songId,
                            title = title,
                            artist = artist,
                            isOnline = isOnline
                        )
                    )

                    if (!songId.isNullOrBlank() && title.isNotBlank()) {
                        scope.launch(Dispatchers.IO) {
                            try {
                                playedSongHistoryDao.insertOrUpdate(
                                    PlayedSongHistoryEntity(
                                        id = songId,
                                        title = title,
                                        artist = artist,
                                        thumbnailUrl = art,
                                        durationMs = dur,
                                        isOnline = isOnline,
                                        playedAt = System.currentTimeMillis()
                                    )
                                )
                            } catch (e: Exception) {
                                Log.e("MusicController", "Failed to record played history for $songId", e)
                            }
                        }
                    }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                super.onIsPlayingChanged(isPlaying)
                playbackStateManager.updatePlayingState(isPlaying)
                if (isPlaying) {
                    startPositionUpdater()
                    val mediaId = mediaController?.currentMediaItem?.mediaId
                    if (mediaId != null) {
                        onlineRetryCount.remove(mediaId)
                        extractVideoId(mediaId, mediaController?.currentMediaItem?.localConfiguration?.uri?.toString())?.let {
                            onlineRetryCount.remove(it)
                        }
                    }
                } else {
                    stopPositionUpdater()
                }
                val pos = mediaController?.currentPosition ?: 0L
                syncPlaybackInterceptor?.onPlayerIsPlayingChanged(isPlaying, pos)
            }

            override fun onTimelineChanged(timeline: androidx.media3.common.Timeline, reason: Int) {
                val ctrl = mediaController
                val dur = ctrl?.duration ?: 0L
                if (dur > 0L) {
                    playbackStateManager.updateDuration(dur)
                    if (isActiveTrackLocal(ctrl)) {
                        playbackStateManager.updateBufferedPosition(dur)
                    }
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                val ctrl = mediaController
                val isLocal = isActiveTrackLocal(ctrl)
                when (playbackState) {
                    Player.STATE_BUFFERING -> {
                        if (!isLocal && ctrl?.playWhenReady == true) {
                            playbackStateManager.updateMachineState(PlaybackMachineState.BUFFERING)
                        }
                    }
                    Player.STATE_READY -> {
                        playbackStateManager.updateMachineState(
                            if (ctrl?.isPlaying == true) PlaybackMachineState.PLAYING else PlaybackMachineState.READY
                        )
                        val dur = ctrl?.duration ?: 0L
                        if (dur > 0L) {
                            playbackStateManager.updateDuration(dur)
                            if (isLocal) {
                                playbackStateManager.updateBufferedPosition(dur)
                            }
                        }
                    }
                    Player.STATE_IDLE -> {
                        if (activeRecoveryJob?.isActive != true) {
                            playbackStateManager.clearBuffering()
                        }
                    }
                    Player.STATE_ENDED -> {
                        playbackStateManager.clearBuffering()
                        if (activeRecoveryJob?.isActive == true) {
                            Log.d("MusicController", "Ignoring STATE_ENDED while online recovery is active")
                            return
                        }
                        if (audioFeatureManagers.isCrossfading || audioFeatureManagers.awaitingOnlineCrossfadeNext) {
                            Log.d("MusicController", "Ignoring STATE_ENDED while crossfade transition is active")
                            return
                        }
                        val mediaId = mediaController?.currentMediaItem?.mediaId
                        if (!playbackCompletionGuard.isAlreadyHandled(mediaId)) {
                            handlePlaybackEnded()
                        } else {
                            Log.d("MusicController", "PlaybackCompletionGuard rejected duplicate completion for $mediaId")
                        }
                    }
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                val controller = mediaController ?: return
                val currentItem = controller.currentMediaItem
                val mediaId = currentItem?.mediaId ?: ""
                val uriStr = currentItem?.localConfiguration?.uri?.toString()
                val isOnline = isOnlineTrack(mediaId, uriStr)
                val videoId = if (isOnline) extractVideoId(mediaId, uriStr) else null
                val isRetryable = isOnline && !videoId.isNullOrBlank() && isRetryableOnlineError(error)

                if (isOnline && videoId != null) {
                    Log.w("MusicController", "[ONLINE_PLAYBACK_ERROR] videoId=$videoId errorCode=${error.errorCode} errorCodeName=${error.errorCodeName}")
                } else {
                    Log.w("MusicController", "Player error for $mediaId: ${error.errorCodeName} (isOnline=$isOnline)")
                }

                if (!isRetryable || videoId.isNullOrBlank()) {
                    handleOnlineFailureExhausted(mediaId, videoId ?: "", error)
                    return
                }

                val retryAttempt = (onlineRetryCount[videoId] ?: 0) + 1
                onlineRetryCount[videoId] = retryAttempt

                if (retryAttempt > MAX_ONLINE_RETRIES) {
                    Log.e("MusicController", "[ONLINE_RECOVERY_EXHAUSTED] videoId=$videoId exceeded $MAX_ONLINE_RETRIES attempts")
                    onlineRetryCount.remove(videoId)
                    handleOnlineFailureExhausted(mediaId, videoId, error)
                    return
                }

                playbackStateManager.updateMachineState(PlaybackMachineState.RECOVERING)
                val token = ++currentRecoveryToken
                activeRecoveryJob?.cancel()
                activeRecoveryJob = scope.launch {
                    val delayMs = RETRY_DELAYS_MS.getOrElse(retryAttempt - 1) { 1500L }
                    if (delayMs > 0L) {
                        delay(delayMs)
                    }
                    if (token != currentRecoveryToken || !isActive) {
                        Log.d("MusicController", "Recovery cancelled before attempt $retryAttempt for $videoId")
                        return@launch
                    }

                    val isStreamExpired = error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
                    Log.i("MusicController", "[ONLINE_RECOVERY_RESOLVE] videoId=$videoId attempt=$retryAttempt/$MAX_ONLINE_RETRIES expired=$isStreamExpired")
                    val freshUrl = withContext(Dispatchers.IO) {
                        try {
                            playbackSourceResolver.resolveFreshStreamUrl(videoId)
                        } catch (e: Exception) {
                            Log.e("MusicController", "Exception while resolving stream URL for $videoId", e)
                            null
                        }
                    }

                    if (token != currentRecoveryToken || !isActive) {
                        Log.d("MusicController", "Recovery cancelled after resolution for $videoId")
                        return@launch
                    }

                    if (!freshUrl.isNullOrBlank()) {
                        Log.i("MusicController", "[ONLINE_RECOVERY_SUCCESS] videoId=$videoId on attempt $retryAttempt")
                        withContext(Dispatchers.Main) {
                            if (token != currentRecoveryToken || !isActive) return@withContext
                            val ctrl = mediaController ?: return@withContext
                            val activeMediaId = ctrl.currentMediaItem?.mediaId
                            if (activeMediaId != null && activeMediaId != mediaId && activeMediaId != videoId) {
                                Log.w("MusicController", "Active track changed during recovery from $mediaId to $activeMediaId")
                                return@withContext
                            }

                            val qIndex = _songQueue.indexOfFirst { it.id == mediaId || it.videoId == videoId }
                            val queueEntity = if (qIndex != -1) _songQueue[qIndex] else null
                            if (qIndex != -1 && queueEntity != null) {
                                _songQueue[qIndex] = queueEntity.copy(path = freshUrl)
                                _playbackQueue.value = _songQueue.toList()
                            }
                            val onlineSong = playbackStateManager.currentOnlineSong.value
                            if (onlineSong != null && (onlineSong.videoId == videoId || onlineSong.videoId == mediaId)) {
                                playbackStateManager.updateCurrentOnlineSong(onlineSong.copy(streamUrl = freshUrl))
                            }

                            val currentItemMeta = ctrl.currentMediaItem?.mediaMetadata
                            val title = currentItemMeta?.title?.toString() ?: queueEntity?.title ?: "Online Song"
                            val artist = currentItemMeta?.artist?.toString() ?: queueEntity?.artist ?: ""
                            val artworkUri = currentItemMeta?.artworkUri?.toString()
                                ?: queueEntity?.albumArt
                                ?: "https://img.youtube.com/vi/$videoId/hqdefault.jpg"

                            val freshMediaItem = mediaItemFactory.createMediaItem(
                                songId = mediaId.ifBlank { videoId },
                                path = freshUrl,
                                title = title,
                                artist = artist,
                                albumArt = artworkUri
                            )

                            val resumePos = ctrl.currentPosition.coerceAtLeast(0L)

                            if (ctrl.mediaItemCount <= 1) {
                                ctrl.setMediaItem(freshMediaItem, resumePos)
                            } else {
                                val idx = ctrl.currentMediaItemIndex
                                if (idx in 0 until ctrl.mediaItemCount) {
                                    ctrl.replaceMediaItem(idx, freshMediaItem)
                                    ctrl.seekTo(idx, resumePos)
                                } else {
                                    ctrl.setMediaItem(freshMediaItem, resumePos)
                                }
                            }
                            ctrl.prepare()
                            ctrl.play()
                            playbackStateManager.updatePlayingState(true)
                            playbackErrorHandler.clearPlaybackError()
                        }
                    } else {
                        Log.e("MusicController", "[ONLINE_RECOVERY_FAILED] videoId=$videoId attempt $retryAttempt returned null")
                        withContext(Dispatchers.Main) {
                            if (token != currentRecoveryToken || !isActive) return@withContext
                            if (retryAttempt < MAX_ONLINE_RETRIES) {
                                onPlayerError(error)
                            } else {
                                onlineRetryCount.remove(videoId)
                                handleOnlineFailureExhausted(mediaId, videoId, error)
                            }
                        }
                    }
                }
            }

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                super.onShuffleModeEnabledChanged(shuffleModeEnabled)
                // Do not let ExoPlayer's internal shuffleModeEnabled = false overwrite user's
                // shuffle state; _songQueue / _playbackQueue is the single source of truth.
            }

            override fun onRepeatModeChanged(repeatMode: Int) {
                super.onRepeatModeChanged(repeatMode)
                // Do not overwrite user's REPEAT_MODE_ALL when ExoPlayer has a 1-item online queue
                val userMode = playbackStateManager.repeatMode.value
                if (repeatMode == Player.REPEAT_MODE_OFF && userMode == Player.REPEAT_MODE_ALL) {
                    return
                }
                playbackStateManager.updateRepeatMode(repeatMode)
                saveRepeatMode(repeatMode)
            }
        })

        if (pendingPlayOnConnect) {
            pendingPlayOnConnect = false
            play()
        }
    }

    private fun handlePlaybackEnded() {
        val controller = mediaController
        val mediaId = controller?.currentMediaItem?.mediaId ?: ""

        // 1. Repeat One: replay the current song immediately
        if (playbackStateManager.repeatMode.value == Player.REPEAT_MODE_ONE) {
            playbackCompletionGuard.reset() // <-- CRITICAL FIX: Reset guard so song loops infinitely!
            if (controller != null && controller.mediaItemCount > 0) {
                controller.seekTo(0L)
                controller.play()
            } else if (currentQueueIndex in _songQueue.indices) {
                playOnlineQueueIndex(currentQueueIndex)
            }
            return
        }

        // 2. Multi-item pure local queue inside ExoPlayer
        if (controller != null && controller.mediaItemCount > 1 && controller.hasNextMediaItem()) {
            if (userQueuedUpNextCount > 0) userQueuedUpNextCount--
            controller.seekToNext()
            return
        }

        val currentIndex = _songQueue.indexOfFirst {
            !mediaId.isBlank() && (it.id == mediaId || it.videoId == mediaId)
        }.takeIf { it != -1 } ?: currentQueueIndex

        // 3. Next item in _songQueue (sequential even under shuffle because _songQueue is shuffled directly)
        if (currentIndex != -1 && currentIndex + 1 < _songQueue.size) {
            if (userQueuedUpNextCount > 0) userQueuedUpNextCount--
            playbackHistory.push(currentIndex)
            Log.d("MusicController", "Advancing to next queue song at index ${currentIndex + 1}")
            playOnlineQueueIndex(currentIndex + 1)
            return
        }

        // 4. Repeat All: loop back to index 0 (and re-shuffle if shuffle is active)
        if (playbackStateManager.repeatMode.value == Player.REPEAT_MODE_ALL && _songQueue.isNotEmpty()) {
            if (currentIndex in _songQueue.indices) playbackHistory.push(currentIndex)
            if (playbackStateManager.isShuffleOn.value && _songQueue.size > 1) {
                val snapshot = _songQueue.toList().shuffled()
                _songQueue.clear()
                _songQueue.addAll(snapshot)
                _playbackQueue.value = _songQueue.toList()
            }
            Log.d("MusicController", "Queue loop under REPEAT_MODE_ALL, restarting from index 0")
            playbackCompletionGuard.reset()
            playOnlineQueueIndex(0)
            return
        }

        // 5. Queue finished & Repeat Off -> request Autoplay Recommendation
        Log.d("MusicController", "Queue ended, emitting SongCompleted for autoplay recommendation")
        playbackEventBus.emit(PlaybackEvent.SongCompleted(mediaId))
    }

    private fun runOnApplicationThread(action: (MediaController) -> Unit) {
        val execute: () -> Unit = {
            val c = mediaController
            if (c != null && c.isConnected) {
                action(c)
            } else {
                // Queue the latest playback action instead of silently dropping it while reconnecting
                pendingControllerAction = action
                initializeMediaController()
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) {
            execute()
        } else {
            Handler(Looper.getMainLooper()).post(execute)
        }
    }

    private fun isActiveTrackLocal(ctrl: MediaController?): Boolean {
        val uriStr = if (Looper.myLooper() == Looper.getMainLooper()) {
            ctrl?.currentMediaItem?.localConfiguration?.uri?.toString()
        } else {
            null
        }
        if (!uriStr.isNullOrBlank()) {
            return uriStr.startsWith("file://") || uriStr.startsWith("content://") || uriStr.startsWith("/")
        }
        val curPath = playbackStateManager.currentSong.value?.path
        return !curPath.isNullOrBlank() && isLocalFilePath(curPath)
    }

    private fun startPositionUpdater() {
        positionJob?.cancel()
        positionJob = scope.launch(Dispatchers.Main.immediate) {
            val controller = mediaController
            Log.d("MusicController", "PositionUpdater: started on thread=${Thread.currentThread().name} connected=${controller?.isConnected} state=${controller?.playbackState}")
            while (isActive) {
                val ctrl = mediaController
                if (ctrl != null && ctrl.isConnected) {
                    if (Looper.myLooper() == Looper.getMainLooper()) {
                        val pos = ctrl.currentPosition.coerceAtLeast(0L)
                        val dur = ctrl.duration.coerceAtLeast(0L)
                        val isLocal = isActiveTrackLocal(ctrl)
                        val buf = if (isLocal && dur > 0L) dur else ctrl.bufferedPosition.coerceAtLeast(pos)
                        playbackStateManager.updatePosition(pos)
                        playbackStateManager.updateBufferedPosition(buf)
                        val nowMs = android.os.SystemClock.elapsedRealtime()
                        if (nowMs - lastPersistedPosRealtimeMs >= 3000L) {
                            lastPersistedPosRealtimeMs = nowMs
                            playbackPrefs.edit().putLong(KEY_LAST_SONG_POS, pos).apply()
                        }
                        if (dur > 0L) {
                            playbackStateManager.updateDuration(dur)
                        }
                    } else {
                        withContext(Dispatchers.Main) {
                            val c = mediaController
                            if (c != null && c.isConnected) {
                                val pos = c.currentPosition.coerceAtLeast(0L)
                                val dur = c.duration.coerceAtLeast(0L)
                                val isLocal = isActiveTrackLocal(c)
                                val buf = if (isLocal && dur > 0L) dur else c.bufferedPosition.coerceAtLeast(pos)
                                playbackStateManager.updatePosition(pos)
                                playbackStateManager.updateBufferedPosition(buf)
                                if (dur > 0L) {
                                    playbackStateManager.updateDuration(dur)
                                }
                            }
                        }
                    }
                }
                delay(500L)
            }
        }
    }

    private fun stopPositionUpdater() {
        positionJob?.cancel()
        positionJob = null
        if (Looper.myLooper() == Looper.getMainLooper()) {
            val controller = mediaController
            if (controller != null && controller.isConnected) {
                val pos = controller.currentPosition.coerceAtLeast(0L)
                playbackStateManager.updatePosition(pos)
                playbackPrefs.edit().putLong(KEY_LAST_SONG_POS, pos).apply()
            }
        } else {
            scope.launch(Dispatchers.Main.immediate) {
                val controller = mediaController
                if (controller != null && controller.isConnected) {
                    val pos = controller.currentPosition.coerceAtLeast(0L)
                    playbackStateManager.updatePosition(pos)
                    playbackPrefs.edit().putLong(KEY_LAST_SONG_POS, pos).apply()
                }
            }
        }
    }

    /**
     * Resolves locally downloaded artwork (`filesDir/artwork/<id>.jpg` or companion `.jpg`)
     * before falling back to remote URLs so offline playback always displays the song poster
     * even when the song's DB/playlist metadata still holds a googleusercontent.com URL.
     */
    private fun resolveOfflineArtworkUri(song: SongEntity): String? {
        val artDir = java.io.File(context.filesDir, "artwork")
        val candidateIds = listOfNotNull(
            song.videoId?.takeIf { it.isNotBlank() },
            song.id.removePrefix("online://").removePrefix("spotify:").takeIf { it.isNotBlank() },
            song.id.takeIf { it.isNotBlank() }
        ).distinct()
        for (cid in candidateIds) {
            val localArtFile = java.io.File(artDir, "$cid.jpg")
            if (localArtFile.exists() && localArtFile.length() > 512L) {
                return android.net.Uri.fromFile(localArtFile).toString()
            }
        }
        if (song.path.startsWith("/") || song.path.startsWith("file://")) {
            val cleanPath = if (song.path.startsWith("file://")) android.net.Uri.parse(song.path).path else song.path
            if (!cleanPath.isNullOrBlank()) {
                val audioFile = java.io.File(cleanPath)
                val companionJpg = audioFile.parentFile?.let { java.io.File(it, "${audioFile.nameWithoutExtension}.jpg") }
                if (companionJpg != null && companionJpg.exists() && companionJpg.length() > 512L) {
                    return android.net.Uri.fromFile(companionJpg).toString()
                }
            }
        }
        return when {
            !song.albumArt.isNullOrBlank() -> song.albumArt
            !song.videoId.isNullOrBlank() -> "https://img.youtube.com/vi/${song.videoId}/hqdefault.jpg"
            else -> null
        }
    }

    private fun updateCurrentSong() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            Handler(Looper.getMainLooper()).post { updateCurrentSong() }
            return
        }
        val controller = mediaController ?: return
        val currentItem = controller.currentMediaItem
        val mediaId = currentItem?.mediaId
        val uriStr = currentItem?.localConfiguration?.uri?.toString()

        val song = if (currentItem != null) {
            _songQueue.firstOrNull {
                (!mediaId.isNullOrBlank() && (it.id == mediaId || it.videoId == mediaId)) ||
                (!uriStr.isNullOrBlank() && it.path == uriStr)
            } ?: if (controller.mediaItemCount == _songQueue.size && controller.currentMediaItemIndex in _songQueue.indices) {
                val candidate = _songQueue[controller.currentMediaItemIndex]
                if (mediaId.isNullOrBlank() || candidate.id == mediaId || candidate.videoId == mediaId) {
                    candidate
                } else null
            } else null
        } else null

        if (song != null) {
            val resolvedArt = resolveOfflineArtworkUri(song)
            val songWithArt = if (song.albumArt != resolvedArt && !resolvedArt.isNullOrBlank()) {
                song.copy(albumArt = resolvedArt)
            } else {
                song
            }
            playbackStateManager.updateCurrentSong(songWithArt)
            saveLastPlayedSong(songWithArt, controller.currentPosition.coerceAtLeast(0L))
        } else if (currentItem != null) {
            val metadata = currentItem.mediaMetadata
            val ytId = mediaId?.takeIf { it.isNotBlank() }
            val localArtFile = ytId?.let { java.io.File(java.io.File(context.filesDir, "artwork"), "$it.jpg") }
            val resolvedArt = when {
                localArtFile != null && localArtFile.exists() && localArtFile.length() > 512L ->
                    android.net.Uri.fromFile(localArtFile).toString()
                metadata.artworkUri != null ->
                    metadata.artworkUri.toString()
                mediaId != null ->
                    "https://img.youtube.com/vi/$mediaId/hqdefault.jpg"
                else -> null
            }
            val fallbackSong = SongEntity(
                id = mediaId ?: java.util.UUID.randomUUID().toString(),
                title = metadata.title?.toString() ?: "Unknown Track",
                artist = metadata.artist?.toString() ?: "Unknown Artist",
                album = metadata.albumTitle?.toString() ?: "Music",
                duration = controller.duration.coerceAtLeast(0L),
                path = uriStr ?: "",
                albumArt = resolvedArt,
                dateAdded = System.currentTimeMillis(),
                videoId = mediaId
            )
            playbackStateManager.updateCurrentSong(fallbackSong)
            saveLastPlayedSong(fallbackSong, controller.currentPosition.coerceAtLeast(0L))
        }

        if (currentItem != null) {
            val isOnline = uriStr?.startsWith("http") == true || uriStr?.startsWith("online://") == true || (mediaId != null && mediaId.length == 11)
            if (isOnline && !mediaId.isNullOrBlank()) {
                val metadata = currentItem.mediaMetadata
                val art = song?.albumArt ?: metadata.artworkUri?.toString() ?: "https://img.youtube.com/vi/$mediaId/hqdefault.jpg"
                val onlineSong = OnlineSong(
                    videoId = mediaId,
                    title = song?.title ?: metadata.title?.toString() ?: "Unknown Track",
                    artist = song?.artist ?: metadata.artist?.toString() ?: "Unknown Artist",
                    thumbnailUrl = art,
                    durationMs = controller.duration.coerceAtLeast(0L),
                    durationText = "",
                    streamUrl = uriStr ?: "online://$mediaId"
                )
                playbackStateManager.updateCurrentOnlineSong(onlineSong)
            }
        }
    }

    // ── Online Playback Recovery Helpers ──────────────────────────────────────

    private fun isOnlineTrack(mediaId: String?, uriStr: String?): Boolean {
        if (mediaId.isNullOrBlank() && uriStr.isNullOrBlank()) return false
        if (uriStr?.startsWith("http://") == true ||
            uriStr?.startsWith("https://") == true ||
            uriStr?.startsWith("online://") == true) {
            return true
        }
        val queueItem = _songQueue.firstOrNull { it.id == mediaId || it.videoId == mediaId }
        if (queueItem != null) {
            val path = queueItem.path
            if (path.startsWith("http") || path.startsWith("online://")) return true
            if (path.startsWith("/") || path.startsWith("content://") || path.startsWith("file://")) {
                if (java.io.File(path).exists()) return false
            }
            if (!queueItem.videoId.isNullOrBlank()) return true
        }
        val onlineSong = playbackStateManager.currentOnlineSong.value
        if (onlineSong != null && (onlineSong.videoId == mediaId || onlineSong.streamUrl == uriStr)) {
            return true
        }
        if (mediaId != null && mediaId.matches(Regex("^[a-zA-Z0-9_-]{11}$"))) {
            return true
        }
        return false
    }

    private fun extractVideoId(mediaId: String?, uriStr: String?): String? {
        val queueItem = _songQueue.firstOrNull { it.id == mediaId || it.videoId == mediaId }
        queueItem?.videoId?.let { if (it.isNotBlank()) return it }
        val onlineSong = playbackStateManager.currentOnlineSong.value
        if (onlineSong != null && onlineSong.videoId.isNotBlank()) {
            if (onlineSong.videoId == mediaId || onlineSong.streamUrl == uriStr) {
                return onlineSong.videoId
            }
        }
        if (mediaId != null) {
            if (mediaId.startsWith("online://")) return mediaId.removePrefix("online://")
            if (mediaId.matches(Regex("^[a-zA-Z0-9_-]{11}$"))) return mediaId
        }
        if (uriStr != null && uriStr.startsWith("online://")) {
            return uriStr.removePrefix("online://")
        }
        return queueItem?.id?.takeIf { it.matches(Regex("^[a-zA-Z0-9_-]{11}$")) }
    }

    private fun isRetryableOnlineError(error: PlaybackException): Boolean {
        return when (error.errorCode) {
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
            PlaybackException.ERROR_CODE_IO_UNSPECIFIED -> true
            else -> {
                val cause = error.cause
                cause is java.io.IOException ||
                cause is java.net.SocketTimeoutException ||
                cause is java.net.UnknownHostException ||
                cause is androidx.media3.datasource.HttpDataSource.HttpDataSourceException
            }
        }
    }

    private fun handleOnlineFailureExhausted(mediaId: String, videoId: String, error: PlaybackException) {
        val isAutoplayTrack = isCurrentTrackAutoplayRecommendation ||
            _songQueue.firstOrNull { it.id == mediaId || it.videoId == videoId }?.album == "Recommended"

        if (isAutoplayTrack) {
            Log.w("MusicController", "[AUTOPLAY_SKIP_FAILED_TRACK] videoId=$videoId, advancing to next recommendation")
            playbackEventBus.emit(PlaybackEvent.SongError(mediaId.ifBlank { videoId }, "Exhausted retries"))
            playbackEventBus.emit(PlaybackEvent.AutoplayRequested)
        } else {
            val ctrl = mediaController
            val currentMediaId = mediaId.ifBlank { videoId }
            val currentIndex = _songQueue.indexOfFirst {
                it.id == currentMediaId || it.videoId == currentMediaId
            }
            val hasNextInQueue = (ctrl?.hasNextMediaItem() == true) || (currentIndex != -1 && currentIndex + 1 < _songQueue.size)
            playbackEventBus.emit(PlaybackEvent.SongError(currentMediaId, error.message ?: "Playback failed"))
            playbackErrorHandler.handleError(error, hasNextInQueue, isOnline = true, videoId = videoId)
            if (hasNextInQueue) {
                skipToNext()
            } else {
                playbackStateManager.updatePlayingState(false)
                playbackStateManager.updateMachineState(PlaybackMachineState.FAILED)
            }
        }
    }

    private fun cancelActiveRecovery(reason: String) {
        if (activeRecoveryJob != null) {
            Log.d("MusicController", "Cancelling active recovery: $reason")
            activeRecoveryJob?.cancel()
            activeRecoveryJob = null
        }
        currentRecoveryToken++
        onlineRetryCount.clear()
    }

    // ── Local Playback ────────────────────────────────────────────────────────

    fun playSongs(songs: List<SongEntity>, startIndex: Int = 0, resumePositionMs: Long = 0L) {
        val safeSongs = songs.toList()
        if (safeSongs.isEmpty()) return
        pendingResumeSeekMs = resumePositionMs.coerceAtLeast(0L)
        audioFeatureManagers.abortActiveCrossfade(scope)
        cancelActiveRecovery("playSongs")
        isCurrentTrackAutoplayRecommendation = false
        val clampedIndex = startIndex.coerceIn(0, safeSongs.size - 1)
        val selectedSong = safeSongs[clampedIndex]

        if (syncPlaybackInterceptor?.onPlayRequested(selectedSong, clampedIndex) == true) {
            Log.d("MusicController", "[SYNC PLAY INTERCEPT] Intercepted playback request for: ${selectedSong.title}")
            val resolvedArt = selectedSong.albumArt ?: selectedSong.videoId?.let { "https://img.youtube.com/vi/$it/hqdefault.jpg" }
            val songWithArt = if (selectedSong.albumArt.isNullOrBlank() && !resolvedArt.isNullOrBlank()) {
                selectedSong.copy(albumArt = resolvedArt)
            } else {
                selectedSong
            }
            val updatedSongs = safeSongs.toMutableList()
            updatedSongs[clampedIndex] = songWithArt
            _songQueue.clear()
            _songQueue.addAll(updatedSongs)
            _playbackQueue.value = _songQueue.toList()
            currentQueueIndex = clampedIndex
            persistQueueSnapshot()
            playbackStateManager.updateCurrentSong(songWithArt)
            return
        }

        Log.d("MusicController", "[QUEUE_CREATED] size=${safeSongs.size} startIndex=$clampedIndex firstId=${safeSongs.firstOrNull()?.id}")
        userQueuedUpNextCount = 0
        val activeSongs: List<SongEntity>
        val activeStartIndex: Int
        if (playbackStateManager.isShuffleOn.value && safeSongs.size > 1) {
            originalUnshuffledQueue = safeSongs
            val selected = safeSongs[clampedIndex]
            val others = safeSongs.filterIndexed { i, _ -> i != clampedIndex }.shuffled()
            activeSongs = listOf(selected) + others
            activeStartIndex = 0
        } else {
            originalUnshuffledQueue = null
            activeSongs = safeSongs
            activeStartIndex = clampedIndex
        }
        _songQueue.clear()
        _songQueue.addAll(activeSongs)
        _playbackQueue.value = _songQueue.toList()
        currentQueueIndex = activeStartIndex
        persistQueueSnapshot()

        val rawTarget = activeSongs[activeStartIndex]
        val resolvedTargetArt = resolveOfflineArtworkUri(rawTarget)
        val targetSong = if (!resolvedTargetArt.isNullOrBlank() && rawTarget.albumArt != resolvedTargetArt) {
            rawTarget.copy(albumArt = resolvedTargetArt)
        } else rawTarget
        val isTargetLocal = targetSong.path.startsWith("/") || targetSong.path.startsWith("content://") || targetSong.path.startsWith("file://")
        if (isTargetLocal) {
            playbackStateManager.updateCurrentOnlineSong(null)
        } else {
            val resolvedVideoId = targetSong.videoId ?: targetSong.path.removePrefix("online://").takeIf { it.isNotBlank() } ?: targetSong.id
            playbackStateManager.updateCurrentOnlineSong(
                OnlineSong(
                    videoId = resolvedVideoId,
                    title = targetSong.title,
                    artist = targetSong.artist,
                    thumbnailUrl = resolvedTargetArt ?: "https://img.youtube.com/vi/$resolvedVideoId/hqdefault.jpg",
                    durationMs = targetSong.duration
                )
            )
        }
        playbackStateManager.updateCurrentSong(targetSong)
        playbackStateManager.updatePosition(resumePositionMs.coerceAtLeast(0L))
        playbackStateManager.updateBufferedPosition(resumePositionMs.coerceAtLeast(0L))

        val requests = activeSongs.map { song ->
            val isLocalFile = song.path.startsWith("/") || song.path.startsWith("content://") || song.path.startsWith("file://")
            PlayRequest(
                songId = song.id,
                title = song.title,
                artist = song.artist,
                playbackSource = if (isLocalFile) PlaybackSourceType.LOCAL else PlaybackSourceType.ONLINE,
                localUri = if (isLocalFile) song.path else null,
                albumArt = song.albumArt
            )
        }

        playbackRouter.play(scope, this, requests, activeStartIndex)
    }

    /**
     * Unified play dispatcher: plays any PlayableSong regardless of source.
     */
    fun playSong(song: PlayableSong) {
        when (song) {
            is PlayableSong.Local -> playSongs(listOf(song.entity), 0)
            is PlayableSong.Downloaded -> playDownloadedSong(song.entity)
            is PlayableSong.Online -> {
                val onlineSong = OnlineSong(
                    videoId = song.id,
                    title = song.title,
                    artist = song.artist,
                    thumbnailUrl = song.thumbnailUrl ?: "",
                    durationMs = song.durationMs
                )
                playOnlineSong(onlineSong)
            }
        }
    }

    /**
     * Queue an entire playlist and start playback from [startIndex].
     * Supports Local, Downloaded, and Online songs. Converts all to SongEntity for ExoPlayer queue.
     */
    fun playPlaylist(songs: List<PlayableSong>, startIndex: Int = 0) {
        if (songs.isEmpty()) return
        val entities = songs.map { playable ->
            when (playable) {
                is PlayableSong.Local -> playable.entity
                is PlayableSong.Downloaded -> SongEntity(
                    id = playable.entity.id,
                    title = playable.entity.title,
                    artist = playable.entity.artist,
                    album = playable.entity.album.ifBlank { "Downloads" },
                    duration = playable.entity.durationMs,
                    path = playable.entity.localPath,
                    albumArt = playable.entity.thumbnailUrl,
                    dateAdded = playable.entity.downloadedAt,
                    videoId = playable.entity.id
                )
                is PlayableSong.Online -> SongEntity(
                    id = playable.id,
                    title = playable.title,
                    artist = playable.artist,
                    album = "YouTube Music",
                    duration = playable.durationMs,
                    path = "online://${playable.id}",
                    albumArt = playable.thumbnailUrl,
                    dateAdded = System.currentTimeMillis(),
                    videoId = playable.id
                )
            }
        }
        if (entities.isEmpty()) return
        cancelActiveRecovery("playDownloadedSongs")
        isCurrentTrackAutoplayRecommendation = false
        val clampedIndex = startIndex.coerceIn(0, entities.size - 1)
        playSongs(entities, clampedIndex)
    }

    // ── Online Streaming ──────────────────────────────────────────────────────

    fun playOnlineSongs(songs: List<OnlineSong>, startIndex: Int = 0) {
        if (songs.isEmpty()) return
        audioFeatureManagers.abortActiveCrossfade(scope)
        cancelActiveRecovery("playOnlineSongs")
        isCurrentTrackAutoplayRecommendation = false
        val clampedIndex = startIndex.coerceIn(0, songs.size - 1)
        val selectedSong = songs[clampedIndex]

        val syntheticSongs = songs.map { s ->
            val artUrl = s.thumbnailUrl.ifBlank { "https://img.youtube.com/vi/${s.videoId}/hqdefault.jpg" }
            SongEntity(
                id = s.videoId,
                title = s.title,
                artist = s.artist,
                album = "Online",
                duration = s.durationMs,
                path = s.streamUrl ?: "online://${s.videoId}",
                albumArt = artUrl,
                dateAdded = System.currentTimeMillis(),
                videoId = s.videoId
            )
        }
        val selectedSynthetic = syntheticSongs[clampedIndex]

        if (syncPlaybackInterceptor?.onPlayRequested(selectedSynthetic, clampedIndex) == true) {
            Log.d("MusicController", "[SYNC PLAY INTERCEPT] Intercepted online playback request for: ${selectedSynthetic.title}")
            _songQueue.clear()
            _songQueue.addAll(syntheticSongs)
            _playbackQueue.value = _songQueue.toList()
            currentQueueIndex = clampedIndex
            persistQueueSnapshot()
            playbackStateManager.updateCurrentSong(selectedSynthetic)
            playbackStateManager.updateCurrentOnlineSong(selectedSong)
            return
        }

        userQueuedUpNextCount = 0
        val activeOnlineSongs: List<SongEntity>
        val activeStartIndex: Int
        if (playbackStateManager.isShuffleOn.value && syntheticSongs.size > 1) {
            originalUnshuffledQueue = syntheticSongs
            val others = syntheticSongs.filterIndexed { i, _ -> i != clampedIndex }.shuffled()
            activeOnlineSongs = listOf(selectedSynthetic) + others
            activeStartIndex = 0
        } else {
            originalUnshuffledQueue = null
            activeOnlineSongs = syntheticSongs
            activeStartIndex = clampedIndex
        }
        _songQueue.clear()
        _songQueue.addAll(activeOnlineSongs)
        _playbackQueue.value = _songQueue.toList()

        playOnlineQueueIndex(activeStartIndex)
    }

    /**
     * Replaces everything AFTER the currently playing online song with [upcoming] without touching
     * ExoPlayer or the playing track (MusicController's _songQueue alone decides what plays next).
     * Does nothing if the user already moved on to another song in the meantime.
     */
    fun replaceUpcomingOnlineQueue(currentVideoId: String, upcoming: List<OnlineSong>) {
        if (upcoming.isEmpty()) return
        val idx = _songQueue.indexOfFirst { it.videoId == currentVideoId || it.id == currentVideoId }
        if (idx == -1 || idx != currentQueueIndex) return

        val kept = _songQueue.subList(0, idx + 1).toList()
        val keptIds = kept.map { it.videoId ?: it.id }.toSet()
        val tail = upcoming
            .filter { it.videoId !in keptIds }
            .distinctBy { it.videoId }
            .map { s ->
                val artUrl = s.thumbnailUrl.ifBlank { "https://img.youtube.com/vi/${s.videoId}/hqdefault.jpg" }
                SongEntity(
                    id = s.videoId,
                    title = s.title,
                    artist = s.artist,
                    album = "Online",
                    duration = s.durationMs,
                    path = s.streamUrl ?: "online://${s.videoId}",
                    albumArt = artUrl,
                    dateAdded = System.currentTimeMillis(),
                    videoId = s.videoId
                )
            }
        if (tail.isEmpty()) return

        if (playbackStateManager.isShuffleOn.value) {
            val baseOriginal = originalUnshuffledQueue ?: kept
            val baseIds = baseOriginal.map { it.videoId ?: it.id }.toSet()
            originalUnshuffledQueue = baseOriginal + tail.filter { (it.videoId ?: it.id) !in baseIds }
            _songQueue.clear()
            _songQueue.addAll(kept)
            _songQueue.addAll(tail.shuffled())
        } else {
            _songQueue.clear()
            _songQueue.addAll(kept)
            _songQueue.addAll(tail)
        }
        _playbackQueue.value = _songQueue.toList()
        persistQueueSnapshot()
    }

    fun playOnlineQueueIndex(index: Int, resumePositionMs: Long = 0L) {
        if (index !in _songQueue.indices) return
        pendingResumeSeekMs = resumePositionMs.coerceAtLeast(0L)
        cancelActiveRecovery("playOnlineQueueIndex")
        currentQueueIndex = index
        persistQueueSnapshot()
        val rawTargetEntity = _songQueue[index]
        val vId = rawTargetEntity.videoId ?: rawTargetEntity.id
        val artUrl = resolveOfflineArtworkUri(rawTargetEntity) ?: "https://img.youtube.com/vi/$vId/hqdefault.jpg"
        val targetEntity = if (rawTargetEntity.albumArt != artUrl) rawTargetEntity.copy(albumArt = artUrl) else rawTargetEntity
        val onlineSong = OnlineSong(
            videoId = vId,
            title = targetEntity.title,
            artist = targetEntity.artist,
            thumbnailUrl = artUrl,
            durationMs = targetEntity.duration,
            durationText = "",
            streamUrl = if (targetEntity.path.startsWith("http")) targetEntity.path else null
        )

        playbackStateManager.updateCurrentSong(targetEntity)
        playbackStateManager.updateCurrentOnlineSong(onlineSong)
        if (!isLocalFilePath(targetEntity.path)) {
            playbackStateManager.updateMachineState(PlaybackMachineState.BUFFERING)
        }
        if (!audioFeatureManagers.shouldKeepOutgoingPlayingOnResolve) {
            playbackStateManager.updatePosition(resumePositionMs.coerceAtLeast(0L))
            playbackStateManager.updateBufferedPosition(resumePositionMs.coerceAtLeast(0L))
            playbackStateManager.updateDuration(targetEntity.duration)
        }

        val requests = _songQueue.map { entity ->
            val entityVid = entity.videoId ?: entity.id
            val entityArt = entity.albumArt ?: "https://img.youtube.com/vi/$entityVid/hqdefault.jpg"
            val isLocalFile = entity.path.startsWith("/") || entity.path.startsWith("content://") || entity.path.startsWith("file://")
            PlayRequest(
                songId = entityVid,
                title = entity.title,
                artist = entity.artist,
                playbackSource = if (isLocalFile) PlaybackSourceType.LOCAL else PlaybackSourceType.ONLINE,
                localUri = entity.path,
                streamUrl = if (entity.path.startsWith("http")) entity.path else null,
                albumArt = entityArt
            )
        }
        playbackRouter.play(scope, this, requests, index)
    }

    fun playOnlineSong(song: OnlineSong) {
        playOnlineSongs(listOf(song), 0)
    }

    fun playDownloadedSongs(songs: List<DownloadedSongEntity>, startIndex: Int = 0) {
        if (songs.isEmpty()) return
        val entities = songs.map { d ->
            SongEntity(
                id = d.id,
                title = d.title,
                artist = d.artist,
                album = d.album.ifBlank { "Downloads" },
                duration = d.durationMs,
                path = d.localPath,
                albumArt = d.thumbnailUrl,
                dateAdded = d.downloadedAt,
                videoId = d.id
            )
        }
        val clampedIndex = startIndex.coerceIn(0, entities.size - 1)
        playSongs(entities, clampedIndex)
    }

    fun playDownloadedSong(song: DownloadedSongEntity) {
        scope.launch {
            val downloads = withContext(Dispatchers.IO) {
                downloadedSongDao.getAllDownloadsSync()
            }
            if (downloads.isEmpty()) {
                val localSong = SongEntity(
                    id = song.id,
                    title = song.title,
                    artist = song.artist,
                    album = song.album.ifBlank { "Downloads" },
                    duration = song.durationMs,
                    path = song.localPath,
                    albumArt = song.thumbnailUrl,
                    dateAdded = song.downloadedAt,
                    videoId = song.id
                )
                playSongs(listOf(localSong), 0)
                return@launch
            }

            val startIndex = downloads.indexOfFirst { it.id == song.id }.coerceAtLeast(0)
            playDownloadedSongs(downloads, startIndex)
        }
    }

    // ── Controls ──────────────────────────────────────────────────────────────

    fun playPause() {
        if (playbackStateManager.isPlaying.value || playbackStateManager.isBuffering.value) {
            pause()
        } else {
            play()
        }
    }

    fun play() {
        if (syncPlaybackInterceptor?.onResumeRequested() == true) {
            return
        }
        try {
            context.startService(android.content.Intent(context, MusicService::class.java))
        } catch (_: Exception) {}

        val ctrl = mediaController
        if (ctrl == null || !ctrl.isConnected) {
            pendingPlayOnConnect = true
            initializeMediaController()
            return
        }

        runOnApplicationThread { controller ->
            val needsReload = controller.mediaItemCount == 0 ||
                controller.playbackState == Player.STATE_IDLE ||
                playbackStateManager.playbackMachineState.value == PlaybackMachineState.FAILED
            if (needsReload && _songQueue.isNotEmpty()) {
                val queueSnapshot = synchronized(_songQueue) { _songQueue.toList() }
                if (queueSnapshot.isEmpty()) return@runOnApplicationThread
                val targetIdx = currentQueueIndex.coerceIn(0, queueSnapshot.lastIndex)
                val target = queueSnapshot[targetIdx]
                val savedPos = playbackPrefs.getLong(KEY_LAST_SONG_POS, 0L).coerceAtLeast(0L)
                if (!isLocalFilePath(target.path)) {
                    playOnlineQueueIndex(targetIdx, resumePositionMs = savedPos)
                } else {
                    playSongs(queueSnapshot, targetIdx, resumePositionMs = savedPos)
                }
            } else {
                controller.play()
            }
        }
    }

    fun pause() {
        if (syncPlaybackInterceptor?.onPauseRequested() == true) {
            return
        }
        pendingPlayOnConnect = false
        playbackStateManager.clearBuffering()
        mediaController?.let {
            playbackPrefs.edit().putLong(KEY_LAST_SONG_POS, it.currentPosition.coerceAtLeast(0L)).apply()
        }
        runOnApplicationThread { it.pause() }
    }

    fun skipToNext(fromAutoCrossfade: Boolean = false) {
        if (!fromAutoCrossfade && (audioFeatureManagers.isCrossfading || audioFeatureManagers.awaitingOnlineCrossfadeNext)) {
            audioFeatureManagers.abortActiveCrossfade(scope)
        }
        cancelActiveRecovery("skipToNext")
        if (syncPlaybackInterceptor?.onTrackSkipRequested(isNext = true) == true) {
            return
        }
        runOnApplicationThread { controller ->
            val currentMediaId = controller.currentMediaItem?.mediaId ?: ""
            if (currentMediaId.isNotEmpty()) {
                playbackEventBus.emit(PlaybackEvent.SongSkipped(currentMediaId))
            }
            if (controller.mediaItemCount > 1 && controller.hasNextMediaItem()) {
                if (userQueuedUpNextCount > 0) userQueuedUpNextCount--
                controller.seekToNext()
                return@runOnApplicationThread
            }
            val currentIndex = _songQueue.indexOfFirst {
                !currentMediaId.isBlank() && (it.id == currentMediaId || it.videoId == currentMediaId)
            }.takeIf { it != -1 } ?: currentQueueIndex

            if (currentIndex != -1 && currentIndex + 1 < _songQueue.size) {
                if (userQueuedUpNextCount > 0) userQueuedUpNextCount--
                playbackHistory.push(currentIndex)
                playOnlineQueueIndex(currentIndex + 1)
            } else if (playbackStateManager.repeatMode.value == Player.REPEAT_MODE_ALL && _songQueue.isNotEmpty()) {
                if (currentIndex in _songQueue.indices) playbackHistory.push(currentIndex)
                if (playbackStateManager.isShuffleOn.value && _songQueue.size > 1) {
                    val snapshot = _songQueue.toList().shuffled()
                    _songQueue.clear()
                    _songQueue.addAll(snapshot)
                    _playbackQueue.value = _songQueue.toList()
                }
                playOnlineQueueIndex(0)
            } else if (playbackStateManager.repeatMode.value == Player.REPEAT_MODE_ONE && currentIndex in _songQueue.indices) {
                controller.seekTo(0L)
                controller.play()
            } else {
                playbackEventBus.emit(PlaybackEvent.SongCompleted(currentMediaId))
            }
        }
    }

    fun skipToPrevious() {
        if (audioFeatureManagers.isCrossfading || audioFeatureManagers.awaitingOnlineCrossfadeNext) {
            audioFeatureManagers.abortActiveCrossfade(scope)
        }
        cancelActiveRecovery("skipToPrevious")
        if (syncPlaybackInterceptor?.onTrackSkipRequested(isNext = false) == true) {
            return
        }
        runOnApplicationThread { controller ->
            Log.d("MusicController", "[SKIP_PREV] pos=${controller.currentPosition} hasPrev=${controller.hasPreviousMediaItem()} historySize=${playbackHistory.size}")
            if (!playbackHistory.isEmpty()) {
                val prevIndex = playbackHistory.pop()
                if (prevIndex in _songQueue.indices) {
                    isNavigatingHistory = true
                    playOnlineQueueIndex(prevIndex)
                    return@runOnApplicationThread
                }
            }
            if (controller.mediaItemCount > 1 && controller.hasPreviousMediaItem()) {
                controller.seekToPreviousMediaItem()
                return@runOnApplicationThread
            }
            val currentMediaId = controller.currentMediaItem?.mediaId ?: ""
            val currentIndex = _songQueue.indexOfFirst {
                (!currentMediaId.isNullOrBlank() && (it.id == currentMediaId || it.videoId == currentMediaId))
            }.takeIf { it != -1 } ?: currentQueueIndex
            if (currentIndex > 0) {
                playOnlineQueueIndex(currentIndex - 1)
                return@runOnApplicationThread
            }
            controller.seekTo(0L)
        }
    }

    fun seekTo(positionMs: Long) {
        if (syncPlaybackInterceptor?.onSeekRequested(positionMs) == true) {
            return
        }
        runOnApplicationThread { it.seekTo(positionMs) }
        playbackStateManager.updatePosition(positionMs)
    }

    fun getCurrentPosition(): Long {
        return if (Looper.myLooper() == Looper.getMainLooper()) {
            mediaController?.currentPosition ?: playbackStateManager.currentPosition.value
        } else {
            playbackStateManager.currentPosition.value
        }
    }

    /** Clears the one-shot playback error after the UI has shown it. */
    fun clearPlaybackError() { playbackErrorHandler.clearPlaybackError() }

    // ── Sleep Timer ───────────────────────────────────────────────────────────

    fun startSleepTimer(minutes: Int) {
        sleepTimerManager.startSleepTimer(scope, minutes) {
            pause()
        }
    }

    fun cancelSleepTimer() {
        sleepTimerManager.cancelSleepTimer()
    }

    // ── Shuffle & Repeat ──────────────────────────────────────────────────────

    fun isNetworkAvailable(): Boolean = playbackSourceResolver.isNetworkAvailable()

    /**
     * Synchronizes ExoPlayer's internal MediaItem playlist with `_songQueue` (around the currently
     * playing track without interrupting audio) when playing a multi-item pure local queue,
     * keeping ExoPlayer's internal shuffleModeEnabled = false so playback & Queue UI match 100%.
     */
    private fun syncExoPlayerQueueWithSongQueue() {
        runOnApplicationThread { controller ->
            controller.shuffleModeEnabled = false
            if (controller.mediaItemCount <= 1) return@runOnApplicationThread

            val queueSnapshot = synchronized(_songQueue) { _songQueue.toList() }
            if (queueSnapshot.isEmpty()) return@runOnApplicationThread
            val allLocal = queueSnapshot.all { isLocalFilePath(it.path) }

            val curCtrlIdx = controller.currentMediaItemIndex
            if (curCtrlIdx !in 0 until controller.mediaItemCount) return@runOnApplicationThread

            // Isolate the actively playing MediaItem at index 0 without stopping playback
            if (curCtrlIdx + 1 < controller.mediaItemCount) {
                controller.removeMediaItems(curCtrlIdx + 1, controller.mediaItemCount)
            }
            if (curCtrlIdx > 0) {
                controller.removeMediaItems(0, curCtrlIdx)
            }

            if (!allLocal) return@runOnApplicationThread

            val activeMediaId = controller.currentMediaItem?.mediaId.orEmpty()
            val targetCurIdx = queueSnapshot.indexOfFirst {
                activeMediaId.isNotBlank() && (it.id == activeMediaId || it.videoId == activeMediaId)
            }.takeIf { it != -1 } ?: currentQueueIndex.coerceIn(0, queueSnapshot.lastIndex)

            if (targetCurIdx > 0) {
                val beforeItems = queueSnapshot.subList(0, targetCurIdx).map { s ->
                    mediaItemFactory.createMediaItem(
                        songId = s.id,
                        path = s.path,
                        title = s.title,
                        artist = s.artist,
                        albumArt = s.albumArt
                    )
                }
                controller.addMediaItems(0, beforeItems)
            }
            if (targetCurIdx + 1 < queueSnapshot.size) {
                val afterItems = queueSnapshot.subList(targetCurIdx + 1, queueSnapshot.size).map { s ->
                    mediaItemFactory.createMediaItem(
                        songId = s.id,
                        path = s.path,
                        title = s.title,
                        artist = s.artist,
                        albumArt = s.albumArt
                    )
                }
                controller.addMediaItems(controller.mediaItemCount, afterItems)
            }
        }
    }

    fun setShuffleEnabled(enabled: Boolean) {
        playbackStateManager.updateShuffle(enabled)
        saveShuffleMode(enabled)

        val currentMediaId = if (Looper.myLooper() == Looper.getMainLooper()) {
            mediaController?.currentMediaItem?.mediaId.orEmpty()
        } else {
            (playbackStateManager.currentSong.value?.id
                ?: playbackStateManager.currentOnlineSong.value?.videoId).orEmpty()
        }

        synchronized(_songQueue) {
            if (enabled && _songQueue.size > 1) {
                if (originalUnshuffledQueue == null) {
                    originalUnshuffledQueue = _songQueue.toList()
                }
                val curIdx = _songQueue.indexOfFirst {
                    currentMediaId.isNotBlank() && (it.id == currentMediaId || it.videoId == currentMediaId)
                }.takeIf { it != -1 } ?: currentQueueIndex.coerceIn(0, _songQueue.lastIndex)

                val currentSong = _songQueue[curIdx]
                // Keep any explicitly user-queued "Up Next" tracks right after currentSong, shuffle the rest
                val upNextEndExclusive = (curIdx + 1 + userQueuedUpNextCount).coerceAtMost(_songQueue.size)
                val pinnedUpNext = if (upNextEndExclusive > curIdx + 1) {
                    _songQueue.subList(curIdx + 1, upNextEndExclusive).toList()
                } else {
                    emptyList()
                }
                val pinnedIndices = (curIdx until upNextEndExclusive).toSet()
                val others = _songQueue.filterIndexed { i, _ -> i !in pinnedIndices }.shuffled()

                _songQueue.clear()
                _songQueue.add(currentSong)
                _songQueue.addAll(pinnedUpNext)
                _songQueue.addAll(others)
                currentQueueIndex = 0
                playbackHistory.clear()
                _playbackQueue.value = _songQueue.toList()
                persistQueueSnapshot()
            } else if (!enabled) {
                val savedOriginal = originalUnshuffledQueue
                if (savedOriginal != null && savedOriginal.isNotEmpty()) {
                    val currentSong = _songQueue.firstOrNull {
                        currentMediaId.isNotBlank() && (it.id == currentMediaId || it.videoId == currentMediaId)
                    } ?: _songQueue.getOrNull(currentQueueIndex)

                    // Preserve any songs added to the queue while shuffle was enabled
                    val savedIds = savedOriginal.map { it.id }.toSet()
                    val addedWhileShuffled = _songQueue.filter { it.id !in savedIds }
                    val restored = savedOriginal + addedWhileShuffled

                    _songQueue.clear()
                    _songQueue.addAll(restored)
                    val restoredIdx = if (currentSong != null) {
                        _songQueue.indexOfFirst {
                            it.id == currentSong.id || (currentSong.videoId != null && it.videoId == currentSong.videoId)
                        }.takeIf { it != -1 } ?: 0
                    } else 0
                    currentQueueIndex = restoredIdx
                    playbackHistory.clear()
                    _playbackQueue.value = _songQueue.toList()
                    originalUnshuffledQueue = null
                    persistQueueSnapshot()
                }
            }
        }

        syncExoPlayerQueueWithSongQueue()
    }

    fun setRepeatMode(mode: Int) {
        playbackStateManager.updateRepeatMode(mode)
        saveRepeatMode(mode)
        runOnApplicationThread { controller ->
            val effectiveExoRepeat = if (controller.mediaItemCount <= 1 && mode == Player.REPEAT_MODE_ALL) {
                Player.REPEAT_MODE_OFF
            } else {
                mode
            }
            controller.repeatMode = effectiveExoRepeat
        }
    }

    fun cycleRepeatMode() {
        val current = playbackStateManager.repeatMode.value
        val next = when (current) {
            Player.REPEAT_MODE_OFF -> Player.REPEAT_MODE_ALL
            Player.REPEAT_MODE_ALL -> Player.REPEAT_MODE_ONE
            else -> Player.REPEAT_MODE_OFF
        }
        setRepeatMode(next)
    }

    // ── PlaybackRouterDelegate Implementation ──────────────────────────────────

    override fun playMediaItems(mediaItems: List<MediaItem>, startIndex: Int) {
        runOnApplicationThread { controller ->
            if (startIndex >= 0 && startIndex < mediaItems.size) {
                val userRepeat = playbackStateManager.repeatMode.value
                val effectiveExoRepeat = if (mediaItems.size <= 1 && userRepeat == Player.REPEAT_MODE_ALL) {
                    Player.REPEAT_MODE_OFF
                } else {
                    userRepeat
                }
                val initialPosMs = pendingResumeSeekMs.takeIf { it > 0L } ?: C.TIME_UNSET
                pendingResumeSeekMs = 0L
                controller.shuffleModeEnabled = false
                controller.repeatMode = effectiveExoRepeat
                controller.setMediaItems(mediaItems, startIndex, initialPosMs)
                controller.prepare()
                controller.play()

                val targetItem = mediaItems.getOrNull(startIndex)
                val mId = targetItem?.mediaId
                val uriStr = targetItem?.localConfiguration?.uri?.toString()
                val song = if (targetItem != null) {
                    _songQueue.firstOrNull {
                        (!mId.isNullOrBlank() && (it.id == mId || it.videoId == mId)) ||
                        (!uriStr.isNullOrBlank() && it.path == uriStr)
                    } ?: if (mediaItems.size == _songQueue.size && startIndex in _songQueue.indices) {
                        val candidate = _songQueue[startIndex]
                        if (mId.isNullOrBlank() || candidate.id == mId || candidate.videoId == mId) {
                            candidate
                        } else null
                    } else null
                } else null

                val effectiveSong = song ?: if (targetItem != null) {
                    val meta = targetItem.mediaMetadata
                    val art = meta.artworkUri?.toString() ?: mId?.let { "https://img.youtube.com/vi/$it/hqdefault.jpg" }
                    SongEntity(
                        id = mId ?: java.util.UUID.randomUUID().toString(),
                        title = meta.title?.toString() ?: "Unknown Track",
                        artist = meta.artist?.toString() ?: "Unknown Artist",
                        album = meta.albumTitle?.toString() ?: "Online",
                        duration = controller.duration.coerceAtLeast(0L),
                        path = uriStr ?: "",
                        albumArt = art,
                        dateAdded = System.currentTimeMillis(),
                        videoId = mId
                    )
                } else null

                if (effectiveSong != null) {
                    val resolvedArt = resolveOfflineArtworkUri(effectiveSong)
                    val songWithArt = if (!resolvedArt.isNullOrBlank() && effectiveSong.albumArt != resolvedArt) {
                        effectiveSong.copy(albumArt = resolvedArt)
                    } else {
                        effectiveSong
                    }
                    playbackStateManager.updateCurrentSong(songWithArt)
                    playbackStateManager.updatePosition(if (initialPosMs != C.TIME_UNSET) initialPosMs else 0L)
                    if (!uriStr.isNullOrBlank() && isLocalFilePath(uriStr)) {
                        val knownDur = songWithArt.duration.takeIf { it > 0L } ?: controller.duration.coerceAtLeast(0L)
                        if (knownDur > 0L) {
                            playbackStateManager.updateBufferedPosition(knownDur)
                        }
                        playbackStateManager.updatePlayingState(true)
                    } else {
                        // Keep buffering indicator active until ExoPlayer reaches STATE_READY so
                        // loading finishes at the exact instant audio begins playing.
                        playbackStateManager.updateMachineState(PlaybackMachineState.BUFFERING)
                    }
                }
            }
        }
    }

    override fun prepareMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
        onPrepared: () -> Unit
    ) {
        runOnApplicationThread { controller ->
            if (startIndex >= 0 && startIndex < mediaItems.size) {
                controller.setMediaItems(mediaItems, startIndex, startPositionMs)
                controller.playWhenReady = false
                controller.prepare()

                val targetItem = mediaItems.getOrNull(startIndex)
                val mId = targetItem?.mediaId
                val uriStr = targetItem?.localConfiguration?.uri?.toString()
                val song = if (targetItem != null) {
                    _songQueue.firstOrNull {
                        (!mId.isNullOrBlank() && (it.id == mId || it.videoId == mId)) ||
                        (!uriStr.isNullOrBlank() && it.path == uriStr)
                    }
                } else null ?: if (mediaItems.size == _songQueue.size && startIndex in _songQueue.indices) {
                    _songQueue[startIndex]
                } else null

                if (song != null) {
                    val resolvedArt = song.albumArt ?: song.videoId?.let { "https://img.youtube.com/vi/$it/hqdefault.jpg" }
                    val songWithArt = if (song.albumArt.isNullOrBlank() && !resolvedArt.isNullOrBlank()) {
                        song.copy(albumArt = resolvedArt)
                    } else {
                        song
                    }
                    playbackStateManager.updateCurrentSong(songWithArt)
                    playbackStateManager.updatePosition(startPositionMs)
                    playbackStateManager.updatePlayingState(false)
                }

                if (controller.playbackState == Player.STATE_READY) {
                    onPrepared()
                } else {
                    val listener = object : Player.Listener {
                        override fun onPlaybackStateChanged(playbackState: Int) {
                            if (playbackState == Player.STATE_READY || playbackState == Player.STATE_ENDED) {
                                controller.removeListener(this)
                                onPrepared()
                            }
                        }
                        override fun onPlayerError(error: PlaybackException) {
                            controller.removeListener(this)
                            Log.e("MusicController", "prepareMediaItems player error", error)
                        }
                    }
                    controller.addListener(listener)
                }
            }
        }
    }

    fun prepareForSync(song: SongEntity, startPositionMs: Long = 0L, onPrepared: () -> Unit = {}) {
        val resolvedArt = song.albumArt ?: song.videoId?.let { "https://img.youtube.com/vi/$it/hqdefault.jpg" }
        val songWithArt = if (song.albumArt.isNullOrBlank() && !resolvedArt.isNullOrBlank()) {
            song.copy(albumArt = resolvedArt)
        } else {
            song
        }

        if (!_songQueue.any { it.id == songWithArt.id || (it.videoId != null && it.videoId == songWithArt.videoId) }) {
            _songQueue.clear()
            _songQueue.add(songWithArt)
            _playbackQueue.value = _songQueue.toList()
        }
        playbackStateManager.updateCurrentSong(songWithArt)

        val request = PlayRequest(
            songId = songWithArt.id,
            title = songWithArt.title,
            artist = songWithArt.artist,
            playbackSource = if (songWithArt.path.startsWith("/") || songWithArt.path.startsWith("content://") || java.io.File(songWithArt.path).exists()) PlaybackSourceType.LOCAL else PlaybackSourceType.ONLINE,
            localUri = songWithArt.path,
            streamUrl = if (songWithArt.path.startsWith("http")) songWithArt.path else null,
            albumArt = songWithArt.albumArt
        )
        playbackRouter.prepare(scope, this, request, startPositionMs, onPrepared)
    }

    fun startPreparedSyncPlayback(positionMs: Long = 0L) {
        runOnApplicationThread { controller ->
            if (positionMs > 0L && Math.abs(controller.currentPosition - positionMs) > 1000L) {
                controller.seekTo(positionMs)
            }
            controller.playWhenReady = true
            controller.play()
            playbackStateManager.updatePlayingState(true)
        }
    }

    override fun replaceMediaItem(index: Int, mediaItem: MediaItem) {
        runOnApplicationThread { controller ->
            if (index in 0 until controller.mediaItemCount) {
                controller.replaceMediaItem(index, mediaItem)
            } else if (index == controller.mediaItemCount) {
                controller.addMediaItem(mediaItem)
            }
        }
    }

    override fun stopPlayback() {
        runOnApplicationThread { controller ->
            controller.stop()
            playbackStateManager.updatePlayingState(false)
            playbackStateManager.updateMachineState(PlaybackMachineState.STOPPED)
            playbackStateManager.updatePosition(0L)
            playbackStateManager.updateBufferedPosition(0L)
            playbackStateManager.updateDuration(0L)
            playbackStateManager.updateCurrentSong(null)
            playbackStateManager.updateCurrentOnlineSong(null)
        }
    }

    override fun getMediaItemAt(index: Int): MediaItem? {
        val controller = mediaController ?: return null
        if (Looper.myLooper() != Looper.getMainLooper()) {
            return null
        }
        if (index >= 0 && index < controller.mediaItemCount) {
            return controller.getMediaItemAt(index)
        }
        return null
    }

    override fun onStreamResolving(request: PlayRequest) {
        if (audioFeatureManagers.shouldKeepOutgoingPlayingOnResolve) {
            return
        }
        // Immediately pause previous song so old audio NEVER plays under the new song's artwork!
        Handler(Looper.getMainLooper()).post {
            try {
                mediaController?.pause()
            } catch (_: Exception) {}
        }
        playbackStateManager.updatePlayingState(false)
        if (pendingResumeSeekMs <= 0L) {
            playbackStateManager.updatePosition(0L)
            playbackStateManager.updateBufferedPosition(0L)
        }
        playbackStateManager.updateMachineState(PlaybackMachineState.BUFFERING)
    }

    override fun onStreamResolutionFailed(request: PlayRequest, error: String) {
        val isAutoplay = isCurrentTrackAutoplayRecommendation ||
            request.playbackSource == PlaybackSourceType.RECOMMENDATION ||
            _songQueue.firstOrNull { it.id == request.songId || it.videoId == request.songId }?.album == "Recommended"

        if (isAutoplay) {
            Log.w("MusicController", "[AUTOPLAY_RESOLUTION_FAILED] songId=${request.songId}, advancing to next recommendation. Error: $error")
            scope.launch(Dispatchers.Main) {
                playbackEventBus.emit(PlaybackEvent.SongError(request.songId, error))
                playbackEventBus.emit(PlaybackEvent.AutoplayRequested)
            }
        } else {
            // Keep currentSong & queue intact so the UI NEVER gets stuck on "No song playing"!
            playbackStateManager.updatePlayingState(false)
            playbackStateManager.clearBuffering()
            playbackStateManager.updateMachineState(PlaybackMachineState.FAILED)
            playbackErrorHandler.setCustomError(error)
            runOnApplicationThread { it.pause() }
        }
    }

    override fun setCustomError(message: String) {
        playbackErrorHandler.setCustomError(message)
    }

    override fun getMediaItemCount(): Int {
        val controller = mediaController ?: return _songQueue.size
        if (Looper.myLooper() != Looper.getMainLooper()) {
            return _songQueue.size
        }
        return controller.mediaItemCount
    }

    override fun getNextPlayRequest(): PlayRequest? {
        val currentMediaId = if (Looper.myLooper() == Looper.getMainLooper()) {
            mediaController?.currentMediaItem?.mediaId
        } else {
            playbackStateManager.currentSong.value?.id ?: playbackStateManager.currentOnlineSong.value?.videoId
        }
        val currentIndex = _songQueue.indexOfFirst {
            !currentMediaId.isNullOrBlank() && (it.id == currentMediaId || it.videoId == currentMediaId)
        }.takeIf { it != -1 } ?: currentQueueIndex

        val nextIndex = currentIndex + 1

        if (nextIndex in _songQueue.indices) {
            val nextEntity = _songQueue[nextIndex]
            val vId = nextEntity.videoId ?: nextEntity.id
            return PlayRequest(
                songId = vId,
                title = nextEntity.title,
                artist = nextEntity.artist,
                playbackSource = if (nextEntity.path.startsWith("http") || nextEntity.path.startsWith("online://")) PlaybackSourceType.ONLINE else PlaybackSourceType.LOCAL,
                localUri = nextEntity.path,
                streamUrl = if (nextEntity.path.startsWith("http")) nextEntity.path else null,
                albumArt = nextEntity.albumArt
            )
        }
        return null
    }

    // ── ARIA SDK Helpers ──────────────────────────────────────────────────────

    fun getMediaController(): MediaController? = mediaController

    fun getSongQueue(): List<SongEntity> = synchronized(_songQueue) { _songQueue.toList() }

    fun setPlaybackSpeed(speed: Float) {
        runOnApplicationThread { it.setPlaybackSpeed(speed) }
    }

    fun getPlaybackSpeed(): Float {
        return if (Looper.myLooper() == Looper.getMainLooper()) {
            mediaController?.playbackParameters?.speed ?: 1.0f
        } else {
            1.0f
        }
    }

    fun setPlayerVolume(volume: Float) {
        runOnApplicationThread { it.volume = volume }
    }

    fun getPlayerVolume(): Float {
        return if (Looper.myLooper() == Looper.getMainLooper()) {
            mediaController?.volume ?: 1.0f
        } else {
            1.0f
        }
    }

    fun addSongToQueue(song: SongEntity) {
        _songQueue.add(song)
        _playbackQueue.value = _songQueue.toList()
        persistQueueSnapshot()
        val isOnline = song.path.startsWith("online://") || song.path.startsWith("http") || (song.videoId != null && song.videoId.length == 11)
        if (!isOnline && song.path.isNotBlank()) {
            runOnApplicationThread { controller ->
                val mediaItem = MediaItem.Builder()
                    .setMediaId(song.id)
                    .setUri(Uri.parse(song.path))
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(song.title)
                            .setArtist(song.artist)
                            .apply {
                                if (!song.albumArt.isNullOrBlank()) {
                                    setArtworkUri(Uri.parse(song.albumArt))
                                }
                            }
                            .build()
                    )
                    .build()
                controller.addMediaItem(mediaItem)
            }
        }
    }

    /**
     * Spotify-style FIFO "Add to queue": inserts the song immediately after the currently
     * playing track and any previously queued "Up Next" items so multiple queued songs play
     * in exact FIFO order. Starts playback immediately if nothing is queued yet.
     */
    fun addToQueue(song: SongEntity) {
        if (_songQueue.isEmpty()) {
            val isOnline = song.path.startsWith("online://") ||
                song.path.startsWith("http") ||
                (song.videoId != null && song.videoId.length == 11)
            if (isOnline && !song.path.startsWith("/") && !song.path.startsWith("content://") && !song.path.startsWith("file://")) {
                val vid = song.videoId ?: song.id
                playOnlineSong(
                    OnlineSong(
                        videoId = vid,
                        title = song.title,
                        artist = song.artist,
                        thumbnailUrl = song.albumArt ?: "https://img.youtube.com/vi/$vid/hqdefault.jpg",
                        durationMs = song.duration,
                        streamUrl = if (song.path.startsWith("http")) song.path else null
                    )
                )
            } else {
                playSongs(listOf(song), 0)
            }
            return
        }

        val currentId = playbackStateManager.currentSong.value?.id
            ?: playbackStateManager.currentOnlineSong.value?.videoId
        val insertIdx = synchronized(_songQueue) {
            val currentIdx = _songQueue.indexOfFirst {
                !currentId.isNullOrBlank() && (it.id == currentId || it.videoId == currentId)
            }.takeIf { it != -1 } ?: currentQueueIndex.coerceIn(0, (_songQueue.size - 1).coerceAtLeast(0))
            currentQueueIndex = currentIdx
            val targetIdx = (currentIdx + 1 + userQueuedUpNextCount).coerceIn(0, _songQueue.size)
            _songQueue.add(targetIdx, song)
            userQueuedUpNextCount++
            _playbackQueue.value = _songQueue.toList()
            targetIdx
        }
        persistQueueSnapshot()

        val isOnline = song.path.startsWith("online://") ||
            song.path.startsWith("http") ||
            (song.videoId != null && song.videoId.length == 11)
        runOnApplicationThread { controller ->
            if (!isOnline && song.path.isNotBlank() && controller.mediaItemCount > 1) {
                val mediaItem = MediaItem.Builder()
                    .setMediaId(song.id)
                    .setUri(Uri.parse(song.path))
                    .setMediaMetadata(
                        MediaMetadata.Builder()
                            .setTitle(song.title)
                            .setArtist(song.artist)
                            .apply {
                                if (!song.albumArt.isNullOrBlank()) {
                                    setArtworkUri(Uri.parse(song.albumArt))
                                }
                            }
                            .build()
                    )
                    .build()
                controller.addMediaItem(insertIdx.coerceIn(0, controller.mediaItemCount), mediaItem)
            } else if (controller.mediaItemCount > 1) {
                // Trim trailing preloaded local ExoPlayer items so _songQueue controls mixed FIFO order
                val curCtrlIdx = controller.currentMediaItemIndex
                if (curCtrlIdx >= 0 && curCtrlIdx + 1 < controller.mediaItemCount) {
                    controller.removeMediaItems(curCtrlIdx + 1, controller.mediaItemCount)
                }
            }
        }
    }

    fun addToQueue(song: OnlineSong) {
        val artUrl = song.thumbnailUrl.ifBlank { "https://img.youtube.com/vi/${song.videoId}/hqdefault.jpg" }
        addToQueue(
            SongEntity(
                id = song.videoId,
                title = song.title,
                artist = song.artist,
                album = "Online",
                duration = song.durationMs,
                path = song.streamUrl ?: "online://${song.videoId}",
                albumArt = artUrl,
                dateAdded = System.currentTimeMillis(),
                videoId = song.videoId
            )
        )
    }

    fun playQueueIndex(index: Int) {
        audioFeatureManagers.abortActiveCrossfade(scope)
        userQueuedUpNextCount = 0
        pendingResumeSeekMs = 0L
        if (index in _songQueue.indices) {
            currentQueueIndex = index
            persistQueueSnapshot()
            val target = _songQueue[index]
            val isOnline = target.path.startsWith("http") ||
                           target.path.startsWith("online://") ||
                           (target.videoId != null && target.videoId.length == 11)
            val controller = mediaController
            val isMain = Looper.myLooper() == Looper.getMainLooper()
            val controllerItemCount = if (isMain) controller?.mediaItemCount ?: 0 else _songQueue.size
            if (isOnline || controller == null || controllerItemCount <= 1) {
                playOnlineQueueIndex(index)
                return
            }
        }
        runOnApplicationThread { controller ->
            if (index in 0 until controller.mediaItemCount) {
                controller.seekTo(index, C.TIME_UNSET)
                controller.play()
            }
        }
    }

    fun removeFromQueue(index: Int) {
        synchronized(_songQueue) {
            if (index in _songQueue.indices) {
                val curIdx = currentQueueIndex
            val removed = _songQueue[index]
                _songQueue.removeAt(index)
                originalUnshuffledQueue = originalUnshuffledQueue?.filterNot {
                    it.id == removed.id || (removed.videoId != null && it.videoId == removed.videoId)
                }
                if (index < curIdx) {
                    currentQueueIndex = (curIdx - 1).coerceAtLeast(0)
                } else if (index > curIdx && index <= curIdx + userQueuedUpNextCount) {
                    userQueuedUpNextCount = (userQueuedUpNextCount - 1).coerceAtLeast(0)
                }
                _playbackQueue.value = _songQueue.toList()
                persistQueueSnapshot()
                runOnApplicationThread { controller ->
                    if (index in 0 until controller.mediaItemCount) {
                        controller.removeMediaItem(index)
                    }
                }
            }
        }
    }

    fun moveQueueItem(from: Int, to: Int) {
        synchronized(_songQueue) {
            if (from in _songQueue.indices && to in _songQueue.indices && from != to) {
                val item = _songQueue.removeAt(from)
                _songQueue.add(to, item)
                val curIdx = currentQueueIndex
                currentQueueIndex = when {
                    from == curIdx -> to
                    from < curIdx && to >= curIdx -> curIdx - 1
                    from > curIdx && to <= curIdx -> curIdx + 1
                    else -> curIdx
                }
                _playbackQueue.value = _songQueue.toList()
                persistQueueSnapshot()
                runOnApplicationThread { controller ->
                    if (from in 0 until controller.mediaItemCount && to in 0 until controller.mediaItemCount) {
                        controller.moveMediaItem(from, to)
                    }
                }
            }
        }
    }

    companion object {
        const val PREFS_NAME = "playback_preferences"
        const val KEY_REPEAT_MODE = "playback_repeat_mode"
        const val KEY_SHUFFLE_MODE = "playback_shuffle_mode"
        const val KEY_LAST_SONG_ID = "last_song_id"
        const val KEY_LAST_SONG_TITLE = "last_song_title"
        const val KEY_LAST_SONG_ARTIST = "last_song_artist"
        const val KEY_LAST_SONG_ALBUM = "last_song_album"
        const val KEY_LAST_SONG_DURATION = "last_song_duration"
        const val KEY_LAST_SONG_PATH = "last_song_path"
        const val KEY_LAST_SONG_ART = "last_song_art"
        const val KEY_LAST_SONG_VIDEO_ID = "last_song_video_id"
        const val KEY_LAST_SONG_POS = "last_song_position"
        const val KEY_LAST_QUEUE_JSON = "last_queue_json"
        const val KEY_LAST_QUEUE_INDEX = "last_queue_index"
        const val MAX_ONLINE_RETRIES = 3
        val RETRY_DELAYS_MS = longArrayOf(500L, 1500L, 3000L)
    }
}


