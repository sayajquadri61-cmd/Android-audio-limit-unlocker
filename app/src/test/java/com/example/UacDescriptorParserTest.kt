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
    fun `parses UAC1 playback terminal graph and prioritizes playback feature unit over mic`() {
        val raw = byteArrayOf(
            // Interface 0: AudioControl
            0x09, 0x04, 0x00, 0x00, 0x00, 0x01, 0x01, 0x00, 0x00,
            // AC Header (UAC 1.0)
            0x09, 0x24, 0x01, 0x00, 0x01, 0x1E, 0x00, 0x01, 0x01,
            // Feature Unit ID=2 (Mic path, Source=1, MasterMute|Vol)
            0x09, 0x24, 0x06, 0x02, 0x01, 0x01, 0x03, 0x00, 0x00,
            // Input Terminal ID=4 (USB Streaming 0x0101)
            0x0C, 0x24, 0x02, 0x04, 0x01, 0x01, 0x00, 0x02, 0x03, 0x00, 0x00, 0x00,
            // Feature Unit ID=5 (Playback path, Source=4, Master=0, L=Mute|Vol, R=Vol)
            0x0A, 0x24, 0x06, 0x05, 0x04, 0x01, 0x00, 0x03, 0x02, 0x00,
            // Output Terminal ID=6 (Headphones 0x0302, bSourceID=5)
            0x09, 0x24, 0x03, 0x06, 0x02, 0x03, 0x00, 0x05, 0x00,
            // Interface 1 Alt 1: AudioStreaming
            0x09, 0x04, 0x01, 0x01, 0x01, 0x01, 0x02, 0x00, 0x00,
            // AS_GENERAL: terminalLink=4, format=PCM(0x0001)
            0x07, 0x24, 0x01, 0x04, 0x01, 0x01, 0x00,
            // Format Type I: 2ch, 3-byte subslot, 24-bit, 2 rates (48000, 96000)
            0x0E, 0x24, 0x02, 0x01, 0x02, 0x03, 0x18, 0x02,
            0x80.toByte(), 0xBB.toByte(), 0x00,
            0x00, 0x77, 0x01,
            // Isochronous OUT Endpoint 0x01, maxPacket=576 (0x0240), bInterval=1
            0x09, 0x05, 0x01, 0x09, 0x40, 0x02, 0x01, 0x00, 0x00,
            // CS_ENDPOINT: sampling frequency control supported
            0x07, 0x25, 0x01, 0x01, 0x00, 0x00, 0x00,
        )

        val parsed = UacDescriptorParser.parse(raw)
        assertFalse(parsed.isUac2)
        assertEquals("UAC 1.0", parsed.uacVersion)
        assertEquals(2, parsed.featureUnits.size)

        val playbackFu = parsed.featureUnits.first()
        assertEquals(5, playbackFu.unitId)
        assertTrue(playbackFu.isPlaybackPath)
        assertTrue(playbackFu.supportsVolumeControl)
        assertEquals(listOf(1, 2), playbackFu.volumeChannels)

        val micFu = parsed.featureUnits[1]
        assertEquals(2, micFu.unitId)
        assertFalse(micFu.isPlaybackPath)

        assertEquals(24, parsed.maxBitDepth)
        assertEquals(listOf(48000, 96000), parsed.supportedSampleRates)

        assertEquals(1, parsed.streamProfiles.size)
        val profile = parsed.streamProfiles.first()
        assertEquals(1, profile.interfaceNumber)
        assertEquals(1, profile.altSetting)
        assertEquals(0x01, profile.endpointAddress)
        assertEquals(576, profile.maxPacketSize)
        assertEquals(3, profile.subslotBytes)
        assertEquals(24, profile.bitResolution)
        assertTrue(profile.supportsEpRateControl)
    }

    @Test
    fun `prioritizes 24-bit 96kHz profile ahead of 16-bit altSetting on dual-depth UAC1 DAC`() {
        val raw = byteArrayOf(
            // Interface 0: AudioControl
            0x09, 0x04, 0x00, 0x00, 0x00, 0x01, 0x01, 0x00, 0x00,
            // AC Header (UAC 1.0)
            0x09, 0x24, 0x01, 0x00, 0x01, 0x1E, 0x00, 0x01, 0x01,
            // Interface 1 Alt 1: 16-bit 48k/96k
            0x09, 0x04, 0x01, 0x01, 0x01, 0x01, 0x02, 0x00, 0x00,
            0x07, 0x24, 0x01, 0x04, 0x01, 0x01, 0x00,
            0x0E, 0x24, 0x02, 0x01, 0x02, 0x02, 0x10, 0x02,
            0x80.toByte(), 0xBB.toByte(), 0x00,
            0x00, 0x77, 0x01,
            0x09, 0x05, 0x01, 0x09, 0x80.toByte(), 0x01, 0x01, 0x00, 0x00,
            // Interface 1 Alt 2: 24-bit 48k/96k
            0x09, 0x04, 0x01, 0x02, 0x01, 0x01, 0x02, 0x00, 0x00,
            0x07, 0x24, 0x01, 0x04, 0x01, 0x01, 0x00,
            0x0E, 0x24, 0x02, 0x01, 0x02, 0x03, 0x18, 0x02,
            0x80.toByte(), 0xBB.toByte(), 0x00,
            0x00, 0x77, 0x01,
            0x09, 0x05, 0x01, 0x09, 0x40, 0x02, 0x01, 0x00, 0x00,
        )

        val parsed = UacDescriptorParser.parse(raw)
        assertEquals(24, parsed.maxBitDepth)
        assertEquals(2, parsed.streamProfiles.size)
        val preferred = parsed.streamProfiles.first()
        assertEquals(2, preferred.altSetting)
        assertEquals(24, preferred.bitResolution)
        assertEquals(3, preferred.subslotBytes)
        assertTrue(96000 in preferred.sampleRates)
    }
}
