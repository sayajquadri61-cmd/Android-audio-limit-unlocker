package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.OutputRouteInfo
import com.example.data.SystemAudioTelemetry
import com.example.ui.components.StatusPill
import com.example.ui.theme.AmberPeak
import com.example.ui.theme.CyanSignal

@Composable
fun DiagnosticsScreen(
    telemetry: SystemAudioTelemetry,
    diagnosticLogs: List<String>,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 720.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = "HAL & USB Inspector",
                        style = MaterialTheme.typography.headlineMedium,
                    )
                    Text(
                        text = "Android Audio Output Endpoints & UAC Logs",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .testTag("inspector_refresh_button"),
                ) {
                    Icon(
                        imageVector = Icons.Default.Refresh,
                        contentDescription = "Refresh output devices",
                    )
                }
            }
        }

        item {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 720.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, CyanSignal.copy(alpha = 0.45f)),
                shape = MaterialTheme.shapes.large,
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Default.Info, contentDescription = null, tint = CyanSignal)
                        Text(
                            text = "How Zero-Lag Global Bypass Works",
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                    Text(
                        text = "1. Global HAL DSP: Attaches DynamicsProcessing or Clean Loudness to Android's output mix (0 ms extra loopback lag). If your phone's USB HAL ignores global DSP, use DirectAmp's Browser or USB Player for direct 32-bit boost.\n" +
                            "2. UAPP Hardware Unlock: Temporarily claims USB AudioControl EP0, unmutes and sets Feature Units to MAX (0 dB), then immediately re-attaches kernel snd-usb-audio via USBDEVFS_CONNECT.\n" +
                            "3. UAPP Exclusive USB Direct: With Bit-Perfect Mode ON and USB permission granted, Test Sound and USB Player stream directly via native Isochronous USB URBs at 0 dB DAC hardware gain.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }

        item {
            Text(
                text = "Detected Audio Output Routes (${telemetry.outputRoutes.size})",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 720.dp),
            )
        }

        items(telemetry.outputRoutes, key = { it.id }) { route ->
            OutputRouteCard(route = route)
        }

        item {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 720.dp),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
                shape = MaterialTheme.shapes.large,
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(Icons.Default.Terminal, contentDescription = null, tint = AmberPeak)
                        Text(
                            text = "USB Control Transfer Log",
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                    if (diagnosticLogs.isEmpty()) {
                        Text(
                            text = "No USB Audio Class transfers logged yet.",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    } else {
                        diagnosticLogs.forEach { line ->
                            Text(
                                text = line,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OutputRouteCard(route: OutputRouteInfo) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .widthIn(max = 720.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = BorderStroke(
            1.dp,
            if (route.isUsbAudio) CyanSignal.copy(alpha = 0.55f)
            else MaterialTheme.colorScheme.outline.copy(alpha = 0.4f),
        ),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = route.productName,
                        style = MaterialTheme.typography.titleSmall,
                    )
                    Text(
                        text = "${route.typeLabel} • ID #${route.id}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (route.supportsBitPerfect) {
                    StatusPill(label = "BIT-PERFECT", accentColor = CyanSignal)
                } else if (route.isUsbAudio) {
                    StatusPill(label = "USB AUDIO", accentColor = AmberPeak)
                }
            }
            if (route.sampleRates.isNotEmpty()) {
                Text(
                    text = "Rates: ${route.sampleRates.joinToString(", ") { "${it / 1000f}k" }}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (route.encodings.isNotEmpty()) {
                Text(
                    text = "Encodings: ${route.encodings.joinToString(", ")}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (route.bitPerfectFormatSummary != null) {
                Text(
                    text = "Bit-Perfect Profile: ${route.bitPerfectFormatSummary}",
                    style = MaterialTheme.typography.labelSmall,
                    color = CyanSignal,
                )
            }
        }
    }
}
