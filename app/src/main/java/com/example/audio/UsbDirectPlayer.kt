package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import com.example.data.AudioSettings
import com.example.data.AudioTrackItem
import com.example.data.PlayerState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.nio.ByteOrder
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

class UsbDirectPlayer(
    private val context: Context,
    private val routeMonitor: AudioRouteMonitor,
    private val usbController: UsbDacController,
    private val onDirectPlaybackActive: (Boolean) -> Unit = {},
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    private var playbackJob: Job? = null
    private var activeTrack: AudioTrack? = null
    private var activeUsbDevice: AudioDeviceInfo? = null
    private var activeIsoSession: UsbExclusiveIsoSession? = null
    private var latestSettings = AudioSettings()

    @Volatile
    private var pauseRequested = false

    @Volatile
    private var seekTargetMs: Long = -1L

    fun updateSettings(settings: AudioSettings) {
        latestSettings = settings
    }

    fun addTracks(uris: List<Uri>) {
        if (uris.isEmpty()) return
        scope.launch {
            val newItems = uris.mapNotNull { uri -> extractTrackMetadata(uri) }
            if (newItems.isEmpty()) return@launch
            var shouldAutoPlay = false
            _state.update { current ->
                val combined = current.queue + newItems
                shouldAutoPlay = current.currentIndex == -1
                val newIdx = if (current.currentIndex == -1) 0 else current.currentIndex
                current.copy(
                    queue = combined,
                    currentIndex = newIdx,
                    durationMs = if (shouldAutoPlay) newItems.first().durationMs else current.durationMs,
                    statusMessage = "Loaded ${newItems.size} track(s)",
                )
            }
            if (shouldAutoPlay) {
                playAtIndex(0)
            }
        }
    }

    fun removeTrack(id: String) {
        val currentQueue = _state.value.queue
        val removeIdx = currentQueue.indexOfFirst { it.id == id }
        if (removeIdx < 0) return

        val wasCurrent = removeIdx == _state.value.currentIndex
        val updatedQueue = currentQueue.toMutableList().apply { removeAt(removeIdx) }

        if (updatedQueue.isEmpty()) {
            stopPlayback()
            _state.update {
                it.copy(
                    queue = emptyList(),
                    currentIndex = -1,
                    isPlaying = false,
                    positionMs = 0L,
                    durationMs = 0L,
                    peakLeft = 0f,
                    peakRight = 0f,
                    statusMessage = "Queue cleared",
                )
            }
            return
        }

        val nextIdx = when {
            wasCurrent -> removeIdx.coerceAtMost(updatedQueue.lastIndex)
            removeIdx < _state.value.currentIndex -> _state.value.currentIndex - 1
            else -> _state.value.currentIndex
        }
        _state.update { it.copy(queue = updatedQueue, currentIndex = nextIdx) }
        if (wasCurrent) {
            playAtIndex(nextIdx)
        }
    }

    fun playAtIndex(index: Int) {
        val queue = _state.value.queue
        if (index !in queue.indices) return
        pauseRequested = false
        seekTargetMs = -1L
        playbackJob?.cancel()
        cleanupTrack()

        val track = queue[index]
        _state.update {
            it.copy(
                currentIndex = index,
                isPlaying = true,
                positionMs = 0L,
                durationMs = track.durationMs,
                statusMessage = "Initializing low-latency pipeline...",
            )
        }

        playbackJob = scope.launch {
            streamTrackToAudioTrack(track, index)
        }
    }

    fun togglePlayPause() {
        val s = _state.value
        if (s.queue.isEmpty()) return
        if (s.currentIndex !in s.queue.indices) {
            playAtIndex(0)
            return
        }
        if (playbackJob == null || playbackJob?.isActive != true) {
            playAtIndex(s.currentIndex)
            return
        }
        pauseRequested = !pauseRequested
        try {
            if (pauseRequested) {
                activeTrack?.pause()
                _state.update {
                    it.copy(
                        isPlaying = false,
                        peakLeft = 0f,
                        peakRight = 0f,
                        statusMessage = "Paused",
                    )
                }
            } else {
                activeTrack?.play()
                _state.update { it.copy(isPlaying = true, statusMessage = "Playing") }
            }
        } catch (_: Exception) {
        }
    }

    fun seekTo(positionMs: Long) {
        val duration = _state.value.durationMs
        if (duration <= 0) return
        seekTargetMs = positionMs.coerceIn(0L, duration)
        _state.update { it.copy(positionMs = seekTargetMs) }
    }

    fun nextTrack() {
        val s = _state.value
        if (s.queue.isEmpty()) return
        val next = (s.currentIndex + 1) % s.queue.size
        playAtIndex(next)
    }

    fun previousTrack() {
        val s = _state.value
        if (s.queue.isEmpty()) return
        if (s.positionMs > 3000L) {
            seekTo(0L)
        } else {
            val prev = if (s.currentIndex - 1 < 0) s.queue.lastIndex else s.currentIndex - 1
            playAtIndex(prev)
        }
    }

    fun stopPlayback() {
        pauseRequested = false
        playbackJob?.cancel()
        playbackJob = null
        cleanupTrack()
        _state.update {
            it.copy(
                isPlaying = false,
                positionMs = 0L,
                peakLeft = 0f,
                peakRight = 0f,
                isBitPerfectActive = false,
                statusMessage = "Stopped",
            )
        }
    }

    /**
     * Synthesizes a clean 3.5s warm stereo A4-major reference tone directly through
     * the Low-Latency / Bit-Perfect USB AudioTrack so users can test USB DAC output immediately.
     */
    fun playCalibrationTest() {
        pauseRequested = false
        seekTargetMs = -1L
        playbackJob?.cancel()
        cleanupTrack()

        val dacRates = usbController.usbDevices.value
            .firstOrNull { it.hasPermission }
            ?.supportedSampleRates
            .orEmpty()
        val sampleRate = if (latestSettings.isBitPerfectMode && 96000 in dacRates) 96000 else 48000
        val durationMs = 3500L
        _state.update {
            it.copy(
                isPlaying = true,
                positionMs = 0L,
                durationMs = durationMs,
                statusMessage = "Playing USB DAC reference check...",
            )
        }

        playbackJob = scope.launch {
            onDirectPlaybackActive(true)
            try {
                val isoSession = if (latestSettings.isBitPerfectMode && usbController.hasGrantedAudioUsbDevice()) {
                    usbController.openExclusiveIsoSession(sampleRate)
                } else null
                activeIsoSession = isoSession

                val track = if (isoSession == null) buildAudioTrack(sampleRate, 2) else null
                activeTrack = track
                track?.play()

                if (isoSession != null) {
                    _state.update {
                        it.copy(
                            isBitPerfectActive = true,
                            isLowLatencyActive = true,
                            outputSampleRateHz = isoSession.activeSampleRateHz,
                            outputBitDepth = isoSession.profile.bitResolution,
                            bufferLatencyMs = 8.0f,
                            statusMessage = "UAPP USB Direct (${isoSession.profile.bitResolution}-bit @ ${isoSession.activeSampleRateHz / 1000f}kHz, ${isoSession.unlockedGainDb} dB DAC)",
                        )
                    }
                }

                val targetRate = isoSession?.activeSampleRateHz ?: sampleRate
                val chunkFrames = (targetRate / 50).coerceAtLeast(480) // 20ms
                val pcm = ByteArray(chunkFrames * 4)
                val totalFrames = (targetRate * durationMs / 1000L).toInt()
                var frameCursor = 0
                var lastUiUpdateMs = 0L
                val isLittleEndian = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN

                while (coroutineContextIsActive() && frameCursor < totalFrames) {
                    val framesThisChunk = minOf(chunkFrames, totalFrames - frameCursor)
                    for (f in 0 until framesThisChunk) {
                        val t = (frameCursor + f).toDouble() / targetRate
                        val env = when {
                            frameCursor + f < targetRate / 20 -> (frameCursor + f) / (targetRate / 20.0)
                            totalFrames - (frameCursor + f) < targetRate / 10 -> (totalFrames - (frameCursor + f)) / (targetRate / 10.0)
                            else -> 1.0
                        }
                        val wave = (
                            kotlin.math.sin(2.0 * Math.PI * 220.0 * t) * 0.45 +
                                kotlin.math.sin(2.0 * Math.PI * 330.0 * t) * 0.30 +
                                kotlin.math.sin(2.0 * Math.PI * 440.0 * t) * 0.25
                            ) * 0.22 * env

                        val sample = (wave * 32767.0).roundToInt().coerceIn(-32768, 32767)
                        val idx = f * 4
                        if (isLittleEndian) {
                            pcm[idx] = (sample and 0xFF).toByte()
                            pcm[idx + 1] = ((sample shr 8) and 0xFF).toByte()
                            pcm[idx + 2] = (sample and 0xFF).toByte()
                            pcm[idx + 3] = ((sample shr 8) and 0xFF).toByte()
                        } else {
                            pcm[idx] = ((sample shr 8) and 0xFF).toByte()
                            pcm[idx + 1] = (sample and 0xFF).toByte()
                            pcm[idx + 2] = ((sample shr 8) and 0xFF).toByte()
                            pcm[idx + 3] = (sample and 0xFF).toByte()
                        }
                    }

                    val byteLen = framesThisChunk * 4
                    val applyPcmBoost = latestSettings.isGlobalBoostEnabled
                    val (peakL, peakR) = if (applyPcmBoost) {
                        PcmBoostProcessor.processAndBoostPcm16(
                            pcm = pcm,
                            length = byteLen,
                            gainDb = latestSettings.preampGainDb,
                            limiterEnabled = latestSettings.isLimiterEnabled,
                            limiterThresholdDb = latestSettings.limiterThresholdDb,
                        )
                    } else {
                        computeStereoPeaks(pcm, 2, byteLen)
                    }

                    if (isoSession != null) {
                        NativeUsbAudioBridge.writeIsoPcm16(isoSession.streamPtr, pcm, byteLen)
                    } else {
                        track?.write(pcm, 0, byteLen, AudioTrack.WRITE_BLOCKING)
                    }
                    frameCursor += framesThisChunk
                    val nowMs = System.currentTimeMillis()
                    if (nowMs - lastUiUpdateMs >= 66L) {
                        lastUiUpdateMs = nowMs
                        _state.update {
                            it.copy(
                                positionMs = (frameCursor * 1000L) / targetRate,
                                peakLeft = peakL,
                                peakRight = peakR,
                            )
                        }
                    }
                }

                if (isoSession != null && coroutineContextIsActive()) {
                    NativeUsbAudioBridge.drainIsoStream(isoSession.streamPtr)
                }

                _state.update {
                    it.copy(
                        isPlaying = false,
                        positionMs = 0L,
                        peakLeft = 0f,
                        peakRight = 0f,
                        statusMessage = "Calibration check complete",
                    )
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        isPlaying = false,
                        peakLeft = 0f,
                        peakRight = 0f,
                        statusMessage = "Test tone error: ${e.message}",
                    )
                }
            } finally {
                cleanupTrack()
                onDirectPlaybackActive(false)
            }
        }
    }

    private suspend fun streamTrackToAudioTrack(track: AudioTrackItem, trackIndex: Int) {
        onDirectPlaybackActive(true)
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null

        try {
            extractor.setDataSource(context, track.uri, null)
            var audioTrackIdx = -1
            var inputFormat: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME) ?: ""
                if (mime.startsWith("audio/")) {
                    audioTrackIdx = i
                    inputFormat = fmt
                    break
                }
            }

            if (audioTrackIdx < 0 || inputFormat == null) {
                _state.update { it.copy(isPlaying = false, statusMessage = "No audio stream in file") }
                return
            }

            extractor.selectTrack(audioTrackIdx)
            val mime = inputFormat.getString(MediaFormat.KEY_MIME) ?: "audio/mpeg"
            var sampleRate = inputFormat.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, 48000)
            var channelCount = inputFormat.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, 2)
            val durationUs = if (inputFormat.containsKey(MediaFormat.KEY_DURATION)) {
                inputFormat.getLong(MediaFormat.KEY_DURATION)
            } else {
                track.durationMs * 1000L
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(inputFormat, null, null, 0)
            codec.start()

            var isoSession = if (latestSettings.isBitPerfectMode && usbController.hasGrantedAudioUsbDevice()) {
                usbController.openExclusiveIsoSession(sampleRate)
            } else null
            activeIsoSession = isoSession

            var audioTrack: AudioTrack? = if (isoSession == null) buildAudioTrack(sampleRate, channelCount) else null
            activeTrack = audioTrack
            audioTrack?.play()

            if (isoSession != null) {
                val iso = isoSession
                _state.update {
                    it.copy(
                        isBitPerfectActive = true,
                        isLowLatencyActive = true,
                        outputSampleRateHz = iso.activeSampleRateHz,
                        outputBitDepth = iso.profile.bitResolution,
                        bufferLatencyMs = 8.0f,
                        statusMessage = "UAPP USB Direct (${iso.profile.bitResolution}-bit @ ${iso.activeSampleRateHz / 1000f}kHz, ${iso.unlockedGainDb} dB DAC)",
                    )
                }
            }

            val bufferInfo = MediaCodec.BufferInfo()
            var sawInputEos = false
            var sawOutputEos = false
            var pcmScratch = ByteArray(16384)
            var lastUiUpdateMs = 0L

            while (coroutineContextIsActive() && !sawOutputEos) {
                val requestedSeek = seekTargetMs
                if (requestedSeek >= 0L) {
                    seekTargetMs = -1L
                    extractor.seekTo(requestedSeek * 1000L, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                    codec.flush()
                    activeTrack?.flush()
                    sawInputEos = false
                }

                if (pauseRequested) {
                    Thread.sleep(24)
                    continue
                }

                if (!sawInputEos) {
                    val inIdx = codec.dequeueInputBuffer(5000)
                    if (inIdx >= 0) {
                        val inBuf = codec.getInputBuffer(inIdx)
                        if (inBuf != null) {
                            val sampleSize = extractor.readSampleData(inBuf, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(
                                    inIdx,
                                    0,
                                    0,
                                    0L,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                )
                                sawInputEos = true
                            } else {
                                codec.queueInputBuffer(inIdx, 0, sampleSize, extractor.sampleTime, 0)
                                extractor.advance()
                            }
                        }
                    }
                }

                val outIdx = codec.dequeueOutputBuffer(bufferInfo, 5000)
                when {
                    outIdx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(outIdx)
                        if (outBuf != null && bufferInfo.size > 0) {
                            outBuf.position(bufferInfo.offset)
                            outBuf.limit(bufferInfo.offset + bufferInfo.size)
                            val size = bufferInfo.size
                            if (pcmScratch.size < size) {
                                pcmScratch = ByteArray(size)
                            }
                            outBuf.get(pcmScratch, 0, size)

                            val applyPcmBoost = latestSettings.isGlobalBoostEnabled && channelCount == 2
                            val (peakL, peakR) = if (applyPcmBoost) {
                                PcmBoostProcessor.processAndBoostPcm16(
                                    pcm = pcmScratch,
                                    length = size,
                                    gainDb = latestSettings.preampGainDb,
                                    limiterEnabled = latestSettings.isLimiterEnabled,
                                    limiterThresholdDb = latestSettings.limiterThresholdDb,
                                )
                            } else {
                                computeStereoPeaks(pcmScratch, channelCount, size)
                            }

                            val activeIso = isoSession
                            if (activeIso != null) {
                                val outBytes = if (sampleRate != activeIso.activeSampleRateHz) {
                                    PcmBoostProcessor.resamplePcm16(
                                        src = pcmScratch,
                                        srcLength = size,
                                        srcRate = sampleRate,
                                        dstRate = activeIso.activeSampleRateHz,
                                        channels = channelCount,
                                    )
                                } else pcmScratch
                                val outLen = if (sampleRate != activeIso.activeSampleRateHz) outBytes.size else size
                                NativeUsbAudioBridge.writeIsoPcm16(activeIso.streamPtr, outBytes, outLen)
                            } else {
                                audioTrack?.write(pcmScratch, 0, size, AudioTrack.WRITE_BLOCKING)
                            }

                            val nowMs = System.currentTimeMillis()
                            if (nowMs - lastUiUpdateMs >= 66L) {
                                lastUiUpdateMs = nowMs
                                val posMs = (bufferInfo.presentationTimeUs / 1000L)
                                    .coerceIn(0L, (durationUs / 1000L).coerceAtLeast(track.durationMs))
                                _state.update {
                                    it.copy(
                                        positionMs = posMs,
                                        durationMs = (durationUs / 1000L).coerceAtLeast(track.durationMs),
                                        peakLeft = peakL,
                                        peakRight = peakR,
                                    )
                                }
                            }
                        }
                        codec.releaseOutputBuffer(outIdx, false)
                        if ((bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            sawOutputEos = true
                        }
                    }

                    outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        val newFormat = codec.outputFormat
                        val newRate = newFormat.getIntegerOrDefault(MediaFormat.KEY_SAMPLE_RATE, sampleRate)
                        val newCh = newFormat.getIntegerOrDefault(MediaFormat.KEY_CHANNEL_COUNT, channelCount)
                        if (newRate != sampleRate || newCh != channelCount) {
                            sampleRate = newRate
                            channelCount = newCh
                            if (isoSession == null) {
                                cleanupTrack()
                                audioTrack = buildAudioTrack(sampleRate, channelCount)
                                activeTrack = audioTrack
                                audioTrack?.play()
                            }
                        }
                    }
                }
            }

            if (sawOutputEos && coroutineContextIsActive()) {
                isoSession?.let { NativeUsbAudioBridge.drainIsoStream(it.streamPtr) }
                val queue = _state.value.queue
                if (queue.size > 1) {
                    val next = (trackIndex + 1) % queue.size
                    scope.launch { playAtIndex(next) }
                } else {
                    _state.update {
                        it.copy(
                            isPlaying = false,
                            positionMs = 0L,
                            peakLeft = 0f,
                            peakRight = 0f,
                            statusMessage = "Playback finished",
                        )
                    }
                }
            }
        } catch (e: Exception) {
            if (coroutineContextIsActive()) {
                _state.update {
                    it.copy(
                        isPlaying = false,
                        peakLeft = 0f,
                        peakRight = 0f,
                        statusMessage = "Playback error: ${e.message ?: "unsupported format"}",
                    )
                }
            }
        } finally {
            try {
                codec?.stop()
                codec?.release()
            } catch (_: Exception) {
            }
            try {
                extractor.release()
            } catch (_: Exception) {
            }
            cleanupTrack()
            onDirectPlaybackActive(false)
        }
    }

    private fun buildAudioTrack(sampleRateHz: Int, channelCount: Int): AudioTrack {
        val channelMask = if (channelCount <= 1) {
            AudioFormat.CHANNEL_OUT_MONO
        } else {
            AudioFormat.CHANNEL_OUT_STEREO
        }
        val encoding = AudioFormat.ENCODING_PCM_16BIT

        val usbDevice = routeMonitor.findPreferredUsbOutputDevice()
        activeUsbDevice = usbDevice

        var bitPerfectApplied = false
        if (usbDevice != null && latestSettings.isBitPerfectMode) {
            val mixerAttr = routeMonitor.findBestBitPerfectMixerAttributes(
                usbDevice = usbDevice,
                desiredSampleRate = sampleRateHz,
                desiredChannelMask = channelMask,
            )
            if (mixerAttr != null) {
                bitPerfectApplied = routeMonitor.applyBitPerfectMixer(usbDevice, mixerAttr)
            }
        }

        val minBufSize = AudioTrack.getMinBufferSize(sampleRateHz, channelMask, encoding)
            .coerceAtLeast(8192)
        val bufferSize = if (latestSettings.isLowLatencyMode) minBufSize * 2 else minBufSize * 4

        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build()

        val format = AudioFormat.Builder()
            .setSampleRate(sampleRateHz)
            .setChannelMask(channelMask)
            .setEncoding(encoding)
            .build()

        val builder = AudioTrack.Builder()
            .setAudioAttributes(attributes)
            .setAudioFormat(format)
            .setBufferSizeInBytes(bufferSize)
            .setTransferMode(AudioTrack.MODE_STREAM)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && latestSettings.isLowLatencyMode) {
            builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
        }

        val track = builder.build()
        if (usbDevice != null) {
            track.preferredDevice = usbDevice
        }

        val bytesPerFrame = 2 * channelCount.coerceAtLeast(1)
        val bufferFrames = bufferSize / bytesPerFrame
        val latencyMs = ((bufferFrames * 1000f / sampleRateHz.coerceAtLeast(8000)) * 10f).roundToInt() / 10f

        val status = when {
            bitPerfectApplied -> "Bit-Perfect USB Direct (${usbDevice?.productName ?: "USB DAC"})"
            usbDevice != null && latestSettings.isLowLatencyMode ->
                "Low-Latency USB AudioTrack (${usbDevice.productName ?: "USB DAC"})"
            latestSettings.isLowLatencyMode -> "Low-Latency AudioTrack active"
            else -> "Standard AudioTrack active"
        }

        _state.update {
            it.copy(
                isBitPerfectActive = bitPerfectApplied,
                isLowLatencyActive = latestSettings.isLowLatencyMode,
                outputSampleRateHz = sampleRateHz,
                outputBitDepth = 16,
                bufferLatencyMs = latencyMs,
                audioSessionId = track.audioSessionId,
                statusMessage = status,
            )
        }
        return track
    }

    private fun cleanupTrack() {
        usbController.closeExclusiveIsoSession(activeIsoSession)
        activeIsoSession = null
        activeUsbDevice?.let { routeMonitor.clearBitPerfectMixer(it) }
        activeUsbDevice = null
        try {
            activeTrack?.pause()
            activeTrack?.flush()
            activeTrack?.release()
        } catch (_: Exception) {
        }
        activeTrack = null
    }

    private fun computeStereoPeaks(pcm: ByteArray, channelCount: Int, length: Int = pcm.size): Pair<Float, Float> {
        if (length < 4) return 0f to 0f
        val isLittleEndian = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN
        var maxL = 0
        var maxR = 0
        val step = (channelCount.coerceAtLeast(1)) * 2
        var i = 0
        while (i + 1 < length) {
            val lSample = if (isLittleEndian) {
                ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort().toInt()
            } else {
                ((pcm[i].toInt() shl 8) or (pcm[i + 1].toInt() and 0xFF)).toShort().toInt()
            }
            maxL = maxOf(maxL, abs(lSample))
            if (channelCount >= 2 && i + 3 < length) {
                val rSample = if (isLittleEndian) {
                    ((pcm[i + 3].toInt() shl 8) or (pcm[i + 2].toInt() and 0xFF)).toShort().toInt()
                } else {
                    ((pcm[i + 2].toInt() shl 8) or (pcm[i + 3].toInt() and 0xFF)).toShort().toInt()
                }
                maxR = maxOf(maxR, abs(rSample))
            } else {
                maxR = maxL
            }
            i += step * 4 // subsample for minimal CPU overhead
        }
        return (maxL / 32768f).coerceIn(0f, 1f) to (maxR / 32768f).coerceIn(0f, 1f)
    }

    private fun extractTrackMetadata(uri: Uri): AudioTrackItem? {
        val mmr = MediaMetadataRetriever()
        return try {
            mmr.setDataSource(context, uri)
            val title = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE)
                ?.takeIf { it.isNotBlank() }
                ?: queryDisplayName(uri)
                ?: "Audio Track"
            val artist = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST)
                ?.takeIf { it.isNotBlank() }
                ?: "Local Audio"
            val durationMs = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L
            val bitrate = (mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)
                ?.toIntOrNull() ?: 0) / 1000
            val sampleRate = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_SAMPLERATE)?.toIntOrNull() ?: 48000
            } else {
                48000
            }
            val mime = context.contentResolver.getType(uri) ?: "audio/*"

            AudioTrackItem(
                id = UUID.randomUUID().toString(),
                uri = uri,
                title = title,
                artist = artist,
                mimeType = mime,
                durationMs = durationMs,
                sampleRateHz = sampleRate,
                channelCount = 2,
                bitrateKbps = bitrate,
            )
        } catch (_: Exception) {
            null
        } finally {
            try {
                mmr.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun queryDisplayName(uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0)?.substringBeforeLast('.') else null
                }
        } catch (_: Exception) {
            null
        }
    }

    private fun MediaFormat.getIntegerOrDefault(key: String, default: Int): Int {
        return if (containsKey(key)) getInteger(key) else default
    }

    private suspend fun coroutineContextIsActive(): Boolean = kotlinx.coroutines.currentCoroutineContext().isActive
}
