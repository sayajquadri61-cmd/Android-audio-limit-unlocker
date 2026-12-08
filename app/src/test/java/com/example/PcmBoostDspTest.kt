package com.example

import com.example.audio.PcmBoostProcessor
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteOrder
import kotlin.math.abs

class PcmBoostDspTest {

    private fun writeStereoSample(buf: ByteArray, offset: Int, left: Short, right: Short) {
        val le = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN
        if (le) {
            buf[offset] = (left.toInt() and 0xFF).toByte()
            buf[offset + 1] = ((left.toInt() shr 8) and 0xFF).toByte()
            buf[offset + 2] = (right.toInt() and 0xFF).toByte()
            buf[offset + 3] = ((right.toInt() shr 8) and 0xFF).toByte()
        } else {
            buf[offset] = ((left.toInt() shr 8) and 0xFF).toByte()
            buf[offset + 1] = (left.toInt() and 0xFF).toByte()
            buf[offset + 2] = ((right.toInt() shr 8) and 0xFF).toByte()
            buf[offset + 3] = (right.toInt() and 0xFF).toByte()
        }
    }

    private fun readLeftSample(buf: ByteArray, offset: Int): Short {
        val le = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN
        return if (le) {
            ((buf[offset + 1].toInt() shl 8) or (buf[offset].toInt() and 0xFF)).toShort()
        } else {
            ((buf[offset].toInt() shl 8) or (buf[offset + 1].toInt() and 0xFF)).toShort()
        }
    }

    @Test
    fun `processAndBoostPcm16 amplifies low level signal and limits hot peaks`() {
        val pcm = ByteArray(8)
        // Quiet frame (4000) and loud frame (28000)
        writeStereoSample(pcm, 0, 4000, -4000)
        writeStereoSample(pcm, 4, 28000, -28000)

        val (peakL, peakR) = PcmBoostProcessor.processAndBoostPcm16(
            pcm = pcm,
            length = pcm.size,
            gainDb = 12.0f,
            limiterEnabled = true,
            limiterThresholdDb = -0.5f,
        )

        val boostedQuiet = readLeftSample(pcm, 0).toInt()
        val limitedLoud = readLeftSample(pcm, 4).toInt()

        assertTrue("Quiet sample should be amplified significantly", boostedQuiet > 11000)
        assertTrue("Hot sample should be soft-limited without wraparound", limitedLoud in 20000..32767)
        assertTrue("Reported stereo peaks must be normalized", abs(peakL - peakR) < 0.05f && peakL <= 1.0f)
    }

    @Test
    fun `soft limiter output is monotonic across knee with no crossover jump`() {
        var prevOut = 0
        for (sample in 1000..30000 step 500) {
            val pcm = ByteArray(4)
            writeStereoSample(pcm, 0, sample.toShort(), sample.toShort())
            PcmBoostProcessor.processAndBoostPcm16(
                pcm = pcm,
                length = pcm.size,
                gainDb = 10.0f,
                limiterEnabled = true,
                limiterThresholdDb = -1.0f,
            )
            val out = readLeftSample(pcm, 0).toInt()
            assertTrue("Output must never drop discontinuously as input rises ($out < $prevOut)", out >= prevOut)
            prevOut = out
        }
    }

    @Test
    fun `resamplePcm16 scales frame count accurately from 44100 to 48000`() {
        val srcFrames = 441
        val src = ByteArray(srcFrames * 4)
        for (i in 0 until srcFrames) {
            writeStereoSample(src, i * 4, 1000, -1000)
        }
        val resampled = PcmBoostProcessor.resamplePcm16(src, src.size, 44100, 48000, 2)
        assertTrue("Expected ~480 stereo frames (1920 bytes), got ${resampled.size}", resampled.size == 480 * 4)
    }
}
