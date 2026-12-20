package com.myplayer.app.ui.myplayer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

class MyPlayerVibePopupEvent

/**
 * Legacy 15-minute vibe-check popup — permanently disabled for Element.
 */
object MyPlayerVibeCheckManager {
    var enabled by mutableStateOf(false)
    var thresholdMinutes by mutableIntStateOf(15)
    var activePopup by mutableStateOf<MyPlayerVibePopupEvent?>(null)

    fun onPlaybackTick(
        title: String,
        artist: String,
        album: String,
        isPlaying: Boolean
    ) = Unit

    fun dismissPopup() {
        activePopup = null
    }
}

@Composable
fun MyPlayerVibeCheckPopupDialog(
    event: MyPlayerVibePopupEvent,
    onDismiss: () -> Unit,
    onSwitchVibeClick: () -> Unit = {}
) = Unit

@Composable
fun MyPlayerFunnyVibeCheckSettingsCard(
    myplayerState: MyPlayerUiStateHolder
) = Unit
