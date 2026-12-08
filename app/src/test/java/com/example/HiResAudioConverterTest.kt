package com.example

import com.example.audio.HiResAudioConverter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

class HiResAudioConverterTest {

    private fun buildStereoSinePcm16(
        sampleRate: Int,
        freqHz: Double,
        amplitude: Double,
        totalFrames: Int,
        startFrame: Int = 0,
    ): ByteArray {
        val out = ByteArray(totalFrames * 4)
        val le = ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN
        for (i in 0 until totalFrames) {
            val s = (sin(2.0 * PI * freqHz * (startFrame + i) / sampleRate) * amplitude * 32767.0)
                .roundToInt()
                .coerceIn(-32768, 32767)
            val idx = i * 4
            if (le) {
                out[idx] = (s and 0xFF).toByte()
                out[idx + 1] = ((s shr 8) and 0xFF).toByte()
                out[idx + 2] = (s and 0xFF).toByte()
                out[idx + 3] = ((s shr 8) and 0xFF).toByte()
            } else {
                out[idx] = ((s shr 8) and 0xFF).toByte()
                out[idx + 1] = (s and 0xFF).toByte()
                out[idx + 2] = ((s shr 8) and 0xFF).toByte()
                out[idx + 3] = (s and 0xFF).toByte()
            }
        }
        return out
    }

    private fun unpack24LeLeft(buf: ByteArray, frameIndex: Int): Int {
        val base = frameIndex * 6
        val b0 = buf[base].toInt() and 0xFF
        val b1 = buf[base + 1].toInt() and 0xFF
        val b2 = buf[base + 2].toInt() // sign-extended MSB
        return b0 or (b1 shl 8) or (b2 shl 16)
    }

    @Test
    fun `converts 48kHz 16-bit audio to 96kHz 24-bit packed PCM seamlessly across chunks`() {
        val converter = HiResAudioConverter()
        val chunk1 = buildStereoSinePcm16(48000, 1000.0, 0.4, 480, startFrame = 0)
        val chunk2 = buildStereoSinePcm16(48000, 1000.0, 0.4, 480, startFrame = 480)

        val res1 = converter.convertPcm16Stereo(
            srcPcm16 = chunk1,
            srcByteLength = chunk1.size,
            srcRateHz = 48000,
            dstRateHz = 96000,
            dstBitDepth = 24,
            gainDb = 6.0f,
            limiterEnabled = true,
            limiterThresholdDb = -1.0f,
        )
        assertEquals(960 * 6, res1.byteLength)
        val lastSampleChunk1 = unpack24LeLeft(res1.outBytes, 959)

        val res2 = converter.convertPcm16Stereo(
            srcPcm16 = chunk2,
            srcByteLength = chunk2.size,
            srcRateHz = 48000,
            dstRateHz = 96000,
            dstBitDepth = 24,
            gainDb = 6.0f,
            limiterEnabled = true,
            limiterThresholdDb = -1.0f,
        )
        assertEquals(960 * 6, res2.byteLength)
        val firstSampleChunk2 = unpack24LeLeft(res2.outBytes, 0)

        // Adjacent 1kHz @ 96kHz sample delta is small; chunk boundary must have zero discontinuity spike
        val stepDelta = abs(firstSampleChunk2 - lastSampleChunk1) / 8388607f
        assertTrue("Expected continuous transition across chunks, delta=$stepDelta", stepDelta < 0.08f)
        assertTrue(res2.peakLeft in 0.5f..0.95f)
    }

    @Test
    fun `resamples 44_1kHz to 96kHz 24-bit and limits heavy boost cleanly without wraparound`() {
        val converter = HiResAudioConverter()
        val hotChunk = buildStereoSinePcm16(44100, 440.0, 0.85, 441)
        val res = converter.convertPcm16Stereo(
            srcPcm16 = hotChunk,
            srcByteLength = hotChunk.size,
            srcRateHz = 44100,
            dstRateHz = 96000,
            dstBitDepth = 24,
            gainDb = 15.0f,
            limiterEnabled = true,
            limiterThresholdDb = -1.0f,
        )
        val outFrames = res.byteLength / 6
        assertTrue("Expected ~960 upsampled frames, got $outFrames", outFrames in 958..962)
        assertTrue(res.peakLeft <= 0.90f)
        assertTrue(res.peakRight <= 0.90f)
    }
}
