package com.example.ui

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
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
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.Public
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
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import com.example.audio.WebAudioBoostScript
import com.example.ui.screens.BoostConsoleScreen
import com.example.ui.screens.BrowserPlayerScreen
import com.example.ui.screens.DiagnosticsScreen
import com.example.ui.screens.EqualizerScreen
import com.example.ui.screens.UsbPlayerScreen
import com.example.ui.theme.CyanSignal
import kotlinx.coroutines.delay

const val ROUTE_BOOST = "boost_console"
const val ROUTE_BROWSER = "browser_player"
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
        route = ROUTE_BROWSER,
        labelRes = R.string.nav_browser,
        selectedIcon = Icons.Filled.Public,
        unselectedIcon = Icons.Outlined.Public,
        testTag = "nav_tab_browser",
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

@SuppressLint("SetJavaScriptEnabled")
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
    val castState by viewModel.castState.collectAsStateWithLifecycle()
    val activeSessionCount by viewModel.activeSessionCount.collectAsStateWithLifecycle()
    val activePlaybackStreams by viewModel.activePlaybackStreams.collectAsStateWithLifecycle()

    val latestSettings by rememberUpdatedState(settings)
    var browserUrl by remember { mutableStateOf("https://m.youtube.com") }
    var browserProgress by remember { mutableIntStateOf(0) }
    var canGoBack by remember { mutableStateOf(false) }
    var canGoForward by remember { mutableStateOf(false) }
    var hookedMediaCount by remember { mutableIntStateOf(0) }

    val syncWebAudio: (WebView) -> Unit = remember {
        { wv ->
            wv.evaluateJavascript(
                WebAudioBoostScript.buildAttachAndSyncScript(
                    settings = latestSettings,
                    applyGainBoost = true,
                    applyEqBoost = true,
                ),
            ) { result ->
                val count = result?.toIntOrNull()
                if (count != null && count >= 0) {
                    hookedMediaCount = count
                }
            }
        }
    }

    var browserActivated by remember { mutableStateOf(false) }
    var webViewInitRetryToken by remember { mutableIntStateOf(0) }
    var webViewError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(currentRoute) {
        val isBrowser = currentRoute == ROUTE_BROWSER
        if (isBrowser) {
            browserActivated = true
        }
        viewModel.setBrowserForegroundActive(isBrowser)
    }

    // Lazily create a single persistent WebView only after the user opens the Browser tab,
    // avoiding Chromium GPU/rendernode probing at app launch while keeping playback alive across tab switches.
    val browserWebView = remember(context, browserActivated, webViewInitRetryToken) {
        if (!browserActivated) {
            null
        } else {
            runCatching {
                webViewError = null
                WebView(context).apply {
                    this.settings.apply {
                        javaScriptEnabled = true
                        domStorageEnabled = true
                        mediaPlaybackRequiresUserGesture = false
                        mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                        useWideViewPort = true
                        loadWithOverviewMode = true
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onProgressChanged(view: WebView?, newProgress: Int) {
                            browserProgress = newProgress
                            if (newProgress == 100 && view != null) {
                                syncWebAudio(view)
                            }
                        }
                    }
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                            val url = request?.url?.toString() ?: return false
                            return !(url.startsWith("http://") || url.startsWith("https://"))
                        }

                        override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                            if (url != null) browserUrl = url
                            canGoBack = view?.canGoBack() ?: false
                            canGoForward = view?.canGoForward() ?: false
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            if (url != null) browserUrl = url
                            canGoBack = view?.canGoBack() ?: false
                            canGoForward = view?.canGoForward() ?: false
                            if (view != null) syncWebAudio(view)
                        }
                    }
                    loadUrl(browserUrl)
                }
            }.getOrElse { error ->
                webViewError = error.localizedMessage ?: "WebView unavailable on this device"
                null
            }
        }
    }

    DisposableEffect(browserWebView) {
        onDispose {
            browserWebView?.stopLoading()
            browserWebView?.destroy()
        }
    }

    // Sync Gain/EQ/Limiter changes immediately into the live WebView audio graph
    LaunchedEffect(settings, browserWebView) {
        val wv = browserWebView ?: return@LaunchedEffect
        syncWebAudio(wv)
    }

    // Periodically detect dynamically spawned <video> elements only while Browser tab is visible
    LaunchedEffect(browserWebView, currentRoute) {
        val wv = browserWebView ?: return@LaunchedEffect
        if (currentRoute != ROUTE_BROWSER) return@LaunchedEffect
        while (true) {
            delay(1800L)
            syncWebAudio(wv)
        }
    }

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

    val mediaProjectionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            viewModel.startSystemCast(result.resultCode, data)
        }
    }

    val launchMediaProjectionCapture: () -> Unit = {
        val mpm = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjectionLauncher.launch(mpm.createScreenCaptureIntent())
    }

    val recordAudioLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (granted) {
            launchMediaProjectionCapture()
        }
    }

    val toggleSystemCastWithPermissions: () -> Unit = {
        if (castState.isCapturing) {
            viewModel.stopSystemCast()
        } else {
            val hasRecordPerm = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.RECORD_AUDIO,
            ) == PackageManager.PERMISSION_GRANTED
            if (hasRecordPerm) {
                launchMediaProjectionCapture()
            } else {
                recordAudioLauncher.launch(Manifest.permission.RECORD_AUDIO)
            }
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
                            castState = castState,
                            activeSessionCount = activeSessionCount,
                            activePlaybackStreams = activePlaybackStreams,
                            onToggleGlobalBoost = toggleBoostWithPermissionCheck,
                            onPreampGainChange = viewModel::setPreampGainDb,
                            onApplyPreset = viewModel::applyPreset,
                            onMediaVolumeChange = viewModel::setMediaVolume,
                            onRefreshScan = viewModel::refreshRoutesAndUsb,
                            onRequestUsbPermission = viewModel::requestUsbPermission,
                            onUnlockUsbHardware = viewModel::unlockUsbHardwareGain,
                            onTestAudioOutput = viewModel::playCalibrationTest,
                            onToggleCompatibilityMode = viewModel::setCompatibilityLoudnessOnly,
                            onToggleSystemCast = toggleSystemCastWithPermissions,
                            onSelectCastProfile = viewModel::setCastOutputProfile,
                            onToggleCastPreferExclusiveUsb = viewModel::setCastPreferExclusiveUsb,
                            onToggleForcePerAppHook = viewModel::setForcePerAppSessionHook,
                            onToggleCastMuteSpeaker = viewModel::setCastMutePhoneSpeaker,
                        )
                    }
                    composable(ROUTE_BROWSER) {
                        BrowserPlayerScreen(
                            webView = browserWebView,
                            webViewError = webViewError,
                            currentUrl = browserUrl,
                            pageProgress = browserProgress,
                            canGoBack = canGoBack,
                            canGoForward = canGoForward,
                            hookedMediaCount = hookedMediaCount,
                            settings = settings,
                            onNavigateUrl = { newUrl ->
                                browserUrl = newUrl
                                browserWebView?.loadUrl(newUrl)
                            },
                            onToggleBoost = toggleBoostWithPermissionCheck,
                            onResyncAudio = { browserWebView?.let(syncWebAudio) },
                            onRetryInit = { webViewInitRetryToken++ },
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
