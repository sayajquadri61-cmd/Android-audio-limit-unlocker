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
 * Inspects AudioControl Feature Units (hardware volume/mute registers) and
 * AudioStreaming Format Type descriptors (sample rates & bit depths).
 */
object UacDescriptorParser {

    private const val DESC_INTERFACE = 0x04
    private const val DESC_CS_INTERFACE = 0x24

    private const val USB_CLASS_AUDIO = 0x01
    private const val SUBCLASS_AUDIO_CONTROL = 0x01
    private const val SUBCLASS_AUDIO_STREAMING = 0x02

    private const val AC_HEADER = 0x01
    private const val AC_FEATURE_UNIT = 0x06
    private const val AS_FORMAT_TYPE = 0x02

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

        val featureUnits = mutableListOf<UsbFeatureUnitInfo>()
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

                        AC_FEATURE_UNIT -> {
                            parseFeatureUnit(
                                data = rawDescriptors,
                                offset = offset,
                                length = length,
                                isUac2 = isUac2,
                                acInterfaceNumber = currentInterfaceNumber,
                            )?.let { featureUnits.add(it) }
                        }
                    }
                } else if (currentInterfaceSubClass == SUBCLASS_AUDIO_STREAMING && subType == AS_FORMAT_TYPE) {
                    if (!isUac2 && length >= 8) {
                        val formatType = rawDescriptors[offset + 3].toInt() and 0xFF
                        if (formatType == 0x01) { // PCM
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

        return ParsedUacDescriptors(
            uacVersion = uacVersion,
            isUac2 = isUac2,
            featureUnits = featureUnits,
            supportedSampleRates = sampleRates.sorted(),
            maxBitDepth = maxBitDepth,
        )
    }

    private fun parseFeatureUnit(
        data: ByteArray,
        offset: Int,
        length: Int,
        isUac2: Boolean,
        acInterfaceNumber: Int,
    ): UsbFeatureUnitInfo? {
        if (length < 7) return null
        val unitId = data[offset + 3].toInt() and 0xFF
        var supportsMute = false
        var supportsVolume = false
        var channelCount = 0

        if (!isUac2) {
            val controlSize = (data[offset + 5].toInt() and 0xFF).coerceAtLeast(1)
            val controlsStart = offset + 6
            val controlsEnd = (offset + length - 1).coerceAtLeast(controlsStart)
            channelCount = ((controlsEnd - controlsStart) / controlSize - 1).coerceAtLeast(0)
            var idx = controlsStart
            while (idx < controlsEnd) {
                val bits = data[idx].toInt() and 0xFF
                if ((bits and 0x01) != 0) supportsMute = true
                if ((bits and 0x02) != 0) supportsVolume = true
                idx += controlSize
            }
        } else {
            val controlsStart = offset + 5
            val controlsEnd = (offset + length - 1).coerceAtLeast(controlsStart)
            channelCount = ((controlsEnd - controlsStart) / 4 - 1).coerceAtLeast(0)
            var idx = controlsStart
            while (idx + 3 < controlsEnd) {
                val bits = data[idx].toInt() and 0xFF
                if ((bits and 0x03) != 0) supportsMute = true
                if ((bits and 0x0C) != 0) supportsVolume = true
                idx += 4
            }
        }

        return UsbFeatureUnitInfo(
            unitId = unitId,
            acInterfaceNumber = acInterfaceNumber,
            supportsVolumeControl = supportsVolume,
            supportsMuteControl = supportsMute,
            channelCount = channelCount,
            currentGainDb = null,
            minGainDb = null,
            maxGainDb = null,
            stepDb = null,
        )
    }

    private fun read24BitLe(data: ByteArray, pos: Int): Int {
        val b0 = data[pos].toInt() and 0xFF
        val b1 = data[pos + 1].toInt() and 0xFF
        val b2 = data[pos + 2].toInt() and 0xFF
        return b0 or (b1 shl 8) or (b2 shl 16)
    }

    /**
     * Converts UAC 16-bit signed Q8.8 (1/256 dB) register to dB float.
     */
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
