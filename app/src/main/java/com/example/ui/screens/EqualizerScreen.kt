package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.AudioSettings
import com.example.data.BUILTIN_EQ_PRESETS
import com.example.data.EQ_BAND_LABELS
import com.example.data.EqPreset
import com.example.ui.components.FrequencyCurveCanvas
import com.example.ui.theme.AmberPeak
import com.example.ui.theme.CoralClip
import com.example.ui.theme.CyanSignal
import kotlin.math.roundToInt

@Composable
fun EqualizerScreen(
    settings: AudioSettings,
    onBandChange: (Int, Float) -> Unit,
    onResetFlat: () -> Unit,
    onApplyPreset: (EqPreset) -> Unit,
    onLoudnessBoostChange: (Int) -> Unit,
    onLimiterEnabledChange: (Boolean) -> Unit,
    onLimiterThresholdChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 720.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = "10-Band EQ & Limiter",
                            style = MaterialTheme.typography.headlineMedium,
                        )
                        Text(
                            text = "HAL Pre-EQ & True-Peak Protection",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    OutlinedButton(
                        onClick = onResetFlat,
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("eq_reset_button"),
                    ) {
                        Icon(Icons.Default.RestartAlt, contentDescription = null)
                        Text(text = stringResource(R.string.eq_reset))
                    }
                }

                // Preset Chips
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(BUILTIN_EQ_PRESETS, key = { it.id }) { preset ->
                        val selected = settings.selectedPresetId == preset.id
                        FilterChip(
                            selected = selected,
                            onClick = { onApplyPreset(preset) },
                            label = {
                                Text(
                                    text = preset.name,
                                    style = MaterialTheme.typography.labelMedium,
                                )
                            },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("eq_preset_${preset.id}"),
                            colors = FilterChipDefaults.filterChipColors(
                                selectedContainerColor = CyanSignal.copy(alpha = 0.18f),
                                selectedLabelColor = CyanSignal,
                            ),
                        )
                    }
                }

                // Frequency Curve Canvas
                FrequencyCurveCanvas(bandGainsDb = settings.eqBandGainsDb)

                // 10-Band Fader Matrix
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
                    shape = MaterialTheme.shapes.large,
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        settings.eqBandGainsDb.forEachIndexed { index, gain ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = EQ_BAND_LABELS[index],
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.width(34.dp),
                                )
                                Slider(
                                    value = gain,
                                    onValueChange = { onBandChange(index, (it * 2f).roundToInt() / 2f) },
                                    valueRange = -12f..12f,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("eq_band_slider_$index"),
                                    colors = SliderDefaults.colors(
                                        thumbColor = if (gain > 0f) CyanSignal else AmberPeak,
                                        activeTrackColor = if (gain > 0f) CyanSignal else AmberPeak,
                                        inactiveTrackColor = MaterialTheme.colorScheme.outline,
                                    ),
                                )
                                Text(
                                    text = if (gain >= 0) "+${String.format("%.1f", gain)}" else String.format("%.1f", gain),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (gain > 0f) CyanSignal else if (gain < 0f) AmberPeak else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.width(44.dp),
                                )
                            }
                        }
                    }
                }

                // Loudness & True-Peak Limiter Card
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
                    shape = MaterialTheme.shapes.large,
                ) {
                    Column(
                        modifier = Modifier.padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Shield,
                                    contentDescription = "Limiter",
                                    tint = if (settings.isLimiterEnabled) CyanSignal else CoralClip,
                                )
                                Text(
                                    text = stringResource(R.string.eq_limiter_title),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                            }
                            Switch(
                                checked = settings.isLimiterEnabled,
                                onCheckedChange = onLimiterEnabledChange,
                                modifier = Modifier.testTag("limiter_switch"),
                                colors = SwitchDefaults.colors(checkedTrackColor = CyanSignal),
                            )
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "Limiter Ceiling Threshold",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    text = "${String.format("%.1f", settings.limiterThresholdDb)} dB",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = AmberPeak,
                                )
                            }
                            Slider(
                                value = settings.limiterThresholdDb,
                                onValueChange = { onLimiterThresholdChange((it * 2f).roundToInt() / 2f) },
                                valueRange = -6f..0f,
                                enabled = settings.isLimiterEnabled,
                                modifier = Modifier.testTag("limiter_threshold_slider"),
                                colors = SliderDefaults.colors(
                                    thumbColor = AmberPeak,
                                    activeTrackColor = AmberPeak,
                                    inactiveTrackColor = MaterialTheme.colorScheme.outline,
                                ),
                            )
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "Loudness Enhancer Stage",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    text = "+${settings.loudnessBoostMb} mB",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = CyanSignal,
                                )
                            }
                            Slider(
                                value = settings.loudnessBoostMb.toFloat(),
                                onValueChange = { onLoudnessBoostChange(it.roundToInt()) },
                                valueRange = 0f..1200f,
                                modifier = Modifier.testTag("loudness_boost_slider"),
                                colors = SliderDefaults.colors(
                                    thumbColor = CyanSignal,
                                    activeTrackColor = CyanSignal,
                                    inactiveTrackColor = MaterialTheme.colorScheme.outline,
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}
