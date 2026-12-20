package com.myplayer.app.ui.myplayer

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

data class MyPlayerRemoteNotification(
    val id: String = "",
    val title: String = "",
    val message: String = "",
    val category: String = "",
    val buttonText: String = "",
    val actionUrl: String = "",
    val showSystemNotification: Boolean = false,
    val showInAppPopup: Boolean = false,
    val createdAtMs: Long = 0L
)

/**
 * Legacy remote notification manager — permanently disabled for standalone Element builds.
 */
object MyPlayerRemoteNotificationManager {
    var enabled by mutableStateOf(false)
    var highlightDonateSection by mutableStateOf(false)
    var pendingNavigateToSettings by mutableStateOf(false)
    var activeRemotePopup by mutableStateOf<MyPlayerRemoteNotification?>(null)
    var notificationHistory by mutableStateOf<List<MyPlayerRemoteNotification>>(emptyList())
    var unreadCount by mutableIntStateOf(0)
    var lastCheckStatus by mutableStateOf("Disabled")

    fun startAutoPolling(context: Context) = Unit
    fun checkNowFromUi(context: Context) = Unit
    suspend fun fetchNotificationsNow(context: Context, isManualCheck: Boolean = false) = Unit
    fun requestNotificationPermissionIfNeeded(activity: android.app.Activity?) = Unit
    fun dismissActivePopup() {
        activeRemotePopup = null
    }
}

@Composable
fun MyPlayerRemoteNotificationsCenterScreen(
    myplayerState: MyPlayerUiStateHolder? = null,
    onBack: () -> Unit
) {
    onBack()
}
