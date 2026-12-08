package com.example.audio

import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import com.example.data.AudioSettings
import com.example.data.DspEngineMode
import com.example.data.DspEngineState
import com.example.data.EQ_BAND_FREQUENCIES
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlin.math.roundToInt

/**
 * Zero-latency HAL DSP Engine using Android's DynamicsProcessing (API 28+)
 * and LoudnessEnhancer. Can bind to session 0 (global output mix) or to
 * any third-party app's audioSessionId captured via OPEN_AUDIO_EFFECT_CONTROL_SESSION.
 */
class GlobalDspEngine(
    val sessionId: Int = 0,
) {

    private var dynamicsProcessing: DynamicsProcessing? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null

    private val _state = MutableStateFlow(DspEngineState(sessionId = sessionId))
    val state: StateFlow<DspEngineState> = _state.asStateFlow()

    fun applySettings(settings: AudioSettings, forceEnable: Boolean = false): DspEngineState {
        val active = settings.isGlobalBoostEnabled || forceEnable
        if (!active) {
            releaseEffects()
            val standby = DspEngineState(
                mode = DspEngineMode.STANDBY,
                sessionId = sessionId,
                appliedPreampDb = 0f,
                appliedLoudnessMb = 0,
                limiterActive = false,
                statusDetail = "Bypass off — standard Android attenuation",
            )
            _state.value = standby
            return standby
        }

        var dynamicsOk = false
        var dynamicsError: String? = null

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                val dp = ensureDynamicsProcessing()
                if (dp != null) {
                    dp.enabled = true
                    dp.setInputGainAllChannelsTo(settings.preampGainDb)

                    val bandCount = EQ_BAND_FREQUENCIES.size
                    val eq = DynamicsProcessing.Eq(true, true, bandCount)
                    for (i in 0 until bandCount) {
                        val band = DynamicsProcessing.EqBand(
                            true,
                            EQ_BAND_FREQUENCIES[i],
                            settings.eqBandGainsDb.getOrElse(i) { 0f },
                        )
                        eq.setBand(i, band)
                    }
                    dp.setPreEqAllChannelsTo(eq)

                    val limiter = DynamicsProcessing.Limiter(
                        true,
                        settings.isLimiterEnabled,
                        0,
                        1.0f,
                        60.0f,
                        10.0f,
                        settings.limiterThresholdDb,
                        0.0f,
                    )
                    dp.setLimiterAllChannelsTo(limiter)
                    dynamicsOk = true
                }
            } catch (e: Exception) {
                dynamicsError = e.message ?: e::class.java.simpleName
                releaseDynamicsOnly()
            }
        }

        // If DynamicsProcessing works, LoudnessEnhancer adds only the dedicated loudness stage.
        // If DynamicsProcessing is blocked by OEM on session 0, scale LoudnessEnhancer by preampGainDb too!
        val effectiveLoudnessMb = if (dynamicsOk) {
            settings.loudnessBoostMb
        } else {
            (settings.loudnessBoostMb + (settings.preampGainDb * 100f).roundToInt()).coerceIn(0, 2000)
        }

        var loudnessOk = false
        var loudnessError: String? = null
        try {
            val le = ensureLoudnessEnhancer()
            if (le != null) {
                le.setTargetGain(effectiveLoudnessMb)
                le.enabled = effectiveLoudnessMb > 0
                loudnessOk = true
            }
        } catch (e: Exception) {
            loudnessError = e.message ?: e::class.java.simpleName
            releaseLoudnessOnly()
        }

        val newState = when {
            dynamicsOk -> DspEngineState(
                mode = DspEngineMode.ACTIVE_DYNAMICS_HAL,
                sessionId = sessionId,
                appliedPreampDb = settings.preampGainDb,
                appliedLoudnessMb = if (loudnessOk) effectiveLoudnessMb else 0,
                limiterActive = settings.isLimiterEnabled,
                statusDetail = if (sessionId == 0) {
                    "HAL DSP armed (+${settings.preampGainDb} dB, 0 ms lag)"
                } else {
                    "HAL DSP active on app session #$sessionId (+${settings.preampGainDb} dB)"
                },
            )

            loudnessOk -> DspEngineState(
                mode = DspEngineMode.ACTIVE_LOUDNESS_FALLBACK,
                sessionId = sessionId,
                appliedPreampDb = settings.preampGainDb,
                appliedLoudnessMb = effectiveLoudnessMb,
                limiterActive = false,
                statusDetail = "Loudness HAL active (+${effectiveLoudnessMb} mB)" +
                    (dynamicsError?.let { " • Dynamics blocked ($it)" } ?: ""),
            )

            else -> DspEngineState(
                mode = DspEngineMode.RESTRICTED_BY_OEM,
                sessionId = sessionId,
                appliedPreampDb = 0f,
                appliedLoudnessMb = 0,
                limiterActive = false,
                statusDetail = "Session $sessionId blocked by OEM HAL — enable System Capture or USB Player (${dynamicsError ?: loudnessError ?: "restricted"})",
            )
        }

        _state.value = newState
        return newState
    }

    private fun ensureDynamicsProcessing(): DynamicsProcessing? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        dynamicsProcessing?.let { return it }

        val buildConfig = { frameMs: Float ->
            DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                2,
                true,
                EQ_BAND_FREQUENCIES.size,
                false,
                0,
                false,
                0,
                true,
            )
                .setPreferredFrameDuration(frameMs)
                .build()
        }

        val instance = try {
            DynamicsProcessing(0, sessionId, buildConfig(4.0f))
        } catch (_: Exception) {
            DynamicsProcessing(0, sessionId, buildConfig(10.0f))
        }
        return instance.also {
            dynamicsProcessing = it
        }
    }

    private fun ensureLoudnessEnhancer(): LoudnessEnhancer? {
        loudnessEnhancer?.let { return it }
        return LoudnessEnhancer(sessionId).also {
            loudnessEnhancer = it
        }
    }

    fun releaseEffects() {
        releaseDynamicsOnly()
        releaseLoudnessOnly()
    }

    private fun releaseDynamicsOnly() {
        try {
            dynamicsProcessing?.enabled = false
            dynamicsProcessing?.release()
        } catch (_: Exception) {
        }
        dynamicsProcessing = null
    }

    private fun releaseLoudnessOnly() {
        try {
            loudnessEnhancer?.enabled = false
            loudnessEnhancer?.release()
        } catch (_: Exception) {
        }
        loudnessEnhancer = null
    }
}
