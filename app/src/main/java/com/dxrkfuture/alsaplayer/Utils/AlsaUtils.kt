package com.dxrkfuture.alsaplayer.Utils

import android.content.Context
import android.util.Log
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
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
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.dxrkfuture.alsaplayer.Utils.ResampleSettings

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
    private val playbackMutex = Mutex()
    private val stopMutex = Mutex()
    private var currentPlaybackState: PlaybackState? = null
    private var currentPlaybackJob: Job? = null
    private var _isPlaying = mutableStateOf(false)
    val isPlaying: State<Boolean> get() = _isPlaying

    private var playbackStartTime: Long = 0
    private var playbackStartPosition: Long = 0
    private var playbackUpdateJob: Job? = null

    @Volatile
    private var ffmpegProcess: Process? = null

    fun initDatabase(context: Context) {
        database = AppDatabase.getDatabase(context)
    }

    suspend fun getAudioDevices(): List<AudioDevice> = withContext(Dispatchers.IO) {
        val devices = mutableListOf<AudioDevice>()
        try {
            val process = Runtime.getRuntime().exec(arrayOf("su", "-c", "aplay -l"))
            val reader = BufferedReader(InputStreamReader(process.inputStream))
            val errorReader = BufferedReader(InputStreamReader(process.errorStream))

            CoroutineScope(Dispatchers.IO).launch {
                errorReader.forEachLine { line ->
                    Log.e(TAG, "aplay error: $line")
                }
            }

            val universalPattern =
                """card (\d+): ([^\[]+)\[([^\]]*)\], device (\d+): ([^\[]+)\[([^\]]*)\]""".toRegex()

            reader.forEachLine { line ->
                Log.d(TAG, "aplay output: $line")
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
                        Log.d(TAG, "Found device: $fullDeviceName | ID: $deviceId")
                    }
                }
            }

            reader.close()
            errorReader.close()
            process.waitFor()
            Log.d(TAG, "Found ${devices.size} audio devices:")
        } catch (e: Exception) {
            Log.e(TAG, "Error getting audio devices", e)
        }
        return@withContext devices
    }

    private fun validateMusicFolder(path: String): Boolean {
        return try {
            val dir = File(path)
            dir.exists() && dir.isDirectory && dir.canRead()
        } catch (e: Exception) {
            false
        }
    }

    suspend fun getAudioFiles(musicFolder: String): List<AudioFile> = withContext(Dispatchers.IO) {
        val audioFiles = mutableListOf<AudioFile>()
        val supportedExtensions = setOf("mp3", "wav", "dsf", "flac", "ogg", "m4a", "aac")
        try {
            val safePath = musicFolder
                .replace("\"", "\\\"")
                .replace("'", "'\\''")
                .replace(" ", "\\ ")

            val command = "su -c 'find \"$safePath\" -type f'"
            Log.d(TAG, "Executing command: $command")

            val process = Runtime.getRuntime().exec(arrayOf("sh", "-c", command))
            val reader = BufferedReader(InputStreamReader(process.inputStream))
            val errorReader = BufferedReader(InputStreamReader(process.errorStream))

            val filePaths = reader.readLines().filter { it.isNotBlank() }
            val errors = errorReader.readText()

            if (errors.isNotEmpty()) {
                Log.e(TAG, "Command errors: $errors")
            }

            process.waitFor()
            Log.d(TAG, "Found ${filePaths.size} files, exit code: ${process.exitValue()}")

            filePaths.forEach { path ->
                try {
                    val fileName = path.substringAfterLast('/')
                    val extension = fileName.substringAfterLast('.', "").lowercase()
                    val file = File(path)
                    val lastModified = file.lastModified()

                    if (extension in supportedExtensions) {
                        audioFiles.add(
                            AudioFile(
                                name = fileName.substringBeforeLast('.'),
                                path = path,
                                extension = extension,
                                lastModified = lastModified
                            )
                        )
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Error processing path: $path", e)
                }
            }

            database.audioMetadataDao().cleanupOrphanedEntries(
                audioFiles.map { it.path }
            )
            Log.d(TAG, "Valid audio files: ${audioFiles.size}")
        } catch (e: Exception) {
            Log.e(TAG, "Error in getAudioFiles", e)
        }
        return@withContext audioFiles.sortedBy { it.name.lowercase() }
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
            Log.e(TAG, "Error getting metadata", e)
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
            Log.e(TAG, "Error getting audio duration", e)
            0L
        }
    }

    suspend fun scanMusicLibrary(musicFolder: String) = withContext(Dispatchers.IO) {
        try {
            val audioFiles = getAudioFiles(musicFolder)
            audioFiles.forEach { audioFile ->
                getOrCreateMetadata(audioFile)
            }
            Log.d(TAG, "Music library scanned successfully. ${audioFiles.size} files processed.")
        } catch (e: Exception) {
            Log.e(TAG, "Error scanning music library", e)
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
            Log.d(TAG, "setPlayingState cancelled", e)
            // Игнорируем отмену, так как композиция уже уничтожена
        } catch (e: Exception) {
            Log.e(TAG, "Error in setPlayingState", e)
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
        if (::database.isInitialized) {
            withContext(Dispatchers.IO) {
                database.playbackStateDao().saveState(
                    PlaybackStateEntity(
                        id = 0,
                        currentFilePath = filePath,
                        playbackPosition = position,
                        isPlaying = isPlaying,
                        lastUpdated = System.currentTimeMillis()
                    )
                )
            }
        }
    }

    // Загрузка состояния воспроизведения из базы
    suspend fun loadPlaybackStateFromDatabase(): PlaybackStateEntity? {
        return if (::database.isInitialized) {
            withContext(Dispatchers.IO) {
                database.playbackStateDao().getState()
            }
        } else {
            null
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
                Log.d(TAG, "Calling stopPlayback from playAudioFile")
                val stopSuccess = stopPlayback()
                Log.d(TAG, "stopPlayback result: $stopSuccess")

                // Добавляем небольшую задержку для гарантированного завершения процессов
                delay(150)

                if (!stopSuccess) {
                    Log.w(TAG, "Failed to stop previous playback, continuing anyway")
                }

                val metadata = getOrCreateMetadata(audioFile)
                val resampleSettings = getResampleSettings(context)

                // Применяем настройки передискретизации
                val targetSampleRate = resampleSettings.sampleRateMap[getSampleRateKey(metadata.sampleRate)] ?: metadata.sampleRate.toString()
                val targetFormat = resampleSettings.formatMap[metadata.format] ?: metadata.format

                // Преобразуем целевые значения в нужный формат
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
                    "-ss $seconds "
                } else {
                    ""
                }

                val path = audioFile.path
                // Определяем формат для ffmpeg на основе actualFormat
                val ffmpegFormat = when (actualFormat) {
                    "S16_LE" -> "s16le"
                    "S24_LE" -> "s24le"
                    "S24_3LE" -> "s24le"
                    "S32_LE" -> "s32le"
                    else -> "s16le"
                }

                val cmd = arrayOf(
                    "su", "-c",
                    "ffmpeg -v 0 $seekParam-re -i '$path' " +
                            "-c:a pcm_$ffmpegFormat " +
                            "-ar $actualSampleRate " +  // Используем целевую частоту
                            "-ac ${metadata.channels} " +
                            "-f alsa '$deviceId'"
                )

                Log.d(TAG, "Executing: ${cmd.joinToString(" ")}")

                // Используем ProcessBuilder для лучшего контроля над процессом
                val processBuilder = ProcessBuilder(*cmd)
                processBuilder.redirectErrorStream(true)
                ffmpegProcess = processBuilder.start()

                // Запоминаем время начала воспроизведения и позицию
                playbackStartTime = System.currentTimeMillis()
                playbackStartPosition = startPositionMs

                // Запускаем обновление позиции воспроизведения
                playbackUpdateJob?.cancel()
                playbackUpdateJob = CoroutineScope(Dispatchers.Default).launch {
                    while (isActive) {
                        delay(1000)
                        val currentTime = System.currentTimeMillis()
                        val elapsed = currentTime - playbackStartTime
                        val currentPosition = playbackStartPosition + elapsed
                        currentPlaybackState = currentPlaybackState?.copy(playbackPosition = currentPosition)
                    }
                }

                // Обновляем состояние воспроизведения
                setPlayingState(true)
                currentPlaybackState = PlaybackState(audioFile.path, startPositionMs, true)
                // Сохраняем состояние в базу
                savePlaybackStateToDatabase(audioFile.path, startPositionMs, true)
                Log.d(TAG, "Playback started successfully")
                true
            } catch (e: Exception) {
                Log.e(TAG, "Error starting playback", e)
                false
            }
        }
    }

    // Обновляем функцию stopPlayback:
    suspend fun stopPlayback(): Boolean = withContext(Dispatchers.IO) {
        try {
            // Останавливаем обновление позиции
            playbackUpdateJob?.cancel()
            playbackUpdateJob = null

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
                        Log.d(TAG, "Процесс $proc убит через pkill -9")
                        killed = true
                    } else {
                        Log.d(TAG, "Процесс $proc не найден")
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Ошибка при обработке $proc: ${e.message}")
                }
            }

            // Обновляем состояние воспроизведения после остановки
            setPlayingState(false)
            currentPlaybackState = currentPlaybackState?.copy(isPlaying = false)
            currentPlaybackState?.let {
                savePlaybackStateToDatabase(it.currentFilePath, it.playbackPosition, false)
            }

            return@withContext killed
        } catch (e: Exception) {
            Log.e(TAG, "stopPlayback ошибка: ${e.message}")
            return@withContext false
        }
    }


    // Сохранение состояния воспроизведения
    fun savePlaybackState(filePath: String, position: Long, isPlaying: Boolean) {
        currentPlaybackState = PlaybackState(filePath, position, isPlaying)

        // Сохраняем в базу данных
        CoroutineScope(Dispatchers.IO).launch {
            savePlaybackStateToDatabase(filePath, position, isPlaying)
        }
    }

    // Получение состояния воспроизведения
    fun getPlaybackState(): PlaybackState? {
        return currentPlaybackState
    }

    fun getVolumeChannels(device: String): Map<String, Map<String, Int>> {
        val controlsMap = mutableMapOf<String, MutableMap<String, Int>>()
        println(">>> START getVolumeChannels for device: $device")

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
            e.printStackTrace()
        }

        println("<<< END getVolumeChannels. Found ${controlsMap.size} controls")
        return controlsMap
    }

    // Установка общей громкости устройства
    fun setDeviceVolume(device: String, volumePercent: Int): Boolean {
        return try {
            val vol = volumePercent.coerceIn(0, 100)
            val cleanDevice = device.substringBefore(",")

            // Добавляем логирование
            Log.d(TAG, "Setting device volume: $cleanDevice to $vol%")

            // Пробуем разные контролы, если Master не работает
            val controls = listOf("Master", "PCM", "Speaker", "Playback")

            for (control in controls) {
                val cmd = arrayOf(
                    "su", "-c",
                    "amixer -D $cleanDevice set '$control' $vol% unmute"
                )

                Log.d(TAG, "Executing: ${cmd.joinToString(" ")}")

                val process = ProcessBuilder(*cmd)
                    .redirectErrorStream(true)
                    .start()

                val output = process.inputStream.bufferedReader().use { it.readText() }
                val exitCode = process.waitFor()

                Log.d(TAG, "Output: $output\nExit code: $exitCode")

                if (exitCode == 0 && output.contains("$vol%")) {
                    Log.d(TAG, "Volume set successfully using control: $control")
                    return true
                }
            }

            Log.w(TAG, "Failed to set volume using any control")
            false
        } catch (e: Exception) {
            Log.e(TAG, "Error setting volume", e)
            false
        }
    }

    // Получение общей громкости устройства
    fun getDeviceVolume(device: String): Int {
        return try {
            val cleanDevice = device.substringBefore(",")
            Log.d(TAG, "Getting volume for device: $cleanDevice")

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

            Log.d(TAG, "Executing: ${cmd.joinToString(" ")}")

            val process = ProcessBuilder(*cmd)
                .redirectErrorStream(true)
                .start()

            val output = process.inputStream.bufferedReader().use { it.readText() }
            process.waitFor()

            Log.d(TAG, "amixer output:\n$output")

            // Пробуем все паттерны по очереди
            for (pattern in patterns) {
                val regex = Regex(pattern)
                val match = regex.find(output)
                match?.groupValues?.get(1)?.toIntOrNull()?.let {
                    Log.d(TAG, "Volume found: $it% using pattern: $pattern")
                    return it
                }
            }

            Log.w(TAG, "Could not parse volume from output")
            50 // Значение по умолчанию
        } catch (e: Exception) {
            Log.e(TAG, "Error getting volume", e)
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
                println("Ошибка при установке громкости: $output")
                return false
            }
        } catch (e: Exception) {
            e.printStackTrace()
            return false
        }
    }
}