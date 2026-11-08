package com.dxrkfuture.usbhuskplayer.Utils

import android.content.Context
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Centralized player controller.
 * All playback operations go through here — this guarantees
 * exactly one operation runs at a time (mutex) and prevents
 * the crash caused by concurrent prev/next/pause calls.
 */
object PlayerController {

    // ── State ──────────────────────────────────────────────────────────────────
    private val _currentTrack = MutableStateFlow<AudioFile?>(null)
    val currentTrack: StateFlow<AudioFile?> = _currentTrack.asStateFlow()

    private val _trackList = MutableStateFlow<List<AudioFile>>(emptyList())
    val trackList: StateFlow<List<AudioFile>> = _trackList.asStateFlow()

    private val _currentIndex = MutableStateFlow(-1)
    val currentIndex: StateFlow<Int> = _currentIndex.asStateFlow()

    // Delegated from GlobalUtils so all consumers observe the same source
    val isPlaying: StateFlow<Boolean> get() = GlobalUtils.isPlaying

    // ── Saved pause position ───────────────────────────────────────────────────
    // Сохраняется при паузе, сбрасывается при смене трека или нажатии play с 0.
    // Используем volatile + отдельное поле (не currentPlaybackState из GlobalUtils,
    // т.к. тот обнуляется в finally-блоке воспроизводящей корутины).
    @Volatile
    private var pausedTrackPath: String? = null
    @Volatile
    private var pausedPositionMs: Long = 0L

    // ── Internal guard ─────────────────────────────────────────────────────────
    private val mutex = Mutex()

    // ── Track list ─────────────────────────────────────────────────────────────
    fun setTrackList(tracks: List<AudioFile>) {
        _trackList.value = tracks
        val current = _currentTrack.value
        if (current != null) {
            _currentIndex.value = tracks.indexOfFirst { it.path == current.path }
        }
    }

    // ── Core operations ────────────────────────────────────────────────────────

    /** Start playing a specific track from the beginning. */
    suspend fun play(track: AudioFile, deviceId: String, context: Context): Boolean =
        mutex.withLock {
            // Сменили трек — сбрасываем сохранённую позицию
            pausedTrackPath  = null
            pausedPositionMs = 0L

            _currentTrack.value  = track
            _currentIndex.value  = _trackList.value.indexOfFirst { it.path == track.path }
            val result = withContext(Dispatchers.IO) {
                if (isPlaying.value) {
                    GlobalUtils.pausePlayback()
                }
                GlobalUtils.playAudioFile(track, deviceId, 0L, context)
            }
            if (result) {
                // Запускаем foreground service → уведомление + CPU-приоритет при выключенном экране
                com.dxrkfuture.usbhuskplayer.AudioPlaybackService.bringToForeground(context, track)
            }
            result
        }

    /**
     * Toggle play / pause for the current track.
     *
     * PAUSE → сохраняем текущую позицию и полностью останавливаем нативный слой.
     * RESUME → восстанавливаем позицию и запускаем заново.
     *
     * Важно: isPlaying.value проверяется ВНУТРИ mutex, поэтому гонок нет:
     * следующий togglePlayPause дождётся этого вызова полностью.
     */
    suspend fun togglePlayPause(deviceId: String, context: Context): Boolean =
        mutex.withLock {
            if (isPlaying.value) {
                // ── ПАУЗА ─────────────────────────────────────────────────────
                // Сохраняем РЕАЛЬНУЮ позицию через GlobalUtils.getCurrentPositionMs()
                val currentPos = GlobalUtils.getCurrentPositionMs()
                pausedTrackPath = _currentTrack.value?.path
                pausedPositionMs = currentPos

                // NEW: pausePlayback() mutes (fades to silence) instead of a real
                // stop — the USB isochronous pipe stays alive, so resume doesn't
                // pay the hardware transient of cancelling/resubmitting transfers.
                withContext(Dispatchers.IO) { GlobalUtils.pausePlayback() }
                true

            } else {
                // ── ВОЗОБНОВЛЕНИЕ ─────────────────────────────────────────────
                val track = _currentTrack.value ?: return@withLock false

                val resumePos = if (pausedTrackPath == track.path) pausedPositionMs else 0L

                pausedTrackPath  = null
                pausedPositionMs = 0L

                val result = withContext(Dispatchers.IO) {
                    GlobalUtils.playAudioFile(track, deviceId, resumePos, context)
                }
                if (result) {
                    com.dxrkfuture.usbhuskplayer.AudioPlaybackService.bringToForeground(context, track)
                }
                result
            }
        }

    /** Skip to the next track. No-op if at the end of list. */
    suspend fun playNext(deviceId: String, context: Context): Boolean =
        mutex.withLock {
            val list = _trackList.value
            val next = _currentIndex.value + 1
            if (next >= list.size) return@withLock false
            val track = list[next]

            pausedTrackPath  = null
            pausedPositionMs = 0L

            _currentTrack.value = track
            _currentIndex.value = next
            val result = withContext(Dispatchers.IO) {
                // NEW: pausePlayback() mutes instead of a real stop, so
                // playAudioFile()'s nativeInit() can reuse the still-running
                // pipe when the new track's format matches (see
                // AudioOutput::openLibUsb()'s "same_format" case).
                GlobalUtils.pausePlayback()
                GlobalUtils.playAudioFile(track, deviceId, 0L, context)
            }
            if (result) {
                com.dxrkfuture.usbhuskplayer.AudioPlaybackService.bringToForeground(context, track)
            }
            result
        }

    /** Skip to the previous track. No-op if at the start. */
    suspend fun playPrevious(deviceId: String, context: Context): Boolean =
        mutex.withLock {
            val list = _trackList.value
            val prev = _currentIndex.value - 1
            if (prev < 0) return@withLock false
            val track = list[prev]

            pausedTrackPath  = null
            pausedPositionMs = 0L

            _currentTrack.value = track
            _currentIndex.value = prev
            val result = withContext(Dispatchers.IO) {
                // NEW: see playNext() above — mute instead of a real stop.
                GlobalUtils.pausePlayback()
                GlobalUtils.playAudioFile(track, deviceId, 0L, context)
            }
            if (result) {
                com.dxrkfuture.usbhuskplayer.AudioPlaybackService.bringToForeground(context, track)
            }
            result
        }

    /** Stop playback. */
    suspend fun stop(context: Context? = null) = mutex.withLock {
        pausedTrackPath  = null
        pausedPositionMs = 0L
        withContext(Dispatchers.IO) { GlobalUtils.stopPlayback() }
        context?.let {
            com.dxrkfuture.usbhuskplayer.AudioPlaybackService.stopService(it)
        }
    }

    /** Restore state from DB on app start. */
    suspend fun restoreFromDb(context: Context) {
        val db = AppDatabase.getDatabase(context)
        val allTracks = withContext(Dispatchers.IO) {
            db.audioMetadataDao().getAllAudioFilesByName().map { entity ->
                AudioFile(
                    name = entity.title ?: File(entity.path).nameWithoutExtension,
                    path = entity.path,
                    extension = File(entity.path).extension,
                    lastModified = entity.lastModified,
                    metadata = buildMap {
                        entity.artist?.let { put("artist", it) }
                        entity.album?.let { put("album", it) }
                        entity.coverPath?.let { put("coverPath", it) }
                        entity.sampleRate.let { put("sampleRate", it.toString()) }
                        entity.bitsPerSample.let { put("bitsPerSample", it.toString()) }
                        entity.duration.let { put("duration", it.toString()) }
                    }
                )
            }
        }
        _trackList.value = allTracks

        val savedPath = withContext(Dispatchers.IO) {
            db.playbackStateDao().getState()?.currentFilePath
        }
        if (savedPath != null) {
            val track = allTracks.find { it.path == savedPath }
            _currentTrack.value = track
            _currentIndex.value = allTracks.indexOfFirst { it.path == savedPath }
        }
    }

    fun hasNext(): Boolean = _currentIndex.value < _trackList.value.size - 1
    fun hasPrev(): Boolean = _currentIndex.value > 0

    /**
     * Перемотка текущего трека к позиции positionMs.
     * Не требует mutex — атомарная операция в нативном слое.
     * Также обновляет pausedPositionMs чтобы при следующей паузе сохранилась
     * правильная позиция.
     */
    fun seekTo(positionMs: Long): Boolean {
        pausedPositionMs = positionMs  // обновляем на случай паузы сразу после seek
        return GlobalUtils.seekTo(positionMs)
    }
}