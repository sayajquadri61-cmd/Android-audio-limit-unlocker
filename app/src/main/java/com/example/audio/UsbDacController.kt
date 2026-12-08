package com.example.audio

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.example.data.UsbAudioDeviceInfo
import com.example.data.UsbFeatureUnitInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class UsbExclusiveIsoSession(
    val deviceName: String,
    val productName: String,
    val connection: UsbDeviceConnection,
    val claimedInterfaces: List<UsbInterface>,
    val profile: UsbAudioStreamProfile,
    val activeSampleRateHz: Int,
    val streamPtr: Long,
    val unlockedGainDb: Float,
)

class UsbDacController(
    private val context: Context,
    private val onKernelReattachedMaxVolume: suspend () -> Unit = {},
) {

    companion object {
        const val ACTION_USB_PERMISSION = "com.aistudio.directamp.qkzmvr.USB_PERMISSION"

        private const val UAC1_SET_CUR = 0x01
        private const val UAC1_GET_CUR = 0x81
        private const val UAC1_GET_MIN = 0x82
        private const val UAC1_GET_MAX = 0x83
        private const val UAC1_GET_RES = 0x84

        private const val UAC2_CUR = 0x01
        private const val UAC2_RANGE = 0x02

        private const val FU_MUTE_CONTROL = 0x01
        private const val FU_VOLUME_CONTROL = 0x02
        private const val EP_SAMPLING_FREQ_CONTROL = 0x01
        private const val CS_SAM_FREQ_CONTROL = 0x01

        private const val REQ_OUT_CLASS_INTERFACE =
            UsbConstants.USB_DIR_OUT or UsbConstants.USB_TYPE_CLASS or 0x01
        private const val REQ_IN_CLASS_INTERFACE =
            UsbConstants.USB_DIR_IN or UsbConstants.USB_TYPE_CLASS or 0x01
        private const val REQ_OUT_CLASS_ENDPOINT =
            UsbConstants.USB_DIR_OUT or UsbConstants.USB_TYPE_CLASS or 0x02
    }

    private val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val timeFormat = SimpleDateFormat("HH:mm:ss", Locale.US)

    private val _usbDevices = MutableStateFlow<List<UsbAudioDeviceInfo>>(emptyList())
    val usbDevices: StateFlow<List<UsbAudioDeviceInfo>> = _usbDevices.asStateFlow()

    private val _diagnosticLogs = MutableStateFlow<List<String>>(emptyList())
    val diagnosticLogs: StateFlow<List<String>> = _diagnosticLogs.asStateFlow()

    private var registered = false

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            when (intent.action) {
                ACTION_USB_PERMISSION -> {
                    val device = getUsbDeviceExtra(intent)
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    val name = device?.productName ?: device?.deviceName ?: "USB DAC"
                    if (granted && device != null) {
                        appendLog("USB permission granted for $name")
                        refreshDevices(inspectGranted = true)
                    } else {
                        appendLog("USB permission denied for $name")
                        refreshDevices(inspectGranted = false)
                    }
                }

                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    val device = getUsbDeviceExtra(intent)
                    appendLog("USB attached: ${device?.productName ?: device?.deviceName ?: "device"}")
                    refreshDevices(inspectGranted = true)
                }

                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val device = getUsbDeviceExtra(intent)
                    appendLog("USB detached: ${device?.productName ?: device?.deviceName ?: "device"}")
                    refreshDevices(inspectGranted = false)
                }
            }
        }
    }

    fun register() {
        if (registered) return
        val filter = IntentFilter().apply {
            addAction(ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(
            context,
            usbReceiver,
            filter,
            ContextCompat.RECEIVER_EXPORTED,
        )
        registered = true
        refreshDevices(inspectGranted = true)
    }

    fun unregister() {
        if (!registered) return
        try {
            context.unregisterReceiver(usbReceiver)
        } catch (_: IllegalArgumentException) {
        }
        registered = false
    }

    fun onUsbIntentReceived(intent: Intent?) {
        if (intent?.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) {
            val device = getUsbDeviceExtra(intent)
            appendLog("Handshake intent received for ${device?.productName ?: device?.deviceName ?: "USB device"}")
            refreshDevices(inspectGranted = true)
        }
    }

    fun hasGrantedAudioUsbDevice(): Boolean {
        val allUsb = usbManager.deviceList.values.toList()
        val audio = allUsb.filter { isAudioUsbDevice(it) }.ifEmpty { allUsb }
        return audio.any { usbManager.hasPermission(it) }
    }

    fun refreshDevices(inspectGranted: Boolean = true) {
        scope.launch {
            val allUsb = usbManager.deviceList.values.toList()
            val audioDevices = allUsb.filter { isAudioUsbDevice(it) }
            val targetList = if (audioDevices.isNotEmpty()) audioDevices else allUsb

            val found = targetList.map { device -> buildDeviceInfo(device, inspectGranted) }
            _usbDevices.value = found
            if (allUsb.isEmpty()) {
                appendLog("USB Host scan: 0 UsbDevice entries in UsbManager")
            } else {
                found.forEach { d ->
                    appendLog(
                        "USB Host: ${d.productName} (VID=${hex4(d.vendorId)} PID=${hex4(d.productId)}, ${d.uacVersion}, perm=${d.hasPermission})"
                    )
                }
            }
        }
    }

    fun requestPermission(deviceName: String) {
        val device = usbManager.deviceList.values.firstOrNull { it.deviceName == deviceName } ?: return
        if (usbManager.hasPermission(device)) {
            refreshDevices(inspectGranted = true)
            return
        }
        val intent = Intent(ACTION_USB_PERMISSION).apply {
            setPackage(context.packageName)
        }
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        } else {
            PendingIntent.FLAG_UPDATE_CURRENT
        }
        val pendingIntent = PendingIntent.getBroadcast(context, 0, intent, flags)
        appendLog("Requesting USB Host permission for ${device.productName ?: device.deviceName}...")
        usbManager.requestPermission(device, pendingIntent)
    }

    /**
     * UAPP-Style Hardware DAC Unlocker + Auto Kernel Driver Re-Attach:
     * 1. Attempts EP0 read/write safely first.
     * 2. If snd-usb-audio holds the EP0 lock, temporarily claims AudioControl (force=true),
     *    reads real Feature Unit registers, unmutes & writes MAX (0 dB) hardware gain across all
     *    channels, verifies with GET_CUR, then immediately releases & re-attaches snd-usb-audio
     *    via native ioctl(USBDEVFS_CONNECT) so Android system/browser audio stays unmuted!
     */
    fun unlockMaxHardwareGain(deviceName: String, @Suppress("UNUSED_PARAMETER") allowForceClaim: Boolean = true) {
        scope.launch {
            val device = usbManager.deviceList.values.firstOrNull { it.deviceName == deviceName }
            if (device == null) {
                appendLog("Unlock aborted: USB device not found")
                refreshDevices(inspectGranted = false)
                return@launch
            }
            if (!usbManager.hasPermission(device)) {
                appendLog("USB permission required before unlocking DAC mixer")
                requestPermission(deviceName)
                return@launch
            }

            val connection = usbManager.openDevice(device)
            if (connection == null) {
                appendLog("Failed to open USB handle for ${device.productName ?: device.deviceName}")
                return@launch
            }

            var reattachedAll = true
            var unlockedAny = false
            var verifiedGainDb: Float? = null
            var verifiedMaxDb: Float? = null
            val detachedAudioInterfaces = mutableListOf<UsbInterface>()

            try {
                val parsed = UacDescriptorParser.parse(connection.rawDescriptors)
                val allVolUnits = parsed.featureUnits.filter { it.supportsVolumeControl }
                val playbackUnits = allVolUnits.filter { it.isPlaybackPath }.ifEmpty { allVolUnits }

                if (playbackUnits.isEmpty()) {
                    appendLog("No UAC Feature Unit volume registers exposed by ${device.productName ?: "DAC"}")
                    refreshDevices(inspectGranted = true)
                    return@launch
                }

                for (fu in playbackUnits) {
                    val channels = fu.volumeChannels.ifEmpty { listOf(0, 1, 2) }.distinct()
                    val acIntf = findInterfaceByNumber(device, fu.acInterfaceNumber)

                    var range = queryFeatureUnitRange(connection, fu, parsed.isUac2, channels)
                    var forcedClaim = false

                    if (range.currentGainDb == null && range.maxGainDb == null && acIntf != null) {
                        if (connection.claimInterface(acIntf, true)) {
                            forcedClaim = true
                            detachedAudioInterfaces.add(acIntf)
                            range = queryFeatureUnitRange(connection, fu, parsed.isUac2, channels)
                            appendLog("UAPP Handshake claimed AC if#${acIntf.id} (native=${NativeUsbAudioBridge.isLoaded})")
                        }
                    }

                    fun applyUnmuteAndMax(): Boolean {
                        if (fu.supportsMuteControl) {
                            val unmute = byteArrayOf(0x00)
                            for (ch in channels) {
                                sendSetCur(connection, fu, FU_MUTE_CONTROL, ch, unmute, parsed.isUac2)
                            }
                        }
                        val targetMaxDb = range.maxGainDb ?: 0.0f
                        val targetBytes = UacDescriptorParser.dbToRawUacGain(targetMaxDb)
                        var ok = false
                        for (ch in channels) {
                            val res = sendSetCur(connection, fu, FU_VOLUME_CONTROL, ch, targetBytes, parsed.isUac2)
                            if (res >= 0) ok = true
                        }
                        return ok
                    }

                    var unitOk = applyUnmuteAndMax()
                    if (!unitOk && !forcedClaim && acIntf != null) {
                        if (connection.claimInterface(acIntf, true)) {
                            forcedClaim = true
                            detachedAudioInterfaces.add(acIntf)
                            range = queryFeatureUnitRange(connection, fu, parsed.isUac2, channels)
                            unitOk = applyUnmuteAndMax()
                            appendLog("UAPP Handshake escalated to force-claim AC if#${acIntf.id}")
                        }
                    }

                    if (unitOk) {
                        unlockedAny = true
                        val verifyRange = queryFeatureUnitRange(connection, fu, parsed.isUac2, channels)
                        verifiedGainDb = verifyRange.currentGainDb ?: (range.maxGainDb ?: 0.0f)
                        verifiedMaxDb = verifyRange.maxGainDb ?: (range.maxGainDb ?: 0.0f)
                    } else if (range.maxGainDb != null) {
                        verifiedGainDb = range.currentGainDb
                        verifiedMaxDb = range.maxGainDb
                    }

                    appendLog(
                        "FU#${fu.unitId} (ch=$channels, forced=$forcedClaim): before=${range.currentGainDb} dB, max=${range.maxGainDb} dB, unlocked=$unitOk, verified=${verifiedGainDb} dB"
                    )
                }

                // Re-attach kernel snd-usb-audio driver immediately via USBDEVFS_CONNECT
                val fd = connection.fileDescriptor
                for (intf in detachedAudioInterfaces) {
                    try {
                        connection.releaseInterface(intf)
                    } catch (_: Exception) {
                    }
                    val rc = NativeUsbAudioBridge.reattachKernelDriver(fd, intf.id)
                    if (rc < 0) reattachedAll = false
                    appendLog("USBDEVFS_CONNECT if#${intf.id} -> rc=$rc")
                }

                // Also ensure any sibling AudioStreaming interfaces are bound to snd-usb-audio
                if (detachedAudioInterfaces.isNotEmpty()) {
                    for (i in 0 until device.interfaceCount) {
                        val intf = device.getInterface(i)
                        if (intf.interfaceClass == UsbConstants.USB_CLASS_AUDIO &&
                            detachedAudioInterfaces.none { it.id == intf.id }
                        ) {
                            val rc = NativeUsbAudioBridge.reattachKernelDriver(fd, intf.id)
                            appendLog("USBDEVFS_CONNECT sibling if#${intf.id} -> rc=$rc")
                        }
                    }
                    delay(350)
                    onKernelReattachedMaxVolume()
                    delay(550)
                    onKernelReattachedMaxVolume()

                    // Re-verify whether Android AudioService/snd-usb-audio re-attenuated the DAC after binding
                    var postReattachDropDb: Float? = null
                    for (fu in playbackUnits) {
                        val channels = fu.volumeChannels.ifEmpty { listOf(0, 1, 2) }.distinct()
                        val post = queryFeatureUnitRange(connection, fu, parsed.isUac2, channels)
                        val cur = post.currentGainDb
                        val max = post.maxGainDb ?: verifiedMaxDb ?: 0.0f
                        if (cur != null && cur < max - 1.0f) {
                            postReattachDropDb = cur
                            verifiedGainDb = cur
                            unlockedAny = false
                            appendLog("WARNING: Android HAL reset FU#${fu.unitId} to $cur dB after re-attach")
                        }
                    }
                    if (postReattachDropDb != null) {
                        appendLog("Tip: Use System Audio Cast (UAPP Exclusive USB) to keep DAC locked at 0 dB")
                    }
                }

                val statusText = when {
                    unlockedAny && reattachedAll ->
                        "UAPP Unlocker: Hardware DAC locked at ${verifiedGainDb ?: 0.0f} dB MAX & snd-usb-audio active!"
                    unlockedAny && !reattachedAll ->
                        "Hardware DAC unlocked to ${verifiedGainDb ?: 0.0f} dB! Use System Cast or USB Player."
                    else ->
                        "Android USB HAL capped DAC mixer (${verifiedGainDb ?: "locked"} dB) — use System Audio Cast (Exclusive USB) for true Direct AUX 0 dB!"
                }

                val updated = UsbAudioDeviceInfo(
                    deviceName = device.deviceName,
                    productName = device.productName ?: "USB Audio Device",
                    manufacturerName = device.manufacturerName ?: "USB Audio",
                    vendorId = device.vendorId,
                    productId = device.productId,
                    hasPermission = true,
                    uacVersion = parsed.uacVersion,
                    featureUnits = parsed.featureUnits.map { fu ->
                        if (unlockedAny && (fu.isPlaybackPath || playbackUnits.any { it.unitId == fu.unitId })) {
                            fu.copy(
                                currentGainDb = verifiedGainDb ?: 0.0f,
                                maxGainDb = verifiedMaxDb ?: 0.0f,
                            )
                        } else fu
                    },
                    supportedSampleRates = parsed.supportedSampleRates,
                    maxBitDepth = parsed.maxBitDepth,
                    lastActionStatus = statusText,
                    isHardwareUnlocked = unlockedAny,
                    isKernelDriverLocked = !unlockedAny,
                )
                _usbDevices.value = _usbDevices.value.map {
                    if (it.deviceName == deviceName) updated else it
                }
            } catch (e: Exception) {
                appendLog("USB UAPP unlock error: ${e.message}")
            } finally {
                connection.close()
            }
        }
    }

    /**
     * Opens an exclusive UAPP-style Isochronous USB Audio streaming session directly over usbdevfs:
     * claims AC + AS interfaces, unlocks Feature Unit to 0 dB MAX, activates AS altSetting,
     * configures UAC1/UAC2 sample rate, and starts the native C Isochronous URB ring thread.
     */
    fun openExclusiveIsoSession(
        desiredSampleRateHz: Int,
        preferredBitDepth: Int = 24,
        lowLatencyCast: Boolean = false,
    ): UsbExclusiveIsoSession? {
        if (!NativeUsbAudioBridge.isLoaded) {
            appendLog("Native usbdevfs driver unavailable")
            return null
        }

        val allUsb = usbManager.deviceList.values.toList()
        val device = allUsb
            .filter { isAudioUsbDevice(it) && usbManager.hasPermission(it) }
            .firstOrNull()
            ?: allUsb.firstOrNull { usbManager.hasPermission(it) }
            ?: return null

        val connection = usbManager.openDevice(device) ?: return null
        val fd = connection.fileDescriptor
        if (fd < 0) {
            connection.close()
            return null
        }

        val parsed = UacDescriptorParser.parse(connection.rawDescriptors)
        if (parsed.streamProfiles.isEmpty()) {
            appendLog("No Isochronous PCM AudioStreaming profile found on ${device.productName ?: "DAC"}")
            connection.close()
            return null
        }

        val claimed = mutableListOf<UsbInterface>()
        try {
            // Claim all AudioControl & AudioStreaming interfaces exclusively (force=true)
            for (i in 0 until device.interfaceCount) {
                val intf = device.getInterface(i)
                if (intf.interfaceClass == UsbConstants.USB_CLASS_AUDIO) {
                    if (connection.claimInterface(intf, true)) {
                        claimed.add(intf)
                    }
                }
            }

            if (claimed.isEmpty()) {
                appendLog("Failed to claim USB Audio interfaces for UAPP Direct stream")
                connection.close()
                return null
            }

            // Unlock all playback Feature Units to MAX (0 dB) & unmute!
            var unlockedGainDb = 0.0f
            val volUnits = parsed.featureUnits.filter { it.supportsVolumeControl }
            val playbackUnits = volUnits.filter { it.isPlaybackPath }.ifEmpty { volUnits }
            for (fu in playbackUnits) {
                val channels = fu.volumeChannels.ifEmpty { listOf(0, 1, 2) }.distinct()
                val range = queryFeatureUnitRange(connection, fu, parsed.isUac2, channels)
                if (fu.supportsMuteControl) {
                    for (ch in channels) {
                        sendSetCur(connection, fu, FU_MUTE_CONTROL, ch, byteArrayOf(0x00), parsed.isUac2)
                    }
                }
                val maxDb = range.maxGainDb ?: 0.0f
                val maxBytes = UacDescriptorParser.dbToRawUacGain(maxDb)
                for (ch in channels) {
                    if (sendSetCur(connection, fu, FU_VOLUME_CONTROL, ch, maxBytes, parsed.isUac2) >= 0) {
                        unlockedGainDb = maxDb
                    }
                }
            }

            // Pick best 24-bit/stereo AudioStreaming profile whose maxPacketSize fits desiredSampleRateHz
            fun computePacketsPerSec(p: UsbAudioStreamProfile, rate: Int): Int {
                if (!parsed.isUac2 || p.interval >= 4) return 1000
                val maxDeviceRate = parsed.supportedSampleRates.maxOrNull() ?: rate
                val bytesPerMs = (rate * p.channels * p.subslotBytes) / 1000
                return if (p.maxPacketSize <= 1023 && maxDeviceRate <= 96000 && p.maxPacketSize >= bytesPerMs) {
                    1000
                } else {
                    8000 / (1 shl (p.interval - 1).coerceIn(0, 3))
                }
            }

            fun canFitRate(p: UsbAudioStreamProfile, rate: Int): Boolean {
                val pps = computePacketsPerSec(p, rate)
                val bytesPerPacket = (rate * p.channels * p.subslotBytes) / pps
                return p.maxPacketSize >= bytesPerPacket
            }

            val orderedProfiles = if (preferredBitDepth == 16) {
                parsed.streamProfiles.sortedWith(
                    compareByDescending<UsbAudioStreamProfile> { it.channels == 2 }
                        .thenByDescending { it.bitResolution == 16 }
                        .thenBy { it.subslotBytes }
                )
            } else {
                parsed.streamProfiles
            }

            val profile = orderedProfiles.firstOrNull { p ->
                (p.sampleRates.isEmpty() || desiredSampleRateHz in p.sampleRates) &&
                    canFitRate(p, desiredSampleRateHz)
            } ?: orderedProfiles.firstOrNull { p ->
                p.sampleRates.isEmpty() || desiredSampleRateHz in p.sampleRates
            } ?: orderedProfiles.first()

            val activeRate = when {
                profile.sampleRates.isEmpty() ->
                    if (canFitRate(profile, desiredSampleRateHz)) desiredSampleRateHz else 48000
                desiredSampleRateHz in profile.sampleRates && canFitRate(profile, desiredSampleRateHz) ->
                    desiredSampleRateHz
                48000 in profile.sampleRates && canFitRate(profile, 48000) -> 48000
                else -> profile.sampleRates.lastOrNull { canFitRate(profile, it) }
                    ?: profile.sampleRates.first()
            }

            val setIntfRc = NativeUsbAudioBridge.setInterface(fd, profile.interfaceNumber, profile.altSetting)
            if (setIntfRc < 0) {
                appendLog("USBDEVFS_SETINTERFACE if#${profile.interfaceNumber} alt=${profile.altSetting} failed: $setIntfRc")
                closeExclusiveIsoSessionInternal(connection, claimed, profile, 0L)
                return null
            }

            // Set UAC1 or UAC2 sample rate
            if (!parsed.isUac2) {
                if (profile.supportsEpRateControl || profile.sampleRates.size > 1) {
                    val rateBytes = byteArrayOf(
                        (activeRate and 0xFF).toByte(),
                        ((activeRate shr 8) and 0xFF).toByte(),
                        ((activeRate shr 16) and 0xFF).toByte(),
                    )
                    val epRateRc = connection.controlTransfer(
                        REQ_OUT_CLASS_ENDPOINT,
                        UAC1_SET_CUR,
                        EP_SAMPLING_FREQ_CONTROL shl 8,
                        profile.endpointAddress,
                        rateBytes,
                        3,
                        300,
                    )
                    appendLog("UAC1 SET_CUR rate=$activeRate ep=0x${profile.endpointAddress.toString(16)} rc=$epRateRc")
                }
            } else if (profile.clockSourceId > 0) {
                val acIntfNum = parsed.acInterfaceNumbers.firstOrNull() ?: 0
                val rateBytes = byteArrayOf(
                    (activeRate and 0xFF).toByte(),
                    ((activeRate shr 8) and 0xFF).toByte(),
                    ((activeRate shr 16) and 0xFF).toByte(),
                    ((activeRate shr 24) and 0xFF).toByte(),
                )
                val clkRc = connection.controlTransfer(
                    REQ_OUT_CLASS_INTERFACE,
                    UAC2_CUR,
                    CS_SAM_FREQ_CONTROL shl 8,
                    (profile.clockSourceId shl 8) or acIntfNum,
                    rateBytes,
                    4,
                    300,
                )
                appendLog("UAC2 ClockSource#${profile.clockSourceId} rate=$activeRate rc=$clkRc")
            }

            NativeUsbAudioBridge.clearHalt(fd, profile.endpointAddress)

            val packetsPerSec = computePacketsPerSec(profile, activeRate)

            val streamPtr = NativeUsbAudioBridge.startIsoStream(
                fd = fd,
                epAddress = profile.endpointAddress,
                maxPacketSize = profile.maxPacketSize,
                packetsPerSec = packetsPerSec,
                sampleRate = activeRate,
                channels = profile.channels,
                subslotBytes = profile.subslotBytes,
                lowLatency = lowLatencyCast,
            )

            if (streamPtr == 0L) {
                appendLog("Failed to start native USB Isochronous URB stream")
                closeExclusiveIsoSessionInternal(connection, claimed, profile, 0L)
                return null
            }

            appendLog(
                "UAPP Exclusive ISO started: if#${profile.interfaceNumber} alt=${profile.altSetting} " +
                    "ep=0x${profile.endpointAddress.toString(16)} ${profile.bitResolution}-bit @ ${activeRate}Hz ($packetsPerSec pps, DAC=${unlockedGainDb}dB)"
            )

            return UsbExclusiveIsoSession(
                deviceName = device.deviceName,
                productName = device.productName ?: "USB DAC",
                connection = connection,
                claimedInterfaces = claimed,
                profile = profile,
                activeSampleRateHz = activeRate,
                streamPtr = streamPtr,
                unlockedGainDb = unlockedGainDb,
            )
        } catch (e: Exception) {
            appendLog("Exclusive ISO open error: ${e.message}")
            closeExclusiveIsoSessionInternal(connection, claimed, null, 0L)
            return null
        }
    }

    fun closeExclusiveIsoSession(session: UsbExclusiveIsoSession?) {
        if (session == null) return
        closeExclusiveIsoSessionInternal(
            connection = session.connection,
            claimed = session.claimedInterfaces,
            profile = session.profile,
            streamPtr = session.streamPtr,
        )
        appendLog("UAPP Exclusive ISO released & kernel audio re-attached")
    }

    private fun closeExclusiveIsoSessionInternal(
        connection: UsbDeviceConnection,
        claimed: List<UsbInterface>,
        profile: UsbAudioStreamProfile?,
        streamPtr: Long,
    ) {
        val fd = connection.fileDescriptor
        if (streamPtr != 0L) {
            NativeUsbAudioBridge.stopIsoStream(streamPtr)
        }
        if (profile != null && fd >= 0) {
            NativeUsbAudioBridge.setInterface(fd, profile.interfaceNumber, 0)
        }
        for (intf in claimed) {
            try {
                connection.releaseInterface(intf)
            } catch (_: Exception) {
            }
            if (fd >= 0) {
                NativeUsbAudioBridge.reattachKernelDriver(fd, intf.id)
            }
        }
        try {
            connection.close()
        } catch (_: Exception) {
        }
    }

    private fun buildDeviceInfo(device: UsbDevice, inspectGranted: Boolean): UsbAudioDeviceInfo {
        val hasPerm = usbManager.hasPermission(device)
        if (!hasPerm || !inspectGranted) {
            return UsbAudioDeviceInfo(
                deviceName = device.deviceName,
                productName = device.productName ?: "USB Audio Device",
                manufacturerName = device.manufacturerName ?: "USB Audio",
                vendorId = device.vendorId,
                productId = device.productId,
                hasPermission = hasPerm,
                uacVersion = if (hasPerm) "Ready" else "Permission needed",
                featureUnits = emptyList(),
                supportedSampleRates = emptyList(),
                maxBitDepth = 16,
                lastActionStatus = if (hasPerm) "Permission granted" else "Tap Grant USB Access to handshake with DAC",
                isHardwareUnlocked = false,
            )
        }

        val connection = usbManager.openDevice(device) ?: return UsbAudioDeviceInfo(
            deviceName = device.deviceName,
            productName = device.productName ?: "USB Audio Device",
            manufacturerName = device.manufacturerName ?: "USB Audio",
            vendorId = device.vendorId,
            productId = device.productId,
            hasPermission = true,
            uacVersion = "UAC",
            featureUnits = emptyList(),
            supportedSampleRates = emptyList(),
            maxBitDepth = 16,
            lastActionStatus = "Unable to open USB handle",
            isHardwareUnlocked = false,
        )

        return try {
            buildDeviceInfoWithConnection(device, connection)
        } finally {
            connection.close()
        }
    }

    private fun buildDeviceInfoWithConnection(
        device: UsbDevice,
        connection: UsbDeviceConnection,
    ): UsbAudioDeviceInfo {
        val parsed = UacDescriptorParser.parse(connection.rawDescriptors)
        val populatedUnits = parsed.featureUnits.map { fu ->
            if (!fu.supportsVolumeControl) {
                fu
            } else {
                val channels = fu.volumeChannels.ifEmpty { listOf(0, 1, 2) }
                queryFeatureUnitRange(connection, fu, parsed.isUac2, channels)
            }
        }

        val playbackUnits = populatedUnits.filter { it.isPlaybackPath && it.supportsVolumeControl }
            .ifEmpty { populatedUnits.filter { it.supportsVolumeControl } }

        val isAtMax = playbackUnits.any { fu ->
            val cur = fu.currentGainDb
            val max = fu.maxGainDb
            cur != null && max != null && cur >= max - 0.5f
        }

        val kernelLocked = playbackUnits.isNotEmpty() &&
            playbackUnits.all { it.currentGainDb == null && it.maxGainDb == null }

        val hasIsoDriver = parsed.streamProfiles.isNotEmpty() && NativeUsbAudioBridge.isLoaded

        val defaultStatus = when {
            playbackUnits.isEmpty() && hasIsoDriver ->
                "${parsed.uacVersion} ready • Direct UAPP Isochronous USB Player supported"
            playbackUnits.isEmpty() ->
                "${parsed.uacVersion} connected • No USB mixer register (use 0ms HAL Gain)"
            isAtMax ->
                "${parsed.uacVersion} playback gain at MAX (${playbackUnits.firstOrNull()?.maxGainDb ?: 0.0f} dB)"
            playbackUnits.firstOrNull()?.currentGainDb != null -> {
                val fu = playbackUnits.first()
                "Attenuated at ${fu.currentGainDb} dB (max ${fu.maxGainDb} dB) — tap UAPP Unlocker"
            }
            else ->
                "${parsed.uacVersion} connected • Tap UAPP Hardware Unlocker to set DAC 0 dB & re-attach audio"
        }

        return UsbAudioDeviceInfo(
            deviceName = device.deviceName,
            productName = device.productName ?: "USB Audio Device",
            manufacturerName = device.manufacturerName ?: "USB Audio",
            vendorId = device.vendorId,
            productId = device.productId,
            hasPermission = true,
            uacVersion = parsed.uacVersion,
            featureUnits = populatedUnits,
            supportedSampleRates = parsed.supportedSampleRates,
            maxBitDepth = parsed.maxBitDepth,
            lastActionStatus = defaultStatus,
            isHardwareUnlocked = isAtMax,
            isKernelDriverLocked = kernelLocked && !isAtMax,
        )
    }

    private fun queryFeatureUnitRange(
        connection: UsbDeviceConnection,
        fu: UsbFeatureUnitInfo,
        isUac2: Boolean,
        channels: List<Int>,
    ): UsbFeatureUnitInfo {
        for (ch in channels) {
            val wValue = (FU_VOLUME_CONTROL shl 8) or ch
            val wIndex = (fu.unitId shl 8) or fu.acInterfaceNumber

            if (!isUac2) {
                val curBuf = ByteArray(2)
                val minBuf = ByteArray(2)
                val maxBuf = ByteArray(2)
                val resBuf = ByteArray(2)

                val curOk = connection.controlTransfer(REQ_IN_CLASS_INTERFACE, UAC1_GET_CUR, wValue, wIndex, curBuf, 2, 300) == 2
                val minOk = connection.controlTransfer(REQ_IN_CLASS_INTERFACE, UAC1_GET_MIN, wValue, wIndex, minBuf, 2, 300) == 2
                val maxOk = connection.controlTransfer(REQ_IN_CLASS_INTERFACE, UAC1_GET_MAX, wValue, wIndex, maxBuf, 2, 300) == 2
                val resOk = connection.controlTransfer(REQ_IN_CLASS_INTERFACE, UAC1_GET_RES, wValue, wIndex, resBuf, 2, 300) == 2

                if (curOk || maxOk) {
                    return fu.copy(
                        currentGainDb = if (curOk) UacDescriptorParser.rawUacGainToDb(curBuf[0], curBuf[1]) else null,
                        minGainDb = if (minOk) UacDescriptorParser.rawUacGainToDb(minBuf[0], minBuf[1]) else null,
                        maxGainDb = if (maxOk) UacDescriptorParser.rawUacGainToDb(maxBuf[0], maxBuf[1]) else null,
                        stepDb = if (resOk) UacDescriptorParser.rawUacGainToDb(resBuf[0], resBuf[1]) else null,
                    )
                }
            } else {
                val curBuf = ByteArray(2)
                val rangeBuf = ByteArray(64)
                val curOk = connection.controlTransfer(REQ_IN_CLASS_INTERFACE, UAC2_CUR, wValue, wIndex, curBuf, 2, 300) == 2
                val rangeLen = connection.controlTransfer(REQ_IN_CLASS_INTERFACE, UAC2_RANGE, wValue, wIndex, rangeBuf, rangeBuf.size, 300)
                if (curOk || rangeLen >= 8) {
                    return fu.copy(
                        currentGainDb = if (curOk) UacDescriptorParser.rawUacGainToDb(curBuf[0], curBuf[1]) else null,
                        minGainDb = if (rangeLen >= 8) UacDescriptorParser.rawUacGainToDb(rangeBuf[2], rangeBuf[3]) else null,
                        maxGainDb = if (rangeLen >= 8) UacDescriptorParser.rawUacGainToDb(rangeBuf[4], rangeBuf[5]) else null,
                        stepDb = if (rangeLen >= 8) UacDescriptorParser.rawUacGainToDb(rangeBuf[6], rangeBuf[7]) else null,
                    )
                }
            }
        }
        return fu
    }

    private fun sendSetCur(
        connection: UsbDeviceConnection,
        fu: UsbFeatureUnitInfo,
        controlSelector: Int,
        channel: Int,
        payload: ByteArray,
        isUac2: Boolean,
    ): Int {
        val request = if (isUac2) UAC2_CUR else UAC1_SET_CUR
        val wValue = (controlSelector shl 8) or channel
        val wIndex = (fu.unitId shl 8) or fu.acInterfaceNumber
        return connection.controlTransfer(
            REQ_OUT_CLASS_INTERFACE,
            request,
            wValue,
            wIndex,
            payload,
            payload.size,
            300,
        )
    }

    private fun findInterfaceByNumber(device: UsbDevice, interfaceNumber: Int) =
        (0 until device.interfaceCount)
            .map { device.getInterface(it) }
            .firstOrNull { it.id == interfaceNumber }

    private fun isAudioUsbDevice(device: UsbDevice): Boolean {
        if (device.deviceClass == UsbConstants.USB_CLASS_AUDIO) return true
        for (i in 0 until device.interfaceCount) {
            if (device.getInterface(i).interfaceClass == UsbConstants.USB_CLASS_AUDIO) return true
        }
        for (c in 0 until device.configurationCount) {
            val config = device.getConfiguration(c)
            for (i in 0 until config.interfaceCount) {
                if (config.getInterface(i).interfaceClass == UsbConstants.USB_CLASS_AUDIO) return true
            }
        }
        return false
    }

    @Suppress("DEPRECATION")
    private fun getUsbDeviceExtra(intent: Intent): UsbDevice? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
        } else {
            intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
        }
    }

    private fun hex4(value: Int): String = "0x" + value.toString(16).uppercase(Locale.US).padStart(4, '0')

    fun appendLog(message: String) {
        val stamp = timeFormat.format(Date())
        val updated = (listOf("[$stamp] $message") + _diagnosticLogs.value).take(40)
        _diagnosticLogs.value = updated
    }
}
