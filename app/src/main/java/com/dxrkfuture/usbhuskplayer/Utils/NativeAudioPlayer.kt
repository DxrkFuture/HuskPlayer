package com.dxrkfuture.usbhuskplayer.Utils

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.os.Build
import java.io.File

class NativeAudioPlayer {
    companion object {
        init {
            System.loadLibrary("native-audio")
        }


        @JvmStatic external fun nativeInit(
            filePath: String, device: String,
            sampleRate: Int, channels: Int, bitDepth: Int
        ): Boolean

        @JvmStatic external fun nativeDecodeAndPlay(bufferSize: Int): Int
        @JvmStatic external fun nativeSeek(positionMs: Long): Boolean
        @JvmStatic external fun nativeFlushRingBuffer()
        @JvmStatic external fun nativeResetFade()

        // ── НОВЫЕ функции: двухэтапная остановка ─────────────────────────────
        // Шаг 1: сигнализируем нативному слою — push_audio_blocking() вернёт -1,
        //         корутина сможет выйти. Вызывать ДО join playbackJob.
        @JvmStatic external fun nativeStop()

        // Шаг 2: освобождаем память. Вызывать ПОСЛЕ join playbackJob.
        @JvmStatic external fun nativeCleanup()

        @JvmStatic external fun nativeSetVolume(device: String, volumePercent: Int): Boolean

        // ── Программная громкость через AudioFilter ───────────────────────────
        // volumePercent: 0..200 (100 = без изменений, 0 = тишина, 200 = +6dB)
        @JvmStatic external fun nativeSetFilterVolume(volumePercent: Int): Boolean
        @JvmStatic external fun nativeGetFilterVolume(): Int

        // ── Размер кольцевого буфера (мс) ────────────────────────────────────
        // Применяется при следующем nativeInit(). Диапазон: 50..2000 мс.
        // Меньше → быстрее реакция на изменение громкости. По умолчанию 200 мс.
        @JvmStatic external fun nativeSetBufferMs(bufferMs: Int)

        // ── Метаданные ────────────────────────────────────────────────────────
        @JvmStatic external fun nativeGetMetadata(filePath: String): Map<String, Any>?
        @JvmStatic external fun nativeGetCoverArt(filePath: String): ByteArray?
        @JvmStatic external fun nativeHasCoverArt(filePath: String): Boolean

        // ── USB режим ─────────────────────────────────────────────────────────
        @JvmStatic external fun nativeOpenUsbDevice(
            vid: Int, pid: Int, fd: Int,
            busNumber: Int, deviceAddress: Int,
            sampleRate: Int, channels: Int, bitDepth: Int
        ): Long

        @JvmStatic external fun nativeWriteUsbAudio(
            handle: Long, audioData: ByteArray, size: Int
        ): Boolean

        @JvmStatic external fun nativeCloseUsbDevice(handle: Long)
        @JvmStatic external fun nativeGetUsbSupportedFormats(handle: Long): Array<String>?
        @JvmStatic external fun nativeSetUsbVolume(handle: Long, controlName: String, channel: String, volumePercent: Int): Boolean
        @JvmStatic external fun nativeGetUsbVolume(handle: Long, controlName: String, channel: String): Int
        @JvmStatic external fun nativeGetUsbVolumeChannels(handle: Long): Map<String, Map<String, Int>>

        @JvmStatic external fun nativeSetPendingUsbFd(fd: Int)

        @JvmStatic external fun nativeTestDecodeFile(filePath: String, maxSamples: Int): ByteArray?
        @JvmStatic external fun nativeDumpRawAudio(filePath: String, outputPath: String): Boolean
        @JvmStatic external fun nativeGetFileInfo(filePath: String): Map<String, Any>?
    }

    private var isInitialized = false
    private var usbHandle: Long = 0
    private var usbConnection: UsbDeviceConnection? = null

    fun setUsbConnection(connection: UsbDeviceConnection) {
        usbConnection?.close()
        usbConnection = connection
    }

    fun initialize(
        context: Context,
        audioFile: AudioFile,
        deviceId: String,
        targetSampleRate: Int = 0,
        targetChannels: Int = 0,
        targetBitDepth: Int = 0
    ): Boolean {
        copyFfmpegLibs(context)
        isInitialized = nativeInit(
            audioFile.path, deviceId,
            targetSampleRate, targetChannels, targetBitDepth
        )
        return isInitialized
    }

    fun play(bufferSize: Int = 4096): Int {
        if (!isInitialized) return -1
        return try {
            nativeDecodeAndPlay(bufferSize)
        } catch (e: Exception) {
            -4
        }
    }

    fun seekTo(positionMs: Long): Boolean {
        return isInitialized && nativeSeek(positionMs)
    }

    fun flushRingBuffer() {
        try {
            nativeFlushRingBuffer()
        } catch (e: Exception) {
            logError("Failed to flush ring buffer", e)
        }
    }

    fun resetFade() {
        try {
            nativeResetFade()
        } catch (e: Exception) {
            // ignore
        }
    }


    // ── Двухэтапная остановка ─────────────────────────────────────────────────
    // Вызывается из stopPlaybackInternal() ДО отмены coroutine:
    // сигнализирует push_audio_blocking() завершиться.
    fun stop() {
        if (isInitialized) {
            nativeStop()
        }
    }

    // Вызывается ПОСЛЕ join playbackJob — безопасно освобождает нативные ресурсы.
    // UsbDeviceConnection НЕ закрывается здесь — им управляет GlobalUtils
    // (переиспользуется между stop/play циклами для того же устройства).
    fun cleanup() {
        if (isInitialized) {
            nativeCleanup()
            isInitialized = false
        }
        // Не закрываем usbConnection — GlobalUtils.closeActiveUsbConnection() делает это
        // явно при смене устройства или выходе из приложения.
        usbConnection = null
        usbHandle = 0
    }

    fun setVolume(device: String, volumePercent: Int): Boolean {
        return nativeSetVolume(device, volumePercent)
    }

    // ── USB режим ─────────────────────────────────────────────────────────────
    fun openUsbDevice(
        context: Context, usbDevice: UsbDevice,
        sampleRate: Int, channels: Int, bitDepth: Int
    ): Long {
        val connection = UsbAudioManager.openDevice(usbDevice)
        if (connection == null) {
            UsbAudioManager.requestPermission(usbDevice, context)
            return 0L
        }

        usbConnection = connection

        val fd = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            connection.fileDescriptor ?: -1
        } else {
            -1
        }

        val busNumber = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                val f = UsbDevice::class.java.getDeclaredField("mBusNumber")
                f.isAccessible = true
                f.get(usbDevice) as? Int ?: 0
            } else 0
        } catch (e: Exception) { 0 }

        val deviceAddress = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                val f = UsbDevice::class.java.getDeclaredField("mDeviceAddress")
                f.isAccessible = true
                f.get(usbDevice) as? Int ?: 0
            } else 0
        } catch (e: Exception) { 0 }

        usbHandle = nativeOpenUsbDevice(
            usbDevice.vendorId, usbDevice.productId, fd,
            busNumber, deviceAddress, sampleRate, channels, bitDepth
        )
        return usbHandle
    }

    fun writeToUsbDevice(audioData: ByteArray): Boolean {
        return if (usbHandle != 0L) nativeWriteUsbAudio(usbHandle, audioData, audioData.size)
        else false
    }

    fun getUsbSupportedFormats(): Array<String> {
        return if (usbHandle != 0L) nativeGetUsbSupportedFormats(usbHandle) ?: emptyArray()
        else emptyArray()
    }

    fun closeUsbDevice() {
        if (usbHandle != 0L) {
            nativeCloseUsbDevice(usbHandle)
            usbHandle = 0
        }
        usbConnection?.close()
        usbConnection = null
    }

    fun setUsbVolume(handle: Long, controlName: String, channel: String, volumePercent: Int): Boolean {
        return if (handle != 0L) nativeSetUsbVolume(handle, controlName, channel, volumePercent)
        else false
    }

    fun getUsbVolume(handle: Long, controlName: String, channel: String): Int {
        return if (handle != 0L) nativeGetUsbVolume(handle, controlName, channel)
        else 0
    }

    fun getUsbVolumeChannels(handle: Long): Map<String, Map<String, Int>> {
        return if (handle != 0L) nativeGetUsbVolumeChannels(handle) ?: emptyMap()
        else emptyMap()
    }

    private fun copyFfmpegLibs(context: Context) {
        val libsDir = File(context.applicationInfo.nativeLibraryDir)
        val assetLibs = arrayOf(
            "libavcodec.so", "libavformat.so",
            "libswresample.so", "libavfilter.so", "libavutil.so"
        )
        assetLibs.forEach { libName ->
            try {
                context.assets.open(libName).use { input ->
                    File(libsDir, libName).outputStream().use { output -> input.copyTo(output) }
                }
            } catch (e: Exception) { /* Библиотеки уже существуют */ }
        }
    }

    fun testDecodeFile(filePath: String, maxSamples: Int = 1024): ByteArray? {
        return try { nativeTestDecodeFile(filePath, maxSamples) }
        catch (e: Exception) { e.printStackTrace(); null }
    }

    fun dumpRawAudioToFile(inputPath: String, outputPath: String): Boolean {
        return try { nativeDumpRawAudio(inputPath, outputPath) }
        catch (e: Exception) { e.printStackTrace(); false }
    }

    fun getFileInfo(filePath: String): Map<String, Any>? {
        return try { nativeGetFileInfo(filePath) }
        catch (e: Exception) { e.printStackTrace(); null }
    }
}