package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioMixerAttributes
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.example.data.OutputRouteInfo
import com.example.data.SystemAudioTelemetry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

class AudioRouteMonitor(context: Context) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val _telemetry = MutableStateFlow(SystemAudioTelemetry())
    val telemetry: StateFlow<SystemAudioTelemetry> = _telemetry.asStateFlow()

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refreshTelemetry()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refreshTelemetry()
        }
    }

    fun start() {
        audioManager.registerAudioDeviceCallback(deviceCallback, Handler(Looper.getMainLooper()))
        refreshTelemetry()
    }

    fun stop() {
        try {
            audioManager.unregisterAudioDeviceCallback(deviceCallback)
        } catch (_: IllegalArgumentException) {
        }
    }

    fun setMediaVolume(index: Int) {
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val clamped = index.coerceIn(0, max)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, clamped, 0)
        refreshTelemetry()
    }

    fun findPreferredUsbOutputDevice(): AudioDeviceInfo? {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        return outputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_USB_HEADSET || it.type == AudioDeviceInfo.TYPE_USB_DEVICE
        }
    }

    fun findBestBitPerfectMixerAttributes(
        usbDevice: AudioDeviceInfo,
        desiredSampleRate: Int,
        desiredChannelMask: Int,
    ): AudioMixerAttributes? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return null
        return try {
            val supported = audioManager.getSupportedMixerAttributes(usbDevice)
            val bitPerfect = supported.filter {
                it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT
            }
            bitPerfect.firstOrNull {
                it.format.sampleRate == desiredSampleRate && it.format.channelMask == desiredChannelMask
            } ?: bitPerfect.firstOrNull()
        } catch (_: Exception) {
            null
        }
    }

    fun applyBitPerfectMixer(usbDevice: AudioDeviceInfo, mixerAttributes: AudioMixerAttributes): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return false
        return try {
            val attr = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .build()
            audioManager.setPreferredMixerAttributes(attr, usbDevice, mixerAttributes)
        } catch (_: Exception) {
            false
        }
    }

    fun clearBitPerfectMixer(usbDevice: AudioDeviceInfo) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return
        try {
            val attr = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .build()
            audioManager.clearPreferredMixerAttributes(attr, usbDevice)
        } catch (_: Exception) {
        }
    }

    fun refreshTelemetry() {
        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val routes = outputs.map { device ->
            val isUsb = device.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                device.type == AudioDeviceInfo.TYPE_USB_DEVICE
            var supportsBitPerfect = false
            var bitPerfectSummary: String? = null
            if (isUsb && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                try {
                    val attrs = audioManager.getSupportedMixerAttributes(device)
                    val bp = attrs.firstOrNull {
                        it.mixerBehavior == AudioMixerAttributes.MIXER_BEHAVIOR_BIT_PERFECT
                    }
                    if (bp != null) {
                        supportsBitPerfect = true
                        bitPerfectSummary = "${bp.format.sampleRate / 1000f}kHz • ${encodingLabel(bp.format.encoding)}"
                    }
                } catch (_: Exception) {
                }
            }

            OutputRouteInfo(
                id = device.id,
                productName = device.productName?.toString()?.takeIf { it.isNotBlank() }
                    ?: deviceTypeLabel(device.type),
                typeLabel = deviceTypeLabel(device.type),
                isUsbAudio = isUsb,
                sampleRates = device.sampleRates.toList().sorted(),
                channelCounts = device.channelCounts.toList().sorted(),
                encodings = device.encodings.map { encodingLabel(it) }.distinct(),
                supportsBitPerfect = supportsBitPerfect,
                bitPerfectFormatSummary = bitPerfectSummary,
            )
        }

        val usbRoute = routes.firstOrNull { it.isUsbAudio }
        val activeRoute = usbRoute
            ?: routes.firstOrNull { it.typeLabel.contains("Wired") || it.typeLabel.contains("Bluetooth") }
            ?: routes.firstOrNull()

        val sampleRate = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE)?.toIntOrNull() ?: 48000
        val framesPerBuffer = audioManager.getProperty(AudioManager.PROPERTY_OUTPUT_FRAMES_PER_BUFFER)?.toIntOrNull() ?: 256
        val latencyMs = ((framesPerBuffer * 1000f / sampleRate.coerceAtLeast(8000)) * 10f).roundToInt() / 10f

        val currentVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val pct = ((currentVol.toFloat() / maxVol) * 100f).roundToInt()

        _telemetry.value = SystemAudioTelemetry(
            outputRoutes = routes,
            activeRouteLabel = activeRoute?.productName ?: "Built-in Output",
            isUsbRouteConnected = usbRoute != null,
            nativeSampleRateHz = sampleRate,
            framesPerBuffer = framesPerBuffer,
            estimatedHalLatencyMs = latencyMs,
            currentMediaVolume = currentVol,
            maxMediaVolume = maxVol,
            volumePercentage = pct,
        )
    }

    private fun deviceTypeLabel(type: Int): String = when (type) {
        AudioDeviceInfo.TYPE_USB_HEADSET -> "USB Headset"
        AudioDeviceInfo.TYPE_USB_DEVICE -> "USB DAC"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired Headset"
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired Headphones"
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth A2DP"
        AudioDeviceInfo.TYPE_BLE_HEADSET -> "LE Audio Headset"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Built-in Speaker"
        AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> "Earpiece"
        AudioDeviceInfo.TYPE_HDMI -> "HDMI"
        else -> "Audio Out ($type)"
    }

    private fun encodingLabel(encoding: Int): String = when (encoding) {
        AudioFormat.ENCODING_PCM_16BIT -> "PCM 16"
        AudioFormat.ENCODING_PCM_24BIT_PACKED -> "PCM 24"
        AudioFormat.ENCODING_PCM_32BIT -> "PCM 32"
        AudioFormat.ENCODING_PCM_FLOAT -> "PCM Float"
        AudioFormat.ENCODING_PCM_8BIT -> "PCM 8"
        else -> "Enc#$encoding"
    }
}
