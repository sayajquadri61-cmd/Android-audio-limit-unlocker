package com.example.audio

import com.example.data.UsbFeatureUnitInfo
import kotlin.math.roundToInt

data class ParsedUacDescriptors(
    val uacVersion: String,
    val isUac2: Boolean,
    val featureUnits: List<UsbFeatureUnitInfo>,
    val supportedSampleRates: List<Int>,
    val maxBitDepth: Int,
)

/**
 * Pure Kotlin parser for USB Audio Class (UAC1 & UAC2) configuration descriptors.
 * Traces AudioControl Output Terminals -> Feature Units to identify Playback Volume
 * registers (vs Microphone / Sidetone) and records per-channel volume controls.
 */
object UacDescriptorParser {

    private const val DESC_INTERFACE = 0x04
    private const val DESC_CS_INTERFACE = 0x24

    private const val USB_CLASS_AUDIO = 0x01
    private const val SUBCLASS_AUDIO_CONTROL = 0x01
    private const val SUBCLASS_AUDIO_STREAMING = 0x02

    private const val AC_HEADER = 0x01
    private const val AC_INPUT_TERMINAL = 0x02
    private const val AC_OUTPUT_TERMINAL = 0x03
    private const val AC_MIXER_UNIT = 0x04
    private const val AC_SELECTOR_UNIT = 0x05
    private const val AC_FEATURE_UNIT = 0x06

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
        val sourceGraph = mutableMapOf<Int, List<Int>>() // unitId -> list of bSourceIDs
        val rawFeatureUnits = mutableListOf<RawFeatureUnitNode>()
        val sampleRates = linkedSetOf<Int>()
        var maxBitDepth = 16

        var offset = 0
        while (offset + 2 <= rawDescriptors.size) {
            val length = rawDescriptors[offset].toInt() and 0xFF
            if (length < 2 || offset + length > rawDescriptors.size) break
            val type = rawDescriptors[offset + 1].toInt() and 0xFF

            if (type == DESC_INTERFACE && length >= 9) {
                currentInterfaceNumber = rawDescriptors[offset + 2].toInt() and 0xFF
                currentInterfaceClass = rawDescriptors[offset + 5].toInt() and 0xFF
                currentInterfaceSubClass = rawDescriptors[offset + 6].toInt() and 0xFF
            } else if (type == DESC_CS_INTERFACE && currentInterfaceClass == USB_CLASS_AUDIO && length >= 3) {
                val subType = rawDescriptors[offset + 2].toInt() and 0xFF

                if (currentInterfaceSubClass == SUBCLASS_AUDIO_CONTROL) {
                    when (subType) {
                        AC_HEADER -> {
                            if (length >= 5) {
                                val bcdLow = rawDescriptors[offset + 3].toInt() and 0xFF
                                val bcdHigh = rawDescriptors[offset + 4].toInt() and 0xFF
                                val bcd = (bcdHigh shl 8) or bcdLow
                                isUac2 = bcd >= 0x0200
                                uacVersion = if (isUac2) "UAC 2.0" else "UAC 1.0"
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

                        AC_MIXER_UNIT -> {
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

                        AC_SELECTOR_UNIT -> {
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
                } else if (currentInterfaceSubClass == SUBCLASS_AUDIO_STREAMING && subType == AS_FORMAT_TYPE) {
                    if (!isUac2 && length >= 8) {
                        val formatType = rawDescriptors[offset + 3].toInt() and 0xFF
                        if (formatType == 0x01) {
                            val bitResolution = rawDescriptors[offset + 6].toInt() and 0xFF
                            if (bitResolution in 8..32) {
                                maxBitDepth = maxOf(maxBitDepth, bitResolution)
                            }
                            val samFreqType = rawDescriptors[offset + 7].toInt() and 0xFF
                            if (samFreqType == 0 && length >= 14) {
                                val minRate = read24BitLe(rawDescriptors, offset + 8)
                                val maxRate = read24BitLe(rawDescriptors, offset + 11)
                                listOf(44100, 48000, 88200, 96000, 192000)
                                    .filter { it in minRate..maxRate }
                                    .forEach { sampleRates.add(it) }
                            } else {
                                for (i in 0 until samFreqType) {
                                    val pos = offset + 8 + (i * 3)
                                    if (pos + 3 <= offset + length) {
                                        val rate = read24BitLe(rawDescriptors, pos)
                                        if (rate in 8000..768000) {
                                            sampleRates.add(rate)
                                        }
                                    }
                                }
                            }
                        }
                    } else if (isUac2 && length >= 6) {
                        val bitResolution = rawDescriptors[offset + 5].toInt() and 0xFF
                        if (bitResolution in 8..32) {
                            maxBitDepth = maxOf(maxBitDepth, bitResolution)
                        }
                    }
                }
            }

            offset += length
        }

        // Walk backward from Playback Output Terminals (Speakers / Headphones / Headset: 0x0301..0x03FF or 0x0402)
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

        return ParsedUacDescriptors(
            uacVersion = uacVersion,
            isUac2 = isUac2,
            featureUnits = featureUnits,
            supportedSampleRates = sampleRates.sorted(),
            maxBitDepth = maxBitDepth,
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
