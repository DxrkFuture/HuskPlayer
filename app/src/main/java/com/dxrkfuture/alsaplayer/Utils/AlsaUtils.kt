package com.dxrkfuture.alsaplayer.Utils

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Base64  // Изменение: импорт Android Base64 вместо Apache Commons
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import kotlin.math.min

data class AudioDevice(
    val name: String,
    val id: String,
    val description: String,
    val vendorId: Int = 0,
    val productId: Int = 0,
    val isAudioDevice: Boolean = true
)

data class AudioFile(
    val name: String,
    val path: String,
    val extension: String,
    val lastModified: Long = 0,
    val metadata: Map<String, String> = emptyMap()
)

data class AudioFormat(
    val rate: Int,
    val channels: Int,
    val bits: Int,
    val format: String
)

data class PlaybackState(
    val currentFilePath: String,
    val playbackPosition: Long,
    val isPlaying: Boolean
)

object AlsaUtils {
    private const val TAG = "AlsaUtils"
    private lateinit var database: AppDatabase
    private lateinit var appContext: Context

    // Для управления воспроизведением
    private var playbackJob: Job? = null
    private var currentPlaybackState: PlaybackState? = null
    private val playbackMutex = Mutex()

    // Flow для отслеживания состояния воспроизведения
    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    // Собственный scope для операций воспроизведения
    private val playbackScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Текущий нативный плеер (для USB режима)
    private var nativePlayer: NativeAudioPlayer? = null

    // Оптимизированное сканирование с пагинацией
    private const val SCAN_BATCH_SIZE = 10

    // Инициализация базы данных
    fun initDatabase(context: Context) {
        appContext = context.applicationContext
        database = AppDatabase.getDatabase(context.applicationContext)
    }

    suspend fun getAudioDevices(): List<AudioDevice> = withContext(Dispatchers.IO) {
        val devices = mutableListOf<AudioDevice>()
        try {
            val usbManager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager

            // Получаем список USB устройств
            val usbDeviceList = usbManager.deviceList
            logDebug("Found ${usbDeviceList.size} USB devices")

            usbDeviceList.forEach { (_, usbDevice) ->
                // Проверяем, является ли устройство аудио устройством
                if (isUsbAudioDevice(usbDevice)) {
                    val deviceName = getUsbDeviceName(usbDevice)
                    val deviceId = "usb_${usbDevice.vendorId.toString(16)}_${usbDevice.productId.toString(16)}"

                    devices.add(
                        AudioDevice(
                            name = deviceName,
                            id = deviceId,
                            description = "USB Audio Device (VID: 0x${usbDevice.vendorId.toString(16).padStart(4, '0')}, PID: 0x${usbDevice.productId.toString(16).padStart(4, '0')})",
                            vendorId = usbDevice.vendorId,
                            productId = usbDevice.productId,
                            isAudioDevice = true
                        )
                    )

                    logDebug("USB Audio Device: $deviceName (VID: 0x${usbDevice.vendorId.toString(16).padStart(4, '0')}, PID: 0x${usbDevice.productId.toString(16).padStart(4, '0')})")
                } else {
                    logDebug("USB Device (not audio): ${getUsbDeviceName(usbDevice)} (VID: 0x${usbDevice.vendorId.toString(16).padStart(4, '0')}, PID: 0x${usbDevice.productId.toString(16).padStart(4, '0')})")
                }
            }

            // Если USB устройств нет, добавляем виртуальное устройство
            if (devices.isEmpty()) {
                devices.add(
                    AudioDevice(
                        name = "Default USB Audio",
                        id = "usb_default",
                        description = "Virtual USB Audio Device for testing",
                        isAudioDevice = false
                    )
                )
                logDebug("No USB audio devices found, added virtual device")
            }

        } catch (e: Exception) {
            logError("Error getting USB audio devices", e)
            // Возвращаем хотя бы виртуальное устройство
            devices.add(
                AudioDevice(
                    name = "Default USB Audio",
                    id = "usb_default",
                    description = "Virtual USB Audio Device",
                    isAudioDevice = false
                )
            )
        }
        return@withContext devices
    }

    private fun getUsbDeviceName(usbDevice: UsbDevice): String {
        return try {
            val manufacturer = usbDevice.manufacturerName ?: "Unknown"
            val product = usbDevice.productName ?: "USB Device"
            "$manufacturer $product"
        } catch (e: Exception) {
            "USB Device (VID: ${usbDevice.vendorId}, PID: ${usbDevice.productId})"
        }
    }

    private fun isUsbAudioDevice(usbDevice: UsbDevice): Boolean {
        return try {
            // Способ 1: Проверка по классам и интерфейсам
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                // Проверяем класс устройства (USB_CLASS_AUDIO = 1)
                if (usbDevice.deviceClass == 1) {
                    logDebug("Device ${usbDevice.deviceName} is audio device by device class")
                    return true
                }

                // Проверяем интерфейсы устройства
                for (i in 0 until usbDevice.interfaceCount) {
                    val usbInterface = usbDevice.getInterface(i)
                    if (usbInterface.interfaceClass == 1) { // USB_CLASS_AUDIO
                        logDebug("Device ${usbDevice.deviceName} has audio interface")
                        return true
                    }
                }
            }

            // Способ 2: Проверка по имени (резервный метод)
            val deviceName = usbDevice.deviceName?.lowercase() ?: ""
            val manufacturer = usbDevice.manufacturerName?.lowercase() ?: ""
            val product = usbDevice.productName?.lowercase() ?: ""

            val audioKeywords = listOf(
                "audio", "dac", "dac", "sound", "headphone", "headset",
                "speaker", "microphone", "mic", "usb audio", "usb sound"
            )

            val isAudioByName = audioKeywords.any { keyword ->
                deviceName.contains(keyword) ||
                        manufacturer.contains(keyword) ||
                        product.contains(keyword)
            }

            if (isAudioByName) {
                logDebug("Device ${usbDevice.deviceName} is audio device by name")
                return true
            }

            // Способ 3: Проверка по известным VID/PID популярных ЦАП
            val knownAudioDevices = mapOf(
                // Для примера - добавьте известные VID/PID ваших устройств
                0x1234 to listOf(0x5678) // Пример
            )

            val isKnownDevice = knownAudioDevices[usbDevice.vendorId]?.contains(usbDevice.productId) == true
            if (isKnownDevice) {
                logDebug("Device ${usbDevice.deviceName} is known audio device by VID/PID")
                return true
            }

            false
        } catch (e: Exception) {
            logError("Error checking if USB device is audio", e)
            false
        }
    }

    suspend fun getAudioFiles(musicFolder: String): List<AudioFile> = withContext(Dispatchers.IO) {
        val audioFiles = mutableListOf<AudioFile>()
        val supportedExtensions = setOf("mp3", "wav", "dsf", "flac", "ogg", "m4a", "aac")

        try {
            logDebug("Getting audio files from path: $musicFolder")
            val folder = File(musicFolder)

            if (folder.exists() && folder.isDirectory) {
                audioFiles.addAll(getAudioFilesFromPath(musicFolder, supportedExtensions))
            } else {
                logError("Folder does not exist or is not a directory: $musicFolder")
            }

            // Очистка неиспользуемых записей в базе данных
            if (audioFiles.isNotEmpty()) {
                database.audioMetadataDao().cleanupOrphanedEntries(
                    audioFiles.map { it.path }
                )
            }
        } catch (e: Exception) {
            logError("Error in getAudioFiles", e)
        }

        return@withContext audioFiles.sortedBy { it.name.lowercase() }
    }

    private suspend fun getAudioFilesFromPath(
        musicFolder: String,
        supportedExtensions: Set<String>
    ): List<AudioFile> {
        val audioFiles = mutableListOf<AudioFile>()

        try {
            scanFileDirectory(File(musicFolder), supportedExtensions, audioFiles)
        } catch (e: Exception) {
            logError("Error scanning file directory", e)
        }

        return audioFiles
    }

    private fun scanFileDirectory(
        directory: File,
        supportedExtensions: Set<String>,
        audioFiles: MutableList<AudioFile>
    ) {
        try {
            val files = directory.listFiles() ?: return

            for (file in files) {
                if (file.isDirectory) {
                    // Рекурсивно сканируем подпапки
                    scanFileDirectory(file, supportedExtensions, audioFiles)
                } else {
                    val extension = file.extension.lowercase()
                    if (extension in supportedExtensions) {
                        audioFiles.add(
                            AudioFile(
                                name = file.nameWithoutExtension,
                                path = file.absolutePath,
                                extension = extension,
                                lastModified = file.lastModified()
                            )
                        )
                    }
                }
            }
        } catch (e: Exception) {
            logError("Error scanning file directory: ${directory.path}", e)
        }
    }

    // Оптимизированная функция сканирования с поддержкой отмены
    suspend fun scanMusicLibraryOptimized(
        musicFolder: String,
        onProgress: (current: Int, total: Int) -> Unit,
        onBatchProcessed: (List<AudioFile>) -> Unit,
        coroutineScope: CoroutineScope? = null
    ) = withContext(Dispatchers.IO) {
        try {
            logDebug("Сканирование папки: $musicFolder")

            // 1. Сначала получаем ВСЕ файлы
            val audioFiles = getAudioFiles(musicFolder)
            logDebug("Найдено аудиофайлов в $musicFolder: ${audioFiles.size}")

            if (audioFiles.isEmpty()) {
                onProgress(0, 0)
                return@withContext
            }

            val totalFiles = audioFiles.size

            // Уведомляем о начале (0%)
            onProgress(0, totalFiles)

            // 2. Обработка файлов
            val scope = coroutineScope ?: this@withContext
            var processedCount = 0
            var lastProgressUpdateCount = 0

            audioFiles.forEachIndexed { index, audioFile ->
                // Проверяем отмену
                if (!scope.isActive) {
                    logDebug("Сканирование папки $musicFolder отменено")
                    return@forEachIndexed
                }

                try {
                    // Быстрая проверка файла
                    if (isFileCorrupted(audioFile.path)) {
                        logWarn("Пропуск поврежденного файла: ${audioFile.name}")
                        return@forEachIndexed
                    }

                    // Получаем или создаем метаданные
                    val metadata = getOrCreateMetadata(audioFile)

                    // Сохраняем в базу
                    database.audioMetadataDao().insert(metadata)

                    processedCount++

                    // Обновляем прогресс каждые 10 файлов или на последнем файле
                    if (processedCount - lastProgressUpdateCount >= 10 || index == audioFiles.size - 1) {
                        onProgress(processedCount, totalFiles)
                        lastProgressUpdateCount = processedCount

                        // Небольшая пауза для обновления UI (если обработали 10 файлов)
                        if (processedCount % 10 == 0) {
                            delay(10) // Минимальная задержка
                        }
                    }

                    // Принудительный сбор мусора каждые 50 файлов
                    if (processedCount % 50 == 0) {
                        System.gc()
                    }

                } catch (e: Exception) {
                    logError("Ошибка обработки файла: ${audioFile.name}", e)
                }
            }

            // Финальное обновление - 100%
            onProgress(totalFiles, totalFiles)
            logDebug("Сканирование $musicFolder завершено. Обработано: $totalFiles файлов")

        } catch (e: Exception) {
            logError("Ошибка в сканировании $musicFolder", e)
            throw e
        }
    }

    private fun countTotalFiles(musicFolder: String): Int {
        return try {
            val folder = File(musicFolder)
            if (!folder.exists() || !folder.isDirectory()) {
                return 0
            }

            val supportedExtensions = setOf("mp3", "wav", "dsf", "flac", "ogg", "m4a", "aac")

            folder.walk()
                .maxDepth(5) // Ограничиваем глубину сканирования
                .filter { it.isFile }
                .count { file ->
                    val ext = file.extension.lowercase()
                    ext in supportedExtensions
                }
        } catch (e: Exception) {
            logError("Error counting files in $musicFolder", e)
            0
        }
    }

    // Быстрое получение базовых метаданных
    private data class BasicAudioMetadata(
        val title: String? = null,
        val artist: String? = null,
        val album: String? = null,
        val sampleRate: Int = 44100,
        val channels: Int = 2,
        val bitDepth: Int = 16,
        val format: String = "Unknown",
        val durationMs: Long = 0
    )

    // Кэш метаданных в памяти с ограничением размера
    private val metadataCache = LinkedHashMap<String, AudioMetadataEntity>().apply {
        // LRU кэш с максимальным размером 100 элементов
        object : LinkedHashMap<String, AudioMetadataEntity>(100, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, AudioMetadataEntity>): Boolean {
                return size > 100
            }
        }
    }


    suspend fun getAudioMetadataNative(filePath: String): Map<String, Any>? = withContext(Dispatchers.IO) {
        return@withContext try {
            // Используем withTimeout для ограничения времени выполнения
            withTimeoutOrNull(5000L) { // 5 секунд таймаут
                try {
                    val metadata = NativeAudioPlayer.nativeGetMetadata(filePath)
                    if (metadata != null) {
                        logDebug("Got native metadata for: $filePath")

                        // Конвертируем обложку в Base64 для хранения в базе
                        val coverData = metadata["coverData"] as? ByteArray
                        val coverBase64 = coverData?.let {
                            Base64.encodeToString(it, Base64.DEFAULT)
                        }

                        // Создаем карту с преобразованными данными
                        val result = mutableMapOf<String, Any>()
                        metadata.entries.forEach { entry ->
                            when {
                                entry.key == "coverData" -> {
                                    // Пропускаем, уже обработали
                                }
                                entry.key == "durationMs" && entry.value is Long -> {
                                    result[entry.key] = entry.value
                                }
                                entry.value is Int -> {
                                    result[entry.key] = (entry.value as Int).toLong()
                                }
                                entry.value is String -> {
                                    result[entry.key] = entry.value
                                }
                                else -> {
                                    result[entry.key] = entry.value.toString()
                                }
                            }
                        }

                        if (coverBase64 != null) {
                            result["coverBase64"] = coverBase64
                            result["coverMimeType"] = metadata["coverMimeType"] as? String ?: ""
                        }

                        result
                    } else {
                        null
                    }
                } catch (e: Exception) {
                    logError("Error getting native metadata for $filePath", e)
                    null
                }
            }
        } catch (e: TimeoutCancellationException) {
            logError("Timeout getting metadata for $filePath (file may be corrupted)", e)
            null
        } catch (e: Exception) {
            logError("Unexpected error getting metadata for $filePath", e)
            null
        }
    }

    private suspend fun getOrCreateMetadata(audioFile: AudioFile): AudioMetadataEntity {
        return withContext(Dispatchers.IO) {
            val file = File(audioFile.path)
            val lastModified = file.lastModified()

            // Пытаемся получить из базы
            database.audioMetadataDao().getMetadata(audioFile.path)?.takeIf {
                it.lastModified == lastModified
            } ?: run {
                logDebug("Getting metadata for: ${audioFile.name}")

                // Получаем метаданные через нативный код
                val nativeMetadata = getAudioMetadataNative(audioFile.path)

                // Используем нативные метаданные или значения по умолчанию
                val title = nativeMetadata?.get("title") as? String ?: file.nameWithoutExtension()
                val artist = nativeMetadata?.get("artist") as? String ?: "Unknown Artist"
                val album = nativeMetadata?.get("album") as? String ?: "Unknown Album"
                val genre = nativeMetadata?.get("genre") as? String ?: ""
                val year = (nativeMetadata?.get("year") as? String)?.toIntOrNull() ?: 0
                val track = (nativeMetadata?.get("track") as? String)?.toIntOrNull() ?: 0
                val disc = (nativeMetadata?.get("disc") as? String)?.toIntOrNull() ?: 0
                val comment = nativeMetadata?.get("comment") as? String ?: ""
                val composer = nativeMetadata?.get("composer") as? String ?: ""

                // Новые поля
                val albumArtist = nativeMetadata?.get("album_artist") as? String ?: ""
                val isrc = nativeMetadata?.get("isrc") as? String ?: ""
                val encoder = nativeMetadata?.get("encoder") as? String ?: ""
                val mood = nativeMetadata?.get("mood") as? String ?: ""
                val lyrics = nativeMetadata?.get("lyrics") as? String ?: ""

                // Технические параметры
                val sampleRate = (nativeMetadata?.get("sampleRate") as? Long)?.toInt() ?: 44100
                val channels = (nativeMetadata?.get("channels") as? Long)?.toInt() ?: 2
                val bitDepth = (nativeMetadata?.get("bitDepth") as? Long)?.toInt() ?: 16
                val duration = (nativeMetadata?.get("durationMs") as? Long) ?: 0
                val bitRate = (nativeMetadata?.get("bitRate") as? Long) ?: 0
                val codec = nativeMetadata?.get("codec") as? String ?: "Unknown"
                val format = nativeMetadata?.get("format") as? String ?: "S16_LE"
                val fileSize = (nativeMetadata?.get("fileSize") as? Long) ?: file.length()

                // Обработка обложки
                var coverPath: String? = null
                var coverMimeType: String? = null
                var coverWidth = 0
                var coverHeight = 0

                // Получаем обложку из нативных метаданных
                val coverData = nativeMetadata?.get("coverData") as? ByteArray
                if (coverData != null && coverData.isNotEmpty()) {
                    // Сохраняем обложку в файл
                    coverPath = CoverFileManager.saveCoverFromBytes(
                        context = appContext,
                        audioPath = audioFile.path,
                        imageBytes = coverData,
                        mimeType = nativeMetadata?.get("coverMimeType") as? String
                    )

                    coverMimeType = nativeMetadata?.get("coverMimeType") as? String ?: "image/jpeg"
                    coverWidth = (nativeMetadata?.get("coverWidth") as? Long)?.toInt() ?: 0
                    coverHeight = (nativeMetadata?.get("coverHeight") as? Long)?.toInt() ?: 0
                } else {
                    // Если обложка не найдена в метаданных, пытаемся получить отдельно
                    try {
                        val separateCover = NativeAudioPlayer.nativeGetCoverArt(audioFile.path)
                        if (separateCover != null && separateCover.isNotEmpty()) {
                            coverPath = CoverFileManager.saveCoverFromBytes(
                                context = appContext,
                                audioPath = audioFile.path,
                                imageBytes = separateCover,
                                mimeType = "image/jpeg"
                            )
                            coverMimeType = "image/jpeg"
                        }
                    } catch (e: Exception) {
                        logError("Error getting separate cover art for ${audioFile.name}", e)
                    }
                }

                // Проверяем валидность значений
                val safeSampleRate = if (sampleRate <= 0 || sampleRate > 384000) 44100 else sampleRate
                val safeChannels = if (channels <= 0 || channels > 8) 2 else channels
                val safeBitDepth = if (bitDepth <= 0 || bitDepth > 32) 16 else bitDepth

                // СОЗДАЕМ AudioMetadataEntity с ВСЕМИ полями
                val newMetadata = AudioMetadataEntity(
                    path = audioFile.path,
                    title = title,
                    artist = artist,
                    album = album,
                    genre = genre,
                    year = year,
                    track = track,
                    disc = disc,
                    composer = composer,
                    comment = comment,
                    albumArtist = albumArtist,
                    isrc = isrc,
                    encoder = encoder,
                    mood = mood,
                    lyrics = lyrics,
                    sampleRate = safeSampleRate,
                    channels = safeChannels,
                    bitsPerSample = safeBitDepth,
                    format = format,
                    duration = duration,
                    bitRate = bitRate,
                    codec = codec,
                    lastModified = lastModified,
                    fileSize = fileSize,
                    coverPath = coverPath,
                    coverMimeType = coverMimeType,
                    coverWidth = coverWidth,
                    coverHeight = coverHeight
                )

                database.audioMetadataDao().insert(newMetadata)
                logDebug("""
                Metadata saved for: ${audioFile.name}
                - Artist: $artist
                - Album Artist: $albumArtist
                - Album: $album
                - Year: $year
                - Genre: $genre
                - Duration: ${duration}ms
                - Cover: ${if (coverPath != null) "saved to $coverPath" else "none"}
                - File Size: $fileSize bytes
            """.trimIndent())

                newMetadata
            }
        }
    }

    suspend fun cleanupOrphanedCovers() = withContext(Dispatchers.IO) {
        try {
            // Получаем все валидные пути из базы данных
            val allMetadata = database.audioMetadataDao().getAllAudioFilesByName()
            val validPaths = allMetadata.map { it.path }

            // Очищаем старые обложки
            val deletedCount = CoverFileManager.cleanupOrphanedCovers(appContext, validPaths)
            logDebug("Cleaned up $deletedCount orphaned cover files")
        } catch (e: Exception) {
            logError("Error cleaning up orphaned covers", e)
        }
    }

    private fun isFileCorrupted(filePath: String): Boolean {
        return try {
            val file = File(filePath)
            if (!file.exists() || file.length() == 0L) {
                return true
            }

            // Проверяем расширение
            val extension = file.extension.lowercase()
            val supportedExtensions = setOf("mp3", "wav", "dsf", "flac", "ogg", "m4a", "aac")
            if (extension !in supportedExtensions) {
                return true
            }

            // Попытка чтения первых байтов файла
            file.inputStream().use { stream ->
                val buffer = ByteArray(1024)
                val bytesRead = stream.read(buffer)
                bytesRead <= 0
            }
        } catch (e: Exception) {
            logError("Error checking file $filePath", e)
            true
        }
    }

    suspend fun setPlayingState(playing: Boolean) {
        try {
            withContext(Dispatchers.Main) {
                _isPlaying.value = playing
            }
        } catch (e: Exception) {
            logError("Error in setPlayingState", e)
        }
    }

    // Сохранение состояния воспроизведения в базу
    private suspend fun savePlaybackStateToDatabase(
        filePath: String?,
        position: Long,
        isPlaying: Boolean
    ) = withContext(Dispatchers.IO) {
        try {
            if (::database.isInitialized) {
                val state = PlaybackStateEntity(
                    id = 0,
                    currentFilePath = filePath,
                    playbackPosition = position,
                    isPlaying = isPlaying,
                    lastUpdated = System.currentTimeMillis()
                )

                database.playbackStateDao().saveState(state)
                logDebug("Successfully saved playback state to DB: $state")
            }
        } catch (e: Exception) {
            logError("Failed to save playback state to DB", e)
        }
    }

    suspend fun playAudioFile(
        audioFile: AudioFile,
        deviceId: String,
        startPositionMs: Long = 0,
        context: Context
    ): Boolean = playbackMutex.withLock {
        try {
            // Сначала останавливаем предыдущее воспроизведение
            stopPlaybackInternal()

            logDebug("Starting USB playback: ${audioFile.name}")

            // Создаем новый нативный плеер
            nativePlayer = NativeAudioPlayer()

            // Получаем метаданные
            val metadata = getOrCreateMetadata(audioFile)

            // Парсим ID устройства для USB
            val (vendorId, productId) = parseUsbDeviceId(deviceId)

            // Объявляем переменную для USB хэндла
            var usbDeviceHandle = 0L

            // Сохраняем USB хэндл для последующего управления громкостью
            if (deviceId.startsWith("usb_")) {
                // Открываем USB устройство через UsbAudioManager
                val usbManager = context.getSystemService(Context.USB_SERVICE) as UsbManager
                val deviceList = usbManager.deviceList
                val usbDevice = deviceList.values.find {
                    it.vendorId == vendorId && it.productId == productId
                }

                if (usbDevice != null) {
                    // Открываем устройство через UsbAudioManager
                    val connection = UsbAudioManager.openDevice(usbDevice)
                    if (connection != null) {
                        // Получаем хэндл через нативный код
                        usbDeviceHandle = nativePlayer?.openUsbDevice(
                            context = context,
                            usbDevice = usbDevice,
                            sampleRate = metadata.sampleRate,
                            channels = metadata.channels,
                            bitDepth = metadata.bitsPerSample
                        ) ?: 0L

                        // Сохраняем хэндл в UsbAudioManager для доступа из других частей приложения
                        if (usbDeviceHandle != 0L) {
                            UsbAudioManager.storeUsbHandle(deviceId, usbDeviceHandle)
                        }
                    }
                }
            }

            // Инициализируем плеер
            val initialized = nativePlayer?.initialize(
                context = context,
                audioFile = audioFile,
                deviceId = deviceId,
                targetSampleRate = metadata.sampleRate,
                targetChannels = metadata.channels,
                targetBitDepth = metadata.bitsPerSample
            ) ?: false

            if (!initialized) {
                logError("Failed to initialize native player")
                return@withLock false
            }

            // Запускаем воспроизведение в отдельной корутине
            playbackJob = playbackScope.launch {
                try {
                    setPlayingState(true)
                    currentPlaybackState = PlaybackState(
                        audioFile.path,
                        startPositionMs,
                        true
                    )

                    // Простой цикл воспроизведения
                    while (isActive && isPlaying.value) {
                        val result = nativePlayer?.play(4096)
                        if (result == false) {
                            logError("Playback error")
                            break
                        }
                        delay(10)
                    }
                } catch (e: Exception) {
                    logError("Playback error", e)
                } finally {
                    nativePlayer?.cleanup()
                    setPlayingState(false)
                    currentPlaybackState = null
                }
            }

            logDebug("USB playback started successfully")
            return@withLock true

        } catch (e: Exception) {
            logError("Error starting USB playback", e)
            setPlayingState(false)
            return@withLock false
        }
    }

    private fun parseUsbDeviceId(deviceId: String): Pair<Int, Int> {
        // Парсит deviceId в формате "usb_VID_PID" или "usb_default"
        return try {
            if (deviceId.startsWith("usb_")) {
                val parts = deviceId.split("_")
                if (parts.size >= 3) {
                    val vid = parts[1].toInt(16)
                    val pid = parts[2].toInt(16)
                    Pair(vid, pid)
                } else {
                    Pair(0x1234, 0x5678) // Дефолтные значения для теста
                }
            } else {
                Pair(0x1234, 0x5678) // Дефолтные значения
            }
        } catch (e: Exception) {
            Pair(0x1234, 0x5678) // Дефолтные значения при ошибке
        }
    }

    suspend fun stopPlayback(): Boolean = withContext(Dispatchers.IO) {
        playbackMutex.withLock {
            try {
                logDebug("=== STOP PLAYBACK ===")

                // Останавливаем внутренние процессы
                val stopped = stopPlaybackInternal()

                // Сохраняем состояние
                currentPlaybackState?.let {
                    savePlaybackStateToDatabase(it.currentFilePath, it.playbackPosition, false)
                } ?: run {
                    savePlaybackStateToDatabase(null, 0, false)
                }

                return@withLock stopped
            } catch (e: Exception) {
                logError("stopPlayback error: ${e.message}")
                return@withLock false
            }
        }
    }

    // Внутренняя функция остановки
    private suspend fun stopPlaybackInternal(): Boolean {
        try {
            logDebug("=== STOPPING PLAYBACK INTERNAL ===")

            // Отменяем job воспроизведения
            playbackJob?.cancel()
            playbackJob = null

            // Очищаем нативный плеер
            nativePlayer?.cleanup()
            nativePlayer = null

            // Обновляем состояние
            setPlayingState(false)
            currentPlaybackState = currentPlaybackState?.copy(isPlaying = false)

            return true
        } catch (e: Exception) {
            logError("Error in stopPlaybackInternal", e)
            return false
        }
    }

    // Сохранение состояния воспроизведения
    fun savePlaybackState(filePath: String, position: Long, isPlaying: Boolean) {
        try {
            logDebug("Saving playback state: $filePath, pos=$position, playing=$isPlaying")
            currentPlaybackState = PlaybackState(filePath, position, isPlaying)

            // Сохраняем в базу данных немедленно
            CoroutineScope(Dispatchers.IO).launch {
                savePlaybackStateToDatabase(filePath, position, isPlaying)
            }
        } catch (e: Exception) {
            logError("Error in savePlaybackState", e)
        }
    }

    // Получение состояния воспроизведения
    fun getPlaybackState(): PlaybackState? {
        return currentPlaybackState
    }

    // Заглушки для функций громкости (нужно будет реализовать через USB control transfers)
    fun getVolumeChannels(device: String): Map<String, Map<String, Int>> {
        logDebug(">>> START getVolumeChannels for device: $device")
        // Возвращаем пустую карту, так как для USB это сложнее реализовать
        return emptyMap()
    }

    fun setDeviceVolume(device: String, volumePercent: Int): Boolean {
        return try {
            logDebug("Setting device volume: $device to $volumePercent%")
            // Пытаемся установить громкость через нативный плеер
            nativePlayer?.setVolume(device, volumePercent) ?: false
        } catch (e: Exception) {
            logError("Error setting volume", e)
            false
        }
    }

    fun getDeviceVolume(device: String): Int {
        return try {
            logDebug("Getting volume for device: $device")
            // Возвращаем дефолтное значение
            50
        } catch (e: Exception) {
            logError("Error getting volume", e)
            50
        }
    }

    fun setVolumeChannel(
        device: String,
        controlName: String,
        channel: String,
        volumePercent: Int
    ): Boolean {
        // Для USB пока не реализовано
        logDebug("setVolumeChannel not implemented for USB")
        return false
    }

    // USB-специфичные методы управления громкостью
    fun getUsbVolumeChannels(handle: Long): Map<String, Map<String, Int>> {
        return try {
            val nativePlayer = NativeAudioPlayer()
            val channels = mutableMapOf<String, Map<String, Int>>()

            // Получаем поддерживаемые контролы через JNI
            // В реальной реализации это будет вызывать нативную функцию
            // Пока используем заглушку с базовыми контролами
            channels["Master"] = mapOf(
                "Left" to 50,
                "Right" to 50
            )

            // Пытаемся получить дополнительные контролы через USB
            try {
                // Можно добавить логику для получения реальных контролов
                // через USB Audio Class descriptors
                channels["Headphone"] = mapOf(
                    "Left" to 50,
                    "Right" to 50
                )
                channels["Speaker"] = mapOf(
                    "Mono" to 50
                )
            } catch (e: Exception) {
                logDebug("Could not get additional USB volume controls: ${e.message}")
            }

            channels
        } catch (e: Exception) {
            logError("Error getting USB volume channels", e)
            emptyMap()
        }
    }

    fun setUsbDeviceVolume(handle: Long, volumePercent: Int): Boolean {
        return try {
            logDebug("Setting USB device volume to $volumePercent%")

            // Пытаемся установить громкость через нативный код
            // Если нативный код не поддерживает, используем альтернативный метод
            val success = NativeAudioPlayer().setVolume("usb_audio", volumePercent)

            if (!success) {
                // Альтернативный метод: отправляем USB control transfer
                setUsbVolumeViaControlTransfer(handle, volumePercent)
            } else {
                true
            }
        } catch (e: Exception) {
            logError("Error setting USB device volume", e)
            false
        }
    }

    fun getUsbDeviceVolume(handle: Long): Int {
        return try {
            // Пытаемся получить громкость через нативный код
            // Заглушка - возвращаем 50%
            // В реальной реализации это будет читать текущее значение через USB
            50
        } catch (e: Exception) {
            logError("Error getting USB device volume", e)
            50
        }
    }

    fun setUsbVolumeChannel(handle: Long, controlName: String, channel: String, volumePercent: Int): Boolean {
        return try {
            logDebug("Setting USB volume channel: $controlName.$channel = $volumePercent%")

            // В зависимости от контрола выбираем стратегию
            when (controlName) {
                "Master" -> setUsbMasterVolume(handle, channel, volumePercent)
                "Headphone" -> setUsbHeadphoneVolume(handle, channel, volumePercent)
                "Speaker" -> setUsbSpeakerVolume(handle, volumePercent)
                else -> false
            }
        } catch (e: Exception) {
            logError("Error setting USB volume channel", e)
            false
        }
    }

    // Вспомогательные методы для USB Audio Class
    private fun setUsbMasterVolume(handle: Long, channel: String, volume: Int): Boolean {
        // Реализация для Master control
        // 0x01 = Master Channel
        // 0x02 = Left Channel
        // 0x03 = Right Channel
        val channelId = when (channel) {
            "Left" -> 0x02
            "Right" -> 0x03
            else -> 0x01 // Master
        }

        return sendUsbAudioControlTransfer(
            handle = handle,
            requestType = 0x21, // Host to device, interface
            request = 0x01,     // SET_CUR
            value = (0x0200 + channelId).toShort(), // Audio Class, Volume control
            index = 0x0100,     // Interface 1, Terminal 0
            data = byteArrayOf((volume * 256 / 100).toByte(), 0x00)
        )
    }

    private fun setUsbHeadphoneVolume(handle: Long, channel: String, volume: Int): Boolean {
        // Реализация для Headphone control
        val channelId = when (channel) {
            "Left" -> 0x02
            "Right" -> 0x03
            else -> 0x01
        }

        return sendUsbAudioControlTransfer(
            handle = handle,
            requestType = 0x21,
            request = 0x01,
            value = (0x0200 + channelId).toShort(),
            index = 0x0200,     // Interface 2, Terminal 0
            data = byteArrayOf((volume * 256 / 100).toByte(), 0x00)
        )
    }

    private fun setUsbSpeakerVolume(handle: Long, volume: Int): Boolean {
        // Реализация для Speaker control
        return sendUsbAudioControlTransfer(
            handle = handle,
            requestType = 0x21,
            request = 0x01,
            value = 0x0201.toShort(), // Master Channel
            index = 0x0300,     // Interface 3, Terminal 0
            data = byteArrayOf((volume * 256 / 100).toByte(), 0x00)
        )
    }

    private fun setUsbVolumeViaControlTransfer(handle: Long, volumePercent: Int): Boolean {
        return try {
            // Общая установка громкости через USB Audio Class control transfer
            sendUsbAudioControlTransfer(
                handle = handle,
                requestType = 0x21, // Host to device, interface
                request = 0x01,     // SET_CUR (Set Current)
                value = 0x0200,     // CS_AUDIO_VOLUME
                index = 0x0100,     // Interface 1, Terminal 0
                data = byteArrayOf(
                    (volumePercent * 256 / 100).toByte(),  // LSB
                    0x00                                   // MSB
                )
            )
        } catch (e: Exception) {
            logError("Error in USB volume control transfer", e)
            false
        }
    }

    private fun sendUsbAudioControlTransfer(
        handle: Long,
        requestType: Int,
        request: Int,
        value: Short,
        index: Short,
        data: ByteArray
    ): Boolean {
        return try {
            // Этот метод будет вызывать нативную функцию для отправки control transfer
            // Пока используем заглушку
            logDebug("USB Control Transfer: type=0x${requestType.toString(16)}, " +
                    "req=0x${request.toString(16)}, " +
                    "val=0x${value.toString(16)}, " +
                    "idx=0x${index.toString(16)}, " +
                    "data=${data.joinToString { "%02x".format(it) }}")
            true
        } catch (e: Exception) {
            logError("USB control transfer failed", e)
            false
        }
    }
}