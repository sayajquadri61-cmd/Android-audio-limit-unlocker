package com.example

import com.example.audio.WebAudioBoostScript
import com.example.data.AudioSettings
import org.junit.Assert.assertTrue
import org.junit.Test

class WebAudioBoostScriptTest {

    @Test
    fun `generates active gain and eq script when boost enabled`() {
        val settings = AudioSettings(
            isGlobalBoostEnabled = true,
            preampGainDb = 6.0f,
            isLimiterEnabled = true,
            limiterThresholdDb = -0.5f,
        )
        val js = WebAudioBoostScript.buildAttachAndSyncScript(settings)
        assertTrue(js.contains("createMediaElementSource"))
        assertTrue(js.contains("createGain"))
        assertTrue(js.contains("createDynamicsCompressor"))
        assertTrue(js.contains("1.995") || js.contains("1.99"))
    }

    @Test
    fun `generates unity gain when boost disabled or HAL handles gain`() {
        val disabledSettings = AudioSettings(
            isGlobalBoostEnabled = false,
            preampGainDb = 12.0f,
        )
        val jsOff = WebAudioBoostScript.buildAttachAndSyncScript(disabledSettings)
        assertTrue(jsOff.contains("1.000"))
        assertTrue(jsOff.contains("latencyHint: 'playback'"))

        val halActiveSettings = AudioSettings(
            isGlobalBoostEnabled = true,
            preampGainDb = 12.0f,
        )
        val jsNoDouble = WebAudioBoostScript.buildAttachAndSyncScript(
            settings = halActiveSettings,
            applyGainBoost = false,
            applyEqBoost = false,
        )
        assertTrue(jsNoDouble.contains("1.000"))
    }
}
