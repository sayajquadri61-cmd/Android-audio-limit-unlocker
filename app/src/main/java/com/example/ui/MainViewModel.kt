package com.example.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.audio.AudioRuntimeController
import com.example.data.AudioSettings
import com.example.data.CastOutputProfile
import com.example.data.DspEngineState
import com.example.data.EqPreset
import com.example.data.PlayerState
import com.example.data.SystemAudioTelemetry
import com.example.data.SystemCastState
import com.example.data.UsbAudioDeviceInfo
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val controller = AudioRuntimeController.getInstance(application)

    val settings: StateFlow<AudioSettings> = controller.settingsRepository.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AudioSettings())

    val dspState: StateFlow<DspEngineState> = controller.globalDsp.state
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), DspEngineState())

    val telemetry: StateFlow<SystemAudioTelemetry> = controller.routeMonitor.telemetry
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SystemAudioTelemetry())

    val usbDevices: StateFlow<List<UsbAudioDeviceInfo>> = controller.usbController.usbDevices
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val diagnosticLogs: StateFlow<List<String>> = controller.usbController.diagnosticLogs
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val playerState: StateFlow<PlayerState> = controller.directPlayer.state
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), PlayerState())

    val activeSessionCount: StateFlow<Int> = controller.activeSessionCount
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val activePlaybackStreams: StateFlow<Int> = controller.activePlaybackStreams
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    val castState: StateFlow<SystemCastState> = controller.systemCastManager.state
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), SystemCastState())

    fun setGlobalBoostEnabled(enabled: Boolean) {
        viewModelScope.launch {
            controller.settingsRepository.setGlobalBoostEnabled(enabled)
        }
    }

    fun setPreampGainDb(gainDb: Float) {
        viewModelScope.launch {
            controller.settingsRepository.setPreampGainDb(gainDb)
        }
    }

    fun setLoudnessBoostMb(boostMb: Int) {
        viewModelScope.launch {
            controller.settingsRepository.setLoudnessBoostMb(boostMb)
        }
    }

    fun setEqBand(index: Int, gainDb: Float) {
        viewModelScope.launch {
            controller.settingsRepository.setEqBand(index, gainDb)
        }
    }

    fun resetEqFlat() {
        viewModelScope.launch {
            controller.settingsRepository.resetEqFlat()
        }
    }

    fun applyPreset(preset: EqPreset) {
        viewModelScope.launch {
            controller.settingsRepository.applyPreset(preset)
        }
    }

    fun setLimiterEnabled(enabled: Boolean) {
        viewModelScope.launch {
            controller.settingsRepository.setLimiterEnabled(enabled)
        }
    }

    fun setLimiterThresholdDb(thresholdDb: Float) {
        viewModelScope.launch {
            controller.settingsRepository.setLimiterThresholdDb(thresholdDb)
        }
    }

    fun setBitPerfectMode(enabled: Boolean) {
        viewModelScope.launch {
            controller.settingsRepository.setBitPerfectMode(enabled)
        }
    }

    fun setLowLatencyMode(enabled: Boolean) {
        viewModelScope.launch {
            controller.settingsRepository.setLowLatencyMode(enabled)
        }
    }

    fun setCompatibilityLoudnessOnly(enabled: Boolean) {
        viewModelScope.launch {
            controller.settingsRepository.setCompatibilityLoudnessOnly(enabled)
        }
    }

    fun setMediaVolume(index: Int) {
        controller.routeMonitor.setMediaVolume(index)
    }

    fun refreshRoutesAndUsb() {
        controller.routeMonitor.refreshTelemetry()
        controller.usbController.refreshDevices(inspectGranted = true)
    }

    fun requestUsbPermission(deviceName: String) {
        controller.usbController.requestPermission(deviceName)
    }

    fun unlockUsbHardwareGain(deviceName: String, allowForceClaim: Boolean = false) {
        controller.usbController.unlockMaxHardwareGain(deviceName, allowForceClaim)
    }

    fun playCalibrationTest() {
        controller.directPlayer.playCalibrationTest()
    }

    fun addAudioTracks(uris: List<Uri>) {
        controller.directPlayer.addTracks(uris)
    }

    fun removeTrack(id: String) {
        controller.directPlayer.removeTrack(id)
    }

    fun playTrackAt(index: Int) {
        controller.directPlayer.playAtIndex(index)
    }

    fun togglePlayPause() {
        controller.directPlayer.togglePlayPause()
    }

    fun seekTo(ms: Long) {
        controller.directPlayer.seekTo(ms)
    }

    fun nextTrack() {
        controller.directPlayer.nextTrack()
    }

    fun previousTrack() {
        controller.directPlayer.previousTrack()
    }

    fun setBrowserForegroundActive(active: Boolean) {
        controller.setBrowserForegroundActive(active)
    }

    fun setCastOutputProfile(profile: CastOutputProfile) {
        viewModelScope.launch {
            controller.settingsRepository.setCastOutputProfile(profile)
        }
    }

    fun setCastPreferExclusiveUsb(prefer: Boolean) {
        viewModelScope.launch {
            controller.settingsRepository.setCastPreferExclusiveUsb(prefer)
        }
    }

    fun setForcePerAppSessionHook(enabled: Boolean) {
        viewModelScope.launch {
            controller.settingsRepository.setForcePerAppSessionHook(enabled)
        }
    }

    fun setCastMutePhoneSpeaker(mute: Boolean) {
        viewModelScope.launch {
            controller.settingsRepository.setCastMutePhoneSpeaker(mute)
        }
    }

    fun startSystemCast(resultCode: Int, data: Intent) {
        controller.startSystemCast(resultCode, data)
    }

    fun stopSystemCast() {
        controller.stopSystemCast()
    }
}
