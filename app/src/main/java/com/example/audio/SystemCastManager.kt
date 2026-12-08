package com.example.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.projection.MediaProjection
import android.os.Build
import android.os.Process
import com.example.data.AudioSettings
import com.example.data.SystemCastState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.roundToInt

/**
 * Low-latency Screen / System Audio Cast engine (UAPP-style):
 * Captures system playback via MediaProjection + AudioPlaybackCaptureConfiguration,
 * upsamples & boosts normal system audio through HiResAudioConverter (up to 24-bit / 96 kHz),
 * and outputs either directly over UAPP Exclusive USB Isochronous URBs or Low-Latency AudioTrack.
 */
class SystemCastManager(
    private val context: Context,
    private val routeMonitor: AudioRouteMonitor,
    private val usbController: UsbDacController,
    private val onCastActiveChanged: (Boolean) -> Unit = {},
) {
    private val _state = MutableStateFlow(SystemCastState())
    val state: StateFlow<SystemCastState> = _state.asStateFlow()

    private val running = AtomicBoolean(false)
    private var captureThread: Thread? = null
    private var activeProjection: MediaProjection? = null

    @Volatile
    private var latestSettings = AudioSettings()

    fun updateSettings(settings: AudioSettings) {
        latestSettings = settings
    }

    fun startCapture(
        projection: MediaProjection,
        onProjectionStoppedBySystem: () -> Unit,
    ) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            _state.update {
                it.copy(
                    isCapturing = false,
                    errorMessage = "System audio capture requires Android 10 (API 29) or newer",
                )
            }
            return
        }

        stopCaptureInternal()

        activeProjection = projection
        projection.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopCaptureInternal()
                onProjectionStoppedBySystem()
            }
        }, null)

        running.set(true)
        onCastActiveChanged(true)

        val settingsSnapshot = latestSettings
        val thread = Thread({
            runCaptureLoop(projection, settingsSnapshot)
        }, "DirectAmp-SysCast")
        captureThread = thread
        thread.start()
    }

    fun stopCapture() {
        stopCaptureInternal()
    }

    private fun stopCaptureInternal() {
        val wasRunning = running.getAndSet(false)
        captureThread?.let { t ->
            try {
                t.join(900)
            } catch (_: InterruptedException) {
            }
        }
        captureThread = null
        try {
            activeProjection?.stop()
        } catch (_: Exception) {
        }
        activeProjection = null
        if (wasRunning) {
            onCastActiveChanged(false)
        }
        _state.update {
            it.copy(
                isCapturing = false,
                isExclusiveUsbActive = false,
                peakLeft = 0f,
                peakRight = 0f,
                pipelineLatencyMs = 0f,
                statusDetail = "Ready — cast system audio through 24-bit/96 kHz Hi-Res converter",
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun runCaptureLoop(projection: MediaProjection, initialSettings: AudioSettings) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)

        var recorder: AudioRecord? = null
        var isoSession: UsbExclusiveIsoSession? = null
        var fallbackTrack: AudioTrack? = null
        val converter = HiResAudioConverter()
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        var savedSpeakerVol: Int? = null

        try {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return

            val captureConfig = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .excludeUid(Process.myUid())
                .build()

            var inRate = 48000
            recorder = buildAudioRecord(captureConfig, 48000)
            if (recorder == null) {
                inRate = 44100
                recorder = buildAudioRecord(captureConfig, 44100)
            }
            if (recorder == null) {
                _state.update {
                    it.copy(
                        isCapturing = false,
                        errorMessage = "Unable to initialize AudioPlaybackCapture on this device",
                        statusDetail = "System audio capture rejected by device HAL",
                    )
                }
                return
            }

            val profile = initialSettings.castOutputProfile
            if (initialSettings.castPreferExclusiveUsb && usbController.hasGrantedAudioUsbDevice()) {
                isoSession = usbController.openExclusiveIsoSession(
                    desiredSampleRateHz = profile.targetSampleRateHz,
                    preferredBitDepth = profile.targetBitDepth,
                    lowLatencyCast = true,
                )
            }

            var outRate: Int
            var outBits: Int
            var latencyMs: Float

            if (isoSession != null) {
                outRate = isoSession.activeSampleRateHz
                outBits = if (isoSession.profile.bitResolution >= 24) 24 else 16
                latencyMs = 18.0f
                if (initialSettings.castMutePhoneSpeaker) {
                    savedSpeakerVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
                }
            } else {
                val trackAndMeta = buildFallbackTrack(
                    desiredRateHz = profile.targetSampleRateHz,
                    desiredBitDepth = profile.targetBitDepth,
                )
                fallbackTrack = trackAndMeta.first
                outRate = trackAndMeta.second.first
                outBits = trackAndMeta.second.second
                latencyMs = trackAndMeta.third
                fallbackTrack.play()
            }

            val status = if (isoSession != null) {
                "LIVE • ${inRate / 1000}k→${outRate / 1000}k ${outBits}-bit • UAPP USB Direct (${isoSession.unlockedGainDb} dB DAC)"
            } else {
                "LIVE • ${inRate / 1000}k→${outRate / 1000}k ${outBits}-bit • Low-Latency HAL Cast"
            }

            _state.update {
                it.copy(
                    isCapturing = true,
                    isExclusiveUsbActive = isoSession != null,
                    inputSampleRateHz = inRate,
                    outputSampleRateHz = outRate,
                    outputBitDepth = outBits,
                    pipelineLatencyMs = latencyMs,
                    statusDetail = status,
                    errorMessage = null,
                )
            }

            // 10ms stereo capture chunk (480 frames @ 48kHz = 1920 bytes) for minimal latency
            val chunkFrames = (inRate / 100).coerceAtLeast(384)
            val captureBytes = chunkFrames * 4
            val readBuf = ByteArray(captureBytes)

            recorder.startRecording()
            var lastUiUpdateMs = 0L

            while (running.get()) {
                val read = recorder.read(readBuf, 0, captureBytes, AudioRecord.READ_BLOCKING)
                if (read <= 0) {
                    if (read < 0) break
                    continue
                }
                val alignedRead = read and 3.inv()
                if (alignedRead <= 0) continue

                val liveSettings = latestSettings
                val gainDb = if (liveSettings.isGlobalBoostEnabled) liveSettings.preampGainDb else 0f

                val converted = converter.convertPcm16Stereo(
                    srcPcm16 = readBuf,
                    srcByteLength = alignedRead,
                    srcRateHz = inRate,
                    dstRateHz = outRate,
                    dstBitDepth = outBits,
                    gainDb = gainDb,
                    limiterEnabled = liveSettings.isLimiterEnabled,
                    limiterThresholdDb = liveSettings.limiterThresholdDb,
                )

                if (converted.byteLength > 0) {
                    val iso = isoSession
                    if (iso != null) {
                        val rc = if (outBits == 24) {
                            NativeUsbAudioBridge.writeIsoPcm24(iso.streamPtr, converted.outBytes, converted.byteLength)
                        } else {
                            NativeUsbAudioBridge.writeIsoPcm16(iso.streamPtr, converted.outBytes, converted.byteLength)
                        }
                        if (rc < 0) {
                            _state.update {
                                it.copy(errorMessage = "USB Direct stream stopped (code $rc)")
                            }
                            break
                        }
                    } else {
                        fallbackTrack?.write(converted.outBytes, 0, converted.byteLength, AudioTrack.WRITE_BLOCKING)
                    }
                }

                val nowMs = System.currentTimeMillis()
                if (nowMs - lastUiUpdateMs >= 66L) {
                    lastUiUpdateMs = nowMs
                    _state.update {
                        it.copy(
                            peakLeft = converted.peakLeft,
                            peakRight = converted.peakRight,
                        )
                    }
                }
            }
        } catch (e: Exception) {
            _state.update {
                it.copy(
                    isCapturing = false,
                    errorMessage = e.message ?: "System audio cast error",
                    statusDetail = "Cast stopped: ${e.message ?: "error"}",
                )
            }
        } finally {
            running.set(false)
            try {
                recorder?.stop()
                recorder?.release()
            } catch (_: Exception) {
            }
            savedSpeakerVol?.let { prev ->
                try {
                    audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, prev, 0)
                } catch (_: Exception) {
                }
            }
            if (isoSession != null) {
                usbController.closeExclusiveIsoSession(isoSession)
            }
            try {
                fallbackTrack?.pause()
                fallbackTrack?.flush()
                fallbackTrack?.release()
            } catch (_: Exception) {
            }
            onCastActiveChanged(false)
            _state.update {
                it.copy(
                    isCapturing = false,
                    isExclusiveUsbActive = false,
                    peakLeft = 0f,
                    peakRight = 0f,
                )
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun buildAudioRecord(config: AudioPlaybackCaptureConfiguration, sampleRate: Int): AudioRecord? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val format = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(sampleRate)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_STEREO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(3840)
        val bufferSize = maxOf(minBuf, (sampleRate / 100) * 4 * 4)

        return try {
            val rec = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(bufferSize)
                .setAudioPlaybackCaptureConfig(config)
                .build()
            if (rec.state == AudioRecord.STATE_INITIALIZED) rec else {
                rec.release()
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun buildFallbackTrack(
        desiredRateHz: Int,
        desiredBitDepth: Int,
    ): Triple<AudioTrack, Pair<Int, Int>, Float> {
        val usbDevice = routeMonitor.findPreferredUsbOutputDevice()
        val candidates = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && desiredBitDepth == 24) {
                add(desiredRateHz to AudioFormat.ENCODING_PCM_24BIT_PACKED)
                if (desiredRateHz != 48000) add(48000 to AudioFormat.ENCODING_PCM_24BIT_PACKED)
            }
            add(desiredRateHz to AudioFormat.ENCODING_PCM_16BIT)
            add(48000 to AudioFormat.ENCODING_PCM_16BIT)
        }.distinct()

        for ((rate, encoding) in candidates) {
            val minBuf = AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_STEREO, encoding)
            if (minBuf <= 0) continue
            val bytesPerFrame = if (encoding == AudioFormat.ENCODING_PCM_24BIT_PACKED) 6 else 4
            // Keep >= 45ms / 2x HAL period headroom so 20ms AudioPlaybackCapture bursts never underrun
            val targetBuf = maxOf(minBuf * 2, (rate / 22) * bytesPerFrame)

            val attrBuilder = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                attrBuilder.setAllowedCapturePolicy(AudioAttributes.ALLOW_CAPTURE_BY_NONE)
            }

            val fmt = AudioFormat.Builder()
                .setSampleRate(rate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .setEncoding(encoding)
                .build()

            val builder = AudioTrack.Builder()
                .setAudioAttributes(attrBuilder.build())
                .setAudioFormat(fmt)
                .setBufferSizeInBytes(targetBuf)
                .setTransferMode(AudioTrack.MODE_STREAM)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && rate <= 48000) {
                builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            }

            try {
                val track = builder.build()
                if (track.state == AudioTrack.STATE_INITIALIZED) {
                    if (usbDevice != null) {
                        track.preferredDevice = usbDevice
                    }
                    val bits = if (encoding == AudioFormat.ENCODING_PCM_24BIT_PACKED) 24 else 16
                    val frames = targetBuf / bytesPerFrame
                    val latencyMs = ((frames * 1000f / rate) * 10f).roundToInt() / 10f
                    return Triple(track, rate to bits, latencyMs)
                }
                track.release()
            } catch (_: Exception) {
            }
        }
        throw IllegalStateException("No low-latency AudioTrack format supported for System Cast")
    }
}
