package com.example.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Usb
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.R
import com.example.ui.screens.BoostConsoleScreen
import com.example.ui.screens.DiagnosticsScreen
import com.example.ui.screens.EqualizerScreen
import com.example.ui.screens.UsbPlayerScreen
import com.example.ui.theme.CyanSignal

const val ROUTE_BOOST = "boost_console"
const val ROUTE_PLAYER = "usb_player"
const val ROUTE_EQ = "equalizer"
const val ROUTE_INSPECTOR = "diagnostics"

private data class NavTab(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String,
)

private val NAV_TABS = listOf(
    NavTab(
        route = ROUTE_BOOST,
        labelRes = R.string.nav_boost,
        selectedIcon = Icons.Filled.Bolt,
        unselectedIcon = Icons.Outlined.Bolt,
        testTag = "nav_tab_boost",
    ),
    NavTab(
        route = ROUTE_PLAYER,
        labelRes = R.string.nav_player,
        selectedIcon = Icons.Filled.GraphicEq,
        unselectedIcon = Icons.Outlined.GraphicEq,
        testTag = "nav_tab_player",
    ),
    NavTab(
        route = ROUTE_EQ,
        labelRes = R.string.nav_eq,
        selectedIcon = Icons.Filled.Tune,
        unselectedIcon = Icons.Outlined.Tune,
        testTag = "nav_tab_eq",
    ),
    NavTab(
        route = ROUTE_INSPECTOR,
        labelRes = R.string.nav_diagnostics,
        selectedIcon = Icons.Filled.Usb,
        unselectedIcon = Icons.Outlined.Usb,
        testTag = "nav_tab_inspector",
    ),
)

@Composable
fun DirectAmpApp(
    viewModel: MainViewModel = viewModel(),
) {
    val context = LocalContext.current
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: ROUTE_BOOST

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val dspState by viewModel.dspState.collectAsStateWithLifecycle()
    val telemetry by viewModel.telemetry.collectAsStateWithLifecycle()
    val usbDevices by viewModel.usbDevices.collectAsStateWithLifecycle()
    val diagnosticLogs by viewModel.diagnosticLogs.collectAsStateWithLifecycle()
    val playerState by viewModel.playerState.collectAsStateWithLifecycle()
    val activeSessionCount by viewModel.activeSessionCount.collectAsStateWithLifecycle()
    val activePlaybackStreams by viewModel.activePlaybackStreams.collectAsStateWithLifecycle()

    val notificationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { _ ->
        viewModel.setGlobalBoostEnabled(true)
    }

    val toggleBoostWithPermissionCheck: (Boolean) -> Unit = { enabled ->
        if (enabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                viewModel.setGlobalBoostEnabled(true)
            }
        } else {
            viewModel.setGlobalBoostEnabled(enabled)
        }
    }

    val navigateToTab: (String) -> Unit = { route ->
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                if (!useRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                        windowInsets = WindowInsets.navigationBars,
                    ) {
                        NAV_TABS.forEach { tab ->
                            val selected = currentRoute == tab.route
                            val label = stringResource(tab.labelRes)
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateToTab(tab.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = label,
                                    )
                                },
                                label = { Text(text = label, maxLines = 1) },
                                modifier = Modifier.testTag(tab.testTag),
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = CyanSignal,
                                    selectedTextColor = CyanSignal,
                                    indicatorColor = CyanSignal.copy(alpha = 0.16f),
                                ),
                            )
                        }
                    }
                }
            },
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (useRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.statusBarsPadding(),
                    ) {
                        NAV_TABS.forEach { tab ->
                            val selected = currentRoute == tab.route
                            val label = stringResource(tab.labelRes)
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateToTab(tab.route) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = label,
                                    )
                                },
                                label = { Text(text = label, maxLines = 1) },
                                modifier = Modifier.testTag(tab.testTag),
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = CyanSignal,
                                    selectedTextColor = CyanSignal,
                                    indicatorColor = CyanSignal.copy(alpha = 0.16f),
                                ),
                            )
                        }
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = ROUTE_BOOST,
                    modifier = Modifier.weight(1f),
                ) {
                    composable(ROUTE_BOOST) {
                        BoostConsoleScreen(
                            settings = settings,
                            dspState = dspState,
                            telemetry = telemetry,
                            usbDevices = usbDevices,
                            playerState = playerState,
                            activeSessionCount = activeSessionCount,
                            activePlaybackStreams = activePlaybackStreams,
                            onToggleGlobalBoost = toggleBoostWithPermissionCheck,
                            onPreampGainChange = viewModel::setPreampGainDb,
                            onApplyPreset = viewModel::applyPreset,
                            onMediaVolumeChange = viewModel::setMediaVolume,
                            onRefreshScan = viewModel::refreshRoutesAndUsb,
                            onRequestUsbPermission = viewModel::requestUsbPermission,
                            onUnlockUsbHardware = viewModel::unlockUsbHardwareGain,
                        )
                    }
                    composable(ROUTE_PLAYER) {
                        UsbPlayerScreen(
                            settings = settings,
                            playerState = playerState,
                            telemetry = telemetry,
                            onAddTracks = viewModel::addAudioTracks,
                            onRemoveTrack = viewModel::removeTrack,
                            onPlayTrackAt = viewModel::playTrackAt,
                            onTogglePlayPause = viewModel::togglePlayPause,
                            onSeekTo = viewModel::seekTo,
                            onNextTrack = viewModel::nextTrack,
                            onPreviousTrack = viewModel::previousTrack,
                            onToggleBitPerfect = viewModel::setBitPerfectMode,
                            onToggleLowLatency = viewModel::setLowLatencyMode,
                        )
                    }
                    composable(ROUTE_EQ) {
                        EqualizerScreen(
                            settings = settings,
                            onBandChange = viewModel::setEqBand,
                            onResetFlat = viewModel::resetEqFlat,
                            onApplyPreset = viewModel::applyPreset,
                            onLoudnessBoostChange = viewModel::setLoudnessBoostMb,
                            onLimiterEnabledChange = viewModel::setLimiterEnabled,
                            onLimiterThresholdChange = viewModel::setLimiterThresholdDb,
                        )
                    }
                    composable(ROUTE_INSPECTOR) {
                        DiagnosticsScreen(
                            telemetry = telemetry,
                            diagnosticLogs = diagnosticLogs,
                            onRefresh = viewModel::refreshRoutesAndUsb,
                        )
                    }
                }
            }
        }
    }
}
