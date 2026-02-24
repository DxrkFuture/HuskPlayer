package com.dxrkfuture.usbhuskplayer.Utils

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.os.Build
import java.io.File

class NativeAudioPlayer {
    companion object {
        init {
            // Загружаем только нашу библиотеку, остальные загрузятся автоматически
            System.loadLibrary("native-audio")
        }

        // JNI функции для ALSA режима
        @JvmStatic
        private external fun nativeInit(
            filePath: String,
            device: String,
            sampleRate: Int,
            channels: Int,
            bitDepth: Int
        ): Boolean

        @JvmStatic
        private external fun nativeDecodeAndPlay(bufferSize: Int): Int

        @JvmStatic
        private external fun nativeSeek(positionMs: Long): Boolean

        @JvmStatic
        private external fun nativeCleanup()

        @JvmStatic
        private external fun nativeSetVolume(device: String, volumePercent: Int): Boolean

        // Функции для метаданных
        @JvmStatic
        external fun nativeGetMetadata(filePath: String): Map<String, Any>?

        @JvmStatic
        external fun nativeGetCoverArt(filePath: String): ByteArray?

        @JvmStatic
        external fun nativeHasCoverArt(filePath: String): Boolean

        // JNI функции для USB режима
        @JvmStatic
        private external fun nativeOpenUsbDevice(
            vid: Int, pid: Int, fd: Int,
            busNumber: Int, deviceAddress: Int,
            sampleRate: Int, channels: Int, bitDepth: Int
        ): Long

        @JvmStatic
        private external fun nativeWriteUsbAudio(
            handle: Long, audioData: ByteArray, size: Int
        ): Boolean

        @JvmStatic
        private external fun nativeCloseUsbDevice(handle: Long)

        @JvmStatic
        private external fun nativeGetUsbSupportedFormats(handle: Long): Array<String>?

        // Добавляем JNI функции для USB управления громкостью
        @JvmStatic
        private external fun nativeSetUsbVolume(handle: Long, controlName: String, channel: String, volumePercent: Int): Boolean

        @JvmStatic
        private external fun nativeGetUsbVolume(handle: Long, controlName: String, channel: String): Int

        @JvmStatic
        private external fun nativeGetUsbVolumeChannels(handle: Long): Map<String, Map<String, Int>>

        // Передаёт FD открытого UsbDeviceConnection в нативный слой до вызова nativeInit
        @JvmStatic
        external fun nativeSetPendingUsbFd(fd: Int)

        // НОВЫЕ JNI функции для тестирования декодирования
        @JvmStatic
        private external fun nativeTestDecodeFile(
            filePath: String,
            maxSamples: Int
        ): ByteArray?

        @JvmStatic
        private external fun nativeDumpRawAudio(
            filePath: String,
            outputPath: String
        ): Boolean

        @JvmStatic
        private external fun nativeGetFileInfo(
            filePath: String
        ): Map<String, Any>?

    }

    // ALSA режим
    private var isInitialized = false

    // USB режим
    private var usbHandle: Long = 0
    private var usbConnection: UsbDeviceConnection? = null

    // Сохраняет UsbDeviceConnection чтобы FD оставался живым пока идёт воспроизведение
    fun setUsbConnection(connection: UsbDeviceConnection) {
        usbConnection?.close()
        usbConnection = connection
    }

    // Инициализация ALSA режима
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
            audioFile.path,
            deviceId,
            targetSampleRate,
            targetChannels,
            targetBitDepth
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

    fun cleanup() {
        if (isInitialized) {
            nativeCleanup()
            isInitialized = false
        }
        closeUsbDevice()
    }

    fun setVolume(device: String, volumePercent: Int): Boolean {
        return nativeSetVolume(device, volumePercent)
    }

    // USB режим
    fun openUsbDevice(
        context: Context,
        usbDevice: UsbDevice,
        sampleRate: Int,
        channels: Int,
        bitDepth: Int
    ): Long {
        // Получаем разрешение на устройство через UsbAudioManager
        val connection = UsbAudioManager.openDevice(usbDevice)
        if (connection == null) {
            UsbAudioManager.requestPermission(usbDevice, context)
            return 0L
        }

        usbConnection = connection

        // Получаем файловый дескриптор (только для Android 8.0+)
        val fd = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            connection.fileDescriptor ?: -1
        } else {
            -1
        }

        // Получаем busNumber и deviceAddress через reflection для совместимости
        val busNumber = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                // Используем reflection для доступа к полям
                val busNumberField = UsbDevice::class.java.getDeclaredField("mBusNumber")
                busNumberField.isAccessible = true
                busNumberField.get(usbDevice) as? Int ?: 0
            } else {
                0
            }
        } catch (e: Exception) {
            0
        }

        val deviceAddress = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                // Используем reflection для доступа к полям
                val deviceAddressField = UsbDevice::class.java.getDeclaredField("mDeviceAddress")
                deviceAddressField.isAccessible = true
                deviceAddressField.get(usbDevice) as? Int ?: 0
            } else {
                0
            }
        } catch (e: Exception) {
            0
        }

        usbHandle = nativeOpenUsbDevice(
            usbDevice.vendorId,
            usbDevice.productId,
            fd,
            busNumber,
            deviceAddress,
            sampleRate,
            channels,
            bitDepth
        )

        return usbHandle
    }

    fun writeToUsbDevice(audioData: ByteArray): Boolean {
        return if (usbHandle != 0L) {
            nativeWriteUsbAudio(usbHandle, audioData, audioData.size)
        } else false
    }

    fun getUsbSupportedFormats(): Array<String> {
        return if (usbHandle != 0L) {
            nativeGetUsbSupportedFormats(usbHandle) ?: emptyArray()
        } else emptyArray()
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
        return if (handle != 0L) {
            nativeSetUsbVolume(handle, controlName, channel, volumePercent)
        } else false
    }

    fun getUsbVolume(handle: Long, controlName: String, channel: String): Int {
        return if (handle != 0L) {
            nativeGetUsbVolume(handle, controlName, channel)
        } else 0
    }

    fun getUsbVolumeChannels(handle: Long): Map<String, Map<String, Int>> {
        return if (handle != 0L) {
            nativeGetUsbVolumeChannels(handle) ?: emptyMap()
        } else emptyMap()
    }

    private fun copyFfmpegLibs(context: Context) {
        val libsDir = File(context.applicationInfo.nativeLibraryDir)
        val assetLibs = arrayOf(
            "libavcodec.so", "libavformat.so",
            "libswresample.so", "libavfilter.so",
            "libavutil.so"
        )
        assetLibs.forEach { libName ->
            try {
                context.assets.open(libName).use { input ->
                    File(libsDir, libName).outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
            } catch (e: Exception) {
                // Библиотеки уже существуют
            }
        }
    }

    fun testDecodeFile(filePath: String, maxSamples: Int = 1024): ByteArray? {
        return try {
            nativeTestDecodeFile(filePath, maxSamples)
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

    // НОВЫЙ МЕТОД: Сохранить сырые аудиоданные в файл
    fun dumpRawAudioToFile(inputPath: String, outputPath: String): Boolean {
        return try {
            nativeDumpRawAudio(inputPath, outputPath)
        } catch (e: Exception) {
            e.printStackTrace()
            false
        }
    }

    // НОВЫЙ МЕТОД: Получить техническую информацию о файле
    fun getFileInfo(filePath: String): Map<String, Any>? {
        return try {
            nativeGetFileInfo(filePath)
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }
    }

}