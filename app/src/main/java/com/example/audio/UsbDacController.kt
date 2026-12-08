package com.example.audio

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.example.data.UsbAudioDeviceInfo
import com.example.data.UsbFeatureUnitInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class UsbDacController(
    private val context: Context,
    private val onKernelLockedUnlockFallback: suspend () -> Unit = {},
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

        private const val FU_VOLUME_CONTROL = 0x02
        private const val FU_MUTE_CONTROL = 0x01

        private const val REQ_OUT_CLASS_INTERFACE =
            UsbConstants.USB_DIR_OUT or UsbConstants.USB_TYPE_CLASS or 0x01
        private const val REQ_IN_CLASS_INTERFACE =
            UsbConstants.USB_DIR_IN or UsbConstants.USB_TYPE_CLASS or 0x01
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
     * Unlocks playback Feature Unit hardware gain to MAX (0 dB).
     * Tries non-destructive EP0 control transfers first so Android's snd-usb-audio driver
     * stays bound for global audio; only claims interface forcibly if requested.
     */
    fun unlockMaxHardwareGain(deviceName: String, allowForceClaim: Boolean = false) {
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

            try {
                val parsed = UacDescriptorParser.parse(connection.rawDescriptors)
                val allVolUnits = parsed.featureUnits.filter { it.supportsVolumeControl }
                val playbackUnits = allVolUnits.filter { it.isPlaybackPath }.ifEmpty { allVolUnits }

                if (playbackUnits.isEmpty()) {
                    appendLog("No UAC Feature Unit volume registers exposed by ${device.productName ?: "DAC"}")
                    refreshDevices(inspectGranted = true)
                    return@launch
                }

                var unlockedAny = false
                var blockedByKernelDriver = false

                for (fu in playbackUnits) {
                    val channels = fu.volumeChannels.ifEmpty { listOf(0, 1, 2) }
                    val acIntf = findInterfaceByNumber(device, fu.acInterfaceNumber)

                    // Always claim with force=false so Android's snd-usb-audio stays bound (never mutes audio!)
                    val claimed = if (acIntf != null) connection.claimInterface(acIntf, false) else false
                    val range = queryFeatureUnitRange(connection, fu, parsed.isUac2, channels)

                    try {
                        if (fu.supportsMuteControl) {
                            val unmute = byteArrayOf(0x00)
                            for (ch in channels) {
                                sendSetCur(connection, fu, FU_MUTE_CONTROL, ch, unmute, parsed.isUac2)
                            }
                        }

                        val maxGain = range.maxGainDb
                        var unitOk = false
                        if (maxGain != null) {
                            val targetBytes = UacDescriptorParser.dbToRawUacGain(maxGain)
                            for (ch in channels) {
                                val res = sendSetCur(connection, fu, FU_VOLUME_CONTROL, ch, targetBytes, parsed.isUac2)
                                if (res >= 0) {
                                    unlockedAny = true
                                    unitOk = true
                                } else {
                                    blockedByKernelDriver = true
                                }
                            }
                        } else {
                            blockedByKernelDriver = true
                        }
                        appendLog(
                            "FU#${fu.unitId} (${if (fu.isPlaybackPath) "Playback" else "Mixer"}, ch=$channels): cur=${range.currentGainDb} dB, max=$maxGain dB, wrote=$unitOk"
                        )
                    } finally {
                        if (claimed && acIntf != null) {
                            connection.releaseInterface(acIntf)
                        }
                    }
                }

                val statusText = when {
                    unlockedAny ->
                        "Hardware DAC mixer unlocked to MAX (0 dB) without breaking Android audio"
                    blockedByKernelDriver -> {
                        onKernelLockedUnlockFallback()
                        "Kernel snd-usb-audio protects live audio by locking EP0 mixer. Maxed stream volume & armed 0ms HAL Headroom Unlock!"
                    }
                    else ->
                        "DAC uses fixed analog stage; armed 0ms HAL Headroom Unlock + USB Player."
                }

                val updated = buildDeviceInfoWithConnection(
                    device = device,
                    connection = connection,
                    statusOverride = statusText,
                    unlockedOverride = unlockedAny,
                    kernelLockedOverride = blockedByKernelDriver,
                )
                _usbDevices.value = _usbDevices.value.map {
                    if (it.deviceName == deviceName) updated else it
                }
            } catch (e: Exception) {
                appendLog("USB control transfer error: ${e.message}")
            } finally {
                connection.close()
            }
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
            buildDeviceInfoWithConnection(device, connection, null, null, null)
        } finally {
            connection.close()
        }
    }

    private fun buildDeviceInfoWithConnection(
        device: UsbDevice,
        connection: UsbDeviceConnection,
        statusOverride: String?,
        unlockedOverride: Boolean?,
        kernelLockedOverride: Boolean?,
    ): UsbAudioDeviceInfo {
        val parsed = UacDescriptorParser.parse(connection.rawDescriptors)
        val populatedUnits = parsed.featureUnits.map { fu ->
            if (!fu.supportsVolumeControl) {
                fu
            } else {
                val acIntf = findInterfaceByNumber(device, fu.acInterfaceNumber)
                val claimed = if (acIntf != null) connection.claimInterface(acIntf, false) else false
                try {
                    val channels = fu.volumeChannels.ifEmpty { listOf(0, 1, 2) }
                    queryFeatureUnitRange(connection, fu, parsed.isUac2, channels)
                } finally {
                    if (claimed && acIntf != null) {
                        connection.releaseInterface(acIntf)
                    }
                }
            }
        }

        val playbackUnits = populatedUnits.filter { it.isPlaybackPath && it.supportsVolumeControl }
            .ifEmpty { populatedUnits.filter { it.supportsVolumeControl } }

        val isAtMax = unlockedOverride ?: playbackUnits.any { fu ->
            val cur = fu.currentGainDb
            val max = fu.maxGainDb
            cur != null && max != null && cur >= max - 0.5f
        }

        val kernelLocked = kernelLockedOverride ?: (
            playbackUnits.isNotEmpty() &&
                playbackUnits.all { it.currentGainDb == null && it.maxGainDb == null }
            )

        val defaultStatus = when {
            playbackUnits.isEmpty() ->
                "${parsed.uacVersion} connected • No USB mixer register (use 0ms HAL Gain)"
            isAtMax ->
                "${parsed.uacVersion} playback gain at MAX (${playbackUnits.firstOrNull()?.maxGainDb ?: 0.0f} dB)"
            playbackUnits.firstOrNull()?.currentGainDb != null -> {
                val fu = playbackUnits.first()
                "Attenuated at ${fu.currentGainDb} dB (max ${fu.maxGainDb} dB) — tap Unlock Hardware"
            }
            else ->
                "${parsed.uacVersion} connected • Kernel driver holds EP0 lock — tap below to max Stream + 0ms HAL Boost"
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
            lastActionStatus = statusOverride ?: defaultStatus,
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
