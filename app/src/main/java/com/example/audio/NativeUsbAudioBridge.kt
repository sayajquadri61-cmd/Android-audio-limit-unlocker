package com.example.audio

/**
 * JNI bridge to Linux usbdevfs (src/main/cpp/directamp_usb.c).
 * Enables UAPP-style kernel driver disconnect/reattach (USBDEVFS_CONNECT)
 * and direct USB Isochronous URB audio streaming without Android AudioFlinger.
 */
object NativeUsbAudioBridge {

    val isLoaded: Boolean = try {
        System.loadLibrary("directamp_usb")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    fun reattachKernelDriver(fd: Int, interfaceNumber: Int): Int {
        if (!isLoaded || fd < 0) return -1
        return nativeReattachKernelDriver(fd, interfaceNumber)
    }

    fun setInterface(fd: Int, interfaceNumber: Int, altSetting: Int): Int {
        if (!isLoaded || fd < 0) return -1
        return nativeSetInterface(fd, interfaceNumber, altSetting)
    }

    fun clearHalt(fd: Int, epAddress: Int): Int {
        if (!isLoaded || fd < 0) return -1
        return nativeClearHalt(fd, epAddress)
    }

    fun startIsoStream(
        fd: Int,
        epAddress: Int,
        maxPacketSize: Int,
        packetsPerSec: Int,
        sampleRate: Int,
        channels: Int,
        subslotBytes: Int,
    ): Long {
        if (!isLoaded || fd < 0) return 0L
        return nativeStartIsoStream(
            fd,
            epAddress,
            maxPacketSize,
            packetsPerSec,
            sampleRate,
            channels,
            subslotBytes,
        )
    }

    fun writeIsoPcm16(streamPtr: Long, pcm16: ByteArray, byteLength: Int): Int {
        if (!isLoaded || streamPtr == 0L) return -1
        return nativeWriteIsoPcm16(streamPtr, pcm16, byteLength)
    }

    fun drainIsoStream(streamPtr: Long) {
        if (!isLoaded || streamPtr == 0L) return
        nativeDrainIsoStream(streamPtr)
    }

    fun stopIsoStream(streamPtr: Long) {
        if (!isLoaded || streamPtr == 0L) return
        nativeStopIsoStream(streamPtr)
    }

    private external fun nativeReattachKernelDriver(fd: Int, interfaceNumber: Int): Int
    private external fun nativeSetInterface(fd: Int, interfaceNumber: Int, altSetting: Int): Int
    private external fun nativeClearHalt(fd: Int, epAddress: Int): Int
    private external fun nativeStartIsoStream(
        fd: Int,
        epAddress: Int,
        maxPacketSize: Int,
        packetsPerSec: Int,
        sampleRate: Int,
        channels: Int,
        subslotBytes: Int,
    ): Long

    private external fun nativeWriteIsoPcm16(streamPtr: Long, pcm16: ByteArray, byteLength: Int): Int
    private external fun nativeDrainIsoStream(streamPtr: Long)
    private external fun nativeStopIsoStream(streamPtr: Long)
}
