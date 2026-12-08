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
    private var currentPreEqActive: Boolean = false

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
        val combinedPreampDb = (settings.preampGainDb + settings.loudnessBoostMb / 100f).coerceIn(0f, 15.0f)

        val needsEq = settings.eqBandGainsDb.any { kotlin.math.abs(it) >= 0.05f }
        if (!settings.useCompatibilityLoudnessOnly && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                if (dynamicsProcessing != null && currentPreEqActive != needsEq) {
                    releaseDynamicsOnly()
                }
                val dp = ensureDynamicsProcessing(enablePreEq = needsEq)
                if (dp != null) {
                    if (!dp.enabled) {
                        dp.enabled = true
                    }
                    dp.setInputGainAllChannelsTo(combinedPreampDb)

                    if (needsEq) {
                        val bandCount = EQ_BAND_FREQUENCIES.size
                        val eq = DynamicsProcessing.Eq(true, true, bandCount)
                        for (i in 0 until bandCount) {
                            val band = DynamicsProcessing.EqBand(
                                true,
                                EQ_BAND_FREQUENCIES[i],
                                settings.eqBandGainsDb.getOrElse(i) { 0f }.coerceIn(-12f, 12f),
                            )
                            eq.setBand(i, band)
                        }
                        dp.setPreEqAllChannelsTo(eq)
                    }

                    val safeThreshold = settings.limiterThresholdDb.coerceIn(-6.0f, -0.8f)
                    val limiter = DynamicsProcessing.Limiter(
                        true,
                        settings.isLimiterEnabled,
                        0,
                        1.0f,
                        120.0f,
                        30.0f,
                        safeThreshold,
                        0.0f,
                    )
                    dp.setLimiterAllChannelsTo(limiter)
                    dynamicsOk = true
                }
            } catch (e: Exception) {
                dynamicsError = e.message ?: e::class.java.simpleName
                releaseDynamicsOnly()
            }
        } else {
            releaseDynamicsOnly()
        }

        // Never stack LoudnessEnhancer on top of DynamicsProcessing (causes clipping & stuttering).
        // Only engage LoudnessEnhancer when DynamicsProcessing is bypassed or blocked by OEM HAL.
        var loudnessOk = false
        var loudnessError: String? = null
        val fallbackLoudnessMb = (settings.preampGainDb * 100f).roundToInt().coerceIn(0, 1200)

        if (dynamicsOk) {
            releaseLoudnessOnly()
        } else {
            try {
                val le = ensureLoudnessEnhancer()
                if (le != null) {
                    le.setTargetGain(fallbackLoudnessMb)
                    val shouldEnable = fallbackLoudnessMb > 0
                    if (le.enabled != shouldEnable) {
                        le.enabled = shouldEnable
                    }
                    loudnessOk = true
                }
            } catch (e: Exception) {
                loudnessError = e.message ?: e::class.java.simpleName
                releaseLoudnessOnly()
            }
        }

        val newState = when {
            dynamicsOk -> DspEngineState(
                mode = DspEngineMode.ACTIVE_DYNAMICS_HAL,
                sessionId = sessionId,
                appliedPreampDb = combinedPreampDb,
                appliedLoudnessMb = 0,
                limiterActive = settings.isLimiterEnabled,
                statusDetail = if (sessionId == 0) {
                    "Clean Time-Domain HAL DSP (+${String.format("%.1f", combinedPreampDb)} dB, 0 ms lag)"
                } else {
                    "HAL DSP active on app session #$sessionId (+${String.format("%.1f", combinedPreampDb)} dB)"
                },
            )

            loudnessOk -> DspEngineState(
                mode = DspEngineMode.ACTIVE_LOUDNESS_FALLBACK,
                sessionId = sessionId,
                appliedPreampDb = fallbackLoudnessMb / 100f,
                appliedLoudnessMb = fallbackLoudnessMb,
                limiterActive = false,
                statusDetail = if (settings.useCompatibilityLoudnessOnly) {
                    "Compatibility Loudness HAL active (+${fallbackLoudnessMb} mB, 0 ms lag)"
                } else {
                    "Loudness HAL active (+${fallbackLoudnessMb} mB)" +
                        (dynamicsError?.let { " • Dynamics fallback ($it)" } ?: "")
                },
            )

            else -> DspEngineState(
                mode = DspEngineMode.RESTRICTED_BY_OEM,
                sessionId = sessionId,
                appliedPreampDb = 0f,
                appliedLoudnessMb = 0,
                limiterActive = false,
                statusDetail = "Session $sessionId blocked by OEM HAL — use Built-in Browser or USB Player (${dynamicsError ?: loudnessError ?: "restricted"})",
            )
        }

        _state.value = newState
        return newState
    }

    private fun ensureDynamicsProcessing(enablePreEq: Boolean): DynamicsProcessing? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
        dynamicsProcessing?.let { return it }

        val buildConfig = { frameMs: Float? ->
            val builder = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_TIME_RESOLUTION,
                2,
                enablePreEq,
                if (enablePreEq) EQ_BAND_FREQUENCIES.size else 0,
                false,
                0,
                false,
                0,
                true,
            )
            if (frameMs != null) {
                builder.setPreferredFrameDuration(frameMs)
            }
            builder.build()
        }

        val instance = try {
            DynamicsProcessing(10000, sessionId, buildConfig(10.0f))
        } catch (_: Exception) {
            try {
                DynamicsProcessing(10000, sessionId, buildConfig(null))
            } catch (_: Exception) {
                DynamicsProcessing(0, sessionId, buildConfig(null))
            }
        }
        currentPreEqActive = enablePreEq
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
