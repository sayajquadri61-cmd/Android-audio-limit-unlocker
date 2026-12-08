package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.AudioSettings
import com.example.data.PlayerState
import com.example.data.SystemAudioTelemetry
import com.example.ui.components.StatusPill
import com.example.ui.components.StereoPeakMeter
import com.example.ui.components.TelemetryTile
import com.example.ui.theme.AmberPeak
import com.example.ui.theme.CyanSignal
import java.util.Locale

@Composable
fun UsbPlayerScreen(
    settings: AudioSettings,
    playerState: PlayerState,
    telemetry: SystemAudioTelemetry,
    onAddTracks: (List<Uri>) -> Unit,
    onRemoveTrack: (String) -> Unit,
    onPlayTrackAt: (Int) -> Unit,
    onTogglePlayPause: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onNextTrack: () -> Unit,
    onPreviousTrack: () -> Unit,
    onToggleBitPerfect: (Boolean) -> Unit,
    onToggleLowLatency: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
    ) { uris ->
        if (uris.isNotEmpty()) {
            onAddTracks(uris)
        }
    }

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
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column {
                        Text(
                            text = "USB Direct Player",
                            style = MaterialTheme.typography.headlineMedium,
                        )
                        Text(
                            text = if (telemetry.isUsbRouteConnected) {
                                "Routed to ${telemetry.activeRouteLabel}"
                            } else {
                                "Ready • Plug USB DAC for Bit-Perfect route"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Button(
                        onClick = { filePicker.launch(arrayOf("audio/*")) },
                        modifier = Modifier
                            .height(48.dp)
                            .testTag("add_audio_files_button"),
                        colors = ButtonDefaults.buttonColors(containerColor = CyanSignal),
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(Modifier.size(6.dp))
                        Text(text = stringResource(R.string.player_add_tracks))
                    }
                }

                // USB Direct Mode Toggles
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
                    shape = MaterialTheme.shapes.large,
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.player_bit_perfect),
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    text = "Bypasses Android AudioFlinger mixer on USB DACs (Android 14+)",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = settings.isBitPerfectMode,
                                onCheckedChange = onToggleBitPerfect,
                                modifier = Modifier.testTag("bit_perfect_switch"),
                                colors = SwitchDefaults.colors(checkedTrackColor = CyanSignal),
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = stringResource(R.string.player_low_latency),
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                Text(
                                    text = "Minimal PCM buffer via PERFORMANCE_MODE_LOW_LATENCY",
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = settings.isLowLatencyMode,
                                onCheckedChange = onToggleLowLatency,
                                modifier = Modifier.testTag("low_latency_switch"),
                                colors = SwitchDefaults.colors(checkedTrackColor = AmberPeak),
                            )
                        }
                    }
                }

                // Active Transport Console
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(
                        1.dp,
                        if (playerState.isPlaying) CyanSignal.copy(alpha = 0.6f)
                        else MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                    ),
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
                            StatusPill(
                                label = when {
                                    playerState.isBitPerfectActive -> "BIT-PERFECT USB"
                                    playerState.isLowLatencyActive -> "LOW-LATENCY PCM"
                                    else -> "AUDIO TRACK"
                                },
                                accentColor = if (playerState.isBitPerfectActive) CyanSignal else AmberPeak,
                            )
                            Text(
                                text = "${String.format("%.1f", playerState.outputSampleRateHz / 1000f)} kHz • ${playerState.outputBitDepth}-bit",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }

                        val track = playerState.currentTrack
                        if (track == null) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 18.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Surface(
                                    shape = CircleShape,
                                    color = CyanSignal.copy(alpha = 0.14f),
                                    modifier = Modifier.size(64.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Usb,
                                        contentDescription = null,
                                        tint = CyanSignal,
                                        modifier = Modifier.padding(16.dp),
                                    )
                                }
                                Text(
                                    text = stringResource(R.string.player_empty_title),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    text = stringResource(R.string.player_empty_subtitle),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        } else {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Surface(
                                    shape = MaterialTheme.shapes.medium,
                                    color = CyanSignal.copy(alpha = 0.14f),
                                    modifier = Modifier.size(54.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.GraphicEq,
                                        contentDescription = null,
                                        tint = CyanSignal,
                                        modifier = Modifier.padding(13.dp),
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = track.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Text(
                                        text = track.artist,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }

                            StereoPeakMeter(
                                leftLevel = playerState.peakLeft,
                                rightLevel = playerState.peakRight,
                            )

                            val maxDur = playerState.durationMs.coerceAtLeast(1L)
                            Slider(
                                value = playerState.positionMs.toFloat().coerceIn(0f, maxDur.toFloat()),
                                onValueChange = { onSeekTo(it.toLong()) },
                                valueRange = 0f..maxDur.toFloat(),
                                modifier = Modifier.testTag("player_seek_slider"),
                                colors = SliderDefaults.colors(
                                    thumbColor = CyanSignal,
                                    activeTrackColor = CyanSignal,
                                    inactiveTrackColor = MaterialTheme.colorScheme.outline,
                                ),
                            )

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = formatTimeMs(playerState.positionMs),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Text(
                                    text = formatTimeMs(playerState.durationMs),
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceEvenly,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton(
                                    onClick = onPreviousTrack,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("player_prev_button"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.SkipPrevious,
                                        contentDescription = "Previous Track",
                                        modifier = Modifier.size(32.dp),
                                    )
                                }

                                FilledIconButton(
                                    onClick = onTogglePlayPause,
                                    modifier = Modifier
                                        .size(64.dp)
                                        .testTag("player_play_pause_button"),
                                    colors = IconButtonDefaults.filledIconButtonColors(
                                        containerColor = CyanSignal,
                                        contentColor = MaterialTheme.colorScheme.onPrimary,
                                    ),
                                ) {
                                    Icon(
                                        imageVector = if (playerState.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                        contentDescription = if (playerState.isPlaying) "Pause" else "Play",
                                        modifier = Modifier.size(34.dp),
                                    )
                                }

                                IconButton(
                                    onClick = onNextTrack,
                                    modifier = Modifier
                                        .minimumInteractiveComponentSize()
                                        .testTag("player_next_button"),
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.SkipNext,
                                        contentDescription = "Next Track",
                                        modifier = Modifier.size(32.dp),
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                TelemetryTile(
                                    title = "BUFFER LATENCY",
                                    value = "${playerState.bufferLatencyMs} ms",
                                    accent = CyanSignal,
                                    modifier = Modifier.weight(1f),
                                )
                                TelemetryTile(
                                    title = "PIPELINE",
                                    value = if (playerState.isBitPerfectActive) "Direct USB" else "DSP + Track",
                                    accent = AmberPeak,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }

                        Text(
                            text = playerState.statusMessage,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        if (playerState.queue.isNotEmpty()) {
            item {
                Text(
                    text = "Playback Queue (${playerState.queue.size})",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 720.dp),
                )
            }

            itemsIndexed(playerState.queue, key = { _, item -> item.id }) { index, track ->
                val isCurrent = index == playerState.currentIndex
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 720.dp)
                        .clickable { onPlayTrackAt(index) }
                        .testTag("queue_track_$index"),
                    colors = CardDefaults.cardColors(
                        containerColor = if (isCurrent) CyanSignal.copy(alpha = 0.14f)
                        else MaterialTheme.colorScheme.surface,
                    ),
                    border = BorderStroke(
                        1.dp,
                        if (isCurrent) CyanSignal.copy(alpha = 0.55f)
                        else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
                    ),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.MusicNote,
                            contentDescription = null,
                            tint = if (isCurrent) CyanSignal else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = track.title,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Medium,
                                color = if (isCurrent) CyanSignal else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = "${track.artist} • ${formatTimeMs(track.durationMs)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        IconButton(
                            onClick = { onRemoveTrack(track.id) },
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("remove_track_$index"),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = "Remove track from queue",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun formatTimeMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60L
    val sec = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", min, sec)
}
