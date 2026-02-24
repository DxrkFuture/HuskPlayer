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

    // ── Internal guard ─────────────────────────────────────────────────────────
    private val mutex = Mutex()

    // ── Track list ─────────────────────────────────────────────────────────────
    fun setTrackList(tracks: List<AudioFile>) {
        _trackList.value = tracks
        // Restore index for current track
        val current = _currentTrack.value
        if (current != null) {
            _currentIndex.value = tracks.indexOfFirst { it.path == current.path }
        }
    }

    // ── Core operations ────────────────────────────────────────────────────────

    /** Start playing a specific track from the beginning. */
    suspend fun play(track: AudioFile, deviceId: String, context: Context): Boolean =
        mutex.withLock {
            _currentTrack.value = track
            _currentIndex.value = _trackList.value.indexOfFirst { it.path == track.path }
            withContext(Dispatchers.IO) {
                GlobalUtils.playAudioFile(track, deviceId, 0L, context)
            }
        }

    /** Toggle play / pause for the current track. */
    suspend fun togglePlayPause(deviceId: String, context: Context): Boolean =
        mutex.withLock {
            if (isPlaying.value) {
                withContext(Dispatchers.IO) { GlobalUtils.stopPlayback() }
                true
            } else {
                val track = _currentTrack.value ?: return@withLock false
                val savedPos = GlobalUtils.getPlaybackState()
                    ?.takeIf { it.currentFilePath == track.path }
                    ?.playbackPosition ?: 0L
                withContext(Dispatchers.IO) {
                    GlobalUtils.playAudioFile(track, deviceId, savedPos, context)
                }
            }
        }

    /** Skip to the next track. No-op if at the end of list. */
    suspend fun playNext(deviceId: String, context: Context): Boolean =
        mutex.withLock {
            val list = _trackList.value
            val next = _currentIndex.value + 1
            if (next >= list.size) return@withLock false
            val track = list[next]
            _currentTrack.value = track
            _currentIndex.value = next
            withContext(Dispatchers.IO) {
                GlobalUtils.stopPlayback()
                GlobalUtils.playAudioFile(track, deviceId, 0L, context)
            }
        }

    /** Skip to the previous track. No-op if at the start. */
    suspend fun playPrevious(deviceId: String, context: Context): Boolean =
        mutex.withLock {
            val list = _trackList.value
            val prev = _currentIndex.value - 1
            if (prev < 0) return@withLock false
            val track = list[prev]
            _currentTrack.value = track
            _currentIndex.value = prev
            withContext(Dispatchers.IO) {
                GlobalUtils.stopPlayback()
                GlobalUtils.playAudioFile(track, deviceId, 0L, context)
            }
        }

    /** Stop playback. */
    suspend fun stop() = mutex.withLock {
        withContext(Dispatchers.IO) { GlobalUtils.stopPlayback() }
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
}