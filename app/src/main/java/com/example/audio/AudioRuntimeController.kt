package com.example.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.audiofx.AudioEffect
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.example.data.AudioSettings
import com.example.data.AudioSettingsRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Process-scoped coordinator bridging DataStore settings, Global + Per-Session 0-latency HAL DSP,
 * USB DAC Hardware Controller, Audio Route Monitor, and Low-Latency USB Direct Player.
 */
class AudioRuntimeController private constructor(private val appContext: Context) {

    val settingsRepository = AudioSettingsRepository(appContext)
    val routeMonitor = AudioRouteMonitor(appContext)
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    val globalDsp = GlobalDspEngine(sessionId = 0)
    val usbController: UsbDacController = UsbDacController(appContext) {
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        routeMonitor.setMediaVolume(maxVol)
        routeMonitor.refreshTelemetry()
    }
    val directPlayer: UsbDirectPlayer = UsbDirectPlayer(appContext, routeMonitor, usbController) { active ->
        isDirectPlayerActive = active
        reapplySession0Dsp()
    }
    val systemCastManager: SystemCastManager = SystemCastManager(appContext, routeMonitor, usbController) { active ->
        isSystemCastActive = active
        reapplySession0Dsp()
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val externalSessionEngines = ConcurrentHashMap<Int, GlobalDspEngine>()
    private val _activeSessionCount = MutableStateFlow(0)
    val activeSessionCount: StateFlow<Int> = _activeSessionCount.asStateFlow()

    private val _activePlaybackStreams = MutableStateFlow(0)
    val activePlaybackStreams: StateFlow<Int> = _activePlaybackStreams.asStateFlow()

    private val dspLock = Any()

    @Volatile
    private var latestSettings = AudioSettings()

    @Volatile
    private var isDirectPlayerActive = false

    @Volatile
    private var isBrowserForeground = false

    @Volatile
    private var isSystemCastActive = false

    fun setBrowserForegroundActive(active: Boolean) {
        if (isBrowserForeground != active) {
            isBrowserForeground = active
            reapplySession0Dsp()
        }
    }

    fun startSystemCast(resultCode: Int, resultData: Intent) {
        val intent = Intent(appContext, SystemCastService::class.java).apply {
            action = SystemCastService.ACTION_START_CAST
            putExtra(SystemCastService.EXTRA_RESULT_CODE, resultCode)
            putExtra(SystemCastService.EXTRA_RESULT_DATA, resultData)
        }
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                appContext.startForegroundService(intent)
            } else {
                appContext.startService(intent)
            }
        } catch (_: Exception) {
        }
    }

    fun stopSystemCast() {
        systemCastManager.stopCapture()
        val intent = Intent(appContext, SystemCastService::class.java).apply {
            action = SystemCastService.ACTION_STOP_CAST
        }
        try {
            appContext.startService(intent)
        } catch (_: Exception) {
        }
    }

    private fun isSession0Suppressed(): Boolean =
        isDirectPlayerActive || isBrowserForeground || isSystemCastActive

    private fun reapplySession0Dsp() {
        synchronized(dspLock) {
            val suppressSession0 = isSession0Suppressed()
            val effectiveSettings = if (suppressSession0) {
                latestSettings.copy(isGlobalBoostEnabled = false)
            } else {
                latestSettings
            }
            val session0State = globalDsp.applySettings(effectiveSettings)
            val attachPerApp = !suppressSession0 && (
                latestSettings.forcePerAppSessionHook ||
                    session0State.mode == com.example.data.DspEngineMode.RESTRICTED_BY_OEM
                )
            externalSessionEngines.values.forEach { engine ->
                if (attachPerApp) {
                    engine.applySettings(latestSettings)
                } else {
                    engine.releaseEffects()
                }
            }
        }
    }

    private val sessionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val sessionId = intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, AudioEffect.ERROR)
            val pkg = intent.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME) ?: "external app"
            if (sessionId <= 0 || pkg == appContext.packageName) return

            when (intent.action) {
                AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION -> {
                    synchronized(dspLock) {
                        val engine = externalSessionEngines.getOrPut(sessionId) { GlobalDspEngine(sessionId) }
                        val attachPerApp = !isSession0Suppressed() && (
                            latestSettings.forcePerAppSessionHook ||
                                globalDsp.state.value.mode == com.example.data.DspEngineMode.RESTRICTED_BY_OEM
                            )
                        if (attachPerApp) {
                            engine.applySettings(latestSettings)
                        } else {
                            engine.releaseEffects()
                        }
                        _activeSessionCount.value = externalSessionEngines.size
                        usbController.appendLog(
                            if (attachPerApp) "Hooked Direct AUX HAL DSP on $pkg (session #$sessionId)"
                            else "Observed $pkg (session #$sessionId)"
                        )
                    }
                }

                AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION -> {
                    synchronized(dspLock) {
                        externalSessionEngines.remove(sessionId)?.releaseEffects()
                        _activeSessionCount.value = externalSessionEngines.size
                        usbController.appendLog("Detached HAL DSP from $pkg (session #$sessionId)")
                    }
                }
            }
        }
    }

    private val playbackCallback = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>?) {
                _activePlaybackStreams.value = configs?.size ?: 0
            }
        }
    } else null

    init {
        routeMonitor.start()
        usbController.register()
        registerSessionListeners()

        scope.launch {
            settingsRepository.settingsFlow.collectLatest { settings ->
                latestSettings = settings
                reapplySession0Dsp()
                directPlayer.updateSettings(settings)
                systemCastManager.updateSettings(settings)
                syncForegroundService(settings)
            }
        }
    }

    private fun registerSessionListeners() {
        val filter = IntentFilter().apply {
            addAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
            addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
        }
        ContextCompat.registerReceiver(
            appContext,
            sessionReceiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED,
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && playbackCallback != null) {
            audioManager.registerAudioPlaybackCallback(playbackCallback, Handler(Looper.getMainLooper()))
            _activePlaybackStreams.value = audioManager.activePlaybackConfigurations.size
        }
    }

    private fun syncForegroundService(settings: AudioSettings) {
        val shouldRun = settings.isGlobalBoostEnabled || directPlayer.state.value.isPlaying
        val intent = Intent(appContext, AudioEngineService::class.java)
        if (shouldRun) {
            intent.action = AudioEngineService.ACTION_START_OR_UPDATE
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appContext.startForegroundService(intent)
                } else {
                    appContext.startService(intent)
                }
            } catch (_: Exception) {
            }
        } else {
            intent.action = AudioEngineService.ACTION_STOP
            try {
                appContext.startService(intent)
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        @Volatile
        private var instance: AudioRuntimeController? = null

        fun getInstance(context: Context): AudioRuntimeController {
            return instance ?: synchronized(this) {
                instance ?: AudioRuntimeController(context.applicationContext).also { instance = it }
            }
        }
    }
}
