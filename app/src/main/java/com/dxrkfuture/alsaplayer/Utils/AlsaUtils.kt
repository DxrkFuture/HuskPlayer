package com.dxrkfuture.alsaplayer.Utils

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.documentfile.provider.DocumentFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AudioDevice(
    val name: String,
    val id: String,
    val description: String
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

// Структура для сохранения состояния воспроизведения
data class PlaybackState(
    val currentFilePath: String,
    val playbackPosition: Long,
    val isPlaying: Boolean
)

object AlsaUtils {
    private const val TAG = "AlsaUtils"
    private lateinit var database: AppDatabase
    private lateinit var appContext: Context // Добавляем контекст

    // Для управления воспроизведением
    private var ffmpegProcess: Process? = null
    private var playbackUpdateJob: Job? = null
    private var playbackStartTime: Long = 0
    private var playbackStartPosition: Long = 0
    private var currentPlaybackState: PlaybackState? = null
    private val playbackMutex = Mutex()

    // Flow для отслеживания состояния воспроизведения
    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    // Инициализация базы данных
    fun initDatabase(context: Context) {
        appContext = context.applicationContext // Сохраняем контекст
        database = AppDatabase.getDatabase(context.applicationContext)
    }

    suspend fun getAudioDevices(): List<AudioDevice> = withContext(Dispatchers.IO) {
        val devices = mutableListOf<AudioDevice>()
        try {
            val process = Runtime.getRuntime().exec(arrayOf("su", "-c", "aplay -l"))
            val reader = BufferedReader(InputStreamReader(process.inputStream))
            val errorReader = BufferedReader(InputStreamReader(process.errorStream))

            CoroutineScope(Dispatchers.IO).launch {
                errorReader.forEachLine { line ->
                    logError("aplay error: $line")
                }
            }

            val universalPattern =
                """card (\d+): ([^\[]+)\[([^\]]*)\], device (\d+): ([^\[]+)\[([^\]]*)\]""".toRegex()

            reader.forEachLine { line ->
                logDebug("aplay output: $line")
                val match = universalPattern.find(line)
                if (match != null) {
                    val cardNum = match.groupValues[1].toIntOrNull()
                    val cardName = match.groupValues[2].trim()
                    val cardDesc = match.groupValues[3].trim()
                    val deviceNum = match.groupValues[4].toIntOrNull()
                    val deviceName = match.groupValues[5].trim()
                    val deviceDesc = match.groupValues[6].trim()

                    if (cardNum != null && deviceNum != null) {
                        val fullDeviceName = "$cardDesc: $deviceName"
                        val deviceId = "hw:$cardNum,$deviceNum"
                        devices.add(
                            AudioDevice(
                                name = fullDeviceName,
                                id = deviceId,
                                description = "Card: $cardName | Device: $deviceDesc"
                            )
                        )
                        logDebug("Found device: $fullDeviceName | ID: $deviceId")
                    }
                }
            }

            reader.close()
            errorReader.close()
            process.waitFor()
            logDebug("Found ${devices.size} audio devices:")
        } catch (e: Exception) {
            logError("Error getting audio devices", e)
        }
        return@withContext devices
    }

    suspend fun getAudioFiles(musicFolder: String): List<AudioFile> = withContext(Dispatchers.IO) {
        val audioFiles = mutableListOf<AudioFile>()
        val supportedExtensions = setOf("mp3", "wav", "dsf", "flac", "ogg", "m4a", "aac")

        try {
            // Обрабатываем путь через UriUtils
            val processedPath = UriUtils.processAudioFilePath(appContext, musicFolder)
            val folderToScan = processedPath.filePath

            logDebug("Processing folder: $musicFolder -> $folderToScan (isUri: ${processedPath.isUri})")

            // Проверяем, является ли путь URI
            if (processedPath.isUri && processedPath.uri != null) {
                // Используем DocumentFile для доступа через Storage Access Framework
                logDebug("Using DocumentFile API for URI: ${processedPath.uri}")
                audioFiles.addAll(getAudioFilesFromDocumentUri(processedPath.uri, supportedExtensions))
            } else {
                // Используем стандартный File API
                logDebug("Using File API for path: $folderToScan")
                audioFiles.addAll(getAudioFilesFromPath(folderToScan, supportedExtensions))
            }

            // Очистка неиспользуемых записей в базе данных
            database.audioMetadataDao().cleanupOrphanedEntries(
                audioFiles.map { it.path }
            )
            logDebug("Valid audio files: ${audioFiles.size}")
        } catch (e: Exception) {
            logError("Error in getAudioFiles", e)
        }

        return@withContext audioFiles.sortedBy { it.name.lowercase() }
    }


    private suspend fun getAudioFilesFromDocumentUri(
        uri: Uri,
        supportedExtensions: Set<String>
    ): List<AudioFile> {
        val audioFiles = mutableListOf<AudioFile>()

        try {
            if (!::appContext.isInitialized) {
                logError("AppContext not initialized in AlsaUtils")
                return emptyList()
            }

            val documentFile = DocumentFile.fromTreeUri(appContext, uri)
            if (documentFile != null && documentFile.isDirectory) {
                scanDocumentDirectory(documentFile, supportedExtensions, audioFiles)
            }
        } catch (e: Exception) {
            logError("Error scanning document directory", e)
        }

        return audioFiles
    }

    private suspend fun getAudioFilesFromPath(
        musicFolder: String,
        supportedExtensions: Set<String>
    ): List<AudioFile> {
        val audioFiles = mutableListOf<AudioFile>()

        try {
            // Проверяем разрешения для Android 9 и ниже
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                val folder = File(musicFolder)
                if (folder.exists() && folder.isDirectory) {
                    scanFileDirectory(folder, supportedExtensions, audioFiles)
                } else {
                    logError("Folder does not exist or is not a directory: $musicFolder")
                }
            } else {
                // Для Android 10+ используем стандартный API с разрешениями
                logDebug("Using standard file access for Android 10+")
                scanFileDirectory(File(musicFolder), supportedExtensions, audioFiles)
            }
        } catch (e: SecurityException) {
            logError("Permission denied for folder: $musicFolder", e)
        } catch (e: Exception) {
            logError("Error scanning file directory", e)
        }

        return audioFiles
    }

    private fun scanDocumentDirectory(
        directory: DocumentFile,
        supportedExtensions: Set<String>,
        audioFiles: MutableList<AudioFile>
    ) {
        try {
            val files = directory.listFiles()

            for (file in files) {
                if (file.isDirectory) {
                    // Рекурсивно сканируем подпапки
                    scanDocumentDirectory(file, supportedExtensions, audioFiles)
                } else {
                    val fileName = file.name ?: continue
                    val extension = fileName.substringAfterLast('.', "").lowercase()

                    if (extension in supportedExtensions) {
                        // Преобразуем URI файла в путь
                        val filePath = getFilePathFromDocumentFile(file)

                        audioFiles.add(
                            AudioFile(
                                name = fileName.substringBeforeLast('.'),
                                path = filePath, // Сохраняем преобразованный путь
                                extension = extension,
                                lastModified = file.lastModified()
                            )
                        )
                    }
                }
            }
        } catch (e: Exception) {
            logError("Error scanning document directory: ${directory.uri}", e)
        }
    }

    /**
     * Преобразовать DocumentFile в файловый путь
     */
    private fun getFilePathFromDocumentFile(documentFile: DocumentFile): String {
        return try {
            // Пытаемся получить реальный путь из URI
            val realPath = UriUtils.getRealPathFromUri(appContext, documentFile.uri)
            if (realPath != null) {
                realPath
            } else {
                // Если не удалось преобразовать, сохраняем URI
                documentFile.uri.toString()
            }
        } catch (e: Exception) {
            logError("Error getting file path from DocumentFile", e)
            documentFile.uri.toString()
        }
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
                    val fileName = file.name
                    val extension = fileName.substringAfterLast('.', "").lowercase()

                    if (extension in supportedExtensions) {
                        audioFiles.add(
                            AudioFile(
                                name = fileName.substringBeforeLast('.'),
                                path = file.absolutePath,
                                extension = extension,
                                lastModified = file.lastModified()
                            )
                        )
                    }
                }
            }
        } catch (e: SecurityException) {
            logError("Permission denied for directory: ${directory.path}", e)
        } catch (e: Exception) {
            logError("Error scanning file directory: ${directory.path}", e)
        }
    }

    private fun getAudioMetadata(filePath: String): Map<String, String> {
        val metadata = mutableMapOf<String, String>()
        try {
            val command =
                "ffprobe -v quiet -show_entries format_tags=artist,album,title -of default=nw=1 \"$filePath\""
            val process = Runtime.getRuntime().exec(arrayOf("su", "-c", command))
            val reader = BufferedReader(InputStreamReader(process.inputStream))

            reader.forEachLine { line ->
                when {
                    line.startsWith("TAG:artist=") -> metadata["artist"] = line.substringAfter("=")
                    line.startsWith("TAG:album=") -> metadata["album"] = line.substringAfter("=")
                    line.startsWith("TAG:title=") -> metadata["title"] = line.substringAfter("=")
                }
            }
            process.waitFor()
        } catch (e: Exception) {
            logError("Error getting metadata", e)
        }
        return metadata
    }

    suspend fun getOrCreateMetadata(audioFile: AudioFile): AudioMetadataEntity {
        return withContext(Dispatchers.IO) {
            val file = File(audioFile.path)
            val lastModified = file.lastModified()

            database.audioMetadataDao().getMetadata(audioFile.path)?.takeIf {
                it.lastModified == lastModified
            } ?: run {
                val metadata = getAudioMetadata(audioFile.path)
                val format = getAudioFileFormat(audioFile)
                val duration = getAudioDuration(audioFile.path)

                val newMetadata = AudioMetadataEntity(
                    path = audioFile.path,
                    title = metadata["title"],
                    artist = metadata["artist"],
                    album = metadata["album"],
                    sampleRate = format.rate,
                    channels = format.channels,
                    bitsPerSample = format.bits,
                    format = format.format,
                    duration = duration,
                    lastModified = audioFile.lastModified
                )

                database.audioMetadataDao().insert(newMetadata)
                newMetadata
            }
        }
    }

    private fun getAudioDuration(filePath: String): Long {
        return try {
            val cmd =
                "ffprobe -v quiet -show_entries format=duration -of default=noprint_wrappers=1:nokey=1 \"$filePath\""
            val process = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
            val reader = BufferedReader(InputStreamReader(process.inputStream))

            val durationText = reader.readLine()?.trim()
            process.waitFor()

            (durationText?.toFloat()?.times(1000))?.toLong() ?: 0L
        } catch (e: Exception) {
            logError("Error getting audio duration", e)
            0L
        }
    }

    suspend fun scanMusicLibraryWithProgress(
        musicFolder: String,
        onProgress: (current: Int, total: Int) -> Unit
    ) = withContext(Dispatchers.IO) {
        try {
            logDebug("Starting scan with progress for folder: $musicFolder")

            // Получаем список всех аудиофайлов
            val audioFiles = getAudioFiles(musicFolder)
            val totalFiles = audioFiles.size

            logDebug("Found $totalFiles files to process")

            // Обрабатываем каждый файл с обновлением прогресса
            audioFiles.forEachIndexed { index, audioFile ->
                try {
                    // Обновляем прогресс перед обработкой каждого файла
                    withContext(Dispatchers.Main) {
                        onProgress(index, totalFiles)
                    }

                    // Получаем или создаем метаданные
                    getOrCreateMetadata(audioFile)

                    // Логируем прогресс каждые 10 файлов
                    if ((index + 1) % 10 == 0 || index == totalFiles - 1) {
                        logDebug("Processed ${index + 1}/$totalFiles files")
                    }
                } catch (e: Exception) {
                    logError("Error processing file ${audioFile.name}: ${e.message}", e)
                }
            }

            // Завершаем прогресс
            withContext(Dispatchers.Main) {
                onProgress(totalFiles, totalFiles)
            }

            logDebug("Music library scanned successfully. $totalFiles files processed.")

        } catch (e: Exception) {
            logError("Error scanning music library with progress", e)
        }
    }

    suspend fun getResampleSettings(context: Context): ResampleSettings {
        if (!::database.isInitialized) {
            initDatabase(context)
        }
        return withContext(Dispatchers.IO) {
            val entity = database.resampleSettingsDao().getSettings()
            if (entity != null) {
                ResampleSettings(
                    sampleRateMap = entity.sampleRateMap,
                    bitDepthMap = entity.bitDepthMap,
                    formatMap = entity.formatMap
                )
            } else {
                ResampleSettings()
            }
        }
    }

    private suspend fun getAudioFileFormat(audioFile: AudioFile): AudioFormat =
        withContext(Dispatchers.IO) {
            val path = audioFile.path

            fun runProbe(cmd: String): String {
                val process = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
                return process.inputStream.bufferedReader().readText().trim()
            }

            val rate = runProbe("ffprobe -v error -select_streams a:0 -show_entries stream=sample_rate -of default=noprint_wrappers=1:nokey=1 '$path'").toIntOrNull() ?: 44100
            val channels = runProbe("ffprobe -v error -select_streams a:0 -show_entries stream=channels -of default=noprint_wrappers=1:nokey=1 '$path'").toIntOrNull() ?: 2
            val bits = runProbe("ffprobe -v error -select_streams a:0 -show_entries stream=bits_per_raw_sample -of default=noprint_wrappers=1:nokey=1 '$path'").toIntOrNull() ?: 16

            val format = when (bits) {
                16 -> "S16_LE"
                24 -> "S24_3LE"
                32 -> "S32_LE"
                else -> "S16_LE"
            }

            return@withContext AudioFormat(rate, channels, bits, format)
        }

    suspend fun setPlayingState(playing: Boolean) {
        try {
            withContext(Dispatchers.Main) {
                _isPlaying.value = playing
            }
        } catch (e: CancellationException) {
            logDebug("setPlayingState cancelled")
            // Игнорируем отмену, так как композиция уже уничтожена
        } catch (e: Exception) {
            logError("Error in setPlayingState", e)
        }
    }

    // Вспомогательная функция для определения ключа частоты дискретизации
    private fun getSampleRateKey(sampleRate: Int): String {
        return when {
            sampleRate < 44100 -> "Менее 44.1 кГц"
            sampleRate == 44100 -> "44.1 кГц"
            sampleRate == 48000 -> "48 кГц"
            sampleRate == 88200 -> "88.2 кГц"
            sampleRate == 96000 -> "96 кГц"
            sampleRate == 176400 -> "176.4 кГц"
            sampleRate == 192000 -> "192 кГц"
            sampleRate == 352800 -> "352.8 кГц"
            sampleRate == 384000 -> "384 кГц"
            else -> "Оригинал"
        }
    }

    // Сохранение состояния воспроизведения в базу
    private suspend fun savePlaybackStateToDatabase(filePath: String?, position: Long, isPlaying: Boolean) {
        try {
            if (::database.isInitialized) {
                withContext(Dispatchers.IO) {
                    val state = PlaybackStateEntity(
                        id = 0,
                        currentFilePath = filePath,
                        playbackPosition = position,
                        isPlaying = isPlaying,
                        lastUpdated = System.currentTimeMillis()
                    )

                    database.playbackStateDao().saveState(state)
                    logDebug("Saved playback state to DB: $state")
                }
            } else {
                logError("Database not initialized in savePlaybackStateToDatabase")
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
    ): Boolean = withContext(Dispatchers.IO) {
        playbackMutex.withLock {
            try {
                logDebug("Calling stopPlayback from playAudioFile")
                stopPlayback()
                delay(150)

                val metadata = getOrCreateMetadata(audioFile)
                val resampleSettings = getResampleSettings(context)

                // Применяем настройки передискретизации
                val targetSampleRate = resampleSettings.sampleRateMap[getSampleRateKey(metadata.sampleRate)]
                    ?: metadata.sampleRate.toString()

                val targetFormat = resampleSettings.formatMap[metadata.format]
                    ?: metadata.format

                // Преобразуем целевые значения
                val actualSampleRate = if (targetSampleRate == "Оригинал") {
                    metadata.sampleRate
                } else {
                    targetSampleRate.replace(" кГц", "").toFloat().toInt() * 1000
                }

                val actualFormat = if (targetFormat == "Оригинал") {
                    metadata.format
                } else {
                    targetFormat
                }

                val seekParam = if (startPositionMs > 0) {
                    val seconds = startPositionMs / 1000.0
                    arrayOf("-ss", seconds.toString())
                } else {
                    emptyArray()
                }

                val path = audioFile.path
                val ffmpegFormat = when (actualFormat) {
                    "S16_LE" -> "s16le"
                    "S24_LE" -> "s24le"
                    "S24_3LE" -> "s24le"
                    "S32_LE" -> "s32le"
                    else -> "s16le"
                }

                // СОХРАНЯЕМ СОСТОЯНИЕ ДО ЗАПУСКА FFMPEG
                savePlaybackStateToDatabase(audioFile.path, startPositionMs, true)
                currentPlaybackState = PlaybackState(
                    audioFile.path,
                    startPositionMs,
                    true
                )

                logDebug("Saved playback state before starting ffmpeg")

                // Собираем команду как массив аргументов
                val cmdArgs = mutableListOf<String>().apply {
                    add("su")
                    add("-c")

                    // Собираем команду ffmpeg с экранированием
                    val ffmpegCmd = StringBuilder()
                    ffmpegCmd.append("ffmpeg -v 0 ")

                    if (startPositionMs > 0) {
                        ffmpegCmd.append("-ss ").append(startPositionMs / 1000.0).append(" ")
                    }

                    ffmpegCmd.append("-re -i ")
                    ffmpegCmd.append("'").append(path.replace("'", "'\"'\"'")).append("' ")
                    ffmpegCmd.append("-c:a pcm_").append(ffmpegFormat).append(" ")
                    ffmpegCmd.append("-ar ").append(actualSampleRate).append(" ")
                    ffmpegCmd.append("-ac ").append(metadata.channels).append(" ")
                    ffmpegCmd.append("-f alsa ")
                    ffmpegCmd.append("'").append(deviceId.replace("'", "'\"'\"'")).append("'")

                    add(ffmpegCmd.toString())
                }

                logDebug("Executing: ${cmdArgs.joinToString(" ")}")

                val processBuilder = ProcessBuilder(cmdArgs)
                processBuilder.redirectErrorStream(true)
                ffmpegProcess = processBuilder.start()

                // Мониторинг процесса
                CoroutineScope(Dispatchers.IO).launch {
                    ffmpegProcess?.inputStream?.bufferedReader()?.useLines { lines ->
                        lines.forEach { line ->
                            logDebug("[FFmpegOutput] $line")
                        }
                    }
                }

                playbackStartTime = System.currentTimeMillis()
                playbackStartPosition = startPositionMs

                // Обновление позиции воспроизведения
                playbackUpdateJob?.cancel()
                playbackUpdateJob = CoroutineScope(Dispatchers.Default).launch {
                    while (isActive && ffmpegProcess?.isAlive == true) {
                        delay(1000)
                        val currentTime = System.currentTimeMillis()
                        val elapsed = currentTime - playbackStartTime
                        val currentPosition = playbackStartPosition + elapsed
                        currentPlaybackState = currentPlaybackState?.copy(
                            playbackPosition = currentPosition
                        )
                    }
                }

                setPlayingState(true)
                currentPlaybackState = PlaybackState(
                    audioFile.path,
                    startPositionMs,
                    true
                )

                // Сохраняем состояние еще раз после успешного запуска
                withContext(Dispatchers.IO) {
                    savePlaybackStateToDatabase(audioFile.path, startPositionMs, true)
                }
                logDebug("Playback started successfully")
                true

            } catch (e: Exception) {
                logError("Error starting playback", e)
                false
            }
        }
    }

    suspend fun cleanupOldPlaybackState() = withContext(Dispatchers.IO) {
        try {
            val state = database.playbackStateDao().getState()
            if (state != null) {
                // Проверяем, не слишком ли старое состояние
                val age = System.currentTimeMillis() - state.lastUpdated
                if (age > 24 * 60 * 60 * 1000) { // 24 часа
                    database.playbackStateDao().saveState(
                        PlaybackStateEntity(
                            id = 0,
                            currentFilePath = null,
                            playbackPosition = 0,
                            isPlaying = false,
                            lastUpdated = System.currentTimeMillis()
                        )
                    )
                    logDebug("Очищено старое состояние воспроизведения (возраст: ${age}ms)")
                }
            }
        } catch (e: Exception) {
            logError("Ошибка очистки старого состояния", e)
        }
    }

    suspend fun stopPlayback(): Boolean = withContext(Dispatchers.IO) {
        try {
            // Останавливаем обновление позиции
            playbackUpdateJob?.cancel()
            playbackUpdateJob = null

            // Останавливаем процессы
            val processes = listOf("ffmpeg", "aplay")
            var killed = false

            for (proc in processes) {
                try {
                    // проверяем есть ли процесс
                    val checkProcess = ProcessBuilder("su", "-c", "pgrep -x $proc")
                        .redirectErrorStream(true).start()
                    val exitCode = checkProcess.waitFor()

                    if (exitCode == 0) {
                        // если найден — убиваем
                        val killProcess = ProcessBuilder("su", "-c", "pkill -9 $proc")
                            .redirectErrorStream(true).start()
                        killProcess.waitFor()
                        logDebug("Процесс $proc убит через pkill -9")
                        killed = true
                    } else {
                        logDebug("Процесс $proc не найден")
                    }
                } catch (e: Exception) {
                    logError("Ошибка при обработке $proc: ${e.message}")
                }
            }

            // ВАЖНО: сохраняем состояние ВСЕГДА, даже если не нашли процессы
            setPlayingState(false)
            currentPlaybackState = currentPlaybackState?.copy(isPlaying = false)

            // Сохраняем последнее известное состояние
            currentPlaybackState?.let {
                savePlaybackStateToDatabase(it.currentFilePath, it.playbackPosition, false)
                logDebug("Saved stopped playback state: ${it.currentFilePath}")
            }

            // Если state был null, все равно сохраняем stopped state
            if (currentPlaybackState == null) {
                savePlaybackStateToDatabase(null, 0, false)
            }

            return@withContext killed
        } catch (e: Exception) {
            logError("stopPlayback ошибка: ${e.message}")
            return@withContext false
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

    fun getVolumeChannels(device: String): Map<String, Map<String, Int>> {
        val controlsMap = mutableMapOf<String, MutableMap<String, Int>>()
        logDebug(">>> START getVolumeChannels for device: $device")

        try {
            // Получаем список контролов
            val cleanDevice = device.substringBefore(",")
            val controlsProcess = ProcessBuilder("su", "-c", "amixer -D $cleanDevice scontrols")
                .redirectErrorStream(true)
                .start()

            val controlsOutput =
                controlsProcess.inputStream.bufferedReader().use { it.readText() }
            controlsProcess.waitFor()

            // Парсим контролы из строк типа: Simple mixer control 'Master',0
            val controlRegex = Regex("""Simple mixer control '([^']+)'""")
            val controls =
                controlRegex.findAll(controlsOutput).map { it.groupValues[1] }.toList()

            // Для каждого контрола вытягиваем каналы и громкости
            for (control in controls) {
                val process =
                    ProcessBuilder("su", "-c", "amixer -D $cleanDevice get '$control'")
                        .redirectErrorStream(true)
                        .start()

                val output = process.inputStream.bufferedReader().use { it.readText() }
                process.waitFor()

                // Формат строки для каналов:
                // Front Left: Playback 74 [100%] [0.00dB] [on]
                val channelRegex =
                    Regex("""(?<channel>[A-Za-z ]+): Playback \d+ \[(?<percent>\d+)%]""")

                val channelMap = mutableMapOf<String, Int>()

                channelRegex.findAll(output).forEach { match ->
                    val channel = match.groups["channel"]?.value?.trim() ?: return@forEach
                    val percent =
                        match.groups["percent"]?.value?.toIntOrNull() ?: return@forEach
                    channelMap[channel] = percent
                }

                if (channelMap.isNotEmpty()) {
                    controlsMap[control] = channelMap
                }
            }
        } catch (e: Exception) {
            logError("Error in getVolumeChannels", e)
        }

        logDebug("<<< END getVolumeChannels. Found ${controlsMap.size} controls")
        return controlsMap
    }

    // Установка общей громкости устройства
    fun setDeviceVolume(device: String, volumePercent: Int): Boolean {
        return try {
            val vol = volumePercent.coerceIn(0, 100)
            val cleanDevice = device.substringBefore(",")

            // Добавляем логирование
            logDebug("Setting device volume: $cleanDevice to $vol%")

            // Пробуем разные контролы, если Master не работает
            val controls = listOf("Master", "PCM", "Speaker", "Playback")

            for (control in controls) {
                val cmd = arrayOf(
                    "su", "-c",
                    "amixer -D $cleanDevice set '$control' $vol% unmute"
                )

                logDebug("Executing: ${cmd.joinToString(" ")}")

                val process = ProcessBuilder(*cmd)
                    .redirectErrorStream(true)
                    .start()

                val output = process.inputStream.bufferedReader().use { it.readText() }
                val exitCode = process.waitFor()

                logDebug("Output: $output\nExit code: $exitCode")

                if (exitCode == 0 && output.contains("$vol%")) {
                    logDebug("Volume set successfully using control: $control")
                    return true
                }
            }

            logWarn("Failed to set volume using any control")
            false
        } catch (e: Exception) {
            logError("Error setting volume", e)
            false
        }
    }

    // Получение общей громкости устройства
    fun getDeviceVolume(device: String): Int {
        return try {
            val cleanDevice = device.substringBefore(",")
            logDebug("Getting volume for device: $cleanDevice")

            // Пробуем разные паттерны для парсинга
            val patterns = listOf(
                "\\[([0-9]+)%\\]",       // [50%]
                "([0-9]+)%",              // 50%
                "Playback (\\d+) \\[",   // Playback 50 [
                "\\b(\\d+)%\\b"           // 50%
            )

            val cmd = arrayOf(
                "su", "-c",
                "amixer -D $cleanDevice get 'Master' || " +
                        "amixer -D $cleanDevice get 'PCM' || " +
                        "amixer -D $cleanDevice get 'Speaker'"
            )

            logDebug("Executing: ${cmd.joinToString(" ")}")

            val process = ProcessBuilder(*cmd)
                .redirectErrorStream(true)
                .start()

            val output = process.inputStream.bufferedReader().use { it.readText() }
            process.waitFor()

            logDebug("amixer output:\n$output")

            // Пробуем все паттерны по очереди
            for (pattern in patterns) {
                val regex = Regex(pattern)
                val match = regex.find(output)
                match?.groupValues?.get(1)?.toIntOrNull()?.let {
                    logDebug("Volume found: $it% using pattern: $pattern")
                    return it
                }
            }

            logWarn("Could not parse volume from output")
            50 // Значение по умолчанию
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
        try {
            // Ограничиваем громкость от 0 до 100
            val vol = volumePercent.coerceIn(0, 100)

            // Формируем команду, в которой канал указывается через --
            val cleanDevice = device.substringBefore(",")
            val cmd = listOf(
                "su", "-c",
                "amixer -D $cleanDevice set \"$controlName\" ${vol}% unmute -- \"$channel\""
            )

            val process = ProcessBuilder(cmd)
                .redirectErrorStream(true)
                .start()

            val output = process.inputStream.bufferedReader().use { it.readText() }
            val exitCode = process.waitFor()

            if (exitCode == 0) {
                return true
            } else {
                logError("Ошибка при установке громкости: $output")
                return false
            }
        } catch (e: Exception) {
            logError("Error in setVolumeChannel", e)
            return false
        }
    }
}