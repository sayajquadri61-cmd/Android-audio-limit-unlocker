package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.audioDataStore: DataStore<Preferences> by preferencesDataStore(name = "directamp_settings")

class AudioSettingsRepository(private val context: Context) {

    private object Keys {
        val GLOBAL_BOOST_ENABLED = booleanPreferencesKey("global_boost_enabled")
        val PREAMP_GAIN_DB = floatPreferencesKey("preamp_gain_db")
        val LOUDNESS_BOOST_MB = intPreferencesKey("loudness_boost_mb")
        val EQ_BANDS_CSV = stringPreferencesKey("eq_bands_csv")
        val LIMITER_ENABLED = booleanPreferencesKey("limiter_enabled")
        val LIMITER_THRESHOLD_DB = floatPreferencesKey("limiter_threshold_db")
        val PRESET_ID = stringPreferencesKey("preset_id")
        val BIT_PERFECT_MODE = booleanPreferencesKey("bit_perfect_mode")
        val LOW_LATENCY_MODE = booleanPreferencesKey("low_latency_mode")
        val COMPAT_LOUDNESS_ONLY = booleanPreferencesKey("compat_loudness_only")
        val CAST_OUTPUT_PROFILE = stringPreferencesKey("cast_output_profile")
        val CAST_PREFER_EXCLUSIVE_USB = booleanPreferencesKey("cast_prefer_exclusive_usb")
        val FORCE_PER_APP_SESSION_HOOK = booleanPreferencesKey("force_per_app_session_hook")
        val CAST_MUTE_PHONE_SPEAKER = booleanPreferencesKey("cast_mute_phone_speaker")
    }

    val settingsFlow: Flow<AudioSettings> = context.audioDataStore.data.map { prefs ->
        val defaultPreset = BUILTIN_EQ_PRESETS.first()
        val parsedBands = prefs[Keys.EQ_BANDS_CSV]
            ?.split(",")
            ?.mapNotNull { it.toFloatOrNull() }
            ?.takeIf { it.size == EQ_BAND_FREQUENCIES.size }
            ?: defaultPreset.bandGainsDb

        AudioSettings(
            isGlobalBoostEnabled = prefs[Keys.GLOBAL_BOOST_ENABLED] ?: false,
            preampGainDb = (prefs[Keys.PREAMP_GAIN_DB] ?: defaultPreset.preampGainDb).coerceIn(0f, 15f),
            loudnessBoostMb = (prefs[Keys.LOUDNESS_BOOST_MB] ?: defaultPreset.loudnessBoostMb).coerceIn(0, 1200),
            eqBandGainsDb = parsedBands,
            isLimiterEnabled = prefs[Keys.LIMITER_ENABLED] ?: true,
            limiterThresholdDb = (prefs[Keys.LIMITER_THRESHOLD_DB] ?: -1.0f).coerceIn(-6f, 0f),
            selectedPresetId = prefs[Keys.PRESET_ID] ?: defaultPreset.id,
            isBitPerfectMode = prefs[Keys.BIT_PERFECT_MODE] ?: true,
            isLowLatencyMode = prefs[Keys.LOW_LATENCY_MODE] ?: true,
            useCompatibilityLoudnessOnly = prefs[Keys.COMPAT_LOUDNESS_ONLY] ?: false,
            castOutputProfile = CastOutputProfile.entries.firstOrNull {
                it.id == prefs[Keys.CAST_OUTPUT_PROFILE]
            } ?: CastOutputProfile.HI_RES_24_96,
            castPreferExclusiveUsb = prefs[Keys.CAST_PREFER_EXCLUSIVE_USB] ?: true,
            forcePerAppSessionHook = prefs[Keys.FORCE_PER_APP_SESSION_HOOK] ?: true,
            castMutePhoneSpeaker = prefs[Keys.CAST_MUTE_PHONE_SPEAKER] ?: false,
        )
    }

    suspend fun setGlobalBoostEnabled(enabled: Boolean) {
        context.audioDataStore.edit { it[Keys.GLOBAL_BOOST_ENABLED] = enabled }
    }

    suspend fun setPreampGainDb(gainDb: Float) {
        context.audioDataStore.edit {
            it[Keys.PREAMP_GAIN_DB] = gainDb.coerceIn(0f, 15f)
            it[Keys.PRESET_ID] = "custom"
        }
    }

    suspend fun setLoudnessBoostMb(boostMb: Int) {
        context.audioDataStore.edit {
            it[Keys.LOUDNESS_BOOST_MB] = boostMb.coerceIn(0, 1200)
            it[Keys.PRESET_ID] = "custom"
        }
    }

    suspend fun setEqBand(bandIndex: Int, gainDb: Float) {
        context.audioDataStore.edit { prefs ->
            val current = prefs[Keys.EQ_BANDS_CSV]
                ?.split(",")
                ?.mapNotNull { it.toFloatOrNull() }
                ?.takeIf { it.size == EQ_BAND_FREQUENCIES.size }
                ?.toMutableList()
                ?: BUILTIN_EQ_PRESETS.first().bandGainsDb.toMutableList()
            if (bandIndex in current.indices) {
                current[bandIndex] = gainDb.coerceIn(-12f, 12f)
                prefs[Keys.EQ_BANDS_CSV] = current.joinToString(",")
                prefs[Keys.PRESET_ID] = "custom"
            }
        }
    }

    suspend fun resetEqFlat() {
        context.audioDataStore.edit { prefs ->
            prefs[Keys.EQ_BANDS_CSV] = List(EQ_BAND_FREQUENCIES.size) { 0f }.joinToString(",")
            prefs[Keys.PRESET_ID] = "custom"
        }
    }

    suspend fun applyPreset(preset: EqPreset) {
        context.audioDataStore.edit { prefs ->
            prefs[Keys.PRESET_ID] = preset.id
            prefs[Keys.PREAMP_GAIN_DB] = preset.preampGainDb.coerceIn(0f, 15f)
            prefs[Keys.LOUDNESS_BOOST_MB] = preset.loudnessBoostMb.coerceIn(0, 1200)
            prefs[Keys.EQ_BANDS_CSV] = preset.bandGainsDb.joinToString(",")
        }
    }

    suspend fun setLimiterEnabled(enabled: Boolean) {
        context.audioDataStore.edit { it[Keys.LIMITER_ENABLED] = enabled }
    }

    suspend fun setLimiterThresholdDb(thresholdDb: Float) {
        context.audioDataStore.edit { it[Keys.LIMITER_THRESHOLD_DB] = thresholdDb.coerceIn(-6f, 0f) }
    }

    suspend fun setBitPerfectMode(enabled: Boolean) {
        context.audioDataStore.edit { it[Keys.BIT_PERFECT_MODE] = enabled }
    }

    suspend fun setLowLatencyMode(enabled: Boolean) {
        context.audioDataStore.edit { it[Keys.LOW_LATENCY_MODE] = enabled }
    }

    suspend fun setCompatibilityLoudnessOnly(enabled: Boolean) {
        context.audioDataStore.edit { it[Keys.COMPAT_LOUDNESS_ONLY] = enabled }
    }

    suspend fun setCastOutputProfile(profile: CastOutputProfile) {
        context.audioDataStore.edit { it[Keys.CAST_OUTPUT_PROFILE] = profile.id }
    }

    suspend fun setCastPreferExclusiveUsb(prefer: Boolean) {
        context.audioDataStore.edit { it[Keys.CAST_PREFER_EXCLUSIVE_USB] = prefer }
    }

    suspend fun setForcePerAppSessionHook(enabled: Boolean) {
        context.audioDataStore.edit { it[Keys.FORCE_PER_APP_SESSION_HOOK] = enabled }
    }

    suspend fun setCastMutePhoneSpeaker(mute: Boolean) {
        context.audioDataStore.edit { it[Keys.CAST_MUTE_PHONE_SPEAKER] = mute }
    }
}
