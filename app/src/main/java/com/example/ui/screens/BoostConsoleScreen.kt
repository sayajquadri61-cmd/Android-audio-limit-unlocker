package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.filled.Usb
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.AudioSettings
import com.example.data.BUILTIN_EQ_PRESETS
import com.example.data.CastOutputProfile
import com.example.data.DspEngineMode
import com.example.data.DspEngineState
import com.example.data.EqPreset
import com.example.data.OutputRouteInfo
import com.example.data.PlayerState
import com.example.data.SystemAudioTelemetry
import com.example.data.SystemCastState
import com.example.data.UsbAudioDeviceInfo
import com.example.ui.components.GainArcGauge
import com.example.ui.components.StatusPill
import com.example.ui.components.StereoPeakMeter
import com.example.ui.components.SystemAudioCastCard
import com.example.ui.components.TelemetryTile
import com.example.ui.theme.AmberPeak
import com.example.ui.theme.CoralClip
import com.example.ui.theme.CyanSignal
import kotlin.math.roundToInt

@Composable
fun BoostConsoleScreen(
    settings: AudioSettings,
    dspState: DspEngineState,
    telemetry: SystemAudioTelemetry,
    usbDevices: List<UsbAudioDeviceInfo>,
    playerState: PlayerState,
    castState: SystemCastState,
    activeSessionCount: Int,
    activePlaybackStreams: Int,
    onToggleGlobalBoost: (Boolean) -> Unit,
    onPreampGainChange: (Float) -> Unit,
    onApplyPreset: (EqPreset) -> Unit,
    onMediaVolumeChange: (Int) -> Unit,
    onRefreshScan: () -> Unit,
    onRequestUsbPermission: (String) -> Unit,
    onUnlockUsbHardware: (String, Boolean) -> Unit,
    onTestAudioOutput: () -> Unit,
    onToggleCompatibilityMode: (Boolean) -> Unit,
    onToggleSystemCast: () -> Unit,
    onSelectCastProfile: (CastOutputProfile) -> Unit,
    onToggleCastPreferExclusiveUsb: (Boolean) -> Unit,
    onToggleForcePerAppHook: (Boolean) -> Unit,
    onToggleCastMuteSpeaker: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeAccent = when {
        dspState.mode == DspEngineMode.ACTIVE_DYNAMICS_HAL -> CyanSignal
        dspState.mode == DspEngineMode.ACTIVE_LOUDNESS_FALLBACK -> AmberPeak
        dspState.mode == DspEngineMode.RESTRICTED_BY_OEM && activeSessionCount == 0 -> CoralClip
        dspState.mode == DspEngineMode.RESTRICTED_BY_OEM -> AmberPeak
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val usbOrHeadsetRoutes = telemetry.outputRoutes.filter {
        it.isUsbAudio || it.typeLabel.contains("Wired") || it.typeLabel.contains("Bluetooth")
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
                // Header strip
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.onBackground,
                        )
                        Text(
                            text = telemetry.activeRouteLabel,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        StatusPill(
                            label = if (settings.isGlobalBoostEnabled) "0ms HAL" else "STANDBY",
                            accentColor = activeAccent,
                        )
                        IconButton(
                            onClick = onRefreshScan,
                            modifier = Modifier
                                .minimumInteractiveComponentSize()
                                .testTag("refresh_audio_scan_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Refresh,
                                contentDescription = "Scan USB DAC and audio routes",
                                tint = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }

                // Hero Card: Zero-Latency Global 20% Lock Bypass
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(
                        1.dp,
                        if (settings.isGlobalBoostEnabled) CyanSignal.copy(alpha = 0.55f)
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
                            Row(
                                modifier = Modifier.weight(1f),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Bolt,
                                    contentDescription = "Global Bypass",
                                    tint = if (settings.isGlobalBoostEnabled) CyanSignal else MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(26.dp),
                                )
                                Column {
                                    Text(
                                        text = stringResource(R.string.global_bypass_title),
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = "0 ms added lag • $activeSessionCount app session(s) hooked • $activePlaybackStreams stream(s)",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            Switch(
                                checked = settings.isGlobalBoostEnabled,
                                onCheckedChange = onToggleGlobalBoost,
                                modifier = Modifier.testTag("global_boost_switch"),
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                                    checkedTrackColor = CyanSignal,
                                ),
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.Center,
                        ) {
                            GainArcGauge(
                                gainDb = settings.preampGainDb,
                                isActive = settings.isGlobalBoostEnabled,
                            )
                        }

                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = "Pre-Amp Headroom Unlock",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "+${String.format("%.1f", settings.preampGainDb)} dB",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = CyanSignal,
                                )
                            }
                            Slider(
                                value = settings.preampGainDb,
                                onValueChange = onPreampGainChange,
                                valueRange = 0f..15f,
                                modifier = Modifier.testTag("preamp_gain_slider"),
                                colors = SliderDefaults.colors(
                                    thumbColor = CyanSignal,
                                    activeTrackColor = CyanSignal,
                                    inactiveTrackColor = MaterialTheme.colorScheme.outline,
                                ),
                            )
                        }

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
                                        .testTag("preset_chip_${preset.id}"),
                                    colors = FilterChipDefaults.filterChipColors(
                                        selectedContainerColor = CyanSignal.copy(alpha = 0.18f),
                                        selectedLabelColor = CyanSignal,
                                    ),
                                )
                            }
                        }

                        val meterL = when {
                            playerState.isPlaying -> playerState.peakLeft
                            settings.isGlobalBoostEnabled -> (settings.preampGainDb / 15f * 0.45f).coerceIn(0.12f, 0.55f)
                            else -> 0f
                        }
                        val meterR = when {
                            playerState.isPlaying -> playerState.peakRight
                            else -> meterL
                        }
                        StereoPeakMeter(leftLevel = meterL, rightLevel = meterR)

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = dspState.statusDetail,
                                style = MaterialTheme.typography.labelMedium,
                                color = activeAccent,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedButton(
                                onClick = onTestAudioOutput,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("test_audio_output_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Default.GraphicEq,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(Modifier.size(6.dp))
                                Text("Test Sound")
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Clean Loudness Compatibility Mode",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "Turn ON if your phone's audio stutters or distorts with Dynamics HAL",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = settings.useCompatibilityLoudnessOnly,
                                onCheckedChange = onToggleCompatibilityMode,
                                modifier = Modifier.testTag("compatibility_mode_switch"),
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                                    checkedTrackColor = AmberPeak,
                                ),
                            )
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "Direct Per-App USB Hook (Wavelet-Style)",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = "Hooks Spotify, YT Music & game sessions before USB HAL bypass",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Switch(
                                checked = settings.forcePerAppSessionHook,
                                onCheckedChange = onToggleForcePerAppHook,
                                modifier = Modifier.testTag("force_per_app_hook_switch"),
                                colors = SwitchDefaults.colors(
                                    checkedThumbColor = MaterialTheme.colorScheme.onPrimary,
                                    checkedTrackColor = CyanSignal,
                                ),
                            )
                        }
                    }
                }

                // System Audio Cast (Screen Capture -> 24-bit/96kHz Converter -> USB DAC)
                SystemAudioCastCard(
                    settings = settings,
                    castState = castState,
                    onToggleCast = onToggleSystemCast,
                    onSelectProfile = onSelectCastProfile,
                    onTogglePreferExclusiveUsb = onToggleCastPreferExclusiveUsb,
                    onToggleMuteSpeaker = onToggleCastMuteSpeaker,
                )

                // USB DAC & Connected Headset Card
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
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
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Usb,
                                    contentDescription = "USB DAC",
                                    tint = AmberPeak,
                                )
                                Text(
                                    text = stringResource(R.string.usb_unlock_title),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                            }
                            OutlinedButton(
                                onClick = onRefreshScan,
                                modifier = Modifier
                                    .minimumInteractiveComponentSize()
                                    .testTag("usb_scan_button"),
                            ) {
                                Text(text = stringResource(R.string.usb_scan_devices))
                            }
                        }

                        if (usbDevices.isEmpty() && usbOrHeadsetRoutes.isEmpty()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(vertical = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Headphones,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(32.dp),
                                )
                                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(
                                        text = "No USB-C DAC or External Headset Detected",
                                        style = MaterialTheme.typography.titleSmall,
                                        color = MaterialTheme.colorScheme.onSurface,
                                    )
                                    Text(
                                        text = "Plug in Cloud III or your USB-C DAC (enable OTG in Android Settings if needed) and tap Scan USB.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        } else {
                            usbDevices.forEach { usb ->
                                UsbDeviceHardwareCard(
                                    device = usb,
                                    onGrantPermission = { onRequestUsbPermission(usb.deviceName) },
                                    onUnlockSafe = { onUnlockUsbHardware(usb.deviceName, false) },
                                )
                            }
                            if (usbDevices.isEmpty()) {
                                usbOrHeadsetRoutes.forEach { route ->
                                    AudioHalRouteCard(route = route)
                                }
                            }
                        }
                    }
                }

                // System Volume & Zero-Added Latency Telemetry
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.5f)),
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
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                    contentDescription = "System Media Volume",
                                    tint = CyanSignal,
                                )
                                Text(
                                    text = "Android Stream Volume",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                            }
                            Text(
                                text = "${telemetry.volumePercentage}% (${telemetry.currentMediaVolume}/${telemetry.maxMediaVolume})",
                                style = MaterialTheme.typography.labelLarge,
                                color = AmberPeak,
                            )
                        }

                        Slider(
                            value = telemetry.currentMediaVolume.toFloat(),
                            onValueChange = { onMediaVolumeChange(it.roundToInt()) },
                            valueRange = 0f..telemetry.maxMediaVolume.toFloat().coerceAtLeast(1f),
                            modifier = Modifier.testTag("system_volume_slider"),
                            colors = SliderDefaults.colors(
                                thumbColor = AmberPeak,
                                activeTrackColor = AmberPeak,
                                inactiveTrackColor = MaterialTheme.colorScheme.outline,
                            ),
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            TelemetryTile(
                                title = "ADDED CAPTURE LAG",
                                value = "0.0 ms",
                                subtitle = "Direct HAL & Hardware",
                                accent = CyanSignal,
                                modifier = Modifier.weight(1f),
                            )
                            TelemetryTile(
                                title = "NATIVE OUTPUT",
                                value = "${String.format("%.1f", telemetry.nativeSampleRateHz / 1000f)} kHz",
                                subtitle = "${telemetry.framesPerBuffer}f (${telemetry.estimatedHalLatencyMs} ms HAL)",
                                accent = AmberPeak,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AudioHalRouteCard(route: OutputRouteInfo) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = MaterialTheme.shapes.medium,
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
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "${route.typeLabel} (Audio HAL route #${route.id})",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                StatusPill(
                    label = if (route.supportsBitPerfect) "BIT-PERFECT" else "HAL ROUTE",
                    accentColor = if (route.supportsBitPerfect) CyanSignal else AmberPeak,
                )
            }
            Text(
                text = "Detected via Android Audio HAL. 0-latency HAL Boost and Bit-Perfect USB Player are ready for this route.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun UsbDeviceHardwareCard(
    device: UsbAudioDeviceInfo,
    onGrantPermission: () -> Unit,
    onUnlockSafe: () -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = MaterialTheme.shapes.medium,
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = device.productName,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    val ratesSummary = if (device.supportedSampleRates.isNotEmpty()) {
                        " • " + device.supportedSampleRates.joinToString("/") { rate ->
                            if (rate % 1000 == 0) "${rate / 1000}k" else "${String.format("%.1f", rate / 1000f)}k"
                        }
                    } else ""
                    Text(
                        text = "${device.uacVersion} • ${device.maxBitDepth}-bit$ratesSummary • VID:${device.vendorId.toString(16)} PID:${device.productId.toString(16)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (device.isHardwareUnlocked) {
                    StatusPill(label = "0 dB MAX", accentColor = CyanSignal)
                } else if (device.isKernelDriverLocked) {
                    StatusPill(label = "KERNEL AUDIO", accentColor = AmberPeak)
                }
            }

            val fuSummary = device.featureUnits.firstOrNull { it.isPlaybackPath && it.supportsVolumeControl }
                ?: device.featureUnits.firstOrNull { it.supportsVolumeControl }
            if (fuSummary != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TelemetryTile(
                        title = "CUR HARDWARE",
                        value = fuSummary.currentGainDb?.let { "$it dB" }
                            ?: if (device.isKernelDriverLocked) "HAL Managed" else "--",
                        accent = if (device.isHardwareUnlocked) CyanSignal else AmberPeak,
                        modifier = Modifier.weight(1f),
                    )
                    TelemetryTile(
                        title = "MAX HARDWARE",
                        value = fuSummary.maxGainDb?.let { "$it dB" } ?: "0.0 dB",
                        accent = CyanSignal,
                        modifier = Modifier.weight(1f),
                    )
                }
            }

            Text(
                text = device.lastActionStatus,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (!device.hasPermission) {
                Button(
                    onClick = onGrantPermission,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("usb_grant_button"),
                    colors = ButtonDefaults.buttonColors(containerColor = AmberPeak),
                ) {
                    Icon(Icons.Default.Speed, contentDescription = null)
                    Spacer(Modifier.size(8.dp))
                    Text(text = stringResource(R.string.usb_grant_permission))
                }
            } else {
                Button(
                    onClick = onUnlockSafe,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp)
                        .testTag("usb_unlock_button"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (device.isHardwareUnlocked) CyanSignal.copy(alpha = 0.22f) else CyanSignal,
                        contentColor = if (device.isHardwareUnlocked) CyanSignal else MaterialTheme.colorScheme.onPrimary,
                    ),
                ) {
                    Icon(
                        imageVector = if (device.isHardwareUnlocked) Icons.Default.CheckCircle else Icons.Default.LockOpen,
                        contentDescription = null,
                    )
                    Spacer(Modifier.size(8.dp))
                    Text(
                        text = when {
                            device.isHardwareUnlocked -> "Unlocked 0 dB (Re-run UAPP Unlocker)"
                            device.isKernelDriverLocked -> "UAPP Unlock Hardware 0 dB"
                            else -> stringResource(R.string.usb_unlock_button)
                        },
                    )
                }
            }
        }
    }
}
