package com.example.audio

import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.tanh

/**
 * Stateful, allocation-minimized Hi-Res audio converter:
 * - Converts normal 16-bit 44.1/48 kHz system PCM into 24-bit / 96 kHz (or 24/48, 16/48).
 * - Uses 4-tap Catmull-Rom Cubic Hermite interpolation with persistent 3-frame overlap
 *   history across chunks so there are zero chunk-boundary clicks or phase jumps.
 * - Applies 32-bit float preamp gain, C1-continuous soft-knee anti-clipping limiter,
 *   and TPDF dither before 24-bit packed (Int24 LE) or 16-bit PCM quantization.
 */
class HiResAudioConverter {

    private val historyL = FloatArray(3)
    private val historyR = FloatArray(3)
    private var workL = FloatArray(4096)
    private var workR = FloatArray(4096)
    private var phase = 0.0
    private var ditherState = 0x13579BDF

    data class ConvertResult(
        val outBytes: ByteArray,
        val byteLength: Int,
        val peakLeft: Float,
        val peakRight: Float,
    )

    private var outScratch = ByteArray(65536)

    fun reset() {
        historyL.fill(0f)
        historyR.fill(0f)
        phase = 0.0
    }

    fun convertPcm16Stereo(
        srcPcm16: ByteArray,
        srcByteLength: Int,
        srcRateHz: Int,
        dstRateHz: Int,
        dstBitDepth: Int,
        gainDb: Float,
        limiterEnabled: Boolean,
        limiterThresholdDb: Float,
    ): ConvertResult {
        val srcFrames = srcByteLength / 4
        if (srcFrames <= 0 || srcRateHz <= 0 || dstRateHz <= 0) {
            return ConvertResult(outScratch, 0, 0f, 0f)
        }

        val neededWork = 3 + srcFrames
        if (workL.size < neededWork) {
            workL = FloatArray(neededWork + 1024)
            workR = FloatArray(neededWork + 1024)
        }

        // Prepend 3-frame overlap history from previous chunk
        for (h in 0 until 3) {
            workL[h] = historyL[h]
            workR[h] = historyR[h]
        }

        val isLittleEndian = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN
        for (f in 0 until srcFrames) {
            val idx = f * 4
            val sL = if (isLittleEndian) {
                ((srcPcm16[idx + 1].toInt() shl 8) or (srcPcm16[idx].toInt() and 0xFF)).toShort()
            } else {
                ((srcPcm16[idx].toInt() shl 8) or (srcPcm16[idx + 1].toInt() and 0xFF)).toShort()
            }
            val sR = if (isLittleEndian) {
                ((srcPcm16[idx + 3].toInt() shl 8) or (srcPcm16[idx + 2].toInt() and 0xFF)).toShort()
            } else {
                ((srcPcm16[idx + 2].toInt() shl 8) or (srcPcm16[idx + 3].toInt() and 0xFF)).toShort()
            }
            workL[3 + f] = sL / 32768f
            workR[3 + f] = sR / 32768f
        }

        val linearGain = 10.0.pow(gainDb / 20.0).toFloat()
        val ceiling = 10.0.pow(limiterThresholdDb / 20.0).toFloat().coerceIn(0.35f, 0.99f)
        val knee = ceiling * 0.7f
        val headroom = (ceiling - knee).coerceAtLeast(0.05f)

        val bytesPerFrame = if (dstBitDepth == 24) 6 else 4
        val step = srcRateHz.toDouble() / dstRateHz.toDouble()
        val maxEstimatedFrames = ((srcFrames / step).toInt() + 16).coerceAtLeast(16)
        val maxNeededBytes = maxEstimatedFrames * bytesPerFrame
        if (outScratch.size < maxNeededBytes) {
            outScratch = ByteArray(maxNeededBytes + 4096)
        }

        var peakL = 0f
        var peakR = 0f
        var outPos = 0

        if (srcRateHz == dstRateHz) {
            // Bit-clean path when sample rate matches (e.g. 48 kHz -> 24-bit / 48 kHz)
            for (f in 0 until srcFrames) {
                val rawL = workL[3 + f] * linearGain
                val rawR = workR[3 + f] * linearGain
                val outL = if (limiterEnabled) softLimit(rawL, knee, headroom) else rawL.coerceIn(-0.9999f, 0.9999f)
                val outR = if (limiterEnabled) softLimit(rawR, knee, headroom) else rawR.coerceIn(-0.9999f, 0.9999f)
                peakL = maxOf(peakL, abs(outL))
                peakR = maxOf(peakR, abs(outR))
                outPos = writeStereoSample(outScratch, outPos, outL, outR, dstBitDepth)
            }
            phase = 0.0
        } else {
            val endLimit = srcFrames + 1.0
            var pos = 1.0 + phase
            while (pos < endLimit) {
                val idx = pos.toInt()
                val t = (pos - idx).toFloat()

                val interpL = cubicCatmullRom(workL[idx - 1], workL[idx], workL[idx + 1], workL[idx + 2], t)
                val interpR = cubicCatmullRom(workR[idx - 1], workR[idx], workR[idx + 1], workR[idx + 2], t)

                val rawL = interpL * linearGain
                val rawR = interpR * linearGain
                val outL = if (limiterEnabled) softLimit(rawL, knee, headroom) else rawL.coerceIn(-0.9999f, 0.9999f)
                val outR = if (limiterEnabled) softLimit(rawR, knee, headroom) else rawR.coerceIn(-0.9999f, 0.9999f)

                peakL = maxOf(peakL, abs(outL))
                peakR = maxOf(peakR, abs(outR))
                outPos = writeStereoSample(outScratch, outPos, outL, outR, dstBitDepth)

                pos += step
            }
            phase = pos - endLimit
        }

        // Save trailing 3 frames into overlap history for seamless next chunk
        historyL[0] = workL[neededWork - 3]
        historyL[1] = workL[neededWork - 2]
        historyL[2] = workL[neededWork - 1]
        historyR[0] = workR[neededWork - 3]
        historyR[1] = workR[neededWork - 2]
        historyR[2] = workR[neededWork - 1]

        return ConvertResult(
            outBytes = outScratch,
            byteLength = outPos,
            peakLeft = peakL.coerceIn(0f, 1f),
            peakRight = peakR.coerceIn(0f, 1f),
        )
    }

    private fun cubicCatmullRom(y0: Float, y1: Float, y2: Float, y3: Float, t: Float): Float {
        val t2 = t * t
        val t3 = t2 * t
        return 0.5f * (
            (2f * y1) +
                (-y0 + y2) * t +
                (2f * y0 - 5f * y1 + 4f * y2 - y3) * t2 +
                (-y0 + 3f * y1 - 3f * y2 + y3) * t3
            )
    }

    private fun softLimit(sample: Float, knee: Float, headroom: Float): Float {
        val mag = abs(sample)
        if (mag <= knee) return sample
        val over = mag - knee
        val limited = knee + headroom * tanh((over / headroom).toDouble()).toFloat()
        return if (sample >= 0f) limited else -limited
    }

    private fun nextRandomUnit(): Float {
        var x = ditherState
        x = x xor (x shl 13)
        x = x xor (x ushr 17)
        x = x xor (x shl 5)
        ditherState = x
        return (x and 0xFFFF) / 65536f - 0.5f
    }

    private fun tpdfDither(lsbScale: Float): Float = (nextRandomUnit() - nextRandomUnit()) * lsbScale

    private fun writeStereoSample(buf: ByteArray, offset: Int, left: Float, right: Float, bitDepth: Int): Int {
        if (bitDepth == 24) {
            val l24 = ((left * 8388607f) + tpdfDither(1.0f)).roundToInt().coerceIn(-8388608, 8388607)
            val r24 = ((right * 8388607f) + tpdfDither(1.0f)).roundToInt().coerceIn(-8388608, 8388607)
            // Packed 24-bit signed little-endian (matching Android ENCODING_PCM_24BIT_PACKED & USB Audio)
            buf[offset] = (l24 and 0xFF).toByte()
            buf[offset + 1] = ((l24 shr 8) and 0xFF).toByte()
            buf[offset + 2] = ((l24 shr 16) and 0xFF).toByte()
            buf[offset + 3] = (r24 and 0xFF).toByte()
            buf[offset + 4] = ((r24 shr 8) and 0xFF).toByte()
            buf[offset + 5] = ((r24 shr 16) and 0xFF).toByte()
            return offset + 6
        } else {
            val l16 = ((left * 32767f) + tpdfDither(1.0f)).roundToInt().coerceIn(-32768, 32767)
            val r16 = ((right * 32767f) + tpdfDither(1.0f)).roundToInt().coerceIn(-32768, 32767)
            buf[offset] = (l16 and 0xFF).toByte()
            buf[offset + 1] = ((l16 shr 8) and 0xFF).toByte()
            buf[offset + 2] = (r16 and 0xFF).toByte()
            buf[offset + 3] = ((r16 shr 8) and 0xFF).toByte()
            return offset + 4
        }
    }
}
