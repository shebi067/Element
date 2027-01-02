package com.myplayer.app.ui.screens.home

import android.net.Uri
import android.widget.Toast
import java.util.Calendar
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import coil.compose.AsyncImage
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Celebration
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Nightlight
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.myplayer.app.R
import com.myplayer.app.data.local.entity.SongEntity
import com.myplayer.app.data.recommendation.model.RecommendationSong
import com.myplayer.app.ui.common.AlbumArtImage
import com.myplayer.app.ui.opentune.OpenTuneDaylistHeroCard
import com.myplayer.app.ui.opentune.OpenTuneMadeForYouMixesShelf
import com.myplayer.app.ui.opentune.OpenTuneQuickPicksSection
import com.myplayer.app.ui.opentune.OpenTuneSongOptionsMenu
import com.myplayer.app.ui.opentune.OpenTuneTrendingNowSection
import com.myplayer.app.ui.opentune.OpenTuneRecentsBottomSheet
import com.myplayer.app.ui.opentune.OpenTuneRecognizeDialog
import com.myplayer.app.ui.opentune.OpenTuneSpeedDialFullDialog
import com.myplayer.app.ui.opentune.OpenTuneSpeedDialItem
import com.myplayer.app.ui.opentune.OpenTuneSpeedDialSection
import com.myplayer.app.ui.opentune.OpenTuneUiPrefs
import com.myplayer.app.ui.theme.CardBorderOlive
import com.myplayer.app.ui.theme.NeonLimePrimary
import com.myplayer.app.ui.theme.SurfaceContainerHigh
import com.myplayer.app.ui.theme.ThemeState
import com.myplayer.app.ui.theme.bouncyPopClick
import com.myplayer.app.ui.theme.carouselSlidePop
import com.myplayer.app.ui.theme.slidePopIn

@Composable
fun HomeScreen(
    onNavigateToNowPlaying: () -> Unit,
    onNavigateToSettings: () -> Unit = {},
    bottomPadding: Dp = 100.dp,
    viewModel: HomeViewModel = hiltViewModel()
) {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        OpenTuneUiPrefs.load(context)
    }

    val recentSongs by viewModel.recentSongs.collectAsStateWithLifecycle()
    val recentHistorySongs by viewModel.recentHistorySongs.collectAsStateWithLifecycle()
    val mostPlayed by viewModel.mostPlayed.collectAsStateWithLifecycle()
    val favoriteSongs by viewModel.favoriteSongs.collectAsStateWithLifecycle()
    val allSongs by viewModel.allSongs.collectAsStateWithLifecycle()
    val currentSong by viewModel.currentSong.collectAsStateWithLifecycle()
    val userName by viewModel.userName.collectAsStateWithLifecycle()
    val recommendations by viewModel.recommendations.collectAsStateWithLifecycle()
    val hotlistSongs by viewModel.hotlistSongs.collectAsStateWithLifecycle()
    val isLoadingRecommendations by viewModel.isLoadingRecommendations.collectAsStateWithLifecycle()

    val popularPool = remember(mostPlayed, recentSongs, allSongs) {
        (mostPlayed.ifEmpty { recentSongs.ifEmpty { allSongs } }).take(8)
    }

    val showTasteOnboarding by viewModel.showTasteOnboarding.collectAsStateWithLifecycle()
    val trendingChartsSongs by viewModel.trendingChartsSongs.collectAsStateWithLifecycle()
    val isLoadingTrendingCharts by viewModel.isLoadingTrendingCharts.collectAsStateWithLifecycle()
    val homePlaylists by viewModel.playlists.collectAsStateWithLifecycle()
    val downloadedIds by viewModel.downloadedIds.collectAsStateWithLifecycle()
    val downloadProgress by viewModel.downloadProgress.collectAsStateWithLifecycle()
    var homeSongToAddToPlaylist by remember { mutableStateOf<com.myplayer.app.data.online.model.OnlineSong?>(null) }

    fun toOnlineSong(song: SongEntity): com.myplayer.app.data.online.model.OnlineSong {
        val vid = (song.videoId ?: song.id).removePrefix("online://").removePrefix("spotify:").trim()
        return com.myplayer.app.data.online.model.OnlineSong(
            videoId = vid,
            title = song.title,
            artist = song.artist,
            thumbnailUrl = song.albumArt ?: "https://img.youtube.com/vi/$vid/hqdefault.jpg",
            durationMs = song.duration,
            durationText = "",
            streamUrl = "online://$vid"
        )
    }

    fun toOnlineSong(reco: com.myplayer.app.data.recommendation.model.RecommendationSong): com.myplayer.app.data.online.model.OnlineSong {
        return com.myplayer.app.data.online.model.OnlineSong(
            videoId = reco.videoId,
            title = reco.title,
            artist = reco.artist,
            thumbnailUrl = reco.thumbnailUrl,
            durationMs = reco.durationMs,
            durationText = "",
            streamUrl = "online://${reco.videoId}"
        )
    }

    homeSongToAddToPlaylist?.let { targetSong ->
        AlertDialog(
            onDismissRequest = { homeSongToAddToPlaylist = null },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.primary,
            textContentColor = MaterialTheme.colorScheme.onSurface,
            title = { Text("Add to Playlist", fontWeight = FontWeight.Bold) },
            text = {
                if (homePlaylists.isEmpty()) {
                    Text("No playlists yet. Create one in Library first.")
                } else {
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        items(homePlaylists.size, key = { homePlaylists[it].id }) { idx ->
                            val pl = homePlaylists[idx]
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                    .clickable {
                                        viewModel.addSongToPlaylist(pl.id, targetSong)
                                        Toast.makeText(context, "Added to ${pl.name}", Toast.LENGTH_SHORT).show()
                                        homeSongToAddToPlaylist = null
                                    }
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.AutoMirrored.Filled.QueueMusic, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(12.dp))
                                Text(
                                    text = pl.name,
                                    style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { homeSongToAddToPlaylist = null }) {
                    Text("Close")
                }
            }
        )
    }
    val selectedLanguages by viewModel.selectedLanguages.collectAsStateWithLifecycle()
    val selectedGenres by viewModel.selectedGenres.collectAsStateWithLifecycle()
    val selectedArtists by viewModel.selectedArtists.collectAsStateWithLifecycle()

    val profilePictureUri by viewModel.profilePictureUri.collectAsStateWithLifecycle()
    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetContent()
    ) { uri: Uri? ->
        if (uri != null) {
            viewModel.saveProfilePicture(uri)
        }
    }

    var showEditNameDialog by remember { mutableStateOf(false) }
    var nameInput by remember { mutableStateOf("") }
    var showSpeedDialAll by remember { mutableStateOf(false) }
    var showRecentsSheet by remember { mutableStateOf(false) }
    var showRecognizeDialog by remember { mutableStateOf(false) }

    if (showTasteOnboarding) {
        TasteOnboardingDialog(
            initialLanguages = selectedLanguages,
            initialGenres = selectedGenres,
            initialArtists = selectedArtists,
            onDismiss = { viewModel.dismissTasteSelector() },
            onSave = { langs, genres, artists ->
                viewModel.saveUserTastePreferences(langs, genres, artists)
            }
        )
    }

    val selectedCategory by viewModel.selectedCategory.collectAsStateWithLifecycle()
    BackHandler(enabled = selectedCategory != "All") {
        viewModel.selectCategory("All")
    }
    val displayedDownloadedSongs by viewModel.displayedDownloadedSongs.collectAsStateWithLifecycle()

    val greeting = remember {
        when (Calendar.getInstance().get(Calendar.HOUR_OF_DAY)) {
            in 5..11 -> "Good morning"
            in 12..16 -> "Good afternoon"
            in 17..20 -> "Good evening"
            else -> "Late night"
        }
    }

    // Build dynamic algorithm-driven Speed Dial items (up to 50) interleaving fresh
    // algorithm recommendations/hotlist with live played history, most-played & favorites.
    val speedDialSongs = remember(recentHistorySongs, mostPlayed, favoriteSongs, recentSongs, recommendations, hotlistSongs) {
        fun keyOf(s: SongEntity) = "${s.title.trim().lowercase()}_${s.artist.trim().lowercase()}"

        val recoSongs = recommendations.map { reco ->
            SongEntity(
                id = reco.videoId,
                title = reco.title,
                artist = reco.artist,
                album = "Recommended",
                duration = reco.durationMs,
                path = "online://${reco.videoId}",
                albumArt = reco.thumbnailUrl,
                dateAdded = 0L,
                videoId = reco.videoId
            )
        }
        val hotlistMapped = hotlistSongs.map { s ->
            SongEntity(
                id = s.videoId,
                title = s.title,
                artist = s.artist,
                album = "Hotlist",
                duration = s.durationMs,
                path = "online://${s.videoId}",
                albumArt = s.thumbnailUrl,
                dateAdded = 0L,
                videoId = s.videoId
            )
        }

        val personalPool = (recentHistorySongs + mostPlayed + favoriteSongs).distinctBy { keyOf(it) }
        val algoPool = (recoSongs + hotlistMapped).distinctBy { keyOf(it) }

        val combined = mutableListOf<SongEntity>()
        val seenKeys = HashSet<String>()
        fun tryAdd(song: SongEntity) {
            if (seenKeys.add(keyOf(song))) combined.add(song)
        }

        var pIdx = 0
        var aIdx = 0
        while (combined.size < 50 && (pIdx < personalPool.size || aIdx < algoPool.size)) {
            if (aIdx < algoPool.size) tryAdd(algoPool[aIdx++])
            if (combined.size < 50 && aIdx < algoPool.size) tryAdd(algoPool[aIdx++])
            if (combined.size < 50 && pIdx < personalPool.size) tryAdd(personalPool[pIdx++])
        }
        if (combined.size < 50) {
            for (fallback in recentSongs) {
                if (combined.size >= 50) break
                tryAdd(fallback)
            }
        }
        combined
    }

    val speedDialItems = remember(speedDialSongs, downloadedIds, downloadProgress) {
        speedDialSongs.mapIndexed { idx, song ->
            val vid = (song.videoId ?: song.id).removePrefix("online://").removePrefix("spotify:").trim()
            val onlineItem = toOnlineSong(song)
            OpenTuneSpeedDialItem(
                id = "sd_${song.id}_$idx",
                title = song.title,
                subtitle = song.artist,
                thumbnailUrl = song.albumArt,
                isDownloaded = vid in downloadedIds || song.id in downloadedIds,
                isDownloading = vid in downloadProgress,
                onPlay = {
                    if (viewModel.playSong(speedDialSongs, idx)) {
                        onNavigateToNowPlaying()
                    }
                },
                onAddToQueue = { viewModel.addToQueue(song) },
                onAddToPlaylist = { homeSongToAddToPlaylist = onlineItem },
                onDownloadOffline = { viewModel.downloadSongOffline(onlineItem) },
                onExportFile = { fmt -> viewModel.exportSongAsFile(onlineItem, fmt) },
                onRemoveDownload = { viewModel.removeDownload(vid) }
            )
        }
    }

    val onShuffleSpeedDial: () -> Unit = {
        val shuffled = speedDialSongs.shuffled()
        if (shuffled.isNotEmpty() && viewModel.playSong(shuffled, 0)) {
            onNavigateToNowPlaying()
        }
    }

    if (showSpeedDialAll) {
        OpenTuneSpeedDialFullDialog(
            items = speedDialItems,
            onShuffleAll = onShuffleSpeedDial,
            onDismiss = { showSpeedDialAll = false }
        )
    }

    if (showRecentsSheet) {
        val recentsPool = remember(recentSongs, mostPlayed, allSongs) {
            (recentSongs + mostPlayed + allSongs).distinctBy { it.id }
        }
        OpenTuneRecentsBottomSheet(
            recentSongs = recentsPool,
            onPlaySongAt = { idx ->
                if (viewModel.playSong(recentsPool, idx)) {
                    onNavigateToNowPlaying()
                }
            },
            onDismiss = { showRecentsSheet = false }
        )
    }

    if (com.myplayer.app.BuildConfig.DEBUG && showRecognizeDialog) {
        OpenTuneRecognizeDialog(
            shazamRecognizer = viewModel.shazamRecognizer,
            onPlayMatchedSong = { title, artist, coverUrl ->
                viewModel.playRecognizedSong(title, artist, coverUrl) {
                    onNavigateToNowPlaying()
                }
            },
            onDismiss = { showRecognizeDialog = false }
        )
    }

    if (showEditNameDialog) {
        AlertDialog(
            onDismissRequest = { showEditNameDialog = false },
            containerColor = MaterialTheme.colorScheme.surface,
            titleContentColor = MaterialTheme.colorScheme.onSurface,
            textContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            icon = { Icon(Icons.Filled.Person, contentDescription = null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text("Profile & Display Name", fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .size(80.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .clickable {
                                photoPickerLauncher.launch("image/*")
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (profilePictureUri.isNotBlank()) {
                            AsyncImage(
                                model = java.io.File(profilePictureUri.substringBefore("?")),
                                contentDescription = "Profile Picture",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        } else {
                            Text(
                                text = (nameInput.ifBlank { userName.ifBlank { "E" } }).take(1).uppercase(),
                                style = MaterialTheme.typography.headlineMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(Color.Black.copy(alpha = 0.3f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.PhotoCamera,
                                contentDescription = "Change Photo",
                                tint = Color.White,
                                modifier = Modifier.size(24.dp)
                            )
                        }
                    }

                    Spacer(Modifier.height(8.dp))

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TextButton(
                            onClick = { photoPickerLauncher.launch("image/*") }
                        ) {
                            Text("Change Photo", fontWeight = FontWeight.SemiBold)
                        }

                        if (profilePictureUri.isNotBlank()) {
                            TextButton(
                                onClick = { viewModel.removeProfilePicture() },
                                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
                            ) {
                                Text("Remove")
                            }
                        }
                    }

                    Spacer(Modifier.height(12.dp))

                    OutlinedTextField(
                        value = nameInput,
                        onValueChange = { nameInput = it },
                        singleLine = true,
                        label = { Text("Display Name") },
                        colors = OutlinedTextFieldDefaults.colors(
                            focusedBorderColor = MaterialTheme.colorScheme.primary,
                            unfocusedBorderColor = MaterialTheme.colorScheme.outlineVariant,
                            focusedTextColor = MaterialTheme.colorScheme.onSurface,
                            unfocusedTextColor = MaterialTheme.colorScheme.onSurface,
                            cursorColor = MaterialTheme.colorScheme.primary
                        ),
                        modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("Your Name", color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (nameInput.isNotBlank()) {
                            viewModel.setUserName(nameInput.trim())
                        }
                        showEditNameDialog = false
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary
                    ),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Save", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showEditNameDialog = false },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.onSurfaceVariant)
                ) {
                    Text("Cancel")
                }
            }
        )
    }

    val jumpBackInSongs = remember(popularPool, recentSongs, allSongs) {
        (recentSongs.ifEmpty { popularPool.ifEmpty { allSongs } }).take(8)
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding(),
        contentPadding = PaddingValues(bottom = bottomPadding + 28.dp)
    ) {
        // ── OpenTune + MyPlayer Merged Greeting & Top Action Bar ─────────────
        item(key = "home_top_header") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .clickable {
                            nameInput = userName
                            showEditNameDialog = true
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (profilePictureUri.isNotBlank()) {
                        AsyncImage(
                            model = java.io.File(profilePictureUri.substringBefore("?")),
                            contentDescription = "Profile Picture",
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .border(1.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.7f), CircleShape)
                        )
                    } else {
                        Box(
                            modifier = Modifier
                                .size(44.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceVariant),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = (userName.ifBlank { "E" }).take(1).uppercase(),
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                    Column {
                        Text(
                            text = greeting,
                            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = userName.ifBlank { "Element" },
                            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.ExtraBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Right Action Glass Buttons: Shazam Recognize | Theme | Settings
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    // 1. Shazam Recognize ("What's this song?") - debug only
                    if (com.myplayer.app.BuildConfig.DEBUG) {
                        Box(
                            modifier = Modifier
                                .size(40.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                                .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), CircleShape)
                                .clickable { showRecognizeDialog = true },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.GraphicEq,
                                contentDescription = "Recognize song nearby",
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                    
                    // 3. Day / Night Theme Switcher
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                            .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), CircleShape)
                            .clickable { ThemeState.toggle() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (ThemeState.isDarkMode) Icons.Filled.LightMode else Icons.Filled.DarkMode,
                            contentDescription = "Switch Theme",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(19.dp)
                        )
                    }                    
                }
            }
        }

        // ── OpenTune Streak & Quick Stats Pill Row ───────────────────────────
        if (OpenTuneUiPrefs.showStreakPill) {
            item(key = "home_streak_row") {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.padding(bottom = 4.dp)
                ) {
                    item {
                        Surface(
                            shape = RoundedCornerShape(18.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.LocalFireDepartment,
                                    contentDescription = null,
                                    tint = Color(0xFFF97316),
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = "Daily Listening Streak Active",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }
        }


        if (selectedCategory == "All") {
            // ── 1. OpenTune Speed Dial (3x3 Paged Square Grid) ───────────────
            if (OpenTuneUiPrefs.showSpeedDialOnHome && speedDialItems.isNotEmpty()) {
                item(key = "opentune_speed_dial") {
                    OpenTuneSpeedDialSection(
                        items = speedDialItems,
                        userName = userName,
                        profilePictureUri = profilePictureUri,
                        onShuffleAll = onShuffleSpeedDial,
                        onOpenAll = { showSpeedDialAll = true }
                    )
                }
            }


            // ── 3. OpenTune Quick Picks (4-Row Horizontal Pager) ─────────────
            if (OpenTuneUiPrefs.showQuickPicksOnHome && recommendations.isNotEmpty()) {
                item(key = "opentune_quick_picks") {
                    OpenTuneQuickPicksSection(
                        songs = recommendations,
                        currentPlayingId = currentSong?.videoId ?: currentSong?.id,
                        downloadedIds = downloadedIds,
                        downloadProgress = downloadProgress,
                        onPlaySongAt = { index ->
                            if (viewModel.playRecommendedSongs(recommendations, index)) {
                                onNavigateToNowPlaying()
                            }
                        },
                        onAddToQueue = { reco -> viewModel.addToQueue(reco) },
                        onAddToPlaylist = { reco -> homeSongToAddToPlaylist = toOnlineSong(reco) },
                        onDownloadOffline = { reco -> viewModel.downloadSongOffline(toOnlineSong(reco)) },
                        onExportFile = { reco, fmt -> viewModel.exportSongAsFile(toOnlineSong(reco), fmt) },
                        onRemoveDownload = { reco -> viewModel.removeDownload(reco.videoId) },
                        onOpenRecents = { showRecentsSheet = true },
                        onPlayAll = {
                            if (viewModel.playRecommendedSongs(recommendations, 0)) {
                                onNavigateToNowPlaying()
                            }
                        }
                    )
                }
            }

            // ── 3b. Trending Now Quick-Play (4-Row Horizontal Pager, Auto-Refreshing) ──
            if (trendingChartsSongs.isNotEmpty()) {
                item(key = "opentune_trending_now") {
                    OpenTuneTrendingNowSection(
                        songs = trendingChartsSongs,
                        currentPlayingId = currentSong?.videoId ?: currentSong?.id,
                        isRefreshing = isLoadingTrendingCharts,
                        downloadedIds = downloadedIds,
                        downloadProgress = downloadProgress,
                        onPlaySongAt = { index ->
                            if (viewModel.playRecommendedSongs(trendingChartsSongs, index)) {
                                onNavigateToNowPlaying()
                            }
                        },
                        onAddToQueue = { reco -> viewModel.addToQueue(reco) },
                        onAddToPlaylist = { reco -> homeSongToAddToPlaylist = toOnlineSong(reco) },
                        onDownloadOffline = { reco -> viewModel.downloadSongOffline(toOnlineSong(reco)) },
                        onExportFile = { reco, fmt -> viewModel.exportSongAsFile(toOnlineSong(reco), fmt) },
                        onRemoveDownload = { reco -> viewModel.removeDownload(reco.videoId) },
                        onRefresh = { viewModel.refreshTrendingCharts() },
                        onPlayAll = {
                            if (viewModel.playRecommendedSongs(trendingChartsSongs, 0)) {
                                onNavigateToNowPlaying()
                            }
                        }
                    )
                }
            }

            // ── Jump Back In Track List with Play all button ──────
            if (jumpBackInSongs.isNotEmpty()) {
                item(key = "jump_back_in_header") {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Jump Back In",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Button(
                            onClick = {
                                viewModel.playSong(jumpBackInSongs, 0)
                                onNavigateToNowPlaying()
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.surfaceVariant,
                                contentColor = MaterialTheme.colorScheme.onSurface
                            ),
                            shape = RoundedCornerShape(20.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Icon(
                                Icons.Filled.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(Modifier.width(4.dp))
                            Text("Play all", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }

                itemsIndexed(jumpBackInSongs, key = { _, song -> "jump_back_${song.id}" }) { index, song ->
                    val isPlaying = currentSong?.id == song.id
                    val vid = (song.videoId ?: song.id).removePrefix("online://").removePrefix("spotify:").trim()
                    val onlineItem = toOnlineSong(song)
                    StitchTrackRow(
                        title = song.title,
                        artist = song.artist,
                        album = song.album,
                        artUri = song.albumArt,
                        durationMs = song.duration,
                        isPlaying = isPlaying,
                        isDownloaded = vid in downloadedIds || song.id in downloadedIds,
                        isDownloading = vid in downloadProgress,
                        modifier = Modifier.padding(horizontal = 12.dp).slidePopIn(index),
                        onClick = {
                            viewModel.playSong(jumpBackInSongs, index)
                            onNavigateToNowPlaying()
                        },
                        onAddToQueue = { viewModel.addToQueue(song) },
                        onAddToPlaylist = { homeSongToAddToPlaylist = onlineItem },
                        onDownloadOffline = { viewModel.downloadSongOffline(onlineItem) },
                        onExportFile = { fmt -> viewModel.exportSongAsFile(onlineItem, fmt) },
                        onRemoveDownload = { viewModel.removeDownload(vid) }
                    )
                }

                item(key = "jump_back_in_spacer") {
                    Spacer(Modifier.height(10.dp))
                }
            }

            // ── 6. MyPlayer Preserved: Your Quick Mixes (2x2 Bento Tiles) ────
            // ── 7. MyPlayer Preserved: Recommended For You Track List ────────
            item(key = "recommended_for_you_header") {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Recommended For You",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Button(
                        onClick = {
                            if (recommendations.isNotEmpty()) {
                                viewModel.playRecommendedSongs(recommendations, 0)
                                onNavigateToNowPlaying()
                            } else if (allSongs.isNotEmpty()) {
                                viewModel.playSong(allSongs, 0)
                                onNavigateToNowPlaying()
                            }
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant,
                            contentColor = MaterialTheme.colorScheme.onSurface
                        ),
                        shape = RoundedCornerShape(20.dp),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier = Modifier.height(34.dp)
                    ) {
                        Icon(
                            Icons.Filled.PlayArrow,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(Modifier.width(4.dp))
                        Text("Play all", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            if (recommendations.isNotEmpty()) {
                itemsIndexed(recommendations.take(12), key = { index, reco -> "${reco.videoId}_$index" }) { index, reco ->
                    val isPlaying = currentSong?.videoId == reco.videoId || currentSong?.id == reco.videoId
                    val onlineItem = toOnlineSong(reco)
                    StitchTrackRow(
                        title = reco.title,
                        artist = reco.artist,
                        album = reco.album,
                        artUri = reco.thumbnailUrl,
                        durationMs = reco.durationMs,
                        isPlaying = isPlaying,
                        isDownloaded = reco.videoId in downloadedIds,
                        isDownloading = reco.videoId in downloadProgress,
                        modifier = Modifier.padding(horizontal = 12.dp).slidePopIn(index),
                        onClick = {
                            viewModel.playRecommendedSongs(recommendations, index)
                            onNavigateToNowPlaying()
                        },
                        onAddToQueue = { viewModel.addToQueue(reco) },
                        onAddToPlaylist = { homeSongToAddToPlaylist = onlineItem },
                        onDownloadOffline = { viewModel.downloadSongOffline(onlineItem) },
                        onExportFile = { fmt -> viewModel.exportSongAsFile(onlineItem, fmt) },
                        onRemoveDownload = { viewModel.removeDownload(reco.videoId) }
                    )
                }
            } else if (allSongs.isNotEmpty()) {
                itemsIndexed(allSongs.take(12), key = { _, s -> s.id }) { index, s ->
                    val isPlaying = currentSong?.id == s.id
                    val vid = (s.videoId ?: s.id).removePrefix("online://").removePrefix("spotify:").trim()
                    val onlineItem = toOnlineSong(s)
                    StitchTrackRow(
                        title = s.title,
                        artist = s.artist,
                        album = s.album,
                        artUri = s.albumArt,
                        durationMs = s.duration,
                        isPlaying = isPlaying,
                        isDownloaded = vid in downloadedIds || s.id in downloadedIds,
                        isDownloading = vid in downloadProgress,
                        modifier = Modifier.padding(horizontal = 12.dp).slidePopIn(index),
                        onClick = {
                            viewModel.playSong(allSongs, index)
                            onNavigateToNowPlaying()
                        },
                        onAddToQueue = { viewModel.addToQueue(s) },
                        onAddToPlaylist = { homeSongToAddToPlaylist = onlineItem },
                        onDownloadOffline = { viewModel.downloadSongOffline(onlineItem) },
                        onExportFile = { fmt -> viewModel.exportSongAsFile(onlineItem, fmt) },
                        onRemoveDownload = { viewModel.removeDownload(vid) }
                    )
                }
            }
        } else {
            // ── Category Specific Mode (Energize, Relax, Workout, Deep Focus, etc.) ─
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .clickable { viewModel.selectCategory("All") },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Back to All",
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(
                            text = selectedCategory,
                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    if (recommendations.isNotEmpty()) {
                        Button(
                            onClick = {
                                viewModel.playRecommendedSongs(recommendations, 0)
                                onNavigateToNowPlaying()
                            },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            shape = RoundedCornerShape(20.dp),
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 4.dp),
                            modifier = Modifier.height(34.dp)
                        ) {
                            Icon(
                                Icons.Filled.PlayArrow,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onPrimary
                            )
                            Spacer(Modifier.width(4.dp))
                            Text(
                                "Play Mix",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        }
                    }
                }
            }

            if (displayedDownloadedSongs.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Downloaded",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = "${displayedDownloadedSongs.size} songs",
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                item {
                    val downloadedState = rememberLazyListState()
                    LazyRow(
                        state = downloadedState,
                        contentPadding = PaddingValues(horizontal = 20.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        modifier = Modifier.padding(vertical = 10.dp)
                    ) {
                        itemsIndexed(displayedDownloadedSongs, key = { _, song -> song.id }) { index, song ->
                            PopularSongCard(
                                song = song,
                                isPlaying = currentSong?.id == song.id,
                                modifier = Modifier.carouselSlidePop(downloadedState, index),
                                onClick = {
                                    viewModel.playSong(displayedDownloadedSongs, index)
                                    onNavigateToNowPlaying()
                                }
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            } else {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 8.dp)
                            .clip(RoundedCornerShape(16.dp))
                            .background(MaterialTheme.colorScheme.surface)
                            .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), RoundedCornerShape(16.dp))
                            .padding(16.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                Icons.Filled.FolderOpen,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(24.dp)
                            )
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(
                                    text = "No downloaded $selectedCategory songs",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                Text(
                                    text = "Stream from 30+ $selectedCategory recommendations below",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(16.dp))
                }
            }

            if (recommendations.isEmpty() && isLoadingRecommendations) {
                item {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 36.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            CircularProgressIndicator(
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(32.dp)
                            )
                            Spacer(Modifier.height(10.dp))
                            Text(
                                text = "Loading $selectedCategory tracks...",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "$selectedCategory Recommendations",
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    if (recommendations.isNotEmpty()) {
                        Text(
                            text = "${recommendations.size} tracks",
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            item {
                val catRecoState = rememberLazyListState()
                LazyRow(
                    state = catRecoState,
                    contentPadding = PaddingValues(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    if (recommendations.isNotEmpty()) {
                        itemsIndexed(recommendations.take(10), key = { index, reco -> "${reco.videoId}_$index" }) { index, reco ->
                            RecommendedSongCard(
                                song = reco,
                                isPlaying = currentSong?.videoId == reco.videoId || currentSong?.id == reco.videoId,
                                modifier = Modifier.carouselSlidePop(catRecoState, index),
                                onClick = {
                                    viewModel.playRecommendedSongs(recommendations, index)
                                    onNavigateToNowPlaying()
                                }
                            )
                        }
                    } else {
                        items(4) {
                            RecommendationPlaceholderCard()
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }

            if (recommendations.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "All $selectedCategory Tracks (${recommendations.size})",
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }

                itemsIndexed(recommendations, key = { index, s -> "${s.videoId}_$index" }) { index, reco ->
                    DarkRecommendationListItem(
                        index = index,
                        song = reco,
                        isPlaying = currentSong?.videoId == reco.videoId || currentSong?.id == reco.videoId,
                        onClick = {
                            viewModel.playRecommendedSongs(recommendations, index)
                            onNavigateToNowPlaying()
                        }
                    )
                }
                item {
                    Spacer(Modifier.height(16.dp))
                }
            }
        }

        if (allSongs.isEmpty() && recentSongs.isEmpty() && recommendations.isEmpty()) {
            item { DarkEmptyState() }
        }
    }
}

@Composable
private fun RecommendationPlaceholderCard() {
    Box(
        modifier = Modifier
            .width(156.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), RoundedCornerShape(20.dp))
            .padding(12.dp)
    ) {
        Column {
            Box(
                modifier = Modifier
                    .size(132.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
            )
            Spacer(Modifier.height(8.dp))
            Box(
                modifier = Modifier
                    .width(90.dp)
                    .height(14.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
            )
            Spacer(Modifier.height(4.dp))
            Box(
                modifier = Modifier
                    .width(60.dp)
                    .height(10.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLow)
            )
        }
    }
}

@Composable
private fun RecommendedSongCard(
    song: RecommendationSong,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .width(156.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(
                BorderStroke(
                    1.dp,
                    if (isPlaying) MaterialTheme.colorScheme.primary.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outlineVariant
                ),
                RoundedCornerShape(20.dp)
            )
            .bouncyPopClick(onClick = onClick)
            .padding(12.dp)
    ) {
        Column {
            Box(
                modifier = Modifier
                    .size(132.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLow),
                contentAlignment = Alignment.Center
            ) {
                AlbumArtImage(
                    uri = song.thumbnailUrl,
                    title = song.title,
                    artist = song.artist,
                    size = 132.dp,
                    shape = RoundedCornerShape(14.dp),
                    iconSize = 44.dp
                )

                if (isPlaying) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(8.dp)
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center
                    ) {
                        AnimatedEqualizerBars(modifier = Modifier.size(16.dp), color = MaterialTheme.colorScheme.onPrimary)
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            Text(
                text = song.title,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(Modifier.height(2.dp))

            Text(
                text = song.artist,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun DarkRecommendationListItem(
    index: Int = 0,
    song: RecommendationSong,
    isPlaying: Boolean,
    onClick: () -> Unit
) {
    val durSec = (song.durationMs / 1000).coerceAtLeast(0L)
    val durText = if (durSec > 0) " • %d:%02d".format(durSec / 60, durSec % 60) else ""

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .slidePopIn(index)
            .padding(horizontal = 20.dp, vertical = 3.dp)
            .clip(RoundedCornerShape(16.dp))
            .background(if (isPlaying) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
            .bouncyPopClick(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier.width(34.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            if (isPlaying) {
                Icon(
                    Icons.Filled.Equalizer,
                    contentDescription = "Playing",
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            } else {
                Text(
                    text = "%02d".format(index + 1),
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = song.title,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontWeight = FontWeight.Bold,
                    fontSize = 15.sp
                ),
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "${song.artist}$durText",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        Icon(
            Icons.Filled.MoreHoriz,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.outline,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun PopularSongCard(
    song: SongEntity,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .width(156.dp)
            .clip(RoundedCornerShape(20.dp))
            .background(MaterialTheme.colorScheme.surface)
            .border(
                BorderStroke(
                    1.dp,
                    if (isPlaying) MaterialTheme.colorScheme.primary.copy(alpha = 0.6f) else MaterialTheme.colorScheme.outlineVariant
                ),
                RoundedCornerShape(20.dp)
            )
            .bouncyPopClick(onClick = onClick)
            .padding(12.dp)
    ) {
        Column {
            Box(
                modifier = Modifier
                    .size(132.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerLow),
                contentAlignment = Alignment.Center
            ) {
                AlbumArtImage(
                    uri = song.albumArt,
                    title = song.title,
                    artist = song.artist,
                    size = 132.dp,
                    shape = RoundedCornerShape(14.dp),
                    iconSize = 44.dp
                )

                if (isPlaying) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(8.dp)
                            .size(28.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary),
                        contentAlignment = Alignment.Center
                    ) {
                        AnimatedEqualizerBars(modifier = Modifier.size(16.dp), color = MaterialTheme.colorScheme.onPrimary)
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            Text(
                text = song.title,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = if (isPlaying) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Spacer(Modifier.height(2.dp))

            Text(
                text = song.artist,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun DarkEmptyState() {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(60.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(80.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.surface)
                .border(BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                Icons.Filled.LibraryMusic,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(40.dp)
            )
        }
        Spacer(Modifier.height(20.dp))
        Text("No music yet", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurface)
        Spacer(Modifier.height(8.dp))
        Text(
            "Search online to stream or download songs",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
fun AnimatedEqualizerBars(
    modifier: Modifier = Modifier.size(18.dp),
    color: Color = MaterialTheme.colorScheme.primary
) {
    val transition = rememberInfiniteTransition(label = "eqBars")
    val bar1 by transition.animateFloat(
        initialValue = 0.25f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(420), RepeatMode.Reverse), label = "b1"
    )
    val bar2 by transition.animateFloat(
        initialValue = 0.85f, targetValue = 0.2f,
        animationSpec = infiniteRepeatable(tween(340), RepeatMode.Reverse), label = "b2"
    )
    val bar3 by transition.animateFloat(
        initialValue = 0.4f, targetValue = 0.95f,
        animationSpec = infiniteRepeatable(tween(500), RepeatMode.Reverse), label = "b3"
    )

    Canvas(modifier = modifier) {
        val barWidth = size.width / 5f
        val maxH = size.height
        val heights = floatArrayOf(bar1, bar2, bar3)
        for (i in 0..2) {
            val h = (heights[i] * maxH).coerceAtLeast(barWidth)
            val x = i * (barWidth * 1.8f) + barWidth / 2f
            drawLine(
                color = color,
                start = Offset(x, maxH - (maxH - h) / 2f),
                end = Offset(x, (maxH - h) / 2f),
                strokeWidth = barWidth,
                cap = StrokeCap.Round
            )
        }
    }
}

@Composable
private fun JumpBackInCard(
    song: SongEntity,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Column(
        modifier = modifier
            .width(144.dp)
            .bouncyPopClick(onClick = onClick)
    ) {
        Box(
            modifier = Modifier
                .size(144.dp)
                .shadow(10.dp, RoundedCornerShape(16.dp), spotColor = Color(0x20171C26))
                .clip(RoundedCornerShape(16.dp))
                .background(SurfaceContainerHigh),
            contentAlignment = Alignment.Center
        ) {
            AlbumArtImage(
                uri = song.albumArt,
                title = song.title,
                artist = song.artist,
                size = 144.dp,
                shape = RoundedCornerShape(16.dp),
                iconSize = 52.dp
            )

            Box(
                modifier = Modifier
                    .size(40.dp)
                    .shadow(6.dp, CircleShape, spotColor = Color(0x33000000))
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(22.dp)
                )
            }

            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(8.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.85f))
                    .padding(horizontal = 7.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF34D399))
                )
                Text(
                    text = "Recent",
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        Text(
            text = song.title,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = song.artist,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun StitchTrackRow(
    title: String,
    artist: String,
    album: String?,
    artUri: String?,
    durationMs: Long,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    isDownloaded: Boolean = false,
    isDownloading: Boolean = false,
    onClick: () -> Unit,
    onAddToQueue: (() -> Unit)? = null,
    onAddToPlaylist: (() -> Unit)? = null,
    onDownloadOffline: (() -> Unit)? = null,
    onExportFile: ((String) -> Unit)? = null,
    onRemoveDownload: (() -> Unit)? = null
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (isPlaying) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
            .bouncyPopClick(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerLow),
            contentAlignment = Alignment.Center
        ) {
            AlbumArtImage(
                uri = artUri,
                title = title,
                artist = artist,
                size = 48.dp,
                shape = RoundedCornerShape(10.dp),
                iconSize = 22.dp
            )

            if (isPlaying) {
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)),
                    contentAlignment = Alignment.Center
                ) {
                    AnimatedEqualizerBars(modifier = Modifier.size(18.dp), color = MaterialTheme.colorScheme.onPrimary)
                }
            }
        }

        Spacer(Modifier.width(12.dp))

        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = if (isPlaying) FontWeight.Bold else FontWeight.SemiBold
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (isPlaying) {
                    Spacer(Modifier.width(6.dp))
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(MaterialTheme.colorScheme.primary)
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Text(
                text = "$artist${if (!album.isNullOrBlank()) " • $album" else ""}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (durationMs > 0) {
            val minutes = (durationMs / 1000) / 60
            val seconds = (durationMs / 1000) % 60
            Text(
                text = String.format("%d:%02d", minutes, seconds),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 6.dp)
            )
        }

        val context = LocalContext.current
        var showMenu by remember { mutableStateOf(false) }
        Box {
            IconButton(
                onClick = { showMenu = true },
                modifier = Modifier.size(36.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.MoreVert,
                    contentDescription = "More",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
            OpenTuneSongOptionsMenu(
                expanded = showMenu,
                onDismiss = { showMenu = false },
                isDownloaded = isDownloaded,
                isDownloading = isDownloading,
                onAddToQueue = onAddToQueue,
                onAddToPlaylist = onAddToPlaylist,
                onDownloadOffline = onDownloadOffline,
                onExportFile = onExportFile,
                onRemoveDownload = onRemoveDownload
            )
        }
    }
}
