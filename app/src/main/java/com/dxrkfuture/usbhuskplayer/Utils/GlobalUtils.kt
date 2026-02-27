package com.dxrkfuture.usbhuskplayer.Utils

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Base64  // Изменение: импорт Android Base64 вместо Apache Commons
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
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
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.yield
import java.io.File
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable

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

object GlobalUtils {
    private const val TAG = "GlobalUtils"
    private lateinit var database: AppDatabase
    private lateinit var appContext: Context

    // Для управления воспроизведением
    @Volatile private var playbackJob: Job? = null
    @Volatile private var currentPlaybackState: PlaybackState? = null
    private val playbackMutex = Mutex()

    // USB соединение — держим живым между stop/play если устройство то же самое.
    // ВАЖНО: НЕ закрываем при обычной остановке — libusb на некоторых устройствах
    // не успевает освободить интерфейс до libusb_exit(), и повторный
    // usbManager.openDevice() возвращает null → воспроизведение не запускается.
    // Закрываем только при смене deviceId или уничтожении приложения.
    @Volatile private var activeUsbConnection: android.hardware.usb.UsbDeviceConnection? = null
    @Volatile private var activeUsbDeviceId: String? = null

    // Flow для отслеживания состояния воспроизведения
    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    // Собственный scope для операций воспроизведения
    private val playbackScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Текущий нативный плеер (для USB режима)
    @Volatile private var nativePlayer: NativeAudioPlayer? = null

    // Оптимизированное сканирование с пагинацией
    private const val SCAN_BATCH_SIZE = 100

    // Текущий уровень громкости (0..200), 100 = unity gain
    private var currentVolumePercent: Int = 100

    // AudioFocus для корректной реакции на звонки/уведомления
    private var audioFocusRequest: AudioFocusRequest? = null
    private val audioFocusLock = Any()
    private var playbackPausedByFocus = false

    // Флаг «переключаем трек» — пока true, AUDIOFOCUS_LOSS игнорируется.
    // Без этого: releaseAudioFocus() → requestAudioFocus() → Android асинхронно
    // доставляет LOSS новому listener'у → handleAudioFocusChange вызывает
    // stopPlayback() → убивает только что запущенное воспроизведение.
    @Volatile private var isSwitchingTracks = false

    // Инициализация базы данных
    fun initDatabase(context: Context) {
        appContext = context.applicationContext
        database = AppDatabase.getDatabase(context.applicationContext)
    }

    suspend fun loadSavedSettings() = withContext(Dispatchers.IO) {
        val repo = SettingsRepository(database.SettingsDao())
        currentVolumePercent = repo.loadVolume()
        // Загружаем сохранённый размер буфера и применяем в нативный слой
        val savedBufferMs = database.appSettingsDao().getBufferSize()
        if (savedBufferMs != null && savedBufferMs > 0) {
            NativeAudioPlayer.nativeSetBufferMs(savedBufferMs)
            logDebug("Buffer duration loaded: ${savedBufferMs} ms")
        }
    }

    fun getAudioDevices(): List<AudioDevice> = runBlocking {
        withContext(Dispatchers.IO) {
            val devices = mutableListOf<AudioDevice>()

            try {
                // Пытаемся получить реальные USB устройства
                val usbManager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager
                val usbDeviceList = usbManager.deviceList

                logDebug("Found ${usbDeviceList.size} USB devices")

                usbDeviceList.forEach { (_, usbDevice) ->
                    if (isUsbAudioDevice(usbDevice)) {
                        val deviceName = getUsbDeviceName(usbDevice)
                        val deviceId = "usb_${usbDevice.vendorId.toString(16)}_${usbDevice.productId.toString(16)}"

                        devices.add(
                            AudioDevice(
                                name = deviceName,
                                id = deviceId,
                                description = "USB Audio Device",
                                vendorId = usbDevice.vendorId,
                                productId = usbDevice.productId,
                                isAudioDevice = true
                            )
                        )

                        logDebug("Real USB device found: $deviceName")
                    }
                }

            } catch (e: Exception) {
                logError("Error getting USB devices", e)
            }

            return@withContext devices
        }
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

                    // Обновляем прогресс каждые SCAN_BATCH_SIZE файлов или на последнем файле
                    if (processedCount - lastProgressUpdateCount >= SCAN_BATCH_SIZE || index == audioFiles.size - 1) {
                        onProgress(processedCount, totalFiles)
                        lastProgressUpdateCount = processedCount

                        // Небольшая пауза для обновления UI (если обработали 10 файлов)
                        if (processedCount % SCAN_BATCH_SIZE == 0) {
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
            logDebug("=== STARTING PLAYBACK ===")
            logDebug("File: ${audioFile.name}")
            logDebug("Device: $deviceId")

            // Устанавливаем флаг ДО остановки: пока он true, AUDIOFOCUS_LOSS
            // не будет вызывать stopPlayback() — иначе Android может асинхронно
            // доставить LOSS новому listener'у после releaseAudioFocus() + requestAudioFocus().
            isSwitchingTracks = true
            try {
                // Сначала останавливаем предыдущее воспроизведение
                stopPlaybackInternal()
            } finally {
                // Сбросим ПОСЛЕ requestAudioFocus() чуть ниже
            }

            // Создаем новый нативный плеер
            nativePlayer = NativeAudioPlayer()

            // Получаем метаданные
            val metadata = getOrCreateMetadata(audioFile)
            logDebug("Metadata: sampleRate=${metadata.sampleRate}, channels=${metadata.channels}, bits=${metadata.bitsPerSample}")

            // ТЕСТИРОВАНИЕ: Сначала протестируем декодирование
//                logDebug("=== TESTING AUDIO DECODING ===")
//                try {
//                    // Тест 1: Получаем информацию о файле
//                    val fileInfo = nativePlayer?.getFileInfo(audioFile.path)
//                    if (fileInfo != null) {
//                        logDebug("File info from decoder:")
//                        fileInfo.forEach { (key, value) ->
//                            logDebug("  $key: $value")
//                        }
//                    } else {
//                        logError("Failed to get file info")
//                    }
//
//                    // Тест 2: Декодируем небольшой кусок
//                    val rawData = withContext(Dispatchers.IO) {
//                        nativePlayer?.testDecodeFile(audioFile.path, 512)
//                    }
//
//                    if (rawData != null) {
//                        logDebug("Successfully decoded ${rawData.size} bytes")
//
//                        // Анализируем данные
//                        if (rawData.size >= 16) {
//                            val hexString = rawData.take(16).joinToString(" ") {
//                                "%02x".format(it)
//                            }
//                            logDebug("First 16 bytes (hex): $hexString")
//
//                            // Если это 16-bit PCM
//                            if (metadata.bitsPerSample == 16 && rawData.size >= 8) {
//                                val samples = mutableListOf<Int>()
//                                for (i in 0 until minOf(4, rawData.size / 2)) {
//                                    val sample = ((rawData[i * 2 + 1].toInt() and 0xFF) shl 8) or
//                                            (rawData[i * 2].toInt() and 0xFF)
//                                    samples.add(if (sample > 32767) sample - 65536 else sample)
//                                }
//                                logDebug("First 4 samples (16-bit signed): $samples")
//                            }
//                        }
//                    } else {
//                        logError("Failed to decode test data")
//                    }
//                } catch (e: Exception) {
//                    logError("Error in decoding test", e)
//                    return@withLock false
//                }
//
//                logDebug("=== TEST COMPLETE, INITIALIZING PLAYBACK ===")
//

            // Для USB устройств: проверяем разрешение и передаём FD в нативный слой
            if (deviceId.startsWith("usb_")) {
                val usbManager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager
                val usbDevice = usbManager.deviceList.values.find { device ->
                    "usb_${device.vendorId.toString(16)}_${device.productId.toString(16)}" == deviceId
                }

                if (usbDevice == null) {
                    logError("USB device not found in system: $deviceId")
                    return@withLock false
                }

                if (!usbManager.hasPermission(usbDevice)) {
                    logDebug("No USB permission, requesting for: ${usbDevice.deviceName}")
                    UsbAudioManager.requestPermission(usbDevice, appContext)
                    return@withLock false
                }

                // Переиспользуем существующее соединение если устройство то же самое.
                // Это критично: повторный openDevice() может вернуть null пока libusb
                // не освободил интерфейс от предыдущей сессии.
                val connection = if (activeUsbConnection != null && activeUsbDeviceId == deviceId) {
                    logDebug("Reusing existing USB connection for device: $deviceId")
                    activeUsbConnection!!
                } else {
                    // Другое устройство или первый запуск — закрываем старое и открываем новое
                    try { activeUsbConnection?.close() } catch (_: Exception) {}
                    activeUsbConnection = null
                    activeUsbDeviceId = null

                    val conn = usbManager.openDevice(usbDevice)
                    if (conn == null) {
                        logError("Failed to open UsbDeviceConnection for: $deviceId")
                        return@withLock false
                    }
                    activeUsbConnection = conn
                    activeUsbDeviceId = deviceId
                    conn
                }

                val fd = connection.fileDescriptor
                logDebug("USB device fd=$fd")

                if (fd <= 0) {
                    // fd стал невалидным (устройство переподключено?) — сбрасываем и пробуем заново
                    logError("Invalid USB file descriptor: fd=$fd — closing stale connection")
                    try { connection.close() } catch (_: Exception) {}
                    activeUsbConnection = null
                    activeUsbDeviceId = null
                    val conn = usbManager.openDevice(usbDevice) ?: run {
                        logError("Retry openDevice failed for: $deviceId")
                        return@withLock false
                    }
                    activeUsbConnection = conn
                    activeUsbDeviceId = deviceId
                    val newFd = conn.fileDescriptor
                    if (newFd <= 0) {
                        logError("Retry fd also invalid: $newFd")
                        return@withLock false
                    }
                    logDebug("Retry USB fd=$newFd")
                    nativePlayer!!.setUsbConnection(conn)
                    NativeAudioPlayer.nativeSetPendingUsbFd(newFd)
                } else {
                    nativePlayer!!.setUsbConnection(connection)
                    NativeAudioPlayer.nativeSetPendingUsbFd(fd)
                }

                logDebug("USB fd set for device: $deviceId")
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
                logError("Failed to initialize native player for device: $deviceId")
                return@withLock false
            }

            logDebug("Native player initialized successfully")

            if (!requestAudioFocus(context)) {
                logError("Could not obtain audio focus")
                // Можно продолжить — AudioFocus не обязателен, но желателен
            }
            // AudioFocus запрошен — теперь LOSS снова будет обрабатываться нормально.
            // Короткая задержка перед сбросом флага: AudioManager доставляет
            // AUDIOFOCUS_LOSS асинхронно через Handler, обычно это < 50 мс.
            // Ждём чуть дольше чтобы гарантированно перехватить "ложный" LOSS
            // до того как флаг будет снят.
            kotlinx.coroutines.delay(150)
            isSwitchingTracks = false
            // Восстанавливаем текущую громкость для нового плеера
            NativeAudioPlayer.nativeSetFilterVolume(currentVolumePercent)

            // Запускаем воспроизведение в отдельной корутине
            playbackJob = playbackScope.launch {
                try {
                    // Поднимаем приоритет потока до THREAD_PRIORITY_AUDIO (-16).
                    // Это критично: без этого Android может вытеснить поток на десятки
                    // миллисекунд при уведомлениях/UI — буфер успеет опустеть.
                    android.os.Process.setThreadPriority(
                        android.os.Process.THREAD_PRIORITY_AUDIO
                    )

                    setPlayingState(true)
                    currentPlaybackState = PlaybackState(
                        audioFile.path,
                        startPositionMs,
                        true
                    )

                    logDebug("Starting playback loop...")
                    var packetCount = 0

                    // Цикл декодирования — без фиксированных задержек.
                    //
                    // play() → nativeDecodeAndPlay() → AudioOutput::write() →
                    //   push_audio_blocking() — блокируется в нативном коде
                    //   (nanosleep 0.5 мс) пока в кольцевом буфере нет места.
                    //
                    // Благодаря этому поток автоматически синхронизируется с
                    // тактовой частотой ЦАП без JVM-планировщика в критическом пути.
                    while (isActive && isPlaying.value) {
                        val result = nativePlayer?.play(4096) ?: -1
                        when (result) {
                            0 -> {
                                packetCount++
                                if (packetCount % 200 == 0) {
                                    logDebug("Played $packetCount packets")
                                }
                            }
                            -2 -> {
                                logDebug("End of file reached after $packetCount packets")
                                break
                            }
                            -4 -> {
                                logDebug("Playback stopped or write error at packet $packetCount")
                                break
                            }
                            -1 -> {
                                // nativePlayer == null (уже очищен stopPlaybackInternal),
                                // прерываем цикл — иначе будем спиннить без толку
                                logDebug("nativePlayer is null, exiting loop")
                                break
                            }
                            else -> {
                                logDebug("Unexpected result=$result, stopping")
                                break
                            }
                        }
                        yield()
                    }

                    logDebug("Playback loop ended. Total packets: $packetCount")
                } catch (e: Exception) {
                    if (e !is kotlinx.coroutines.CancellationException) {
                        logError("Playback error", e)
                    }
                } finally {
                    // ВАЖНО: withContext(NonCancellable) гарантирует выполнение
                    // setPlayingState даже если корутина была отменена (cancel()).
                    // Без NonCancellable, withContext(Dispatchers.Main) в cancelled
                    // корутине бросает CancellationException и isPlaying остаётся true,
                    // что вызывает "показывает play → сразу pause" на следующем запуске.
                    withContext(kotlinx.coroutines.NonCancellable) {
                        setPlayingState(false)
                    }
                    currentPlaybackState = null
                }
            }

            logDebug("=== PLAYBACK STARTED SUCCESSFULLY IN TEST MODE ===")
            return@withLock true

        } catch (e: Exception) {
            logError("Error starting playback", e)
            isSwitchingTracks = false  // сбрасываем флаг при любой ошибке
            setPlayingState(false)
            return@withLock false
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
        return try {
            logDebug("=== STOPPING PLAYBACK INTERNAL ===")

            val jobToJoin = playbackJob
            val playerToCleanup = nativePlayer
            // НЕ закрываем activeUsbConnection здесь — переиспользуем при следующем play.
            // Смотри комментарий у activeUsbConnection выше.

            playbackJob = null
            nativePlayer = null

            // ЭТАП 1: Сигнализируем нативному слою остановиться.
            playerToCleanup?.stop()

            // ЭТАП 2: Отменяем корутину и ждём её завершения.
            jobToJoin?.cancel()
            jobToJoin?.join()

            // ЭТАП 3: Безопасно освобождаем нативные ресурсы (декодер, libusb context).
            // UsbDeviceConnection намеренно оставляем открытым для переиспользования.
            playerToCleanup?.cleanup()

            setPlayingState(false)
            currentPlaybackState = currentPlaybackState?.copy(isPlaying = false)

            // Освобождаем AudioFocus
            releaseAudioFocus()

            logDebug("stopPlaybackInternal: done")
            true
        } catch (e: Exception) {
            logError("Error in stopPlaybackInternal", e)
            false
        }
    }

    /** Закрыть USB соединение принудительно (смена устройства / выход из приложения). */
    fun closeActiveUsbConnection() {
        try { activeUsbConnection?.close() } catch (_: Exception) {}
        activeUsbConnection = null
        activeUsbDeviceId = null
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

    /**
     * Возвращает AudioFile текущего трека — для onPlay() в MediaSession.
     */
    fun getCurrentAudioFile(): AudioFile? {
        val path = currentPlaybackState?.currentFilePath ?: return null
        val name = path.substringAfterLast('/')
        val ext  = name.substringAfterLast('.', "")
        return AudioFile(name = name, path = path, extension = ext)
    }

    /**
     * Возвращает ID USB-устройства текущего сеанса.
     */
    fun getCurrentDeviceId(): String? = activeUsbDeviceId

    /**
     * Длительность текущего трека в миллисекундах.
     * Берётся из кэша метаданных — не блокирует.
     * Возвращает 0 если метаданные ещё не загружены.
     */
    fun getCurrentTrackDurationMs(): Long {
        val path = currentPlaybackState?.currentFilePath ?: return 0L
        // metadataCache — ConcurrentHashMap<String, AudioMetadataEntity>
        return metadataCache[path]?.duration ?: 0L
    }

    /**
     * Устанавливает программную громкость через AudioFilter.
     * @param volumePercent 0..200 (100 = без изменений, 0 = mute, 200 = +6dB)
     */
    fun setFilterVolume(volumePercent: Int): Boolean {
        val clamped = volumePercent.coerceIn(0, 200)
        currentVolumePercent = clamped
        return try {
            NativeAudioPlayer.nativeSetFilterVolume(clamped)
        } catch (e: Exception) {
            logError("Error setting filter volume", e)
            false
        }
    }

    fun getFilterVolume(): Int {
        return try {
            NativeAudioPlayer.nativeGetFilterVolume()
        } catch (e: Exception) {
            currentVolumePercent
        }
    }

    /**
     * Перемотка текущего трека к позиции positionMs.
     * Потокобезопасно: устанавливает атомарный флаг в нативном слое.
     * Decode-поток выполнит seek + flush ring buffer между пакетами.
     */
    fun seekTo(positionMs: Long): Boolean {
        return try {
            nativePlayer?.seekTo(positionMs) ?: false
        } catch (e: Exception) {
            logError("Error seeking to $positionMs ms", e)
            false
        }
    }

    /**
     * Установить длительность кольцевого буфера (мс) для следующего открытия устройства.
     * Влияет на задержку изменения громкости: меньше ms → быстрее реакция.
     * Допустимые значения: 50..2000 мс. Сохраняется в AppSettings.bufferSize.
     * Вызывается из экрана настроек.
     */
    fun setBufferMs(ms: Int) {
        val clamped = ms.coerceIn(50, 2000)
        // Применяем в нативный слой немедленно (вступит в силу при следующем nativeInit)
        NativeAudioPlayer.nativeSetBufferMs(clamped)
        CoroutineScope(Dispatchers.IO).launch {
            try {
                database.appSettingsDao().updateBufferSize(clamped)
                logDebug("Buffer duration saved: ${clamped} ms")
            } catch (e: Exception) {
                logError("Error saving buffer ms", e)
            }
        }
    }

    /** Увеличить громкость на step% (для кнопки VOL+) */
    fun volumeUp(step: Int = 10): Boolean {
        return setFilterVolume(currentVolumePercent + step)
    }

    /** Уменьшить громкость на step% (для кнопки VOL-) */
    fun volumeDown(step: Int = 10): Boolean {
        return setFilterVolume(currentVolumePercent - step)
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


    // НОВЫЙ МЕТОД: Протестировать декодирование файла
    suspend fun testAudioDecoding(context: Context, audioFile: AudioFile) {
        try {
            logDebug("=== TESTING AUDIO DECODING ===")
            logDebug("File: ${audioFile.name}")
            logDebug("Path: ${audioFile.path}")

            // Получаем метаданные из базы
            val metadata = database.audioMetadataDao().getMetadata(audioFile.path)
            if (metadata != null) {
                logDebug("Metadata from DB:")
                logDebug("  Sample Rate: ${metadata.sampleRate}")
                logDebug("  Channels: ${metadata.channels}")
                logDebug("  Bit Depth: ${metadata.bitsPerSample}")
                logDebug("  Duration: ${metadata.duration} ms")
                logDebug("  Format: ${metadata.format}")
                logDebug("  Codec: ${metadata.codec}")
            }

            // Используем NativeAudioPlayer для тестирования декодирования
            val nativePlayer = NativeAudioPlayer()

            // 1. Получаем информацию через декодер
            val fileInfo = nativePlayer.getFileInfo(audioFile.path)
            if (fileInfo != null) {
                logDebug("Decoder file info:")
                fileInfo.forEach { (key, value) ->
                    logDebug("  $key: $value")
                }
            }

            // 2. Тестируем декодирование (первые 1024 сэмпла)
            val rawData = nativePlayer.testDecodeFile(audioFile.path, 1024)
            if (rawData != null) {
                logDebug("Decoded ${rawData.size} bytes of raw audio data")

                // Анализируем первые несколько байт
                if (rawData.size >= 16) {
                    val hexString = rawData.take(16).joinToString(" ") {
                        "%02x".format(it)
                    }
                    logDebug("First 16 bytes (hex): $hexString")

                    // Если это 16-bit PCM, интерпретируем как сэмплы
                    metadata?.let { meta ->
                        if (meta.bitsPerSample == 16 && rawData.size >= 8) {
                            val samples = mutableListOf<Int>()
                            for (i in 0 until minOf(4, rawData.size / 2)) {
                                val sample = ((rawData[i*2 + 1].toInt() and 0xFF) shl 8) or
                                        (rawData[i*2].toInt() and 0xFF)
                                samples.add(if (sample > 32767) sample - 65536 else sample)
                            }
                            logDebug("First 4 samples (16-bit signed): $samples")
                        }
                    }
                }

                // Сохраняем в файл для дальнейшего анализа
                val outputFile = File(context.cacheDir, "test_${audioFile.name}.raw")
                outputFile.writeBytes(rawData)
                logDebug("Raw data saved to: ${outputFile.absolutePath}")
                logDebug("File size: ${outputFile.length()} bytes")
            }

            // 3. Дамп полных сырых данных (первые 100 пакетов)
            val dumpFile = File(context.cacheDir, "dump_${audioFile.name}.raw")
            val success = nativePlayer.dumpRawAudioToFile(audioFile.path, dumpFile.absolutePath)
            if (success) {
                logDebug("Full dump saved to: ${dumpFile.absolutePath}")
                logDebug("Dump file size: ${dumpFile.length()} bytes")
            }

            logDebug("=== TEST COMPLETE ===")

        } catch (e: Exception) {
            logError("Error testing audio decoding", e)
        }
    }
    // ── AUDIO FOCUS ───────────────────────────────────────────────────────────────

    private fun requestAudioFocus(context: Context): Boolean {
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
            val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAcceptsDelayedFocusGain(true)
                .setOnAudioFocusChangeListener { focusChange ->
                    handleAudioFocusChange(focusChange)
                }
                .build()

            audioFocusRequest = focusRequest
            val result = audioManager.requestAudioFocus(focusRequest)
            result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            @Suppress("DEPRECATION")
            val result = audioManager.requestAudioFocus(
                { focusChange -> handleAudioFocusChange(focusChange) },
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            )
            result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
    }

    private fun releaseAudioFocus() {
        try {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
                audioFocusRequest = null
            } else {
                @Suppress("DEPRECATION")
                audioManager.abandonAudioFocus(null)
            }
        } catch (e: Exception) {
            logError("Error releasing audio focus", e)
        }
    }

    private fun handleAudioFocusChange(focusChange: Int) {
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                // Проверяем флаг: если идёт переключение трека — это "ложный" LOSS
                // вызванный тем что мы только что abandon+request AudioFocus.
                // Реагировать на него нельзя — убьём только что запущенное воспроизведение.
                if (isSwitchingTracks) {
                    logDebug("AudioFocus: LOSS ignored (track switching in progress)")
                    return
                }
                // Телефонный звонок или другое приложение захватило фокус надолго
                logDebug("AudioFocus: LOSS — stopping playback")
                playbackScope.launch { stopPlayback() }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                if (isSwitchingTracks) {
                    logDebug("AudioFocus: LOSS_TRANSIENT ignored (track switching)")
                    return
                }
                // Короткая потеря фокуса (навигация, уведомление с звуком)
                logDebug("AudioFocus: LOSS_TRANSIENT — muting")
                NativeAudioPlayer.nativeSetFilterVolume(0)
                playbackPausedByFocus = true
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                if (isSwitchingTracks) {
                    logDebug("AudioFocus: DUCK ignored (track switching)")
                    return
                }
                // Краткое уведомление — приглушаем на 30%
                logDebug("AudioFocus: DUCK — setting volume to 30%")
                NativeAudioPlayer.nativeSetFilterVolume(30)
                playbackPausedByFocus = true
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                // Фокус вернулся — восстанавливаем громкость
                logDebug("AudioFocus: GAIN — restoring volume to $currentVolumePercent%")
                if (playbackPausedByFocus) {
                    NativeAudioPlayer.nativeSetFilterVolume(currentVolumePercent)
                    playbackPausedByFocus = false
                }
            }
        }
    }
}