package com.myplayer.app.ui.screens.search

import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.myplayer.app.data.local.dao.DownloadedSongDao
import com.myplayer.app.data.local.dao.PlayedSongHistoryDao
import com.myplayer.app.data.local.entity.PlayedSongHistoryEntity
import com.myplayer.app.data.online.InnertubeApi
import com.myplayer.app.data.online.model.OnlineSong
import com.myplayer.app.data.repository.DownloadRepository
import com.myplayer.app.data.repository.MusicRepository
import com.myplayer.app.data.repository.OnlineSearchRepository
import com.myplayer.app.data.repository.PlayableSong
import com.myplayer.app.playback.MusicController
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class OnlineSearchViewModel @Inject constructor(
    private val searchRepository: OnlineSearchRepository,
    private val downloadRepository: DownloadRepository,
    val innertubeApi: InnertubeApi,
    val musicController: MusicController,
    private val musicRepository: MusicRepository,
    private val playedSongHistoryDao: PlayedSongHistoryDao,
    private val downloadedSongDao: DownloadedSongDao
) : ViewModel() {

    private val _query = MutableStateFlow("")
    val query: StateFlow<String> = _query.asStateFlow()

    private val fifteenDaysCutoff = System.currentTimeMillis() - 15L * 24 * 60 * 60 * 1000L

    val playedHistory: StateFlow<List<PlayedSongHistoryEntity>> = playedSongHistoryDao
        .getPlayedHistory(fifteenDaysCutoff)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _isLoadingStream = MutableStateFlow<String?>(null) // videoId currently loading
    val isLoadingStream: StateFlow<String?> = _isLoadingStream.asStateFlow()

    private val _errorMessage = MutableStateFlow<String?>(null)
    val errorMessage: StateFlow<String?> = _errorMessage.asStateFlow()

    private val _downloadedIds = MutableStateFlow<Set<String>>(emptySet())
    val downloadedIds: StateFlow<Set<String>> = _downloadedIds.asStateFlow()
 
    val downloadProgress: StateFlow<Map<String, Int>> = downloadRepository.downloadProgress

    val playlists = musicRepository.getAllPlaylists()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun addSongToPlaylist(playlistId: Long, song: OnlineSong) {
        viewModelScope.launch {
            val playable = PlayableSong.Online(
                id = song.videoId,
                title = song.title,
                artist = song.artist,
                durationMs = song.durationMs,
                thumbnailUrl = song.thumbnailUrl
            )
            musicRepository.addSongToPlaylist(playlistId, playable, 0)
        }
    }

    fun addSongsToPlaylist(playlistId: Long, songs: List<OnlineSong>) {
        viewModelScope.launch {
            songs.forEachIndexed { index, song ->
                val playable = PlayableSong.Online(
                    id = song.videoId,
                    title = song.title,
                    artist = song.artist,
                    durationMs = song.durationMs,
                    thumbnailUrl = song.thumbnailUrl
                )
                musicRepository.addSongToPlaylist(playlistId, playable, index)
            }
        }
    }

    private val _searchSongs = MutableStateFlow<List<OnlineSong>>(emptyList())
    val searchSongs: StateFlow<List<OnlineSong>> = _searchSongs.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    private val _isLoadingMore = MutableStateFlow(false)
    val isLoadingMore: StateFlow<Boolean> = _isLoadingMore.asStateFlow()

    private val _searchError = MutableStateFlow<String?>(null)
    val searchError: StateFlow<String?> = _searchError.asStateFlow()

    private val _hasMoreResults = MutableStateFlow(false)
    val hasMoreResults: StateFlow<Boolean> = _hasMoreResults.asStateFlow()

    private var activeContinuationToken: String? = null
    private var activeSearchIsBroad: Boolean = false
    private var activeSearchQuery: String = ""
    private val _searchTrigger = MutableStateFlow(0)

    @OptIn(ExperimentalCoroutinesApi::class, FlowPreview::class)
    val searchResults: Flow<PagingData<OnlineSong>> = _query
        .debounce(500)
        .filter { it.length >= 2 }
        .flatMapLatest { q -> searchRepository.search(q) }
        .cachedIn(viewModelScope)

    val recentSearches = searchRepository.getRecentSearches()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    init {
        // Track which songs are already downloaded
        viewModelScope.launch {
            downloadRepository.getAllDownloads().collect { downloads ->
                _downloadedIds.value = downloads.map { it.id }.toSet()
            }
        }

        // Smooth live-typing search: keeps previous results visible while fetching next word,
        // cancels stale requests automatically, and never gets stuck on infinite loading.
        @OptIn(FlowPreview::class)
        viewModelScope.launch {
            combine(
                _query.map { it.trim() }.distinctUntilChanged().debounce(260L),
                _searchTrigger
            ) { q, _ -> q }
                .collectLatest { trimmed ->
                    if (trimmed.isEmpty()) {
                        activeSearchQuery = ""
                        activeContinuationToken = null
                        _searchSongs.value = emptyList()
                        _isSearching.value = false
                        _isLoadingMore.value = false
                        _searchError.value = null
                        _hasMoreResults.value = false
                        return@collectLatest
                    }

                    if (!musicController.isNetworkAvailable()) {
                        _isSearching.value = false
                        _isLoadingMore.value = false
                        _hasMoreResults.value = false
                        _searchError.value = "No internet connection"
                        return@collectLatest
                    }

                    activeSearchQuery = trimmed
                    activeContinuationToken = null
                    activeSearchIsBroad = false
                    _isSearching.value = true
                    _searchError.value = null

                    try {
                        val (songs, nextToken, isBroad) = withContext(Dispatchers.IO) {
                            executeLiveSearch(trimmed)
                        }
                        if (activeSearchQuery == trimmed) {
                            _searchSongs.value = songs
                            activeContinuationToken = nextToken
                            activeSearchIsBroad = isBroad
                            _hasMoreResults.value = !nextToken.isNullOrBlank()
                            _searchError.value = null
                        }
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e("OnlineSearchViewModel", "Live search failed for '$trimmed'", e)
                        if (activeSearchQuery == trimmed) {
                            _searchError.value = if (!musicController.isNetworkAvailable()) {
                                "No internet connection"
                            } else {
                                "Couldn't load results. Tap Retry to try again."
                            }
                        }
                    } finally {
                        if (activeSearchQuery == trimmed) {
                            _isSearching.value = false
                        }
                    }
                }
        }

        viewModelScope.launch(Dispatchers.IO) {
            try {
                playedSongHistoryDao.pruneOldHistory(fifteenDaysCutoff)
                val downloads = downloadedSongDao.getAllDownloadsSync()
                downloads.filter { it.downloadedAt >= fifteenDaysCutoff }.forEach { dl ->
                    playedSongHistoryDao.insertOrUpdate(
                        PlayedSongHistoryEntity(
                            id = dl.id,
                            title = dl.title,
                            artist = dl.artist,
                            thumbnailUrl = dl.thumbnailUrl,
                            durationMs = dl.durationMs,
                            isOnline = false,
                            playedAt = dl.downloadedAt
                        )
                    )
                }
            } catch (e: Exception) {
                Log.e("OnlineSearchViewModel", "Failed to sync initial played history", e)
            }
        }
    }

    private suspend fun executeLiveSearch(query: String): Triple<List<OnlineSong>, String?, Boolean> {
        val ytVideoId = innertubeApi.extractYouTubeVideoId(query)
        if (ytVideoId != null) {
            val page = innertubeApi.searchByVideoId(ytVideoId)
            return Triple(page.songs.distinctBy { it.videoId }, null, false)
        }

        val filteredPage = innertubeApi.search(query, continuationToken = null, filtered = true)
        val filteredSongs = filteredPage.songs.distinctBy { it.videoId }
        if (filteredSongs.size >= 8) {
            return Triple(filteredSongs, filteredPage.continuationToken, false)
        }

        // Broaden fallback if curated songs shelf returned fewer than 8 items
        val broadPage = innertubeApi.search(query, continuationToken = null, filtered = false)
        val seen = filteredSongs.map { it.videoId }.toHashSet()
        val merged = filteredSongs + broadPage.songs.filter { seen.add(it.videoId) }
        val nextToken = broadPage.continuationToken ?: filteredPage.continuationToken
        val isBroad = broadPage.continuationToken != null
        return Triple(merged, nextToken, isBroad)
    }

    fun retrySearch() {
        _searchTrigger.value = _searchTrigger.value + 1
    }

    fun loadMoreResults() {
        val token = activeContinuationToken ?: return
        val q = activeSearchQuery
        if (q.isBlank() || _isLoadingMore.value || _isSearching.value) return
        if (!musicController.isNetworkAvailable()) return

        _isLoadingMore.value = true
        viewModelScope.launch {
            try {
                val page = withContext(Dispatchers.IO) {
                    innertubeApi.search(q, continuationToken = token, filtered = !activeSearchIsBroad)
                }
                if (activeSearchQuery == q) {
                    val existing = _searchSongs.value
                    val seen = existing.map { it.videoId }.toHashSet()
                    val appended = page.songs.filter { seen.add(it.videoId) }
                    _searchSongs.value = existing + appended
                    activeContinuationToken = page.continuationToken
                    _hasMoreResults.value = !page.continuationToken.isNullOrBlank() && appended.isNotEmpty()
                }
            } catch (e: Exception) {
                Log.w("OnlineSearchViewModel", "Load more failed for '$q'", e)
                _hasMoreResults.value = false
            } finally {
                _isLoadingMore.value = false
            }
        }
    }

    fun onQueryChange(q: String) {
        _query.value = q
        if (q.trim().isEmpty()) {
            activeSearchQuery = ""
            activeContinuationToken = null
            _searchSongs.value = emptyList()
            _isSearching.value = false
            _isLoadingMore.value = false
            _searchError.value = null
            _hasMoreResults.value = false
        }
    }

    fun onSearch(q: String) {
        if (q.isBlank()) return
        _query.value = q
        _searchTrigger.value = _searchTrigger.value + 1
        viewModelScope.launch {
            searchRepository.saveSearch(q)
        }
    }

    fun deleteRecentSearch(query: String) {
        viewModelScope.launch {
            searchRepository.deleteSearch(query)
        }
    }

    fun deletePlayedHistoryItem(id: String) {
        viewModelScope.launch(Dispatchers.IO) {
            playedSongHistoryDao.deleteById(id)
        }
    }

    fun clearPlayedHistory() {
        viewModelScope.launch(Dispatchers.IO) {
            playedSongHistoryDao.clearHistory()
        }
    }

    fun playHistorySong(song: PlayedSongHistoryEntity) {
        viewModelScope.launch {
            val downloaded = withContext(Dispatchers.IO) { downloadedSongDao.getById(song.id) }
            if (downloaded != null && java.io.File(downloaded.localPath).exists()) {
                musicController.playDownloadedSong(downloaded)
                withContext(Dispatchers.IO) {
                    playedSongHistoryDao.insertOrUpdate(
                        song.copy(playedAt = System.currentTimeMillis(), isOnline = false)
                    )
                }
            } else {
                val onlineSong = OnlineSong(
                    videoId = song.id,
                    title = song.title,
                    artist = song.artist,
                    thumbnailUrl = song.thumbnailUrl ?: "https://img.youtube.com/vi/${song.id}/hqdefault.jpg",
                    durationMs = song.durationMs
                )
                playSongFromSearch(onlineSong)
                withContext(Dispatchers.IO) {
                    playedSongHistoryDao.insertOrUpdate(
                        song.copy(playedAt = System.currentTimeMillis(), isOnline = true)
                    )
                }
            }
        }
    }

    /**
     * Resolves the stream URL and plays the song immediately,
     * queueing remaining search results so playback advances continuously.
     */
    fun playSongFromSearch(song: OnlineSong, contextSongs: List<OnlineSong> = emptyList()) {
        viewModelScope.launch {
            val localDl = withContext(Dispatchers.IO) { downloadedSongDao.getById(song.videoId) }
            if (localDl != null && java.io.File(localDl.localPath).exists()) {
                musicController.playDownloadedSong(localDl)
                return@launch
            }
            if (!musicController.isNetworkAvailable()) {
                _errorMessage.value = "No internet connection"
                musicController.setCustomError("No internet connection")
                return@launch
            }
            _isLoadingStream.value = song.videoId
            try {
                // Record in played history
                withContext(Dispatchers.IO) {
                    playedSongHistoryDao.insertOrUpdate(
                        PlayedSongHistoryEntity(
                            id = song.videoId,
                            title = song.title,
                            artist = song.artist,
                            thumbnailUrl = song.thumbnailUrl,
                            durationMs = song.durationMs,
                            isOnline = true,
                            playedAt = System.currentTimeMillis()
                        )
                    )
                }

                val url = innertubeApi.getStreamUrl(song.videoId)
                if (url != null) {
                    val playableSong = song.copy(streamUrl = url)
                    if (contextSongs.isNotEmpty()) {
                        // Compose the queue in the selected song's context so next track
                        // continues the vibe, not the next same-title YouTube search result.
                        val (orderedList, index) = SearchQueueComposer.compose(song, contextSongs)
                        val playlist = orderedList.map { s ->
                            if (s.videoId == song.videoId) playableSong else s
                        }
                        musicController.playOnlineSongs(playlist, index)
                        extendQueueWithRadio(song, orderedList.drop(1))
                    } else {
                        musicController.playOnlineSong(playableSong)
                        extendQueueWithRadio(song, emptyList())
                    }
                } else {
                    _errorMessage.value = if (!musicController.isNetworkAvailable()) {
                        "No internet connection"
                    } else {
                        "Could not resolve stream URL for '${song.title}'"
                    }
                }
            } catch (e: com.myplayer.app.data.online.YouTubeStreamBlockedException) {
                _errorMessage.value = com.myplayer.app.playback.userErrorMessage("This track isn't available right now.", e)
            } catch (e: Exception) {
                Log.e("OnlineSearchViewModel", "Stream failed", e)
                _errorMessage.value = if (!musicController.isNetworkAvailable()) {
                    "No internet connection"
                } else {
                    com.myplayer.app.playback.userErrorMessage("Couldn't play this song. Please try again.", e)
                }
            } finally {
                _isLoadingStream.value = null
            }
        }
    }

    /**
     * After playback has started, swap the upcoming part of the queue for YouTube Music's radio of
     * the selected song (vibe-matched by YouTube), vetted by [SearchQueueComposer]. The first song
     * is never delayed by this; on any failure the search-based queue simply stays.
     */
    private fun extendQueueWithRadio(seed: OnlineSong, vettedSearch: List<OnlineSong>) {
        viewModelScope.launch {
            try {
                val radio = withContext(Dispatchers.IO) { innertubeApi.getNextRadioTracks(seed.videoId) }
                if (radio.isEmpty()) return@launch
                val tail = SearchQueueComposer.composeRadioTail(seed, radio, vettedSearch)
                if (tail.isNotEmpty()) musicController.replaceUpcomingOnlineQueue(seed.videoId, tail)
            } catch (e: Exception) {
                Log.w("OnlineSearchViewModel", "Radio queue extension failed", e)
            }
        }
    }

    fun streamSong(song: OnlineSong) {
        playSongFromSearch(song, emptyList())
    }

    /**
     * Resolves the stream URL and then queues a download.
     */
    fun downloadSong(song: OnlineSong) {
        viewModelScope.launch {
            Log.i("DOWNLOAD_DEBUG", "DOWNLOAD BUTTON CLICKED for: ${song.title} (${song.videoId})")
            if (downloadRepository.isDownloaded(song.videoId)) {
                Log.i("DOWNLOAD_DEBUG", "Already downloaded, skipping")
                _errorMessage.value = "Already available offline"
                return@launch
            }
            if (!musicController.isNetworkAvailable()) {
                _errorMessage.value = "No internet connection"
                return@launch
            }

            _isLoadingStream.value = song.videoId + "_dl"
            try {
                Log.i("DOWNLOAD_DEBUG", "Resolving stream URL...")
                val url = innertubeApi.getStreamUrl(song.videoId)
                if (url != null) {
                    Log.i("DOWNLOAD_DEBUG", "STREAM URL RECEIVED: ${url.take(80)}...")
                    val started = downloadRepository.startDownload(song.copy(streamUrl = url))
                    if (started) {
                        Log.i("DOWNLOAD_DEBUG", "Foreground download service started for ${song.title}")
                    } else {
                        Log.e("DOWNLOAD_DEBUG", "Failed to start download service for ${song.title}")
                        _errorMessage.value = "Could not start download for '${song.title}'"
                    }
                } else {
                    Log.e("DOWNLOAD_DEBUG", "Stream URL was NULL")
                    _errorMessage.value = "Could not resolve download URL for '${song.title}'"
                }
            } catch (e: com.myplayer.app.data.online.YouTubeStreamBlockedException) {
                Log.e("DOWNLOAD_DEBUG", "YouTube blocked: ${e.message}")
                _errorMessage.value = com.myplayer.app.playback.userErrorMessage("This track can't be downloaded right now.", e)
            } catch (e: Exception) {
                Log.e("DOWNLOAD_DEBUG", "Download resolution FAILED", e)
                _errorMessage.value = com.myplayer.app.playback.userErrorMessage("Download failed. Please try again.", e)
            } finally {
                _isLoadingStream.value = null
            }
        }
    }

    fun addToQueue(song: OnlineSong) {
        musicController.addToQueue(song)
    }

    fun clearError() { _errorMessage.value = null }

    fun deleteDownload(videoId: String) {
        viewModelScope.launch {
            downloadRepository.deleteDownloadById(videoId)
        }
    }

    fun exportSongAsFile(song: OnlineSong, formatExt: String = "mp3") {
        viewModelScope.launch {
            val extLabel = formatExt.uppercase()
            _errorMessage.value = "Saving '${song.title}' as .$extLabel to device storage..."
            _isLoadingStream.value = song.videoId + "_dl"
            try {
                val url = if (downloadRepository.isDownloaded(song.videoId)) {
                    song.streamUrl
                } else {
                    innertubeApi.getCachedStreamUrl(song.videoId) ?: innertubeApi.getStreamUrl(song.videoId)
                }
                val res = downloadRepository.exportSongToDeviceStorage(
                    song.copy(streamUrl = url),
                    formatExt = formatExt
                )
                res.onSuccess { savedLoc ->
                    _errorMessage.value = "Saved $extLabel to: $savedLoc"
                }.onFailure { err ->
                    _errorMessage.value = com.myplayer.app.playback.userErrorMessage("Failed to save $extLabel file.", err)
                }
            } catch (e: Exception) {
                _errorMessage.value = com.myplayer.app.playback.userErrorMessage("Failed to save $extLabel file.", e)
            } finally {
                _isLoadingStream.value = null
            }
        }
    }
}


