package com.myplayer.app.ui.screens.main

import androidx.lifecycle.ViewModel
import com.myplayer.app.playback.MusicController
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

import androidx.lifecycle.viewModelScope
import android.util.Log
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import com.myplayer.app.data.local.entity.SongEntity
import com.myplayer.app.data.online.InnertubeApi
import com.myplayer.app.data.online.model.OnlineSong
import com.myplayer.app.data.repository.DownloadRepository
import com.myplayer.app.data.repository.MusicRepository
import com.myplayer.app.data.repository.PlayableSong

@HiltViewModel
class MainViewModel @Inject constructor(
    val musicController: MusicController,
    private val musicRepository: MusicRepository,
    private val downloadRepository: DownloadRepository,
    private val innertubeApi: InnertubeApi,
    val localCastManager: com.myplayer.app.cast.LocalCastManager
) : ViewModel() {

    init {
        viewModelScope.launch {
            try {
                downloadRepository.performIntegrityCheck()
            } catch (e: Exception) {
                Log.e("MainViewModel", "Integrity check failed on startup", e)
            }
        }
    }

    val currentSong = musicController.currentSong
    val currentOnlineSong = musicController.currentOnlineSong
    val isPlaying = musicController.isPlaying
    val isBuffering = musicController.isBuffering
    val currentPosition = musicController.currentPosition
    val bufferedPosition = musicController.bufferedPosition
    val currentDuration = musicController.currentDuration
    val sleepTimerRemainingSeconds = musicController.sleepTimerRemainingSeconds
    val isShuffleOn = musicController.isShuffleOn
    val repeatMode = musicController.repeatMode
    val currentAudioQuality = musicController.currentAudioQuality
    val playbackQueue = musicController.playbackQueue
    val playbackError = musicController.playbackError
    fun clearPlaybackError() = musicController.clearPlaybackError()

    fun playSong(song: com.myplayer.app.data.repository.PlayableSong) = musicController.playSong(song)
    fun playPlaylist(songs: List<com.myplayer.app.data.repository.PlayableSong>, startIndex: Int): Boolean {
        if (songs.isEmpty()) return false
        val clamped = startIndex.coerceIn(0, songs.lastIndex)
        val target = songs[clamped]
        if (!musicController.isNetworkAvailable()) {
            val dlSet = downloadedIds.value
            val isOfflineReady = when (target) {
                is PlayableSong.Downloaded -> true
                is PlayableSong.Local -> !target.entity.path.startsWith("online://") ||
                    dlSet.contains(target.entity.id) ||
                    (target.entity.videoId != null && dlSet.contains(target.entity.videoId))
                is PlayableSong.Online -> {
                    val clean = target.id.removePrefix("online://").removePrefix("spotify:").trim()
                    dlSet.contains(target.id) || (clean.isNotBlank() && dlSet.contains(clean))
                }
            }
            if (!isOfflineReady) {
                musicController.setCustomError("No internet connection")
                return false
            }
        }
        musicController.playPlaylist(songs, clamped)
        return true
    }
    fun playQueueIndex(index: Int) = musicController.playQueueIndex(index)
    fun removeFromQueue(index: Int) = musicController.removeFromQueue(index)
    fun moveQueueItem(from: Int, to: Int) = musicController.moveQueueItem(from, to)
    fun playPause() = musicController.playPause()
    fun skipToNext() = musicController.skipToNext()
    fun skipToPrevious() = musicController.skipToPrevious()
    fun seekTo(positionMs: Long) = musicController.seekTo(positionMs)
    fun startSleepTimer(minutes: Int) = musicController.startSleepTimer(minutes)
    fun cancelSleepTimer() = musicController.cancelSleepTimer()
    fun toggleShuffle() = musicController.setShuffleEnabled(!musicController.isShuffleOn.value)
    fun cycleRepeatMode() = musicController.cycleRepeatMode()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val isFavorite: StateFlow<Boolean> = combine(currentSong, currentOnlineSong) { local, online ->
        local?.id ?: online?.videoId
    }.flatMapLatest { songId ->
        if (songId != null) {
            musicRepository.isFavorite(songId)
        } else {
            flowOf(false)
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    fun toggleFavorite() {
        val local = currentSong.value
        val online = currentOnlineSong.value
        val playable = local?.let { PlayableSong.Local(it) }
            ?: online?.let { PlayableSong.Online(it.videoId, it.title, it.artist, it.durationMs, it.thumbnailUrl) }
            ?: return
            
        val currentlyFavorite = isFavorite.value
        viewModelScope.launch {
            musicRepository.toggleFavorite(playable, currentlyFavorite)
        }
    }

    // ── Downloads ───────────────────────────────────────────────────────────
    val downloadedIds: StateFlow<Set<String>> = downloadRepository.getAllDownloads()
        .map { downloads -> downloads.map { it.id }.toSet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    // videoIds currently being resolved/queued for download (stores both raw/Spotify & resolved YouTube IDs)
    private val _resolvingDownloadIds = MutableStateFlow<Set<String>>(emptySet())

    private val _downloadError = MutableStateFlow<String?>(null)
    val downloadError: StateFlow<String?> = _downloadError.asStateFlow()
    fun clearDownloadError() { _downloadError.value = null }

    /**
     * Resolves the downloadable metadata for the currently playing track regardless
     * of whether it was initiated as a direct OnlineSong or mapped as a SongEntity.
     */
    fun getDownloadableTrack(
        online: OnlineSong?,
        local: SongEntity?,
        downloadedSet: Set<String>
    ): OnlineSong? {
        if (online != null && online.videoId.isNotBlank()) {
            return online
        }
        if (local != null) {
            val videoId = local.videoId?.takeIf { it.isNotBlank() }
                ?: if (local.path.startsWith("online://")) {
                    local.path.removePrefix("online://").takeIf { it.isNotBlank() }
                } else null
                ?: if (downloadedSet.contains(local.id)) {
                    local.id
                } else null
                ?: if (local.id.matches(Regex("^[a-zA-Z0-9_-]{11}$"))) {
                    local.id
                } else null

            if (videoId != null) {
                val streamUrl = if (local.path.startsWith("http://") || local.path.startsWith("https://")) {
                    local.path
                } else null
                return OnlineSong(
                    videoId = videoId,
                    title = local.title,
                    artist = local.artist,
                    thumbnailUrl = local.albumArt ?: "",
                    durationMs = local.duration,
                    streamUrl = streamUrl
                )
            }
        }
        return null
    }

    /** True if any song is currently loaded (canDownload flag for UI). */
    val isCurrentSongOnline: StateFlow<Boolean> = combine(currentOnlineSong, currentSong, downloadedIds) { online, local, _ ->
        online != null || local != null
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /** True if the currently playing online song is already downloaded. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val isCurrentSongDownloaded: StateFlow<Boolean> =
        combine(currentOnlineSong, currentSong, downloadedIds) { online, local, ids ->
            val track = getDownloadableTrack(online, local, ids)
            track != null && ids.contains(track.videoId)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /** True while the current online song's download is being resolved or is in progress. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val isCurrentSongDownloading: StateFlow<Boolean> =
        combine(
            currentOnlineSong,
            currentSong,
            downloadedIds,
            downloadRepository.downloadProgress,
            _resolvingDownloadIds
        ) { online, local, dlIds, progress, resolvingSet ->
            val track = getDownloadableTrack(online, local, dlIds)
            val id = track?.videoId.orEmpty()
            val cleanId = id.removePrefix("online://").removePrefix("spotify:").trim()
            if (id.isEmpty() || dlIds.contains(id) || (cleanId.isNotEmpty() && dlIds.contains(cleanId))) {
                false
            } else {
                resolvingSet.contains(id) ||
                    (cleanId.isNotEmpty() && resolvingSet.contains(cleanId)) ||
                    progress.containsKey(id) ||
                    (cleanId.isNotEmpty() && progress.containsKey(cleanId))
            }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /** Determinate download progress (0f..1f) when actively transferring bytes, or null while resolving. */
    val currentSongDownloadProgress: StateFlow<Float?> =
        combine(
            currentOnlineSong,
            currentSong,
            downloadedIds,
            downloadRepository.downloadProgress
        ) { online, local, dlIds, progress ->
            val track = getDownloadableTrack(online, local, dlIds)
            val id = track?.videoId.orEmpty()
            val cleanId = id.removePrefix("online://").removePrefix("spotify:").trim()
            val pct = progress[id] ?: if (cleanId.isNotEmpty()) progress[cleanId] else null
            pct?.let { (it / 100f).coerceIn(0f, 1f) }
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)

    private val youtubeIdRegex = Regex("^[a-zA-Z0-9_-]{11}$")

    /**
     * Resolves the stream URL for the currently playing online song and queues a download.
     * Supports both direct 11-char YouTube IDs and 22-char Spotify IDs (resolving via search & caching).
     */
    fun downloadCurrentSong() {
        val currentLocal = currentSong.value
        val currentOnline = currentOnlineSong.value
        val song = getDownloadableTrack(currentOnline, currentLocal, downloadedIds.value)

        if (song == null) {
            // Track is a pure local file already stored on device storage
            if (currentLocal != null) {
                Log.i("MainViewModel", "[DOWNLOAD] Song '${currentLocal.title}' is pure local storage file")
                _downloadError.value = "This song is already available on your device storage"
            } else {
                Log.w("MainViewModel", "[DOWNLOAD] No downloadable track in Now Playing")
            }
            return
        }

        val rawId = song.videoId
            .removePrefix("online://")
            .removePrefix("spotify:")
            .trim()
        if (rawId.isBlank()) return

        Log.i("MainViewModel", "[DOWNLOAD] Click received for '${song.title}' ($rawId)")

        // Case 3 — Already downloaded
        if (downloadedIds.value.contains(rawId)) {
            Log.i("MainViewModel", "[DOWNLOAD] Song '$rawId' already downloaded, skipping")
            _downloadError.value = "Already downloaded and available offline"
            return
        }

        // Case 2 — Already downloading (prevent duplicate jobs)
        if (_resolvingDownloadIds.value.contains(song.videoId) ||
            _resolvingDownloadIds.value.contains(rawId) ||
            downloadRepository.isDownloading(rawId)
        ) {
            Log.i("MainViewModel", "[DOWNLOAD] Song '$rawId' is already downloading, skipping duplicate")
            return
        }

        if (!musicController.isNetworkAvailable()) {
            _downloadError.value = "No internet connection"
            return
        }

        _downloadError.value = null
        val trackedKeys = mutableSetOf(song.videoId, rawId)
        _resolvingDownloadIds.update { it + trackedKeys }

        viewModelScope.launch {
            try {
                // Step 1: Check if rawId is already an 11-char YouTube videoId.
                // If it's a 22-char Spotify ID, resolve it to an 11-char YouTube videoId first!
                val realYtId = if (youtubeIdRegex.matches(rawId)) {
                    rawId
                } else {
                    val query = "${song.title} ${song.artist}".trim()
                    val matchedYtId = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        runCatching {
                            innertubeApi.search(query, filtered = true).songs.firstOrNull()?.videoId
                                ?: innertubeApi.search(query, filtered = false).songs.firstOrNull()?.videoId
                        }.getOrNull()
                    }
                    if (!matchedYtId.isNullOrBlank()) {
                        musicRepository.cacheResolvedYoutubeId(
                            originalId = song.videoId,
                            rawSpotifyId = rawId,
                            youtubeVideoId = matchedYtId
                        )
                    }
                    matchedYtId
                }

                if (realYtId.isNullOrBlank()) {
                    val msg = if (!musicController.isNetworkAvailable()) {
                        "No internet connection"
                    } else {
                        "Download failed: could not match song on YouTube"
                    }
                    Log.e("MainViewModel", "[DOWNLOAD] $msg for '${song.title}' ($rawId)")
                    _downloadError.value = msg
                    return@launch
                }

                trackedKeys.add(realYtId)
                _resolvingDownloadIds.update { it + realYtId }

                if (downloadedIds.value.contains(realYtId) || downloadRepository.isDownloaded(realYtId)) {
                    _downloadError.value = "Already downloaded and available offline"
                    return@launch
                }

                // Step 2: Grab stream URL from memory cache (0ms if song is already playing!) or fetch it
                var streamUrl = song.streamUrl?.takeIf { it.startsWith("http") }
                if (streamUrl.isNullOrBlank()) {
                    streamUrl = innertubeApi.getCachedStreamUrl(realYtId)
                }
                if (streamUrl.isNullOrBlank()) {
                    Log.i("MainViewModel", "[DOWNLOAD] Resolving stream URL via InnertubeApi for: $realYtId")
                    streamUrl = innertubeApi.getStreamUrl(realYtId)
                }

                if (streamUrl.isNullOrBlank()) {
                    val msg = if (!musicController.isNetworkAvailable()) {
                        "No internet connection"
                    } else {
                        "Download failed: no valid media URL"
                    }
                    Log.e("MainViewModel", "[DOWNLOAD] $msg for '${song.title}' ($realYtId)")
                    _downloadError.value = msg
                    return@launch
                }

                // Step 3: Start download with the valid 11-char YouTube videoId and streamUrl
                Log.i("MainViewModel", "[DOWNLOAD] Enqueuing download in DownloadRepository for '${song.title}' ($realYtId)")
                val enqueued = downloadRepository.startDownload(
                    song.copy(
                        videoId = realYtId,
                        streamUrl = streamUrl
                    )
                )
                if (!enqueued) {
                    val msg = "Download failed: could not schedule download"
                    Log.e("MainViewModel", "[DOWNLOAD] $msg for '${song.title}' ($realYtId)")
                    _downloadError.value = msg
                }
            } catch (e: com.myplayer.app.data.online.YouTubeStreamBlockedException) {
                val msg = com.myplayer.app.playback.userErrorMessage("This track can't be downloaded right now.", e)
                Log.e("MainViewModel", "[DOWNLOAD] $msg for '${song.title}' ($rawId)", e)
                _downloadError.value = msg
            } catch (e: Exception) {
                val msg = if (!musicController.isNetworkAvailable()) {
                    "No internet connection"
                } else {
                    com.myplayer.app.playback.userErrorMessage("Download failed. Please try again.", e)
                }
                Log.e("MainViewModel", "[DOWNLOAD] $msg for '${song.title}' ($rawId)", e)
                _downloadError.value = msg
            } finally {
                _resolvingDownloadIds.update { it - trackedKeys }
            }
        }
    }

    fun removeCurrentSongDownload() {
        val song = getDownloadableTrack(currentOnlineSong.value, currentSong.value, downloadedIds.value) ?: return
        Log.i("MainViewModel", "[DOWNLOAD] Removing download for '${song.title}' (${song.videoId})")
        viewModelScope.launch {
            downloadRepository.deleteDownloadById(song.videoId)
        }
    }

    /**
     * Downloads and exports the currently playing song as a standalone user-accessible
     * .mp3 or .m4a audio file in the device's Downloads/MyPlayer & Music/MyPlayer folder.
     */
    fun exportCurrentSongAsFile(formatExt: String = "mp3") {
        val currentLocal = currentSong.value
        val currentOnline = currentOnlineSong.value
        val song = getDownloadableTrack(currentOnline, currentLocal, downloadedIds.value)
            ?: currentLocal?.let {
                OnlineSong(
                    videoId = it.videoId ?: it.id,
                    title = it.title,
                    artist = it.artist,
                    thumbnailUrl = it.albumArt ?: "",
                    durationMs = it.duration,
                    streamUrl = it.path
                )
            }
            ?: return

        val extLabel = formatExt.uppercase()
        _downloadError.value = "Saving '${song.title}' as .$extLabel to device storage..."

        viewModelScope.launch {
            try {
                val rawId = song.videoId.removePrefix("online://").removePrefix("spotify:").trim()
                var streamOrLocalPath = song.streamUrl
                var realYtId = rawId

                val alreadyLocal = !streamOrLocalPath.isNullOrBlank() &&
                    (streamOrLocalPath.startsWith("/") || streamOrLocalPath.startsWith("content://") || streamOrLocalPath.startsWith("file://"))

                if (!alreadyLocal && !downloadRepository.isDownloaded(rawId)) {
                    if (!youtubeIdRegex.matches(rawId)) {
                        val query = "${song.title} ${song.artist}".trim()
                        val matchedYtId = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching {
                                innertubeApi.search(query, filtered = true).songs.firstOrNull()?.videoId
                                    ?: innertubeApi.search(query, filtered = false).songs.firstOrNull()?.videoId
                            }.getOrNull()
                        }
                        if (!matchedYtId.isNullOrBlank()) {
                            realYtId = matchedYtId
                        }
                    }
                    if (streamOrLocalPath.isNullOrBlank() || !streamOrLocalPath.startsWith("http")) {
                        streamOrLocalPath = innertubeApi.getCachedStreamUrl(realYtId)
                            ?: innertubeApi.getStreamUrl(realYtId)
                    }
                }

                val res = downloadRepository.exportSongToDeviceStorage(
                    song.copy(videoId = realYtId, streamUrl = streamOrLocalPath),
                    formatExt = formatExt
                )
                res.onSuccess { savedLocation ->
                    _downloadError.value = "Saved $extLabel to: $savedLocation"
                }.onFailure { err ->
                    _downloadError.value = com.myplayer.app.playback.userErrorMessage("Failed to save $extLabel file.", err)
                }
            } catch (e: Exception) {
                _downloadError.value = com.myplayer.app.playback.userErrorMessage("Failed to save $extLabel file.", e)
            }
        }
    }
}


