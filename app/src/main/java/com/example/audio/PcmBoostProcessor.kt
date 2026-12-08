package com.example.audio

import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.tanh

/**
 * In-place 32-bit float PCM gain and soft-knee anti-clipping limiter for the direct USB player.
 */
object PcmBoostProcessor {
    fun processAndBoostPcm16(
        pcm: ByteArray,
        length: Int,
        gainDb: Float,
        limiterEnabled: Boolean,
        limiterThresholdDb: Float,
    ): Pair<Float, Float> {
        if (length < 4) return 0f to 0f
        val linearGain = 10.0.pow(gainDb / 20.0).toFloat()
        val ceiling = 10.0.pow(limiterThresholdDb / 20.0).toFloat().coerceIn(0.35f, 0.99f)
        val knee = ceiling * 0.7f
        val headroom = (ceiling - knee).coerceAtLeast(0.05f)
        val isLittleEndian = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN

        var maxL = 0f
        var maxR = 0f
        var i = 0
        while (i + 3 < length) {
            val rawL = if (isLittleEndian) {
                ((pcm[i + 1].toInt() shl 8) or (pcm[i].toInt() and 0xFF)).toShort()
            } else {
                ((pcm[i].toInt() shl 8) or (pcm[i + 1].toInt() and 0xFF)).toShort()
            }
            val rawR = if (isLittleEndian) {
                ((pcm[i + 3].toInt() shl 8) or (pcm[i + 2].toInt() and 0xFF)).toShort()
            } else {
                ((pcm[i + 2].toInt() shl 8) or (pcm[i + 3].toInt() and 0xFF)).toShort()
            }

            val boostedL = (rawL / 32768f) * linearGain
            val boostedR = (rawR / 32768f) * linearGain

            val outL = if (limiterEnabled) {
                softLimitSample(boostedL, knee, headroom)
            } else {
                boostedL.coerceIn(-0.99f, 0.99f)
            }

            val outR = if (limiterEnabled) {
                softLimitSample(boostedR, knee, headroom)
            } else {
                boostedR.coerceIn(-0.99f, 0.99f)
            }

            maxL = maxOf(maxL, abs(outL))
            maxR = maxOf(maxR, abs(outR))

            val sL = (outL * 32767f).roundToInt().coerceIn(-32768, 32767)
            val sR = (outR * 32767f).roundToInt().coerceIn(-32768, 32767)

            if (isLittleEndian) {
                pcm[i] = (sL and 0xFF).toByte()
                pcm[i + 1] = ((sL shr 8) and 0xFF).toByte()
                pcm[i + 2] = (sR and 0xFF).toByte()
                pcm[i + 3] = ((sR shr 8) and 0xFF).toByte()
            } else {
                pcm[i] = ((sL shr 8) and 0xFF).toByte()
                pcm[i + 1] = (sL and 0xFF).toByte()
                pcm[i + 2] = ((sR shr 8) and 0xFF).toByte()
                pcm[i + 3] = (sR and 0xFF).toByte()
            }

            i += 4
        }
        return maxL.coerceIn(0f, 1f) to maxR.coerceIn(0f, 1f)
    }

    private fun softLimitSample(sample: Float, knee: Float, headroom: Float): Float {
        val mag = abs(sample)
        if (mag <= knee) return sample
        val over = mag - knee
        val limited = knee + headroom * tanh((over / headroom).toDouble()).toFloat()
        return if (sample >= 0f) limited else -limited
    }

    fun resamplePcm16(
        src: ByteArray,
        srcLength: Int,
        srcRate: Int,
        dstRate: Int,
        channels: Int,
    ): ByteArray {
        if (srcRate == dstRate || srcRate <= 0 || dstRate <= 0 || srcLength < channels * 2) {
            return if (srcLength == src.size) src else src.copyOf(srcLength)
        }
        val ch = channels.coerceIn(1, 2)
        val bytesPerFrame = ch * 2
        val srcFrames = srcLength / bytesPerFrame
        if (srcFrames < 2) return src.copyOf(srcLength)

        val dstFrames = ((srcFrames.toLong() * dstRate) / srcRate).toInt().coerceAtLeast(1)
        val out = ByteArray(dstFrames * bytesPerFrame)
        val isLittleEndian = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN

        fun readSample(frame: Int, channel: Int): Float {
            val idx = (frame * ch + channel) * 2
            val s = if (isLittleEndian) {
                ((src[idx + 1].toInt() shl 8) or (src[idx].toInt() and 0xFF)).toShort()
            } else {
                ((src[idx].toInt() shl 8) or (src[idx + 1].toInt() and 0xFF)).toShort()
            }
            return s.toFloat()
        }

        fun writeSample(dstFrame: Int, channel: Int, value: Float) {
            val s = value.roundToInt().coerceIn(-32768, 32767)
            val idx = (dstFrame * ch + channel) * 2
            if (isLittleEndian) {
                out[idx] = (s and 0xFF).toByte()
                out[idx + 1] = ((s shr 8) and 0xFF).toByte()
            } else {
                out[idx] = ((s shr 8) and 0xFF).toByte()
                out[idx + 1] = (s and 0xFF).toByte()
            }
        }

        val ratio = (srcFrames - 1).toDouble() / (dstFrames - 1).coerceAtLeast(1)
        for (df in 0 until dstFrames) {
            val pos = df * ratio
            val f0 = pos.toInt().coerceIn(0, srcFrames - 1)
            val f1 = (f0 + 1).coerceAtMost(srcFrames - 1)
            val frac = (pos - f0).toFloat()
            for (c in 0 until ch) {
                val s0 = readSample(f0, c)
                val s1 = readSample(f1, c)
                writeSample(df, c, s0 + (s1 - s0) * frac)
            }
        }
        return out
    }
}
