package com.example

import com.example.audio.UacDescriptorParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UacDescriptorParserTest {

    @Test
    fun `q8_8 gain roundtrip encodes and decodes dB accurately`() {
        val zeroDb = UacDescriptorParser.dbToRawUacGain(0.0f)
        assertEquals(0.0f, UacDescriptorParser.rawUacGainToDb(zeroDb[0], zeroDb[1]), 0.01f)

        val minus12Db = UacDescriptorParser.dbToRawUacGain(-12.5f)
        assertEquals(-12.5f, UacDescriptorParser.rawUacGainToDb(minus12Db[0], minus12Db[1]), 0.01f)
    }

    @Test
    fun `parses UAC1 audio control feature unit and streaming format rates`() {
        // Minimal synthetic UAC1 descriptor stream:
        // 1) Standard Interface Descriptor: AudioControl (class=1, sub=1, ifNum=0)
        // 2) CS_INTERFACE AC_HEADER (bcdADC = 0x0100)
        // 3) CS_INTERFACE FEATURE_UNIT (unitId=5, ctrlSize=1, master=0x03 mute+vol, L=0x02, R=0x02)
        // 4) Standard Interface Descriptor: AudioStreaming (class=1, sub=2, ifNum=1)
        // 5) CS_INTERFACE FORMAT_TYPE (PCM, 24-bit, 2 discrete rates: 48000 & 96000)
        val raw = byteArrayOf(
            // Interface 0: AudioControl
            0x09, 0x04, 0x00, 0x00, 0x00, 0x01, 0x01, 0x00, 0x00,
            // AC Header (UAC 1.0)
            0x09, 0x24, 0x01, 0x00, 0x01, 0x1E, 0x00, 0x01, 0x01,
            // Feature Unit ID=5, SourceID=1, bControlSize=1, Master(Mute|Vol=0x03), Ch1(0x02), Ch2(0x02), iFeature=0
            0x0A, 0x24, 0x06, 0x05, 0x01, 0x01, 0x03, 0x02, 0x02, 0x00,
            // Interface 1: AudioStreaming
            0x09, 0x04, 0x01, 0x01, 0x01, 0x01, 0x02, 0x00, 0x00,
            // Format Type I: 2ch, 3-byte subslot, 24-bit, 2 rates (48000 = 0x00BB80, 96000 = 0x017700)
            0x0E, 0x24, 0x02, 0x01, 0x02, 0x03, 0x18, 0x02,
            0x80.toByte(), 0xBB.toByte(), 0x00,
            0x00, 0x77, 0x01,
        )

        val parsed = UacDescriptorParser.parse(raw)
        assertFalse(parsed.isUac2)
        assertEquals("UAC 1.0", parsed.uacVersion)
        assertEquals(1, parsed.featureUnits.size)
        val fu = parsed.featureUnits.first()
        assertEquals(5, fu.unitId)
        assertTrue(fu.supportsVolumeControl)
        assertTrue(fu.supportsMuteControl)
        assertEquals(24, parsed.maxBitDepth)
        assertEquals(listOf(48000, 96000), parsed.supportedSampleRates)
    }
}
