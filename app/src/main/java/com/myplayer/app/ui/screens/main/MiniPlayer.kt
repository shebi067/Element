package com.myplayer.app.ui.screens.main

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.myplayer.app.data.local.entity.SongEntity
import com.myplayer.app.ui.common.AlbumArtImage
import com.myplayer.app.ui.opentune.OpenTuneCastDialog

private fun lerpDp(a: Dp, b: Dp, t: Float): Dp = a + (b - a) * t

/**
 * Modern, clean, flat YouTube Music / Spotify style MiniPlayer:
 * - Clean dark surface container (no purple gradient, no protruding cards).
 * - Left: Square album art with slight rounded corners (46dp).
 * - Middle: Song Title (bold, onSurface) and Artist (onSurfaceVariant).
 * - Right: Cast button, Play/Pause button, Next button.
 * - Bottom: Hairline (2dp) linear progress bar indicating playback position.
 * - Morphing navbar: Smoothly fits between the left and right tab circles when scrolling!
 */
@Composable
fun MiniPlayer(
    song: SongEntity,
    isPlaying: Boolean,
    onPlayPauseClick: () -> Unit,
    onNextClick: () -> Unit,
    onPlayerClick: () -> Unit,
    onPreviousClick: () -> Unit = {},
    collapseProgress: Float = 0f,
    modifier: Modifier = Modifier,
    mainViewModel: MainViewModel = hiltViewModel()
) {
    val t = collapseProgress.coerceIn(0f, 1f)
    val livePositionMs by mainViewModel.currentPosition.collectAsStateWithLifecycle()
    val liveDurationMs by mainViewModel.currentDuration.collectAsStateWithLifecycle()
    val isBuffering by mainViewModel.isBuffering.collectAsStateWithLifecycle()

    val effectiveDurationMs = remember(song.duration, liveDurationMs) {
        when {
            liveDurationMs > 0L -> liveDurationMs
            song.duration > 0L -> song.duration
            else -> 1L
        }
    }
    val progress = (livePositionMs.toFloat() / effectiveDurationMs.toFloat()).coerceIn(0f, 1f)

    var swipeOffsetX by remember { mutableFloatStateOf(0f) }
    var showCastDialog by remember { mutableStateOf(false) }

    if (showCastDialog) {
        OpenTuneCastDialog(
            localCastManager = mainViewModel.localCastManager,
            onDismiss = { showCastDialog = false }
        )
    }

    val animatedOffsetX by animateFloatAsState(
        targetValue = swipeOffsetX,
        animationSpec = spring(dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "miniSwipe"
    )

    val cornerRadius = lerpDp(16.dp, 29.dp, t)
    val artSize = lerpDp(46.dp, 40.dp, t)
    val horizontalOuterPad = lerpDp(2.dp, 0.dp, t)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalOuterPad)
            .graphicsLayer {
                translationX = animatedOffsetX * 0.35f
                rotationZ = (animatedOffsetX / 60f).coerceIn(-2.5f, 2.5f)
            }
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onHorizontalDrag = { _, dragAmount ->
                        swipeOffsetX = (swipeOffsetX + dragAmount).coerceIn(-220f, 220f)
                    },
                    onDragEnd = {
                        if (swipeOffsetX < -100f) {
                            onNextClick()
                        } else if (swipeOffsetX > 100f) {
                            onPreviousClick()
                        }
                        swipeOffsetX = 0f
                    },
                    onDragCancel = { swipeOffsetX = 0f }
                )
            }
    ) {
        val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
        val barBg = if (isDark) Color(0xFF0D0D0F) else Color(0xFFFFFFFF)
        val barBorder = if (isDark) Color.White.copy(alpha = 0.12f) else Color.Black.copy(alpha = 0.08f)
        val shadowSpot = if (isDark) Color.Black else Color.Black.copy(alpha = 0.2f)
        val cardShape = RoundedCornerShape(cornerRadius)

        // Main Clean Flat Bar
        Box(
            modifier = Modifier
                .fillMaxSize()
                .shadow(elevation = 10.dp, shape = cardShape, spotColor = shadowSpot)
                .clip(cardShape)
                .background(barBg)
                .border(
                    width = 1.dp,
                    color = barBorder,
                    shape = cardShape
                )
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onPlayerClick
                )
        ) {
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = lerpDp(10.dp, 8.dp, t)),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Left: Square Album Art
                AlbumArtImage(
                    uri = song.albumArt,
                    title = song.title,
                    artist = song.artist,
                    album = song.album,
                    modifier = Modifier
                        .size(artSize)
                        .clip(RoundedCornerShape(8.dp))
                )

                Spacer(Modifier.width(10.dp))

                // Middle: Title & Artist
                AnimatedContent(
                    targetState = song.title to song.artist,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 4.dp),
                    transitionSpec = {
                        (slideInHorizontally { it / 2 } + fadeIn(tween(200)))
                            .togetherWith(slideOutHorizontally { -it / 2 } + fadeOut(tween(150)))
                    },
                    label = "miniTitleArtistAnim"
                ) { (title, artist) ->
                    Column(
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        Text(
                            text = title.ifBlank { "Unknown Track" },
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = artist.ifBlank { "Unknown Artist" },
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Normal,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Right: Controls (Cast, Play/Pause, Next)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(lerpDp(4.dp, 2.dp, t))
                ) {
                    if (t < 0.35f) {
                        IconButton(
                            onClick = { showCastDialog = true },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Cast,
                                contentDescription = "Cast",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }

                    IconButton(
                        onClick = onPlayPauseClick,
                        modifier = Modifier.size(38.dp)
                    ) {
                        if (isBuffering) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(22.dp),
                                color = MaterialTheme.colorScheme.onSurface,
                                strokeWidth = 2.4.dp
                            )
                        } else {
                            Icon(
                                imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                                contentDescription = if (isPlaying) "Pause" else "Play",
                                tint = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                    }

                    if (t < 0.6f) {
                        IconButton(
                            onClick = onNextClick,
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.SkipNext,
                                contentDescription = "Next",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp)
                            )
                        }
                    }
                }
            }

            // Bottom: Thin Linear Progress Indicator (2dp)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp)
                    .align(Alignment.BottomCenter)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f))
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progress)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.primary)
                )
            }
        }
    }
}
