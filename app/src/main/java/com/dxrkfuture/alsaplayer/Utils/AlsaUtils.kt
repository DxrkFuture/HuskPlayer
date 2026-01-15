package com.dxrkfuture.alsaplayer.Utils

import android.content.Context
import android.content.Intent
import android.os.Build
import com.dxrkfuture.alsaplayer.R
import com.dxrkfuture.alsaplayer.services.PlaybackService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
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
    private var ffmpegProcess: Process? = null
    private var playbackUpdateJob: Job? = null
    private var playbackStartTime: Long = 0
    private var playbackStartPosition: Long = 0
    private var currentPlaybackState: PlaybackState? = null
    private val playbackMutex = Mutex()

    // Flow для отслеживания состояния воспроизведения
    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    // Собственный scope для операций воспроизведения
    private val playbackScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    // Инициализация базы данных
    fun initDatabase(context: Context) {
        appContext = context.applicationContext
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
            logDebug("Getting audio files from path: $musicFolder")

            val folder = File(musicFolder)
            if (folder.exists() && folder.isDirectory) {
                logDebug("Folder exists and is directory: $musicFolder")

                // Получаем список файлов
                val files = folder.listFiles()
                logDebug("Number of items in folder: ${files?.size ?: 0}")

                audioFiles.addAll(getAudioFilesFromPath(musicFolder, supportedExtensions))
            } else {
                logError("Folder does not exist or is not a directory: $musicFolder")
                logDebug("Folder exists: ${folder.exists()}, isDirectory: ${folder.isDirectory}")
            }

            // Очистка неиспользуемых записей в базе данных
            if (audioFiles.isNotEmpty()) {
                database.audioMetadataDao().cleanupOrphanedEntries(
                    audioFiles.map { it.path }
                )
            }
            logDebug("Valid audio files found: ${audioFiles.size}")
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
            logDebug("Scanning directory: $musicFolder")
            scanFileDirectory(File(musicFolder), supportedExtensions, audioFiles)
            logDebug("Found ${audioFiles.size} audio files in $musicFolder")
        } catch (e: SecurityException) {
            logError("Permission denied for folder: $musicFolder", e)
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

            logDebug("Directory ${directory.path} contains ${files.size} items")

            for (file in files) {
                if (file.isDirectory) {
                    logDebug("Entering subdirectory: ${file.path}")
                    // Рекурсивно сканируем подпапки
                    scanFileDirectory(file, supportedExtensions, audioFiles)
                } else {
                    val fileName = file.name
                    val extension = fileName.substringAfterLast('.', "").lowercase()

                    logDebug("Found file: $fileName, extension: $extension")

                    if (extension in supportedExtensions) {
                        logDebug("Adding audio file: $fileName")
                        audioFiles.add(
                            AudioFile(
                                name = fileName.substringBeforeLast('.'),
                                path = file.absolutePath,
                                extension = extension,
                                lastModified = file.lastModified()
                            )
                        )
                    } else {
                        logDebug("File extension $extension not in supported extensions")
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
            logDebug("Starting scan for folder: $musicFolder")

            val audioFiles = getAudioFiles(musicFolder)
            val totalFiles = audioFiles.size

            logDebug("Found $totalFiles files to process in $musicFolder")

            if (totalFiles == 0) {
                logDebug("No audio files found in $musicFolder")
                onProgress(0, 0)
                return@withContext
            }

            // Обрабатываем каждый файл с обновлением прогресса
            audioFiles.forEachIndexed { index, audioFile ->
                try {
                    // Обновляем прогресс
                    onProgress(index + 1, totalFiles)

                    // Получаем или создаем метаданные
                    getOrCreateMetadata(audioFile)

                    // Логируем прогресс
                    if ((index + 1) % 10 == 0 || index == totalFiles - 1) {
                        logDebug("Processed ${index + 1}/$totalFiles files")
                    }
                } catch (e: Exception) {
                    logError("Error processing file ${audioFile.name}: ${e.message}", e)
                }
            }

            // Завершаем прогресс
            onProgress(totalFiles, totalFiles)
            logDebug("Folder scan completed. $totalFiles files processed.")

        } catch (e: Exception) {
            logError("Error scanning music library with progress", e)
            throw e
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
                // Используем настройки по умолчанию с контекстом
                ResampleSettings.getDefault(context)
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
        } catch (e: Exception) {
            logError("Error in setPlayingState", e)
        }
    }

    // Вспомогательная функция для определения ключа частоты дискретизации
    fun getSampleRateKey(context: Context, sampleRate: Int): String {
        return when (sampleRate) {
            44100 -> context.getString(R.string.samplerate_441)
            48000 -> context.getString(R.string.samplerate_48)
            88200 -> context.getString(R.string.samplerate_882)
            96000 -> context.getString(R.string.samplerate_96)
            176400 -> context.getString(R.string.samplerate_1764)
            192000 -> context.getString(R.string.samplerate_192)
            352800 -> context.getString(R.string.samplerate_3528)
            384000 -> context.getString(R.string.samplerate_384)
            else -> if (sampleRate < 44100) {
                context.getString(R.string.samplerate_low_441)
            } else {
                // Для других частот используем ближайшую категорию
                when {
                    sampleRate < 48000 -> context.getString(R.string.samplerate_441)
                    sampleRate < 88200 -> context.getString(R.string.samplerate_48)
                    sampleRate < 96000 -> context.getString(R.string.samplerate_882)
                    sampleRate < 176400 -> context.getString(R.string.samplerate_96)
                    sampleRate < 192000 -> context.getString(R.string.samplerate_1764)
                    sampleRate < 352800 -> context.getString(R.string.samplerate_192)
                    sampleRate < 384000 -> context.getString(R.string.samplerate_3528)
                    else -> context.getString(R.string.samplerate_384)
                }
            }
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
            } else {
                logError("Database not initialized in savePlaybackStateToDatabase")
            }
        } catch (e: Exception) {
            logError("Failed to save playback state to DB", e)
            throw e
        }
    }

    suspend fun getBufferSize(context: Context): Int = withContext(Dispatchers.IO) {
        try {
            if (!::database.isInitialized) {
                initDatabase(context)
            }
            return@withContext database.appSettingsDao().getBufferSize() ?: 1024
        } catch (e: Exception) {
            logError("Error getting buffer size", e)
            return@withContext 1024
        }
    }

    suspend fun playAudioFile(
        audioFile: AudioFile,
        deviceId: String,
        startPositionMs: Long = 0,
        context: Context
    ): Boolean = playbackMutex.withLock {
        try {
            logDebug("File: ${audioFile.name}, Device: $deviceId, Position: ${startPositionMs}ms")

            // Запускаем сервис
            val serviceIntent = Intent(context, PlaybackService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(serviceIntent)
            } else {
                context.startService(serviceIntent)
            }

            // Даем время сервису запуститься
            delay(100)

            // Останавливаем предыдущее воспроизведение
            logDebug("Stopping previous playback...")
            stopPlaybackInternal()
            delay(150)

            val metadata = getOrCreateMetadata(audioFile)
            val resampleSettings = getResampleSettings(context)
            val bufferSize = getBufferSize(context) // Получаем размер буфера из настроек

            // Получаем ключ для текущей частоты дискретизации
            val sampleRateKey = getSampleRateKey(context, metadata.sampleRate)

            // Получаем числовое значение из настроек (0 = оригинальная)
            val targetSampleRate = resampleSettings.sampleRateMap[sampleRateKey] ?: 0

            // Используем целевую частоту или оригинальную
            val actualSampleRate = if (targetSampleRate == 0) {
                metadata.sampleRate
            } else {
                targetSampleRate
            }

            // Получаем целевую битность (0 = оригинальная)
            val bitsPerSampleKey = getBitDepthKey(context, metadata.bitsPerSample)
            val targetBitDepth = resampleSettings.bitDepthMap[bitsPerSampleKey] ?: 0
            val actualBitDepth = if (targetBitDepth == 0) {
                metadata.bitsPerSample
            } else {
                targetBitDepth
            }

            // Получаем целевой формат
            val targetFormatStr = resampleSettings.formatMap[metadata.format]
                ?: context.getString(R.string.samplerate_original)

            val actualFormat = if (targetFormatStr == context.getString(R.string.samplerate_original)) {
                metadata.format
            } else {
                targetFormatStr
            }

            // СОХРАНЯЕМ СОСТОЯНИЕ ДО ЗАПУСКА
            currentPlaybackState = PlaybackState(
                audioFile.path,
                startPositionMs,
                true
            )

            // Сохраняем в базу в основном потоке с блокировкой
            savePlaybackStateToDatabase(audioFile.path, startPositionMs, true)

            // Собираем команду FFmpeg
            val ffmpegCmd = StringBuilder()
            ffmpegCmd.append("chrt -f 99 ffmpeg -v 0 ") // Добавляем chrt для real-time приоритета

            if (startPositionMs > 0) {
                val seconds = startPositionMs / 1000.0
                ffmpegCmd.append("-ss ").append(seconds).append(" ")
            }

            ffmpegCmd.append("-re -i ")
            ffmpegCmd.append("'").append(audioFile.path.replace("'", "'\"'\"'")).append("' ")

            // Преобразуем формат для FFmpeg
            val ffmpegFormat = when (actualFormat) {
                "S16_LE" -> "s16le"
                "S24_LE" -> "s24le"
                "S24_3LE" -> "s24le"
                "S32_LE" -> "s32le"
                else -> "s16le"
            }

            ffmpegCmd.append("-c:a pcm_").append(ffmpegFormat).append(" ")
            ffmpegCmd.append("-ar ").append(actualSampleRate).append(" ")
            ffmpegCmd.append("-ac ").append(metadata.channels).append(" ")
            ffmpegCmd.append("-thread_queue_size ").append(bufferSize).append(" ") // Используем размер буфера из настроек
            ffmpegCmd.append("-f alsa ")
            ffmpegCmd.append("'").append(deviceId.replace("'", "'\"'\"'")).append("'")

            val cmdArgs = listOf("su", "-c", ffmpegCmd.toString())
            logDebug("FFmpeg command: $ffmpegCmd")

            // Запускаем процесс в отдельном scope
            playbackScope.launch {
                try {
                    val processBuilder = ProcessBuilder(cmdArgs)
                    processBuilder.redirectErrorStream(true)
                    ffmpegProcess = processBuilder.start()

                    // Читаем вывод процесса
                    CoroutineScope(Dispatchers.IO).launch {
                        ffmpegProcess?.inputStream?.bufferedReader()?.useLines { lines ->
                            lines.forEach { line ->
                                logDebug("[FFmpegOutput] $line")
                            }
                        }
                    }

                    // Ждем завершения процесса
                    val exitCode = ffmpegProcess?.waitFor() ?: -1
                    logDebug("FFmpeg process exited with code: $exitCode")

                    if (exitCode != 0) {
                        logError("FFmpeg process failed with exit code: $exitCode")
                        // Если процесс завершился с ошибкой, обновляем состояние
                        setPlayingState(false)
                        currentPlaybackState = currentPlaybackState?.copy(isPlaying = false)
                        savePlaybackStateToDatabase(audioFile.path, startPositionMs, false)
                    }
                } catch (e: Exception) {
                    logError("Error in FFmpeg process", e)
                    setPlayingState(false)
                    currentPlaybackState = currentPlaybackState?.copy(isPlaying = false)
                    savePlaybackStateToDatabase(audioFile.path, startPositionMs, false)
                }
            }

            playbackStartTime = System.currentTimeMillis()
            playbackStartPosition = startPositionMs

            // Запускаем обновление позиции
            playbackUpdateJob?.cancel()
            playbackUpdateJob = playbackScope.launch {
                while (isActive) {
                    delay(1000)
                    if (ffmpegProcess?.isAlive == true) {
                        val currentTime = System.currentTimeMillis()
                        val elapsed = currentTime - playbackStartTime
                        val currentPosition = playbackStartPosition + elapsed
                        currentPlaybackState = currentPlaybackState?.copy(
                            playbackPosition = currentPosition
                        )
                    } else {
                        // Процесс завершился
                        setPlayingState(false)
                        break
                    }
                }
            }

            setPlayingState(true)
            logDebug("Playback started successfully")
            return@withLock true

        } catch (e: Exception) {
            logError("Error starting playback", e)
            setPlayingState(false)
            currentPlaybackState = null
            savePlaybackStateToDatabase(null, 0, false)
            return@withLock false
        }
    }

    // Вспомогательная функция для определения ключа битности
    fun getBitDepthKey(context: Context, bitDepth: Int): String {
        return when (bitDepth) {
            16 -> context.getString(R.string.bitdepth_16)
            24 -> context.getString(R.string.bitdepth_24)
            32 -> context.getString(R.string.bitdepth_32)
            else -> context.getString(R.string.bitdepth_16)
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

    // Внутренняя функция остановки
    private suspend fun stopPlaybackInternal(): Boolean {
        try {
            logDebug("=== STOPPING PLAYBACK INTERNAL ===")

            // Отменяем обновление позиции
            playbackUpdateJob?.cancel()
            playbackUpdateJob = null

            // Убиваем процессы
            val processes = listOf("ffmpeg", "aplay")
            var killed = false

            for (proc in processes) {
                try {
                    // Проверяем, есть ли процесс
                    val checkCmd = arrayOf("su", "-c", "pgrep -x $proc")
                    val checkProcess = ProcessBuilder(*checkCmd)
                        .redirectErrorStream(true).start()
                    val exitCode = checkProcess.waitFor()

                    if (exitCode == 0) {
                        // Если найден — убиваем
                        val killCmd = arrayOf("su", "-c", "pkill -9 $proc")
                        val killProcess = ProcessBuilder(*killCmd)
                            .redirectErrorStream(true).start()
                        killProcess.waitFor()
                        logDebug("Killed process: $proc")
                        killed = true
                    } else {
                        logDebug("Process not found: $proc")
                    }
                } catch (e: Exception) {
                    logError("Error stopping $proc: ${e.message}")
                }
            }

            // Убиваем наш ffmpeg процесс, если он еще жив
            ffmpegProcess?.destroy()
            ffmpegProcess = null

            // Обновляем состояние
            setPlayingState(false)
            currentPlaybackState = currentPlaybackState?.copy(isPlaying = false)

            return killed
        } catch (e: Exception) {
            logError("Error in stopPlaybackInternal", e)
            return false
        }
    }

    suspend fun stopPlayback(): Boolean = withContext(Dispatchers.IO) {
        playbackMutex.withLock {
            try {
                logDebug("=== STOP PLAYBACK (PUBLIC) ===")

                // Останавливаем сервис
                val stopIntent = Intent(appContext, PlaybackService::class.java).apply {
                    action = PlaybackService.ACTION_STOP
                }
                appContext.startService(stopIntent)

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