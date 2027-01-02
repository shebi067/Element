package com.myplayer.app.ui.screens.home

import android.content.Context
import android.net.Uri
import android.util.Log
import java.io.File
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.myplayer.app.data.local.datastore.SettingsDataStore
import com.myplayer.app.data.local.entity.SongEntity
import com.myplayer.app.data.online.InnertubeApi
import com.myplayer.app.data.online.model.OnlineSong
import com.myplayer.app.data.recognize.ShazamRecognizer
import com.myplayer.app.data.recommendation.RecommendationCoordinator
import com.myplayer.app.data.recommendation.ai.OnDeviceMusicAiModel
import com.myplayer.app.data.recommendation.model.RecommendationSong
import com.myplayer.app.data.repository.DownloadRepository
import com.myplayer.app.data.repository.MusicRepository
import com.myplayer.app.data.repository.RecentHistoryRepository
import com.myplayer.app.playback.MusicController
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class HomeViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val repository: MusicRepository,
    val musicController: MusicController,
    private val settingsDataStore: SettingsDataStore,
    private val downloadRepository: DownloadRepository,
    private val recommendationCoordinator: RecommendationCoordinator,
    private val recentHistoryRepository: RecentHistoryRepository,
    val innertubeApi: InnertubeApi,
    private val aiModel: OnDeviceMusicAiModel,
    val spotifyManager: com.myplayer.app.data.spotify.SpotifyIntegrationManager,
    val youtubeManager: com.myplayer.app.data.youtube.YouTubeIntegrationManager,
    val shazamRecognizer: ShazamRecognizer
) : ViewModel() {


    val selectedCategory = MutableStateFlow("All")

    val isSpotifyLoggedIn = spotifyManager.isLoggedIn
    val spotifyUsername = spotifyManager.username
    val isSpotifySyncing = spotifyManager.isSyncing

    val isYouTubeLoggedIn = youtubeManager.isLoggedIn
    val youtubeUsername = youtubeManager.username
    val isYouTubeSyncing = youtubeManager.isSyncing

    private var aiTrainingJob: Job? = null

    private val _showTasteOnboarding = MutableStateFlow(!aiModel.hasCompletedTasteOnboarding())
    val showTasteOnboarding: StateFlow<Boolean> = _showTasteOnboarding.asStateFlow()

    private val _selectedLanguages = MutableStateFlow(aiModel.getSelectedLanguages())
    val selectedLanguages: StateFlow<Set<String>> = _selectedLanguages.asStateFlow()

    private val _selectedGenres = MutableStateFlow(aiModel.getSelectedGenres())
    val selectedGenres: StateFlow<Set<String>> = _selectedGenres.asStateFlow()

    private val _selectedArtists = MutableStateFlow(aiModel.getSelectedArtists())
    val selectedArtists: StateFlow<Set<String>> = _selectedArtists.asStateFlow()

    fun openTasteSelector() {
        _selectedLanguages.value = aiModel.getSelectedLanguages()
        _selectedGenres.value = aiModel.getSelectedGenres()
        _selectedArtists.value = aiModel.getSelectedArtists()
        _showTasteOnboarding.value = true
    }

    fun dismissTasteSelector() {
        _showTasteOnboarding.value = false
    }

    fun saveUserTastePreferences(
        languages: Set<String>,
        genres: Set<String>,
        artists: Set<String>
    ) {
        _selectedLanguages.value = languages
        _selectedGenres.value = genres
        _selectedArtists.value = artists
        _showTasteOnboarding.value = false
        viewModelScope.launch(Dispatchers.IO) {
            aiModel.saveUserTasteProfile(languages, genres, artists)
            _categoryRecommendations.value = emptyMap()
            // Refresh BOTH Home feed and World Trending Hotlist according to new taste!
            launch { refreshAiRecommendations() }
            launch { refreshTrendingMusic() }
        }
    }

    private val _categoryRecommendations = MutableStateFlow<Map<String, List<RecommendationSong>>>(emptyMap())

    private val _aiRecommendations = MutableStateFlow<List<RecommendationSong>>(emptyList())

    val recommendations: StateFlow<List<RecommendationSong>> = combine(
        selectedCategory,
        _aiRecommendations,
        _categoryRecommendations,
        recommendationCoordinator.queueState
    ) { category, aiList, catMap, liveQueue ->
        if (category == "All") {
            aiList.ifEmpty { liveQueue }
        } else {
            catMap[category] ?: emptyList()
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _isLoadingRecommendations = MutableStateFlow(true)
    val isLoadingRecommendations: StateFlow<Boolean> = _isLoadingRecommendations.asStateFlow()

    private val _hotlistSongs = MutableStateFlow<List<RecommendationSong>>(emptyList())
    val hotlistSongs: StateFlow<List<RecommendationSong>> = _hotlistSongs.asStateFlow()

    private val _isLoadingHotlist = MutableStateFlow(true)
    val isLoadingHotlist: StateFlow<Boolean> = _isLoadingHotlist.asStateFlow()

    private val _trendingChartsSongs = MutableStateFlow<List<RecommendationSong>>(emptyList())
    val trendingChartsSongs: StateFlow<List<RecommendationSong>> = _trendingChartsSongs.asStateFlow()

    private val _isLoadingTrendingCharts = MutableStateFlow(true)
    val isLoadingTrendingCharts: StateFlow<Boolean> = _isLoadingTrendingCharts.asStateFlow()

    val userName: StateFlow<String> = settingsDataStore.userName
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    val profilePictureUri: StateFlow<String> = settingsDataStore.profilePictureUri
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    val isDarkMode: StateFlow<Boolean> = settingsDataStore.isDarkMode
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    fun toggleDarkMode() {
        viewModelScope.launch {
            settingsDataStore.setDarkMode(!isDarkMode.value)
        }
    }

    private val downloadedEntities: Flow<List<SongEntity>> = downloadRepository.getAllDownloads()
        .map { list ->
            list.map { d ->
                SongEntity(
                    id = d.id,
                    title = d.title,
                    artist = d.artist,
                    album = d.album.ifBlank { "Downloaded" },
                    duration = d.durationMs,
                    path = d.localPath,
                    albumArt = d.thumbnailUrl,
                    dateAdded = d.downloadedAt,
                    videoId = d.id
                )
            }
        }

    private val downloadedIdSet: StateFlow<Set<String>> = downloadRepository.getAllDownloads()
        .map { list -> list.map { it.id }.toSet() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    val downloadedIds: StateFlow<Set<String>> = downloadedIdSet

    val downloadProgress: StateFlow<Map<String, Int>> = downloadRepository.downloadProgress

    val playlists: StateFlow<List<com.myplayer.app.data.local.entity.PlaylistEntity>> =
        repository.getAllPlaylists()
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentSongs: StateFlow<List<SongEntity>> = downloadedEntities
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val recentHistorySongs: StateFlow<List<SongEntity>> = recentHistoryRepository.getRecentHistory()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val mostPlayed: StateFlow<List<SongEntity>> = repository.getMostPlayedSongs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val favoriteSongs: StateFlow<List<SongEntity>> = repository.getFavoriteSongs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val allSongs: StateFlow<List<SongEntity>> = downloadedEntities
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val displayedDownloadedSongs: StateFlow<List<SongEntity>> = combine(
        selectedCategory,
        downloadedEntities
    ) { category, songs ->
        if (category == "All") {
            songs
        } else {
            val keywords = getGenreKeywords(category)
            songs.filter { song ->
                val text = "${song.title} ${song.artist} ${song.album}".lowercase()
                keywords.any { kw -> text.contains(kw) }
            }
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val currentSong = musicController.currentSong
    val isPlaying = musicController.isPlaying

    init {
        viewModelScope.launch(Dispatchers.IO) {
            val current = settingsDataStore.userName.first()
            if (current.isBlank()) {
                val savedName = context.getSharedPreferences("myplayer_ui_prefs", Context.MODE_PRIVATE)
                    .getString("username", "") ?: ""
                if (savedName.isNotBlank()) {
                    settingsDataStore.setUserName(savedName)
                }
            }
        }

        // 1. Load initial Home recommendations & World Trending Hotlist in parallel
        viewModelScope.launch(Dispatchers.IO) {
            launch {
                refreshAiRecommendations()
                val topIds = _aiRecommendations.value.take(2).map { it.videoId }
                if (topIds.isNotEmpty()) {
                    innertubeApi.prefetchVisibleStreams(topIds)
                }
            }
            launch {
                refreshTrendingMusic()
            }
            launch {
                refreshTrendingCharts()
            }
        }

        // 2. Sync recent listening history + most played + favorites + downloads into AI brain
        viewModelScope.launch(Dispatchers.IO) {
            delay(1_200L)
            combine(recentHistorySongs, mostPlayed, favoriteSongs, downloadedEntities) { recent, most, fav, down ->
                val favIds = fav.map { it.id }.toSet()
                // Put recent history & most played first so recency and high-play-count tracks shape Quick Picks
                val allSongsList = (recent + most + fav + down).distinctBy { it.videoId ?: it.id }
                allSongsList to favIds
            }.collect { (localSignals, favIds) ->
                if (localSignals.isNotEmpty()) {
                    aiModel.syncLibrarySignals(localSignals, favIds)
                }
            }
        }

        // 3. Background Spotify & YouTube Music sync (delayed 4s so it NEVER slows down app startup)
        viewModelScope.launch(Dispatchers.IO) {
            delay(4_000L)
            var shouldRefresh = false
            if (spotifyManager.isLoggedIn.value) {
                runCatching { spotifyManager.syncSpotifyTasteIntoAi() }
                shouldRefresh = true
            }
            if (youtubeManager.isLoggedIn.value) {
                runCatching { youtubeManager.syncYouTubeTasteIntoAi() }
                shouldRefresh = true
            }
            if (shouldRefresh) {
                _categoryRecommendations.value = emptyMap()
                refreshAiRecommendations()
            }
        }

        // 4. Observe played song — WAIT 4 SECONDS after click before doing ANY AI, Spotify or YouTube work!
        viewModelScope.launch {
            combine(
                musicController.currentSong,
                musicController.currentOnlineSong
            ) { local, online ->
                when {
                    online != null -> arrayOf(online.videoId, online.title, online.artist, online.durationMs.toString())
                    local != null -> arrayOf(local.videoId ?: local.id, local.title, local.artist, local.duration.toString())
                    else -> null
                }
            }.collect { played ->
                if (played != null && played[0].isNotBlank()) {
                    val playedId = played[0]
                    val playedTitle = played[1]
                    val playedArtist = played[2]
                    val playedDur = played[3].toLongOrNull() ?: 0L

                    aiTrainingJob?.cancel()
                    aiTrainingJob = viewModelScope.launch(Dispatchers.IO) {
                        delay(4_000L)

                        aiModel.onSongTransition(
                            videoId = playedId,
                            title = playedTitle,
                            artist = playedArtist,
                            durationMs = playedDur
                        )

                        if (spotifyManager.isLoggedIn.value || youtubeManager.isLoggedIn.value) {
                            delay(8_000L)
                            val stillPlayingSame =
                                (musicController.currentOnlineSong.value?.title == playedTitle) ||
                                (musicController.currentSong.value?.title == playedTitle)

                            if (stillPlayingSame) {
                                var updatedRecos = false
                                if (spotifyManager.isLoggedIn.value) {
                                    val newSpotifyRecos = spotifyManager.reportPlayedSongAndFetchSpotifyRecommendations(
                                        title = playedTitle,
                                        artist = playedArtist,
                                        syncToSpotifyLibrary = true
                                    )
                                    if (newSpotifyRecos.isNotEmpty()) updatedRecos = true
                                }
                                if (youtubeManager.isLoggedIn.value) {
                                    val newYtRecos = youtubeManager.reportPlayedSongAndFetchYouTubeRecommendations(
                                        videoId = playedId,
                                        title = playedTitle,
                                        artist = playedArtist
                                    )
                                    if (newYtRecos.isNotEmpty()) updatedRecos = true
                                }
                                if (updatedRecos) {
                                    _categoryRecommendations.value = emptyMap()
                                    refreshAiRecommendations()
                                }
                            }
                        }
                    }
                }
            }
        }

        // 5. Periodic auto-refresh every 15 minutes (Quick Picks + Trending Now charts)
        viewModelScope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(15 * 60 * 1000L)
                runCatching { refreshAiRecommendations() }
                runCatching { refreshTrendingCharts() }
            }
        }
    }

    fun syncSpotifyTasteAndRefresh() {
        viewModelScope.launch {
            spotifyManager.syncSpotifyTasteIntoAi()
            refreshAiRecommendations()
        }
    }

    fun syncYouTubeTasteAndRefresh() {
        viewModelScope.launch {
            youtubeManager.syncYouTubeTasteIntoAi()
            refreshAiRecommendations()
        }
    }

    fun refreshTrendingCharts() {
        viewModelScope.launch(Dispatchers.IO) {
            _isLoadingTrendingCharts.value = true
            try {
                val rawTrending = innertubeApi.fetchTrendingCharts(limit = 24)
                if (rawTrending.isNotEmpty()) {
                    val mapped = rawTrending.map { s ->
                        RecommendationSong(
                            videoId = s.videoId,
                            title = s.title,
                            artist = s.artist,
                            thumbnailUrl = s.thumbnailUrl,
                            durationMs = s.durationMs
                        )
                    }
                    _trendingChartsSongs.value = mapped
                    innertubeApi.prefetchVisibleStreams(mapped.take(2).map { it.videoId })
                }
            } catch (e: Exception) {
                Log.w("HomeViewModel", "Failed to fetch live trending charts", e)
            } finally {
                _isLoadingTrendingCharts.value = false
            }
        }
    }

    fun refreshTrendingMusic() {
        viewModelScope.launch(Dispatchers.IO) {
            _isLoadingHotlist.value = true
            try {
                val worldTrending = aiModel.generateWorldTrendingHotlist(limit = 50)
                if (worldTrending.isNotEmpty()) {
                    _hotlistSongs.value = worldTrending
                    innertubeApi.prefetchVisibleStreams(worldTrending.take(2).map { it.videoId })
                }
            } catch (e: Exception) {
                Log.e("HomeViewModel", "Error in HomeViewModel", e)
            } finally {
                _isLoadingHotlist.value = false
            }
        }
    }

    fun refreshHomeFeed() {
        viewModelScope.launch(Dispatchers.IO) {
            refreshAiRecommendations(forceRefresh = true)
        }
    }

    private suspend fun refreshAiRecommendations(forceRefresh: Boolean = false) {
        _isLoadingRecommendations.value = true
        try {
            // Ensure latest recent history & most played tracks are synced before ranking Quick Picks
            val recentSnap = runCatching { recentHistoryRepository.getRecentHistory().first() }.getOrDefault(emptyList())
            val mostSnap = runCatching { repository.getMostPlayedSongs().first() }.getOrDefault(emptyList())
            val favSnap = runCatching { repository.getFavoriteSongs().first() }.getOrDefault(emptyList())
            val mergedSignals = (recentSnap + mostSnap + favSnap).distinctBy { it.videoId ?: it.id }
            if (mergedSignals.isNotEmpty()) {
                aiModel.syncLibrarySignals(mergedSignals, favSnap.map { it.id }.toSet())
            }

            val list = aiModel.generateRecommendations(limit = 45, forceRefresh = forceRefresh)
            if (list.isNotEmpty()) {
                _aiRecommendations.value = list
            }
        } catch (e: Exception) {
            Log.e("HomeViewModel", "Error in HomeViewModel", e)
        } finally {
            _isLoadingRecommendations.value = false
        }
    }

    fun selectCategory(category: String) {
        selectedCategory.value = category
        if (category == "All") return
        if (_categoryRecommendations.value.containsKey(category)) return

        viewModelScope.launch {
            _isLoadingRecommendations.value = true
            try {
                val results = aiModel.generateCategoryRecommendations(category, limit = 35)
                _categoryRecommendations.value = _categoryRecommendations.value + (category to results)
            } catch (e: Exception) {
                Log.e("HomeViewModel", "Error in HomeViewModel", e)
            } finally {
                _isLoadingRecommendations.value = false
            }
        }
    }

    private fun getGenreKeywords(category: String): List<String> = when (category.lowercase()) {
        "deep focus", "focus" -> listOf("focus", "ambient", "drone", "study", "lofi", "lo-fi", "instrumental", "calm", "binaural", "relax")
        "acoustic chill", "relax" -> listOf("acoustic", "guitar", "unplugged", "folk", "indie", "warm", "strings", "chill", "vocal")
        "late night", "sleep" -> listOf("night", "synthwave", "electro", "retro", "midnight", "drive", "dark", "neon", "after hours", "sleep")
        "discoveries", "energize" -> listOf("discover", "indie", "new", "fresh", "rising", "alt", "underground", "gems", "energy")
        "party" -> listOf("party", "dance", "club", "dj", "remix", "edm", "disco", "celebration", "fest", "bass", "electro", "house", "groove", "rave")
        "blues", "romance" -> listOf("blues", "soul", "jazz", "r&b", "rhythm", "acoustic", "guitar", "swing", "love", "romance")
        "sad" -> listOf("sad", "slow", "cry", "broken", "heartbreak", "tear", "alone", "lonely", "dark", "pain", "melancholy", "grief")
        "hip hop" -> listOf("hip hop", "hiphop", "rap", "trap", "flow", "rhyme", "drank", "drill", "freestyle", "cypher", "mc")
        "chill" -> listOf("chill", "lofi", "lo-fi", "relax", "calm", "peace", "ambient", "meditation", "sleep", "soft", "breeze", "easy")
        "workout" -> listOf("workout", "gym", "fitness", "run", "running", "energy", "power", "motivation", "hard", "pump", "training", "beast")
        "pop" -> listOf("pop", "hit", "summer", "dance", "upbeat", "mainstream", "billboard", "chart", "star")
        else -> listOf(category.lowercase())
    }

    fun playCategory(category: String, onStartPlaying: () -> Unit = {}) {
        selectCategory(category)
        viewModelScope.launch {
            val cached = _categoryRecommendations.value[category]
            val songsToPlay = if (!cached.isNullOrEmpty()) {
                cached
            } else {
                try {
                    aiModel.generateCategoryRecommendations(category, limit = 35).also { fetched ->
                        if (fetched.isNotEmpty()) {
                            _categoryRecommendations.update { it + (category to fetched) }
                        }
                    }
                } catch (e: Exception) {
                    emptyList()
                }
            }
            if (songsToPlay.isNotEmpty()) {
                playRecommendedSongs(songsToPlay, 0)
                withContext(Dispatchers.Main) {
                    onStartPlaying()
                }
            }
        }
    }

    fun setUserName(name: String) {
        viewModelScope.launch {
            settingsDataStore.setUserName(name)
        }
    }

    fun saveProfilePicture(uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                context.filesDir.listFiles { _, name ->
                    name.startsWith("user_profile_pic") && name.endsWith(".jpg")
                }?.forEach { it.delete() }

                val file = File(context.filesDir, "user_profile_pic_${System.currentTimeMillis()}.jpg")
                context.contentResolver.openInputStream(uri)?.use { input ->
                    file.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                settingsDataStore.setProfilePictureUri(file.absolutePath)
            } catch (e: Exception) {
                Log.e("HomeViewModel", "Failed to save profile picture", e)
            }
        }
    }

    fun removeProfilePicture() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                context.filesDir.listFiles { _, name ->
                    name.startsWith("user_profile_pic") && name.endsWith(".jpg")
                }?.forEach { it.delete() }
            } catch (e: Exception) {
                Log.e("HomeViewModel", "Failed to delete profile picture", e)
            }
            settingsDataStore.setProfilePictureUri("")
        }
    }

    private fun isSongAvailableOffline(song: SongEntity): Boolean {
        val p = song.path
        if (p.startsWith("/") || p.startsWith("content://") || p.startsWith("file://")) {
            return true
        }
        val dlSet = downloadedIdSet.value
        val cleanId = (song.videoId ?: song.id).removePrefix("online://").removePrefix("spotify:").trim()
        return dlSet.contains(song.id) || (cleanId.isNotBlank() && dlSet.contains(cleanId))
    }

    fun playSong(songs: List<SongEntity>, startIndex: Int): Boolean {
        if (songs.isEmpty()) return false
        val clamped = startIndex.coerceIn(0, songs.lastIndex)
        val song = songs[clamped]
        if (!musicController.isNetworkAvailable() && !isSongAvailableOffline(song)) {
            musicController.setCustomError("No internet connection")
            return false
        }
        musicController.playSongs(songs, clamped)
        viewModelScope.launch(Dispatchers.IO) {
            repository.recordPlayedSong(song)
        }
        return true
    }

    fun toggleFavorite(song: SongEntity, isCurrentlyFavorite: Boolean) {
        if (!isCurrentlyFavorite) {
            aiModel.onPositiveFeedback(song.videoId ?: song.id, song.title, song.artist, song.duration)
        }
        viewModelScope.launch { repository.toggleFavorite(com.myplayer.app.data.repository.PlayableSong.Local(song), isCurrentlyFavorite) }
    }

    fun playRecommendedSongs(songs: List<RecommendationSong>, startIndex: Int = 0): Boolean {
        if (songs.isEmpty()) return false
        val clampedIndex = startIndex.coerceIn(0, songs.size - 1)
        val targetReco = songs[clampedIndex]
        val dlSet = downloadedIdSet.value
        val cleanTargetId = targetReco.videoId.removePrefix("online://").removePrefix("spotify:").trim()
        if (!musicController.isNetworkAvailable() && !dlSet.contains(targetReco.videoId) && !dlSet.contains(cleanTargetId)) {
            musicController.setCustomError("No internet connection")
            return false
        }
        val onlineSongs = songs.map { song ->
            OnlineSong(
                videoId = song.videoId,
                title = song.title,
                artist = song.artist,
                thumbnailUrl = song.thumbnailUrl,
                durationMs = song.durationMs,
                durationText = "${song.durationMs / 60000}:${"%02d".format((song.durationMs % 60000) / 1000)}",
                streamUrl = "online://${song.videoId}"
            )
        }
        musicController.playOnlineSongs(onlineSongs, clampedIndex)
        val selected = onlineSongs.getOrNull(clampedIndex)
        if (selected != null) {
            viewModelScope.launch(Dispatchers.IO) {
                repository.recordPlayedSong(selected.toSongEntity())
            }
        }
        return true
    }

    fun playOnlineSongs(songs: List<OnlineSong>, startIndex: Int = 0): Boolean {
        if (songs.isEmpty()) return false
        val clampedIndex = startIndex.coerceIn(0, songs.size - 1)
        val targetOnline = songs[clampedIndex]
        val dlSet = downloadedIdSet.value
        val cleanTargetId = targetOnline.videoId.removePrefix("online://").removePrefix("spotify:").trim()
        if (!musicController.isNetworkAvailable() && !dlSet.contains(targetOnline.videoId) && !dlSet.contains(cleanTargetId)) {
            musicController.setCustomError("No internet connection")
            return false
        }
        val mapped = songs.map { song ->
            if (song.streamUrl.isNullOrBlank()) {
                song.copy(streamUrl = "online://${song.videoId}")
            } else {
                song
            }
        }
        musicController.playOnlineSongs(mapped, clampedIndex)
        val selected = mapped.getOrNull(clampedIndex)
        if (selected != null) {
            viewModelScope.launch(Dispatchers.IO) {
                repository.recordPlayedSong(selected.toSongEntity())
            }
        }
        return true
    }

    fun addToQueue(song: SongEntity) {
        musicController.addToQueue(song)
    }

    fun addToQueue(song: RecommendationSong) {
        musicController.addToQueue(
            OnlineSong(
                videoId = song.videoId,
                title = song.title,
                artist = song.artist,
                thumbnailUrl = song.thumbnailUrl,
                durationMs = song.durationMs,
                durationText = "${song.durationMs / 60000}:${"%02d".format((song.durationMs % 60000) / 1000)}",
                streamUrl = "online://${song.videoId}"
            )
        )
    }

    fun addToQueue(song: OnlineSong) {
        musicController.addToQueue(song)
    }

    fun addSongToPlaylist(playlistId: Long, song: OnlineSong) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val playable = com.myplayer.app.data.repository.PlayableSong.Online(
                    id = song.videoId,
                    title = song.title,
                    artist = song.artist,
                    thumbnailUrl = song.thumbnailUrl,
                    durationMs = song.durationMs
                )
                repository.addSongToPlaylist(playlistId, playable, 0)
            } catch (e: Exception) {
                Log.e("HomeViewModel", "Failed to add song to playlist $playlistId", e)
            }
        }
    }

    fun downloadSongOffline(song: OnlineSong) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val vid = song.videoId.removePrefix("online://").removePrefix("spotify:").trim()
                if (vid.isBlank()) return@launch
                val streamUrl = innertubeApi.getStreamUrl(vid) ?: return@launch
                downloadRepository.startDownload(song.copy(videoId = vid, streamUrl = streamUrl))
            } catch (e: Exception) {
                Log.e("HomeViewModel", "Failed to download song ${song.title}", e)
            }
        }
    }

    fun exportSongAsFile(song: OnlineSong, format: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val vid = song.videoId.removePrefix("online://").removePrefix("spotify:").trim()
                if (vid.isBlank()) return@launch
                val streamUrl = innertubeApi.getStreamUrl(vid) ?: return@launch
                downloadRepository.exportSongToDeviceStorage(
                    song = song.copy(videoId = vid, streamUrl = streamUrl),
                    formatExt = format
                )
            } catch (e: Exception) {
                Log.e("HomeViewModel", "Failed to export song ${song.title} as $format", e)
            }
        }
    }

    fun removeDownload(videoId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val cleanId = videoId.removePrefix("online://").removePrefix("spotify:").trim()
                downloadRepository.deleteDownloadById(cleanId)
            } catch (e: Exception) {
                Log.e("HomeViewModel", "Failed to remove download $videoId", e)
            }
        }
    }

    private fun OnlineSong.toSongEntity(): SongEntity {
        val artUrl = thumbnailUrl.ifBlank { "https://img.youtube.com/vi/$videoId/hqdefault.jpg" }
        return SongEntity(
            id = videoId,
            title = title,
            artist = artist,
            album = "Online",
            duration = durationMs,
            path = streamUrl ?: "online://$videoId",
            albumArt = artUrl,
            dateAdded = System.currentTimeMillis(),
            videoId = videoId
        )
    }

    fun playRecommendedSong(song: RecommendationSong) {
        playRecommendedSongs(listOf(song), 0)
    }

    /** Searches YouTube Music for a Shazam-recognized track and starts playback immediately. */
    fun playRecognizedSong(title: String, artist: String, coverUrl: String?, onStarted: () -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            val found = runCatching {
                innertubeApi.search("$title $artist".trim(), filtered = true).songs.firstOrNull()
            }.getOrNull()
            if (found != null) {
                val track = if (found.thumbnailUrl.isBlank() && !coverUrl.isNullOrBlank()) {
                    found.copy(thumbnailUrl = coverUrl)
                } else {
                    found
                }
                withContext(Dispatchers.Main) {
                    musicController.playOnlineSong(track)
                    onStarted()
                }
            }
        }
    }
}
