package com.dxrkfuture.usbhuskplayer.Utils

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.util.Base64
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
import android.widget.Toast
import kotlinx.coroutines.Job
import android.os.SystemClock
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlin.coroutines.cancellation.CancellationException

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

    @Volatile private var playbackJob: Job? = null
    @Volatile private var currentPlaybackState: PlaybackState? = null
    private val playbackMutex = Mutex()

    @Volatile private var activeUsbConnection: android.hardware.usb.UsbDeviceConnection? = null
    @Volatile private var activeUsbDeviceId: String? = null

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying.asStateFlow()

    private val playbackThread = java.util.concurrent.Executors
        .newSingleThreadExecutor { r ->
            Thread(r, "HuskAudioThread").also { it.priority = Thread.MAX_PRIORITY }
        }
    private val playbackDispatcher = playbackThread.asCoroutineDispatcher()
    private val playbackScope = CoroutineScope(SupervisorJob() + playbackDispatcher)

    @Volatile private var nativePlayer: NativeAudioPlayer? = null

    private const val SCAN_BATCH_SIZE = 100

    private var currentVolumePercent: Int = 100

    @Volatile private var playbackStartPositionMs: Long = 0L
    @Volatile private var playbackStartElapsedMs: Long  = 0L

    // FIX #6: LRU кэш с корректно работающим removeEldestEntry.
    // Старый код: LinkedHashMap().apply { object : LinkedHashMap() {...} }
    // создавал и немедленно выбрасывал анонимный класс — removeEldestEntry
    // никогда не вызывался, кэш рос без ограничений → GC pressure во время
    // воспроизведения. Правильный вариант: object expression на самом поле.
    private val metadataCache = object : LinkedHashMap<String, AudioMetadataEntity>(
        128, 0.75f, true /* accessOrder = LRU */
    ) {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, AudioMetadataEntity>
        ): Boolean = size > 100
    }

    fun initDatabase(context: Context) {
        appContext = context.applicationContext
        database = AppDatabase.getDatabase(context.applicationContext)
    }

    suspend fun loadSavedSettings() = withContext(Dispatchers.IO) {
        val repo = SettingsRepository(database.SettingsDao())
        currentVolumePercent = repo.loadVolume()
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
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                if (usbDevice.deviceClass == 1) return true
                for (i in 0 until usbDevice.interfaceCount) {
                    val usbInterface = usbDevice.getInterface(i)
                    if (usbInterface.interfaceClass == 1) return true
                }
            }
            val deviceName = usbDevice.deviceName?.lowercase() ?: ""
            val manufacturer = usbDevice.manufacturerName?.lowercase() ?: ""
            val product = usbDevice.productName?.lowercase() ?: ""
            val audioKeywords = listOf(
                "audio", "dac", "sound", "headphone", "headset",
                "speaker", "microphone", "mic", "usb audio", "usb sound"
            )
            if (audioKeywords.any { keyword ->
                    deviceName.contains(keyword) ||
                            manufacturer.contains(keyword) ||
                            product.contains(keyword)
                }) return true

            val knownAudioDevices = mapOf(0x1234 to listOf(0x5678))
            knownAudioDevices[usbDevice.vendorId]?.contains(usbDevice.productId) == true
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
            if (audioFiles.isNotEmpty()) {
                database.audioMetadataDao().cleanupOrphanedEntries(audioFiles.map { it.path })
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

    suspend fun scanMusicLibraryOptimized(
        musicFolder: String,
        onProgress: (current: Int, total: Int) -> Unit,
        onBatchProcessed: (List<AudioFile>) -> Unit,
        coroutineScope: CoroutineScope? = null
    ) = withContext(Dispatchers.IO) {
        try {
            logDebug("Сканирование папки: $musicFolder")
            val audioFiles = getAudioFiles(musicFolder)
            logDebug("Найдено аудиофайлов в $musicFolder: ${audioFiles.size}")
            if (audioFiles.isEmpty()) { onProgress(0, 0); return@withContext }

            val totalFiles = audioFiles.size
            onProgress(0, totalFiles)

            val scope = coroutineScope ?: this@withContext
            var processedCount = 0
            var lastProgressUpdateCount = 0

            audioFiles.forEachIndexed { index, audioFile ->
                if (!scope.isActive) {
                    logDebug("Сканирование папки $musicFolder отменено")
                    return@forEachIndexed
                }
                try {
                    if (isFileCorrupted(audioFile.path)) {
                        logWarn("Пропуск поврежденного файла: ${audioFile.name}")
                        return@forEachIndexed
                    }
                    val metadata = getOrCreateMetadata(audioFile)
                    database.audioMetadataDao().insert(metadata)
                    processedCount++

                    if (processedCount - lastProgressUpdateCount >= SCAN_BATCH_SIZE || index == audioFiles.size - 1) {
                        onProgress(processedCount, totalFiles)
                        lastProgressUpdateCount = processedCount
                        if (processedCount % SCAN_BATCH_SIZE == 0) {
                            delay(10)
                        }
                    }
                    // FIX #11: убран System.gc() каждые 50 файлов.
                    // stop-the-world пауза GC во время сканирования не нужна —
                    // JVM сам управляет памятью. Принудительный вызов только добавляет паузы UI.
                } catch (e: Exception) {
                    logError("Ошибка обработки файла: ${audioFile.name}", e)
                }
            }

            onProgress(totalFiles, totalFiles)
            logDebug("Сканирование $musicFolder завершено. Обработано: $totalFiles файлов")
        } catch (e: Exception) {
            logError("Ошибка в сканировании $musicFolder", e)
            throw e
        }
    }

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

    suspend fun getAudioMetadataNative(filePath: String): Map<String, Any>? = withContext(Dispatchers.IO) {
        return@withContext try {
            withTimeoutOrNull(5000L) {
                try {
                    val metadata = NativeAudioPlayer.nativeGetMetadata(filePath)
                    if (metadata != null) {
                        logDebug("Got native metadata for: $filePath")
                        val coverData = metadata["coverData"] as? ByteArray
                        val coverBase64 = coverData?.let { Base64.encodeToString(it, Base64.DEFAULT) }
                        val result = mutableMapOf<String, Any>()
                        metadata.entries.forEach { entry ->
                            when {
                                entry.key == "coverData" -> { /* skip, handled below */ }
                                entry.key == "durationMs" && entry.value is Long -> result[entry.key] = entry.value
                                entry.value is Int -> result[entry.key] = (entry.value as Int).toLong()
                                entry.value is String -> result[entry.key] = entry.value
                                else -> result[entry.key] = entry.value.toString()
                            }
                        }
                        if (coverBase64 != null) {
                            result["coverBase64"] = coverBase64
                            result["coverMimeType"] = metadata["coverMimeType"] as? String ?: ""
                        }
                        result
                    } else null
                } catch (e: Exception) {
                    logError("Error getting native metadata for $filePath", e)
                    null
                }
            }
        } catch (e: TimeoutCancellationException) {
            logError("Timeout getting metadata for $filePath", e)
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

            database.audioMetadataDao().getMetadata(audioFile.path)?.takeIf {
                it.lastModified == lastModified
            } ?: run {
                logDebug("Getting metadata for: ${audioFile.name}")
                val nativeMetadata = getAudioMetadataNative(audioFile.path)

                val title = nativeMetadata?.get("title") as? String ?: file.nameWithoutExtension()
                val artist = nativeMetadata?.get("artist") as? String ?: "Unknown Artist"
                val album = nativeMetadata?.get("album") as? String ?: "Unknown Album"
                val genre = nativeMetadata?.get("genre") as? String ?: ""
                val year = (nativeMetadata?.get("year") as? String)?.toIntOrNull() ?: 0
                val track = (nativeMetadata?.get("track") as? String)?.toIntOrNull() ?: 0
                val disc = (nativeMetadata?.get("disc") as? String)?.toIntOrNull() ?: 0
                val comment = nativeMetadata?.get("comment") as? String ?: ""
                val composer = nativeMetadata?.get("composer") as? String ?: ""
                val albumArtist = nativeMetadata?.get("album_artist") as? String ?: ""
                val isrc = nativeMetadata?.get("isrc") as? String ?: ""
                val encoder = nativeMetadata?.get("encoder") as? String ?: ""
                val mood = nativeMetadata?.get("mood") as? String ?: ""
                val lyrics = nativeMetadata?.get("lyrics") as? String ?: ""

                val sampleRate = (nativeMetadata?.get("sampleRate") as? Long)?.toInt() ?: 44100
                val channels = (nativeMetadata?.get("channels") as? Long)?.toInt() ?: 2
                val bitDepth = (nativeMetadata?.get("bitDepth") as? Long)?.toInt() ?: 16
                val duration = (nativeMetadata?.get("durationMs") as? Long) ?: 0
                val bitRate = (nativeMetadata?.get("bitRate") as? Long) ?: 0
                val codec = nativeMetadata?.get("codec") as? String ?: "Unknown"
                val format = nativeMetadata?.get("format") as? String ?: "S16_LE"
                val fileSize = (nativeMetadata?.get("fileSize") as? Long) ?: file.length()

                var coverPath: String? = null
                var coverMimeType: String? = null
                var coverWidth = 0
                var coverHeight = 0

                val coverData = nativeMetadata?.get("coverData") as? ByteArray
                if (coverData != null && coverData.isNotEmpty()) {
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

                val safeSampleRate = if (sampleRate <= 0 || sampleRate > 384000) 44100 else sampleRate
                val safeChannels = if (channels <= 0 || channels > 8) 2 else channels
                val safeBitDepth = if (bitDepth <= 0 || bitDepth > 32) 16 else bitDepth

                val newMetadata = AudioMetadataEntity(
                    path = audioFile.path,
                    title = title, artist = artist, album = album,
                    genre = genre, year = year, track = track, disc = disc,
                    composer = composer, comment = comment,
                    albumArtist = albumArtist, isrc = isrc, encoder = encoder,
                    mood = mood, lyrics = lyrics,
                    sampleRate = safeSampleRate, channels = safeChannels,
                    bitsPerSample = safeBitDepth, format = format,
                    duration = duration, bitRate = bitRate, codec = codec,
                    lastModified = lastModified, fileSize = fileSize,
                    coverPath = coverPath, coverMimeType = coverMimeType,
                    coverWidth = coverWidth, coverHeight = coverHeight
                )
                database.audioMetadataDao().insert(newMetadata)
                newMetadata
            }
        }
    }

    suspend fun cleanupOrphanedCovers() = withContext(Dispatchers.IO) {
        try {
            val allMetadata = database.audioMetadataDao().getAllAudioFilesByName()
            val validPaths = allMetadata.map { it.path }
            val deletedCount = CoverFileManager.cleanupOrphanedCovers(appContext, validPaths)
            logDebug("Cleaned up $deletedCount orphaned cover files")
        } catch (e: Exception) {
            logError("Error cleaning up orphaned covers", e)
        }
    }

    private fun isFileCorrupted(filePath: String): Boolean {
        return try {
            val file = File(filePath)
            if (!file.exists() || file.length() == 0L) return true
            val extension = file.extension.lowercase()
            val supportedExtensions = setOf("mp3", "wav", "dsf", "flac", "ogg", "m4a", "aac")
            if (extension !in supportedExtensions) return true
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
            withContext(Dispatchers.Main) { _isPlaying.value = playing }
        } catch (e: Exception) {
            logError("Error in setPlayingState", e)
        }
    }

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
            logDebug("Request: file=${audioFile.path}, startPositionMs=$startPositionMs, deviceId=$deviceId")

            // FIX: previously the old playbackJob (running on playbackDispatcher, outside
            // this mutex) could still be mid-call inside nativeDecodeAndPlay() while the
            // code below reassigns nativePlayer and calls nativeInit() for the new track.
            // nativeInit() replaces g_decoder/g_output on the C++ side, and
            // nativeDecodeAndPlay() is NOT guarded by g_native_mutex — so the old loop could
            // dereference a decoder/output that's being freed out from under it. This is the
            // same use-after-free pattern documented in the native SIGSEGV fixes, just
            // reachable from the normal "play a different track" path instead of a bypassed
            // Kotlin mutex. pausePlaybackInternal() cancels AND joins the old coroutine, so by
            // the time we proceed, no native call from the previous track can still be in
            // flight. Safe to call directly (not via pausePlayback()) since we already hold
            // playbackMutex here and pausePlaybackInternal() doesn't try to re-acquire it.
            //
            // NEW: uses pausePlaybackInternal() (mute) instead of stopPlaybackInternal()
            // (real stop) — this covers the case where the user taps a different track
            // directly in the library while something's playing, bypassing playNext()/
            // playPrevious(). Same reused-pipe benefit applies here.
            if (playbackJob?.isActive == true) {
                logDebug("Previous playback still active — pausing before switching tracks")
                pausePlaybackInternal()
            }

            var actualStartPosition = startPositionMs
            if (currentPlaybackState?.currentFilePath != audioFile.path) {
                actualStartPosition = 0L
                logDebug("New track detected, forcing startPositionMs=0")
            }

            currentPlaybackState = PlaybackState(audioFile.path, actualStartPosition, false)
            playbackStartPositionMs = actualStartPosition
            playbackStartElapsedMs = 0L
            _isPlaying.value = false

            val metadata = getOrCreateMetadata(audioFile)
            metadataCache[audioFile.path] = metadata

            if (deviceId.startsWith("usb_")) {
                val usbManager = appContext.getSystemService(Context.USB_SERVICE) as UsbManager
                val usbDevice = usbManager.deviceList.values.find {
                    "usb_${it.vendorId.toString(16)}_${it.productId.toString(16)}" == deviceId
                }
                if (usbDevice == null) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(appContext, "Устройство вывода не доступно или не найдено", Toast.LENGTH_SHORT).show()
                    }
                    return@withLock false
                }
                nativePlayer = NativeAudioPlayer()
                // FIX: removed unconditional flushRingBuffer()/resetFade() calls that ran
                // here on every track start. By this point the driver is either not created
                // yet (first-ever play) or was already fully stopped by stopPlayback() a
                // moment earlier (event thread joined, seek_interrupt_/flush_pending_ already
                // reset to false in stop()). Calling flush_ring_buffer() here just re-arms
                // those flags as stale `true` values that the NEW track's first ISO callback
                // then has to silently consume — currently harmless only because
                // setup_transfers() creates a brand-new ring_buf_ moments later in
                // nativeInit(), so there's nothing real to lose. This is the same double-flush
                // pattern already identified and fixed once below in seekTo() (see the FIX
                // comment there) — removing it here too instead of relying on today's exact
                // call ordering to keep it harmless.

                if (!usbManager.hasPermission(usbDevice)) {
                    logDebug("No USB permission, requesting for: ${usbDevice.deviceName}")
                    UsbAudioManager.requestPermission(usbDevice, appContext)
                    return@withLock false
                }

                val connection = if (activeUsbConnection != null && activeUsbDeviceId == deviceId) {
                    logDebug("Reusing existing USB connection for device: $deviceId")
                    activeUsbConnection!!
                } else {
                    if (activeUsbDeviceId != null && activeUsbDeviceId != deviceId) {
                        logDebug("Device changed ($activeUsbDeviceId → $deviceId), running nativeCleanup")
                        // FIX: previously called `NativeAudioPlayer().cleanup()` on a freshly
                        // constructed instance. cleanup() only calls nativeCleanup() when
                        // isInitialized == true, and a brand-new instance always has
                        // isInitialized == false — so this was a silent no-op. g_output /
                        // usbContext_ from the OLD device were never released, and
                        // openLibUsb()'s reusingContext fast path would then keep talking to
                        // the old device's handle instead of the new device's fd. nativeCleanup()
                        // is a @JvmStatic external fun — call it directly, no instance needed.
                        try { NativeAudioPlayer.nativeCleanup() } catch (_: Exception) {}
                    }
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
            }

            // Force-resample targets from settings (0 / missing = use file native)
            var targetRate = metadata.sampleRate
            var targetBits = metadata.bitsPerSample
            try {
                val rs = database.resampleSettingsDao().getSettings()
                if (rs != null) {
                    val stdRates = listOf(44100, 48000, 88200, 96000, 176400, 192000, 352800, 384000)
                    val nearest = stdRates.minByOrNull { kotlin.math.abs(it - metadata.sampleRate) }
                        ?: metadata.sampleRate
                    rs.sampleRateMap.entries.firstOrNull { (label, v) ->
                        v != 0 && (
                                label.contains((nearest / 1000).toString()) ||
                                        label.contains("%.1f".format(nearest / 1000.0).replace(',', '.')) ||
                                        (nearest == 44100 && label.contains("44")) ||
                                        (nearest == 88200 && label.contains("88")) ||
                                        (nearest == 176400 && label.contains("176")) ||
                                        (nearest == 352800 && label.contains("352"))
                                )
                    }?.value?.takeIf { it > 0 }?.let { targetRate = it }

                    rs.bitDepthMap.entries.firstOrNull { (_, v) -> v != 0 }?.value
                        ?.takeIf { it > 0 }?.let { targetBits = it }
                }
            } catch (e: Exception) {
                logError("Resample settings lookup failed", e)
            }
            if (targetRate != metadata.sampleRate || targetBits != metadata.bitsPerSample) {
                logDebug("Force resample: file ${metadata.sampleRate}/${metadata.bitsPerSample} → target $targetRate/$targetBits")
            }

            val initialized = nativePlayer?.initialize(
                context = context,
                audioFile = audioFile,
                deviceId = deviceId,
                targetSampleRate = targetRate,
                targetChannels = metadata.channels,
                targetBitDepth = targetBits,
                startPositionMs = actualStartPosition
            ) ?: false

            if (!initialized) {
                logError("Failed to initialize native player for device: $deviceId")
                return@withLock false
            }

            // FIX: previously seeked here via a separate nativePlayer?.seekTo(...) call
            // AFTER initialize() had already unmuted the (possibly still-live) pipe. That
            // seekTo() drives nativeSeek() -> flush_ring_buffer(), a mechanism designed for
            // interrupting a track that's actively playing — called here, before the decode
            // loop had even started, it raced with the decode thread's first writes:
            // whichever happened first, flush_ring_buffer()'s ring_buf_->reset() would
            // non-deterministically discard freshly-buffered real audio and force a rushed
            // ~3ms fade over whatever fragment it grabbed, instead of the clean ~25ms
            // fade-in initialize()/unmute() had already set up — audible as a click,
            // followed by a delay while the buffer refilled from scratch. The decoder now
            // seeks to actualStartPosition directly inside nativeInit(), before the pipe is
            // ever unmuted, so there's nothing to race with.

            NativeAudioPlayer.nativeSetFilterVolume(currentVolumePercent)

            playbackJob = playbackScope.launch {
                try {
                    android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO)
                    playbackStartPositionMs = actualStartPosition
                    playbackStartElapsedMs = SystemClock.elapsedRealtime()
                    currentPlaybackState = PlaybackState(audioFile.path, actualStartPosition, true)
                    setPlayingState(true)

                    logDebug("Starting playback loop...")
                    while (isActive && isPlaying.value) {
                        val result = nativePlayer?.play(4096) ?: -1
                        when (result) {
                            0 -> { /* continue */ }
                            -2 -> {
                                logDebug("End of file")
                                val duration = getCurrentTrackDurationMs()
                                if (duration > 0) {
                                    playbackStartPositionMs = duration
                                    playbackStartElapsedMs  = 0L
                                }
                                // Mute rather than stop — consistent with pause/track-switch.
                                // If the user starts another track shortly after this one ends
                                // naturally, they get the same glitch-free reused-pipe path
                                // instead of forcing a real USB teardown here for no reason.
                                nativePlayer?.mute()
                                break
                            }
                            -4 -> { logDebug("Playback stopped"); break }
                            -1 -> { logDebug("nativePlayer is null"); break }
                            else -> break
                        }
                    }
                } catch (e: Exception) {
                    if (e !is CancellationException) logError("Playback error", e)
                } finally {
                    withContext(NonCancellable) { setPlayingState(false) }
                }
            }

            logDebug("=== PLAYBACK STARTED SUCCESSFULLY ===")
            return@withLock true
        } catch (e: Exception) {
            logError("Error starting playback", e)
            return@withLock false
        }
    }

    suspend fun stopPlayback(): Boolean = withContext(Dispatchers.IO) {
        playbackMutex.withLock {
            try {
                logDebug("=== STOP PLAYBACK ===")
                val stopped = stopPlaybackInternal()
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

    // NEW: used for pause and track-switch instead of stopPlayback(). Identical
    // to stopPlaybackInternal() except it calls mute() instead of stop() — the
    // USB isochronous pipe is never cancelled/resubmitted, just faded to
    // silence and left running. stopPlayback() above is kept as the real
    // teardown path (the actual "stop" button, which ends the session and lets
    // AudioPlaybackService release the device).
    suspend fun pausePlayback(): Boolean = withContext(Dispatchers.IO) {
        playbackMutex.withLock {
            try {
                logDebug("=== PAUSE PLAYBACK (pipe stays alive) ===")
                val paused = pausePlaybackInternal()
                currentPlaybackState?.let {
                    savePlaybackStateToDatabase(it.currentFilePath, it.playbackPosition, false)
                } ?: run {
                    savePlaybackStateToDatabase(null, 0, false)
                }
                return@withLock paused
            } catch (e: Exception) {
                logError("pausePlayback error: ${e.message}")
                return@withLock false
            }
        }
    }

    private suspend fun pausePlaybackInternal(): Boolean {
        return try {
            logDebug("=== PAUSING PLAYBACK INTERNAL (mute, not stop) ===")
            val jobToJoin = playbackJob
            val playerToCleanup = nativePlayer
            playbackJob = null
            nativePlayer = null

            playerToCleanup?.mute()
            jobToJoin?.cancel()
            jobToJoin?.join()

            val pausePositionMs = if (playbackStartElapsedMs != 0L) {
                playbackStartPositionMs + (SystemClock.elapsedRealtime() - playbackStartElapsedMs).coerceAtLeast(0L)
            } else {
                playbackStartPositionMs
            }

            setPlayingState(false)
            currentPlaybackState = currentPlaybackState?.copy(isPlaying = false)
            playbackStartPositionMs = pausePositionMs
            playbackStartElapsedMs = 0L

            logDebug("pausePlaybackInternal: done, pausePositionMs=$pausePositionMs")
            true
        } catch (e: Exception) {
            logError("Error in pausePlaybackInternal", e)
            false
        }
    }

    private suspend fun stopPlaybackInternal(): Boolean {
        return try {
            logDebug("=== STOPPING PLAYBACK INTERNAL ===")
            val jobToJoin = playbackJob
            val playerToCleanup = nativePlayer
            playbackJob = null
            nativePlayer = null

            playerToCleanup?.stop()
            jobToJoin?.cancel()
            jobToJoin?.join()

            val pausePositionMs = if (playbackStartElapsedMs != 0L) {
                playbackStartPositionMs + (SystemClock.elapsedRealtime() - playbackStartElapsedMs).coerceAtLeast(0L)
            } else {
                playbackStartPositionMs
            }

            setPlayingState(false)
            currentPlaybackState = currentPlaybackState?.copy(isPlaying = false)
            playbackStartPositionMs = pausePositionMs
            playbackStartElapsedMs = 0L

            logDebug("stopPlaybackInternal: done, pausePositionMs=$pausePositionMs")
            true
        } catch (e: Exception) {
            logError("Error in stopPlaybackInternal", e)
            false
        }
    }

    fun closeActiveUsbConnection() {
        try { activeUsbConnection?.close() } catch (_: Exception) {}
        activeUsbConnection = null
        activeUsbDeviceId = null
    }

    fun savePlaybackState(filePath: String, position: Long, isPlaying: Boolean) {
        try {
            currentPlaybackState = PlaybackState(filePath, position, isPlaying)
            CoroutineScope(Dispatchers.IO).launch {
                savePlaybackStateToDatabase(filePath, position, isPlaying)
            }
        } catch (e: Exception) {
            logError("Error in savePlaybackState", e)
        }
    }

    fun getPlaybackState(): PlaybackState? = currentPlaybackState

    fun getCurrentAudioFile(): AudioFile? {
        val path = currentPlaybackState?.currentFilePath ?: return null
        val name = path.substringAfterLast('/')
        val ext  = name.substringAfterLast('.', "")
        return AudioFile(name = name, path = path, extension = ext)
    }

    fun getCurrentDeviceId(): String? = activeUsbDeviceId

    fun getCurrentTrackDurationMs(): Long {
        val path = currentPlaybackState?.currentFilePath ?: return 0L
        return metadataCache[path]?.duration ?: 0L
    }

    fun getCurrentPositionMs(): Long {
        if (!isPlaying.value) return playbackStartPositionMs
        val elapsed = SystemClock.elapsedRealtime() - playbackStartElapsedMs
        return (playbackStartPositionMs + elapsed)
            .coerceAtMost(getCurrentTrackDurationMs().takeIf { it > 0 } ?: Long.MAX_VALUE)
    }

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
     * Live audio pipeline snapshot from native.
     * Keys: fileSampleRate, fileBitDepth, fileFormat,
     *       dacSampleRate, dacBitDepth, dacFormat, dacName,
     *       swrActive (0/1), s24Pack (0/1)
     */
    fun getPipelineInfo(): Map<String, Any>? {
        return try {
            NativeAudioPlayer.nativeGetPipelineInfo()
        } catch (e: Exception) {
            logError("getPipelineInfo failed", e)
            null
        }
    }

    private fun updatePlaybackPositionAfterSeek(positionMs: Long) {
        playbackStartPositionMs = positionMs
        playbackStartElapsedMs = SystemClock.elapsedRealtime()
    }

    fun seekTo(positionMs: Long): Boolean {
        return try {
            val success = nativePlayer?.seekTo(positionMs) ?: false
            if (success) {
                updatePlaybackPositionAfterSeek(positionMs)
                // FIX: убран явный вызов flushRingBuffer() отсюда.
                //
                // БЫЛО: здесь вызывался flushRingBuffer(), и decode loop ТОЖЕ
                // вызывал flush_ring_buffer() при обработке g_seek_requested.
                // Двойной flush: первый сбрасывал старое аудио, второй —
                // уже задекодированные новые данные → тишина/пауза после seek.
                //
                // СТАЛО: flush происходит ОДИН РАЗ — в nativeDecodeAndPlay()
                // когда decode loop видит g_seek_requested=true.
                // nativeSeek() только взводит флаг, flush — в decode thread.
            }
            success
        } catch (e: Exception) {
            logError("Error seeking to $positionMs ms", e)
            false
        }
    }

    fun setBufferMs(ms: Int) {
        val clamped = ms.coerceIn(50, 2000)
        NativeAudioPlayer.nativeSetBufferMs(clamped)
        CoroutineScope(Dispatchers.IO).launch {
            try {
                database.appSettingsDao().updateBufferSize(clamped)
            } catch (e: Exception) {
                logError("Error saving buffer ms", e)
            }
        }
    }

    fun volumeUp(step: Int = 10): Boolean = setFilterVolume(currentVolumePercent + step)
    fun volumeDown(step: Int = 10): Boolean = setFilterVolume(currentVolumePercent - step)

    fun getCurrentArtist(): String {
        val path = currentPlaybackState?.currentFilePath ?: return "USB DAC"
        return metadataCache[path]?.artist ?: "Неизвестный"
    }
}