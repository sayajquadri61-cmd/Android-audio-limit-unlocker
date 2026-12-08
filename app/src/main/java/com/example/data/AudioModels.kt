package com.example.data

import android.net.Uri

val EQ_BAND_FREQUENCIES = listOf(32f, 64f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)
val EQ_BAND_LABELS = listOf("32", "64", "125", "250", "500", "1K", "2K", "4K", "8K", "16K")

data class EqPreset(
    val id: String,
    val name: String,
    val description: String,
    val preampGainDb: Float,
    val bandGainsDb: List<Float>,
    val loudnessBoostMb: Int,
)

val BUILTIN_EQ_PRESETS = listOf(
    EqPreset(
        id = "cloud_iii_unlock",
        name = "Cloud III Unlock",
        description = "Restores ~20% Android USB gain loss with crisp vocal & spatial presence",
        preampGainDb = 6.5f,
        bandGainsDb = listOf(2.0f, 1.5f, 0.5f, 0.0f, 0.5f, 1.5f, 2.5f, 3.0f, 2.0f, 1.0f),
        loudnessBoostMb = 450,
    ),
    EqPreset(
        id = "flat_gain",
        name = "Flat + Pure Gain",
        description = "Uncolored transparent boost with anti-clipping limiter",
        preampGainDb = 8.0f,
        bandGainsDb = List(10) { 0f },
        loudnessBoostMb = 500,
    ),
    EqPreset(
        id = "fps_footsteps",
        name = "FPS Footsteps",
        description = "Tightens sub-bass & elevates 2kHz–8kHz positional cues",
        preampGainDb = 7.0f,
        bandGainsDb = listOf(-2.0f, -1.0f, 0.0f, 0.5f, 1.0f, 2.0f, 4.0f, 4.5f, 3.5f, 1.5f),
        loudnessBoostMb = 400,
    ),
    EqPreset(
        id = "studio_warm",
        name = "Studio Warm",
        description = "Rich low-end weight with smooth treble for long listening",
        preampGainDb = 6.0f,
        bandGainsDb = listOf(3.0f, 2.5f, 1.5f, 0.5f, 0.0f, 0.0f, 0.5f, 1.0f, -0.5f, -1.0f),
        loudnessBoostMb = 350,
    ),
    EqPreset(
        id = "max_headroom",
        name = "Max Headroom",
        description = "High-output +12 dB stage with tight true-peak limiting",
        preampGainDb = 12.0f,
        bandGainsDb = listOf(1.5f, 1.0f, 0.5f, 0.5f, 1.0f, 1.0f, 1.5f, 1.5f, 1.0f, 0.5f),
        loudnessBoostMb = 800,
    ),
)

enum class CastOutputProfile(
    val id: String,
    val label: String,
    val targetSampleRateHz: Int,
    val targetBitDepth: Int,
) {
    HI_RES_24_96("hi_res_24_96", "24-bit / 96 kHz", 96000, 24),
    STUDIO_24_48("studio_24_48", "24-bit / 48 kHz", 48000, 24),
    LOW_LATENCY_16_48("low_lat_16_48", "16-bit / 48 kHz", 48000, 16),
}

data class AudioSettings(
    val isGlobalBoostEnabled: Boolean = false,
    val preampGainDb: Float = 6.5f,
    val loudnessBoostMb: Int = 450,
    val eqBandGainsDb: List<Float> = BUILTIN_EQ_PRESETS.first().bandGainsDb,
    val isLimiterEnabled: Boolean = true,
    val limiterThresholdDb: Float = -1.0f,
    val selectedPresetId: String = BUILTIN_EQ_PRESETS.first().id,
    val isBitPerfectMode: Boolean = true,
    val isLowLatencyMode: Boolean = true,
    val useCompatibilityLoudnessOnly: Boolean = false,
    val castOutputProfile: CastOutputProfile = CastOutputProfile.HI_RES_24_96,
    val castPreferExclusiveUsb: Boolean = true,
    val forcePerAppSessionHook: Boolean = true,
    val castMutePhoneSpeaker: Boolean = false,
)

data class AudioTrackItem(
    val id: String,
    val uri: Uri,
    val title: String,
    val artist: String,
    val mimeType: String,
    val durationMs: Long,
    val sampleRateHz: Int,
    val channelCount: Int,
    val bitrateKbps: Int,
)

enum class DspEngineMode {
    STANDBY,
    ACTIVE_DYNAMICS_HAL,
    ACTIVE_LOUDNESS_FALLBACK,
    RESTRICTED_BY_OEM,
}

data class DspEngineState(
    val mode: DspEngineMode = DspEngineMode.STANDBY,
    val sessionId: Int = 0,
    val appliedPreampDb: Float = 0f,
    val appliedLoudnessMb: Int = 0,
    val limiterActive: Boolean = false,
    val statusDetail: String = "Engine in standby",
)

data class OutputRouteInfo(
    val id: Int,
    val productName: String,
    val typeLabel: String,
    val isUsbAudio: Boolean,
    val sampleRates: List<Int>,
    val channelCounts: List<Int>,
    val encodings: List<String>,
    val supportsBitPerfect: Boolean,
    val bitPerfectFormatSummary: String?,
)

data class UsbFeatureUnitInfo(
    val unitId: Int,
    val acInterfaceNumber: Int,
    val supportsVolumeControl: Boolean,
    val supportsMuteControl: Boolean,
    val channelCount: Int,
    val volumeChannels: List<Int> = emptyList(),
    val isPlaybackPath: Boolean = false,
    val currentGainDb: Float?,
    val minGainDb: Float?,
    val maxGainDb: Float?,
    val stepDb: Float?,
)

data class UsbAudioDeviceInfo(
    val deviceName: String,
    val productName: String,
    val manufacturerName: String,
    val vendorId: Int,
    val productId: Int,
    val hasPermission: Boolean,
    val uacVersion: String,
    val featureUnits: List<UsbFeatureUnitInfo>,
    val supportedSampleRates: List<Int>,
    val maxBitDepth: Int,
    val lastActionStatus: String,
    val isHardwareUnlocked: Boolean,
    val isKernelDriverLocked: Boolean = false,
)

data class PlayerState(
    val queue: List<AudioTrackItem> = emptyList(),
    val currentIndex: Int = -1,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val isBitPerfectActive: Boolean = false,
    val isLowLatencyActive: Boolean = false,
    val outputSampleRateHz: Int = 48000,
    val outputBitDepth: Int = 16,
    val bufferLatencyMs: Float = 0f,
    val peakLeft: Float = 0f,
    val peakRight: Float = 0f,
    val audioSessionId: Int = 0,
    val statusMessage: String = "Ready",
) {
    val currentTrack: AudioTrackItem?
        get() = queue.getOrNull(currentIndex)
}

data class SystemAudioTelemetry(
    val outputRoutes: List<OutputRouteInfo> = emptyList(),
    val activeRouteLabel: String = "Built-in Speaker",
    val isUsbRouteConnected: Boolean = false,
    val nativeSampleRateHz: Int = 48000,
    val framesPerBuffer: Int = 256,
    val estimatedHalLatencyMs: Float = 5.3f,
    val currentMediaVolume: Int = 0,
    val maxMediaVolume: Int = 15,
    val volumePercentage: Int = 0,
)

data class SystemCastState(
    val isCapturing: Boolean = false,
    val isExclusiveUsbActive: Boolean = false,
    val inputSampleRateHz: Int = 48000,
    val outputSampleRateHz: Int = 96000,
    val outputBitDepth: Int = 24,
    val pipelineLatencyMs: Float = 0f,
    val peakLeft: Float = 0f,
    val peakRight: Float = 0f,
    val statusDetail: String = "Ready — cast system audio through 24-bit/96 kHz Hi-Res converter",
    val errorMessage: String? = null,
)
