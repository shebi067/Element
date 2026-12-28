package com.myplayer.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import com.myplayer.app.data.local.datastore.SettingsDataStore
import com.myplayer.app.data.update.InAppDownloadState
import com.myplayer.app.data.update.InAppUpdateManager
import com.myplayer.app.data.update.UpdateChecker
import com.myplayer.app.data.update.UpdateInfo
import com.myplayer.app.data.update.UpdateNotifier
import com.myplayer.app.tv.TvMainScreen
import com.myplayer.app.tv.isTelevisionDevice
import com.myplayer.app.ui.components.MyPlayerInAppUpdateSheet
import com.myplayer.app.ui.components.WhatsNewDialog
import com.myplayer.app.ui.components.WhatsNewRepository
import com.myplayer.app.ui.screens.main.MainScreen
import com.myplayer.app.ui.theme.MyPlayerTheme
import com.myplayer.app.ui.theme.ThemeState
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject lateinit var updateChecker: UpdateChecker
    @Inject lateinit var updateNotifier: UpdateNotifier
    @Inject lateinit var inAppUpdateManager: InAppUpdateManager
    @Inject lateinit var settingsDataStore: SettingsDataStore

    private var launchUpdateAvailable by mutableStateOf<UpdateInfo?>(null)
    private var backgroundUpdateInfo by mutableStateOf<UpdateInfo?>(null)
    private var showWhatsNew by mutableStateOf(false)

    private val requestNotificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
            if (isGranted) {
                com.myplayer.app.data.update.UpdateCheckScheduler.schedulePeriodicCheck(this)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 1. Read saved theme synchronously before 1st frame (prevents white flash on startup)
        val prefs = getSharedPreferences("theme_sync_prefs", MODE_PRIVATE)
        val initialDark = prefs.getBoolean("dark_mode_enabled", true)
        ThemeState.isDarkMode = initialDark

        enableEdgeToEdge()

        handleNotificationIntent(intent)

        requestNotificationPermissionIfNeeded()
        checkForUpdatesOnLaunch(
            forceShowEvenIfSnoozed = intent?.action == UpdateNotifier.ACTION_OPEN_IN_APP_UPDATE
        )

        // Fresh users get What's New right after onboarding (MainScreen shows it),
        // so skip the launch-time dialog until onboarding is done.
        val onboardingDone = getSharedPreferences("myplayer_ui_prefs", MODE_PRIVATE)
            .getBoolean("onboarding_done", false)
        if (onboardingDone && WhatsNewRepository.shouldShow(this)) {
            showWhatsNew = true
        }

        setContent {
            val scope = rememberCoroutineScope()
            val dataStoreDark by settingsDataStore.isDarkMode.collectAsStateWithLifecycle(
                initialValue = initialDark
            )
            val savedUserName by settingsDataStore.userName.collectAsStateWithLifecycle(
                initialValue = ""
            )

            // 2. When DataStore emits a value, keep ThemeState & SharedPreferences synced
            LaunchedEffect(dataStoreDark) {
                ThemeState.isDarkMode = dataStoreDark
                prefs.edit().putBoolean("dark_mode_enabled", dataStoreDark).apply()
            }

            // 3. When HomeScreen or SettingsScreen calls ThemeState.toggle() / setDark(),
            // automatically persist to both SharedPreferences and DataStore!
            DisposableEffect(Unit) {
                ThemeState.onThemeChanged = { enabled ->
                    prefs.edit().putBoolean("dark_mode_enabled", enabled).apply()
                    scope.launch {
                        settingsDataStore.setDarkMode(enabled)
                    }
                }
                onDispose {
                    ThemeState.onThemeChanged = null
                }
            }

            MyPlayerTheme(darkTheme = ThemeState.isDarkMode) {
                val downloadState by inAppUpdateManager.downloadState.collectAsStateWithLifecycle()

                Box(modifier = Modifier.fillMaxSize()) {
                    if (isTelevisionDevice(this@MainActivity)) {
                        TvMainScreen()
                    } else {
                        MainScreen()
                    }

                    // Non-blocking floating pill when the user minimized an active/completed update download
                    if (launchUpdateAvailable == null && backgroundUpdateInfo != null) {
                        val bgUpdate = backgroundUpdateInfo!!
                        when (val st = downloadState) {
                            is InAppDownloadState.Downloading -> {
                                val pct = (st.progress * 100f).toInt().coerceIn(0, 100)
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = Color(0xEE181A22),
                                    border = BorderStroke(1.dp, Color(0xFF9CF58A).copy(alpha = 0.55f)),
                                    shadowElevation = 8.dp,
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .statusBarsPadding()
                                        .padding(top = 8.dp)
                                        .clickable { launchUpdateAvailable = bgUpdate }
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.Download,
                                            contentDescription = null,
                                            tint = Color(0xFF9CF58A),
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = "Downloading ${st.versionName} • $pct%",
                                            color = Color.White,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold
                                        )
                                    }
                                }
                            }
                            is InAppDownloadState.ReadyToInstall -> {
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = Color(0xFF9CF58A),
                                    shadowElevation = 8.dp,
                                    modifier = Modifier
                                        .align(Alignment.TopCenter)
                                        .statusBarsPadding()
                                        .padding(top = 8.dp)
                                        .clickable {
                                            inAppUpdateManager.installApk(st.apkFile, st.versionName)
                                        }
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.Center,
                                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Filled.SystemUpdate,
                                            contentDescription = null,
                                            tint = Color(0xFF0B0E11),
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Text(
                                            text = "Update ${st.versionName} Ready • Tap to Install",
                                            color = Color(0xFF0B0E11),
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.ExtraBold
                                        )
                                    }
                                }
                            }
                            else -> Unit
                        }
                    }
                }

                launchUpdateAvailable?.let { update ->
                    MyPlayerInAppUpdateSheet(
                        updateInfo = update,
                        inAppUpdateManager = inAppUpdateManager,
                        userName = savedUserName,
                        onSnooze24h = {
                            updateChecker.snoozeUpdateFor24Hours(update.versionName)
                            launchUpdateAvailable = null
                        },
                        onDismiss = {
                            if (inAppUpdateManager.downloadState.value is InAppDownloadState.Downloading ||
                                inAppUpdateManager.downloadState.value is InAppDownloadState.ReadyToInstall
                            ) {
                                backgroundUpdateInfo = update
                            }
                            launchUpdateAvailable = null
                        }
                    )
                }

                if (launchUpdateAvailable == null && showWhatsNew) {
                    WhatsNewDialog(
                        onDismiss = {
                            showWhatsNew = false
                            WhatsNewRepository.markSeen(this@MainActivity)
                        }
                    )
                }
            }
        }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(
                    this,
                    Manifest.permission.POST_NOTIFICATIONS
                ) != PackageManager.PERMISSION_GRANTED
            ) {
                requestNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
    }

    private fun checkForUpdatesOnLaunch(forceShowEvenIfSnoozed: Boolean = false) {
        lifecycleScope.launch {
            try {
                // Check for updates purely on IO so the app opens & responds immediately.
                // Never auto-download before showing the update sheet; let the user decide.
                val update = withContext(Dispatchers.IO) {
                    updateChecker.checkForUpdate()
                } ?: return@launch
                if (forceShowEvenIfSnoozed || !updateChecker.isUpdateSnoozed(update.versionName)) {
                    backgroundUpdateInfo = update
                    launchUpdateAvailable = update
                }
            } catch (_: Exception) {
                // Silent ignore on launch so offline launches never fail
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNotificationIntent(intent)
    }

    private fun handleNotificationIntent(intent: Intent?) {
        if (intent?.action == UpdateNotifier.ACTION_OPEN_IN_APP_UPDATE) {
            checkForUpdatesOnLaunch(forceShowEvenIfSnoozed = true)
        }
    }
}