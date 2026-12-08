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
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state.asStateFlow()

    private var playbackJob: Job? = null
    private var activeTrack: AudioTrack? = null
    private var activeUsbDevice: AudioDeviceInfo? = null
    private var sessionDsp: GlobalDspEngine? = null
    private var latestSettings = AudioSettings()

    @Volatile
    private var pauseRequested = false

    @Volatile
    private var seekTargetMs: Long = -1L

    fun updateSettings(settings: AudioSettings) {
        latestSettings = settings
        if (!_state.value.isBitPerfectActive) {
            sessionDsp?.applySettings(settings, forceEnable = settings.isGlobalBoostEnabled)
        }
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

    private suspend fun streamTrackToAudioTrack(track: AudioTrackItem, trackIndex: Int) {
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

            var audioTrack = buildAudioTrack(sampleRate, channelCount)
            activeTrack = audioTrack
            audioTrack.play()

            val bufferInfo = MediaCodec.BufferInfo()
            var sawInputEos = false
            var sawOutputEos = false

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
                            val pcmBytes = ByteArray(bufferInfo.size)
                            outBuf.get(pcmBytes)

                            val (peakL, peakR) = if (!(_state.value.isBitPerfectActive) && latestSettings.isGlobalBoostEnabled && channelCount == 2) {
                                PcmBoostProcessor.processAndBoostPcm16(
                                    pcm = pcmBytes,
                                    length = pcmBytes.size,
                                    gainDb = latestSettings.preampGainDb,
                                    limiterEnabled = latestSettings.isLimiterEnabled,
                                    limiterThresholdDb = latestSettings.limiterThresholdDb,
                                )
                            } else {
                                computeStereoPeaks(pcmBytes, channelCount)
                            }
                            audioTrack.write(pcmBytes, 0, pcmBytes.size, AudioTrack.WRITE_BLOCKING)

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
                            cleanupTrack()
                            audioTrack = buildAudioTrack(sampleRate, channelCount)
                            activeTrack = audioTrack
                            audioTrack.play()
                        }
                    }
                }
            }

            if (sawOutputEos && coroutineContextIsActive()) {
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
            .coerceAtLeast(4096)
        val bufferSize = if (latestSettings.isLowLatencyMode) minBufSize else minBufSize * 2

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

        if (!bitPerfectApplied) {
            sessionDsp?.releaseEffects()
            sessionDsp = GlobalDspEngine(track.audioSessionId).apply {
                applySettings(latestSettings, forceEnable = latestSettings.isGlobalBoostEnabled)
            }
        } else {
            sessionDsp?.releaseEffects()
            sessionDsp = null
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
        sessionDsp?.releaseEffects()
        sessionDsp = null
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

    private fun computeStereoPeaks(pcm: ByteArray, channelCount: Int): Pair<Float, Float> {
        if (pcm.size < 4) return 0f to 0f
        val isLittleEndian = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN
        var maxL = 0
        var maxR = 0
        val step = (channelCount.coerceAtLeast(1)) * 2
        var i = 0
        while (i + 1 < pcm.size) {
            val lSample = if (isLittleEndian) {
                ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort().toInt()
            } else {
                ((pcm[i].toInt() shl 8) or (pcm[i + 1].toInt() and 0xFF)).toShort().toInt()
            }
            maxL = maxOf(maxL, abs(lSample))
            if (channelCount >= 2 && i + 3 < pcm.size) {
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
