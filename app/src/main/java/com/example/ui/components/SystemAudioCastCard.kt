package com.example.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cast
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.AudioSettings
import com.example.data.CastOutputProfile
import com.example.data.SystemCastState
import com.example.ui.theme.AmberPeak
import com.example.ui.theme.CoralClip
import com.example.ui.theme.CyanSignal

@Composable
fun SystemAudioCastCard(
    settings: AudioSettings,
    castState: SystemCastState,
    onToggleCast: () -> Unit,
    onSelectProfile: (CastOutputProfile) -> Unit,
    onTogglePreferExclusiveUsb: (Boolean) -> Unit,
    onToggleMuteSpeaker: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val accent = when {
        castState.isCapturing -> CyanSignal
        castState.errorMessage != null -> CoralClip
        else -> AmberPeak
    }

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            1.dp,
            if (castState.isCapturing) CyanSignal.copy(alpha = 0.6f)
            else MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
        ),
        shape = MaterialTheme.shapes.large,
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Default.Cast,
                        contentDescription = "System Audio Cast",
                        tint = accent,
                    )
                    Column {
                        Text(
                            text = "System Audio Cast (Screen Capture)",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Normal audio → ${settings.castOutputProfile.label} converter",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                StatusPill(
                    label = if (castState.isCapturing) "LIVE CAST" else "24B / 96K",
                    accentColor = accent,
                )
            }

            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(CastOutputProfile.entries, key = { it.id }) { profile ->
                    val selected = settings.castOutputProfile == profile
                    FilterChip(
                        selected = selected,
                        enabled = !castState.isCapturing,
                        onClick = { onSelectProfile(profile) },
                        label = {
                            Text(
                                text = profile.label,
                                style = MaterialTheme.typography.labelMedium,
                            )
                        },
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .testTag("cast_profile_chip_${profile.id}"),
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = CyanSignal.copy(alpha = 0.18f),
                            selectedLabelColor = CyanSignal,
                        ),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "UAPP Exclusive USB Direct Cast",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Bypasses Android HAL to prevent USB doubled-wave echo & stream 24-bit/96kHz directly",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Switch(
                    checked = settings.castPreferExclusiveUsb,
                    enabled = !castState.isCapturing,
                    onCheckedChange = onTogglePreferExclusiveUsb,
                    modifier = Modifier.testTag("cast_exclusive_usb_switch"),
                    colors = SwitchDefaults.colors(
                        checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                        checkedTrackColor = CyanSignal,
                    ),
                )
            }

            if (settings.castPreferExclusiveUsb) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Mute Phone Speaker (Direct AUX Mode)",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Silences speaker while USB DAC plays at 0 dB (turn off if your phone mutes capture)",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Switch(
                        checked = settings.castMutePhoneSpeaker,
                        enabled = !castState.isCapturing,
                        onCheckedChange = onToggleMuteSpeaker,
                        modifier = Modifier.testTag("cast_mute_speaker_switch"),
                        colors = SwitchDefaults.colors(
                            checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                            checkedTrackColor = AmberPeak,
                        ),
                    )
                }
            }

            if (castState.isCapturing) {
                StereoPeakMeter(
                    leftLevel = castState.peakLeft,
                    rightLevel = castState.peakRight,
                )
            }

            Text(
                text = castState.errorMessage ?: castState.statusDetail,
                style = MaterialTheme.typography.labelMedium,
                color = if (castState.errorMessage != null) CoralClip else accent,
            )

            if (castState.isCapturing && castState.isExclusiveUsbActive) {
                Text(
                    text = "Exclusive USB active: if your phone's built-in speaker still plays, turn speaker volume down slightly while USB stays at 0 dB max.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Button(
                onClick = onToggleCast,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .testTag("system_cast_toggle_button"),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (castState.isCapturing) CoralClip else CyanSignal,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                Icon(
                    imageVector = if (castState.isCapturing) Icons.Default.Stop else Icons.Default.Cast,
                    contentDescription = null,
                )
                Spacer(Modifier.size(8.dp))
                Text(
                    text = if (castState.isCapturing) {
                        "Stop System Audio Cast"
                    } else {
                        "Start System Audio Cast (${settings.castOutputProfile.label})"
                    },
                )
            }
        }
    }
}
