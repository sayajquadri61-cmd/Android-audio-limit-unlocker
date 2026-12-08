package com.example.audio

import com.example.data.UsbFeatureUnitInfo
import kotlin.math.roundToInt

data class UsbAudioStreamProfile(
    val interfaceNumber: Int,
    val altSetting: Int,
    val endpointAddress: Int,
    val maxPacketSize: Int,
    val interval: Int,
    val channels: Int,
    val subslotBytes: Int,
    val bitResolution: Int,
    val sampleRates: List<Int>,
    val terminalLink: Int,
    val clockSourceId: Int,
    val supportsEpRateControl: Boolean,
)

data class ParsedUacDescriptors(
    val uacVersion: String,
    val isUac2: Boolean,
    val featureUnits: List<UsbFeatureUnitInfo>,
    val supportedSampleRates: List<Int>,
    val maxBitDepth: Int,
    val streamProfiles: List<UsbAudioStreamProfile> = emptyList(),
    val clockSourceIds: List<Int> = emptyList(),
    val acInterfaceNumbers: List<Int> = emptyList(),
)

/**
 * Pure Kotlin parser for USB Audio Class (UAC1 & UAC2) configuration descriptors.
 * Extracts Feature Units (with Playback path tracing), Clock Sources, and
 * AudioStreaming Isochronous OUT endpoint profiles for UAPP-style direct USB playback.
 */
object UacDescriptorParser {

    private const val DESC_INTERFACE = 0x04
    private const val DESC_ENDPOINT = 0x05
    private const val DESC_CS_INTERFACE = 0x24
    private const val DESC_CS_ENDPOINT = 0x25

    private const val USB_CLASS_AUDIO = 0x01
    private const val SUBCLASS_AUDIO_CONTROL = 0x01
    private const val SUBCLASS_AUDIO_STREAMING = 0x02

    private const val AC_HEADER = 0x01
    private const val AC_INPUT_TERMINAL = 0x02
    private const val AC_OUTPUT_TERMINAL = 0x03
    private const val AC_MIXER_UNIT = 0x04
    private const val AC_SELECTOR_UNIT = 0x05
    private const val AC_FEATURE_UNIT = 0x06
    private const val AC_CLOCK_SOURCE = 0x0A

    private const val AS_GENERAL = 0x01
    private const val AS_FORMAT_TYPE = 0x02

    private data class OutputTerminalNode(
        val terminalId: Int,
        val terminalType: Int,
        val sourceId: Int,
    )

    private data class RawFeatureUnitNode(
        val unitId: Int,
        val sourceId: Int,
        val acInterfaceNumber: Int,
        val supportsMute: Boolean,
        val supportsVolume: Boolean,
        val volumeChannels: List<Int>,
        val channelCount: Int,
    )

    private class PendingAltProfile {
        var interfaceNumber: Int = -1
        var altSetting: Int = 0
        var isAudioStreaming: Boolean = false
        var terminalLink: Int = 0
        var isPcm: Boolean = true
        var channels: Int = 2
        var subslotBytes: Int = 2
        var bitResolution: Int = 16
        val sampleRates = linkedSetOf<Int>()
        var outEpAddress: Int = -1
        var outEpMaxPacketSize: Int = 0
        var outEpInterval: Int = 1
        var supportsEpRateControl: Boolean = false

        fun reset(intfNum: Int, alt: Int, isStreaming: Boolean) {
            interfaceNumber = intfNum
            altSetting = alt
            isAudioStreaming = isStreaming
            terminalLink = 0
            isPcm = true
            channels = 2
            subslotBytes = 2
            bitResolution = 16
            sampleRates.clear()
            outEpAddress = -1
            outEpMaxPacketSize = 0
            outEpInterval = 1
            supportsEpRateControl = false
        }
    }

    fun parse(rawDescriptors: ByteArray?): ParsedUacDescriptors {
        if (rawDescriptors == null || rawDescriptors.isEmpty()) {
            return ParsedUacDescriptors(
                uacVersion = "Unknown",
                isUac2 = false,
                featureUnits = emptyList(),
                supportedSampleRates = emptyList(),
                maxBitDepth = 16,
            )
        }

        var currentInterfaceClass = -1
        var currentInterfaceSubClass = -1
        var currentInterfaceNumber = -1
        var isUac2 = false
        var uacVersion = "UAC1"

        val outputTerminals = mutableListOf<OutputTerminalNode>()
        val sourceGraph = mutableMapOf<Int, List<Int>>()
        val rawFeatureUnits = mutableListOf<RawFeatureUnitNode>()
        val usbStreamingInputTerminals = mutableSetOf<Int>()
        val inputTerminalClocks = mutableMapOf<Int, Int>()
        val clockSourceIds = linkedSetOf<Int>()
        val acInterfaceNumbers = linkedSetOf<Int>()
        val sampleRates = linkedSetOf<Int>()
        val streamProfiles = mutableListOf<UsbAudioStreamProfile>()
        var maxBitDepth = 16

        val pendingAlt = PendingAltProfile()

        fun flushPendingAlt() {
            if (pendingAlt.isAudioStreaming &&
                pendingAlt.outEpAddress >= 0 &&
                pendingAlt.outEpMaxPacketSize > 0 &&
                pendingAlt.isPcm &&
                pendingAlt.subslotBytes in 2..4
            ) {
                val clockId = inputTerminalClocks[pendingAlt.terminalLink]
                    ?: clockSourceIds.firstOrNull()
                    ?: 0
                streamProfiles.add(
                    UsbAudioStreamProfile(
                        interfaceNumber = pendingAlt.interfaceNumber,
                        altSetting = pendingAlt.altSetting,
                        endpointAddress = pendingAlt.outEpAddress,
                        maxPacketSize = pendingAlt.outEpMaxPacketSize,
                        interval = pendingAlt.outEpInterval,
                        channels = pendingAlt.channels.coerceIn(1, 2),
                        subslotBytes = pendingAlt.subslotBytes,
                        bitResolution = pendingAlt.bitResolution,
                        sampleRates = pendingAlt.sampleRates.toList().sorted(),
                        terminalLink = pendingAlt.terminalLink,
                        clockSourceId = clockId,
                        supportsEpRateControl = pendingAlt.supportsEpRateControl,
                    )
                )
            }
        }

        var offset = 0
        while (offset + 2 <= rawDescriptors.size) {
            val length = rawDescriptors[offset].toInt() and 0xFF
            if (length < 2 || offset + length > rawDescriptors.size) break
            val type = rawDescriptors[offset + 1].toInt() and 0xFF

            if (type == DESC_INTERFACE && length >= 9) {
                flushPendingAlt()
                currentInterfaceNumber = rawDescriptors[offset + 2].toInt() and 0xFF
                val altSetting = rawDescriptors[offset + 3].toInt() and 0xFF
                currentInterfaceClass = rawDescriptors[offset + 5].toInt() and 0xFF
                currentInterfaceSubClass = rawDescriptors[offset + 6].toInt() and 0xFF

                if (currentInterfaceClass == USB_CLASS_AUDIO && currentInterfaceSubClass == SUBCLASS_AUDIO_CONTROL) {
                    acInterfaceNumbers.add(currentInterfaceNumber)
                }
                pendingAlt.reset(
                    intfNum = currentInterfaceNumber,
                    alt = altSetting,
                    isStreaming = (currentInterfaceClass == USB_CLASS_AUDIO &&
                        currentInterfaceSubClass == SUBCLASS_AUDIO_STREAMING),
                )
            } else if (type == DESC_ENDPOINT && length >= 7 &&
                currentInterfaceClass == USB_CLASS_AUDIO &&
                currentInterfaceSubClass == SUBCLASS_AUDIO_STREAMING
            ) {
                val epAddr = rawDescriptors[offset + 2].toInt() and 0xFF
                val attrs = rawDescriptors[offset + 3].toInt() and 0xFF
                val isOut = (epAddr and 0x80) == 0
                val isIso = (attrs and 0x03) == 1
                if (isOut && isIso) {
                    pendingAlt.outEpAddress = epAddr
                    pendingAlt.outEpMaxPacketSize = read16BitLe(rawDescriptors, offset + 4) and 0x07FF
                    pendingAlt.outEpInterval = (rawDescriptors[offset + 6].toInt() and 0xFF).coerceAtLeast(1)
                }
            } else if (type == DESC_CS_ENDPOINT && length >= 4 &&
                currentInterfaceClass == USB_CLASS_AUDIO &&
                currentInterfaceSubClass == SUBCLASS_AUDIO_STREAMING
            ) {
                val subType = rawDescriptors[offset + 2].toInt() and 0xFF
                if (subType == 0x01) {
                    val attrs = rawDescriptors[offset + 3].toInt() and 0xFF
                    if (!isUac2 && (attrs and 0x01) != 0) {
                        pendingAlt.supportsEpRateControl = true
                    }
                }
            } else if (type == DESC_CS_INTERFACE && currentInterfaceClass == USB_CLASS_AUDIO && length >= 3) {
                val subType = rawDescriptors[offset + 2].toInt() and 0xFF

                if (currentInterfaceSubClass == SUBCLASS_AUDIO_CONTROL) {
                    when (subType) {
                        AC_HEADER -> {
                            if (length >= 5) {
                                val bcd = read16BitLe(rawDescriptors, offset + 3)
                                isUac2 = bcd >= 0x0200
                                uacVersion = if (isUac2) "UAC 2.0" else "UAC 1.0"
                            }
                        }

                        AC_INPUT_TERMINAL -> {
                            if (length >= 8) {
                                val id = rawDescriptors[offset + 3].toInt() and 0xFF
                                val termType = read16BitLe(rawDescriptors, offset + 4)
                                if (termType == 0x0101) {
                                    usbStreamingInputTerminals.add(id)
                                }
                                if (isUac2 && length >= 8) {
                                    val cSourceId = rawDescriptors[offset + 7].toInt() and 0xFF
                                    if (cSourceId > 0) inputTerminalClocks[id] = cSourceId
                                }
                            }
                        }

                        AC_OUTPUT_TERMINAL -> {
                            if (!isUac2 && length >= 9) {
                                val id = rawDescriptors[offset + 3].toInt() and 0xFF
                                val termType = read16BitLe(rawDescriptors, offset + 4)
                                val srcId = rawDescriptors[offset + 7].toInt() and 0xFF
                                outputTerminals.add(OutputTerminalNode(id, termType, srcId))
                                sourceGraph[id] = listOf(srcId)
                            } else if (isUac2 && length >= 12) {
                                val id = rawDescriptors[offset + 3].toInt() and 0xFF
                                val termType = read16BitLe(rawDescriptors, offset + 4)
                                val srcId = rawDescriptors[offset + 7].toInt() and 0xFF
                                outputTerminals.add(OutputTerminalNode(id, termType, srcId))
                                sourceGraph[id] = listOf(srcId)
                            }
                        }

                        AC_CLOCK_SOURCE -> {
                            if (isUac2 && length >= 8) {
                                val clockId = rawDescriptors[offset + 3].toInt() and 0xFF
                                clockSourceIds.add(clockId)
                            }
                        }

                        AC_MIXER_UNIT, AC_SELECTOR_UNIT -> {
                            if (length >= 6) {
                                val id = rawDescriptors[offset + 3].toInt() and 0xFF
                                val nrInPins = rawDescriptors[offset + 4].toInt() and 0xFF
                                val pins = mutableListOf<Int>()
                                for (p in 0 until nrInPins) {
                                    if (offset + 5 + p < offset + length) {
                                        pins.add(rawDescriptors[offset + 5 + p].toInt() and 0xFF)
                                    }
                                }
                                sourceGraph[id] = pins
                            }
                        }

                        AC_FEATURE_UNIT -> {
                            parseRawFeatureUnit(
                                data = rawDescriptors,
                                offset = offset,
                                length = length,
                                isUac2 = isUac2,
                                acInterfaceNumber = currentInterfaceNumber,
                            )?.let { fu ->
                                rawFeatureUnits.add(fu)
                                sourceGraph[fu.unitId] = listOf(fu.sourceId)
                            }
                        }
                    }
                } else if (currentInterfaceSubClass == SUBCLASS_AUDIO_STREAMING) {
                    when (subType) {
                        AS_GENERAL -> {
                            if (!isUac2 && length >= 7) {
                                pendingAlt.terminalLink = rawDescriptors[offset + 3].toInt() and 0xFF
                                val formatTag = read16BitLe(rawDescriptors, offset + 5)
                                pendingAlt.isPcm = (formatTag == 0x0001)
                            } else if (isUac2 && length >= 16) {
                                pendingAlt.terminalLink = rawDescriptors[offset + 3].toInt() and 0xFF
                                val formatType = rawDescriptors[offset + 5].toInt() and 0xFF
                                val bmFormats = read32BitLe(rawDescriptors, offset + 6)
                                pendingAlt.isPcm = (formatType == 1 && (bmFormats and 0x01) != 0)
                                val ch = rawDescriptors[offset + 10].toInt() and 0xFF
                                if (ch in 1..8) pendingAlt.channels = ch
                            }
                        }

                        AS_FORMAT_TYPE -> {
                            if (!isUac2 && length >= 8) {
                                val formatType = rawDescriptors[offset + 3].toInt() and 0xFF
                                if (formatType == 0x01) {
                                    val ch = rawDescriptors[offset + 4].toInt() and 0xFF
                                    val subslot = rawDescriptors[offset + 5].toInt() and 0xFF
                                    val bitResolution = rawDescriptors[offset + 6].toInt() and 0xFF
                                    if (ch in 1..8) pendingAlt.channels = ch
                                    if (subslot in 1..4) pendingAlt.subslotBytes = subslot
                                    if (bitResolution in 8..32) {
                                        pendingAlt.bitResolution = bitResolution
                                        maxBitDepth = maxOf(maxBitDepth, bitResolution)
                                    }
                                    val samFreqType = rawDescriptors[offset + 7].toInt() and 0xFF
                                    if (samFreqType == 0 && length >= 14) {
                                        val minRate = read24BitLe(rawDescriptors, offset + 8)
                                        val maxRate = read24BitLe(rawDescriptors, offset + 11)
                                        listOf(44100, 48000, 88200, 96000, 192000)
                                            .filter { it in minRate..maxRate }
                                            .forEach {
                                                sampleRates.add(it)
                                                pendingAlt.sampleRates.add(it)
                                            }
                                    } else {
                                        for (i in 0 until samFreqType) {
                                            val pos = offset + 8 + (i * 3)
                                            if (pos + 3 <= offset + length) {
                                                val rate = read24BitLe(rawDescriptors, pos)
                                                if (rate in 8000..768000) {
                                                    sampleRates.add(rate)
                                                    pendingAlt.sampleRates.add(rate)
                                                }
                                            }
                                        }
                                    }
                                }
                            } else if (isUac2 && length >= 6) {
                                val formatType = rawDescriptors[offset + 3].toInt() and 0xFF
                                if (formatType == 0x01) {
                                    val subslot = rawDescriptors[offset + 4].toInt() and 0xFF
                                    val bitResolution = rawDescriptors[offset + 5].toInt() and 0xFF
                                    if (subslot in 1..4) pendingAlt.subslotBytes = subslot
                                    if (bitResolution in 8..32) {
                                        pendingAlt.bitResolution = bitResolution
                                        maxBitDepth = maxOf(maxBitDepth, bitResolution)
                                    }
                                }
                            }
                        }
                    }
                }
            }

            offset += length
        }
        flushPendingAlt()

        val playbackUnitIds = collectPlaybackUnitIds(outputTerminals, sourceGraph)

        val featureUnits = rawFeatureUnits
            .map { fu ->
                UsbFeatureUnitInfo(
                    unitId = fu.unitId,
                    acInterfaceNumber = fu.acInterfaceNumber,
                    supportsVolumeControl = fu.supportsVolume,
                    supportsMuteControl = fu.supportsMute,
                    channelCount = fu.channelCount,
                    volumeChannels = fu.volumeChannels,
                    isPlaybackPath = fu.unitId in playbackUnitIds,
                    currentGainDb = null,
                    minGainDb = null,
                    maxGainDb = null,
                    stepDb = null,
                )
            }
            .sortedByDescending { it.isPlaybackPath }

        val playbackProfiles = streamProfiles
            .filter { usbStreamingInputTerminals.isEmpty() || it.terminalLink in usbStreamingInputTerminals || it.terminalLink == 0 }
            .ifEmpty { streamProfiles }
            .sortedWith(
                compareByDescending<UsbAudioStreamProfile> { it.channels == 2 }
                    .thenByDescending { it.bitResolution == 24 }
                    .thenByDescending { it.bitResolution }
                    .thenBy { it.subslotBytes }
            )

        return ParsedUacDescriptors(
            uacVersion = uacVersion,
            isUac2 = isUac2,
            featureUnits = featureUnits,
            supportedSampleRates = sampleRates.sorted(),
            maxBitDepth = maxBitDepth,
            streamProfiles = playbackProfiles,
            clockSourceIds = clockSourceIds.toList(),
            acInterfaceNumbers = acInterfaceNumbers.toList(),
        )
    }

    private fun collectPlaybackUnitIds(
        outputTerminals: List<OutputTerminalNode>,
        sourceGraph: Map<Int, List<Int>>,
    ): Set<Int> {
        val playbackTerms = outputTerminals.filter {
            it.terminalType in 0x0300..0x03FF ||
                it.terminalType in 0x0400..0x04FF ||
                it.terminalType in 0x0600..0x06FF
        }
        val visited = mutableSetOf<Int>()
        val stack = ArrayDeque<Int>()
        playbackTerms.forEach { stack.add(it.sourceId) }
        while (stack.isNotEmpty()) {
            val id = stack.removeFirst()
            if (visited.add(id)) {
                sourceGraph[id]?.forEach { src -> stack.add(src) }
            }
        }
        return visited
    }

    private fun parseRawFeatureUnit(
        data: ByteArray,
        offset: Int,
        length: Int,
        isUac2: Boolean,
        acInterfaceNumber: Int,
    ): RawFeatureUnitNode? {
        if (length < 7) return null
        val unitId = data[offset + 3].toInt() and 0xFF
        val sourceId = data[offset + 4].toInt() and 0xFF
        var supportsMute = false
        val volumeChannels = mutableListOf<Int>()
        var channelCount = 0

        if (!isUac2) {
            val controlSize = (data[offset + 5].toInt() and 0xFF).coerceAtLeast(1)
            val controlsStart = offset + 6
            val controlsEnd = (offset + length - 1).coerceAtLeast(controlsStart)
            var ch = 0
            var idx = controlsStart
            while (idx < controlsEnd) {
                val bits = data[idx].toInt() and 0xFF
                if ((bits and 0x01) != 0) supportsMute = true
                if ((bits and 0x02) != 0) volumeChannels.add(ch)
                ch++
                idx += controlSize
            }
            channelCount = (ch - 1).coerceAtLeast(0)
        } else {
            val controlsStart = offset + 5
            val controlsEnd = (offset + length - 1).coerceAtLeast(controlsStart)
            var ch = 0
            var idx = controlsStart
            while (idx + 3 < controlsEnd) {
                val bits = data[idx].toInt() and 0xFF
                if ((bits and 0x03) != 0) supportsMute = true
                if ((bits and 0x0C) != 0) volumeChannels.add(ch)
                ch++
                idx += 4
            }
            channelCount = (ch - 1).coerceAtLeast(0)
        }

        return RawFeatureUnitNode(
            unitId = unitId,
            sourceId = sourceId,
            acInterfaceNumber = acInterfaceNumber,
            supportsMute = supportsMute,
            supportsVolume = volumeChannels.isNotEmpty(),
            volumeChannels = volumeChannels,
            channelCount = channelCount,
        )
    }

    private fun read16BitLe(data: ByteArray, pos: Int): Int {
        val b0 = data[pos].toInt() and 0xFF
        val b1 = data[pos + 1].toInt() and 0xFF
        return b0 or (b1 shl 8)
    }

    private fun read24BitLe(data: ByteArray, pos: Int): Int {
        val b0 = data[pos].toInt() and 0xFF
        val b1 = data[pos + 1].toInt() and 0xFF
        val b2 = data[pos + 2].toInt() and 0xFF
        return b0 or (b1 shl 8) or (b2 shl 16)
    }

    private fun read32BitLe(data: ByteArray, pos: Int): Int {
        val b0 = data[pos].toInt() and 0xFF
        val b1 = data[pos + 1].toInt() and 0xFF
        val b2 = data[pos + 2].toInt() and 0xFF
        val b3 = data[pos + 3].toInt() and 0xFF
        return b0 or (b1 shl 8) or (b2 shl 16) or (b3 shl 24)
    }

    fun rawUacGainToDb(lo: Byte, hi: Byte): Float {
        val rawShort = (((hi.toInt() and 0xFF) shl 8) or (lo.toInt() and 0xFF)).toShort()
        val db = rawShort / 256.0f
        return (db * 100f).roundToInt() / 100f
    }

    fun dbToRawUacGain(db: Float): ByteArray {
        val raw = (db * 256.0f).roundToInt().coerceIn(-32768, 32767)
        return byteArrayOf((raw and 0xFF).toByte(), ((raw shr 8) and 0xFF).toByte())
    }
}
