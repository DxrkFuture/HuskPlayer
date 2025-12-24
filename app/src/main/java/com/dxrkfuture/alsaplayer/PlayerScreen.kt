package com.dxrkfuture.alsaplayer

import android.annotation.SuppressLint
import android.content.res.Configuration
import android.util.Log
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dxrkfuture.alsaplayer.Utils.AlsaUtils
import com.dxrkfuture.alsaplayer.Utils.AppDatabase
import com.dxrkfuture.alsaplayer.Utils.AudioFile
import com.dxrkfuture.alsaplayer.Utils.AudioMetadataEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import androidx.compose.ui.res.stringResource

private const val TAG = "PlayerScreen"

// Глобальное состояние для хранения текущего списка треков
object PlayerState {
    var currentTrackList: List<AudioFile> = emptyList()
    var currentTrackIndex: Int = 0
}

@SuppressLint("DefaultLocale")
@Composable
fun PlayerContent(
    modifier: Modifier = Modifier,
    audioFile: AudioFile?,
    currentDevice: String,
    onNavigateToVolumeControl: () -> Unit,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val db = remember { AppDatabase.getDatabase(context) }
    val isPlaying by AlsaUtils.isPlaying

    var progress by remember { mutableFloatStateOf(0f) }
    var totalDuration by remember { mutableLongStateOf(0L) }
    var isSeeking by remember { mutableStateOf(false) }
    var audioMetadata by remember { mutableStateOf<AudioMetadataEntity?>(null) }
    var metadataError by remember { mutableStateOf<String?>(null) }
    var isLoadingMetadata by remember { mutableStateOf(false) }
    var isProcessingAction by remember { mutableStateOf(false) }
    var isActive by remember { mutableStateOf(true) }

    // Состояние для текущего трека
    var currentAudioFile by remember { mutableStateOf<AudioFile?>(null) }

    // Состояние для списка треков
    var trackList by remember { mutableStateOf<List<AudioFile>>(emptyList()) }
    var currentIndex by remember { mutableStateOf(0) }
    var isLoadingTracks by remember { mutableStateOf(false) }

    val configuration = LocalConfiguration.current
    val orientation = configuration.orientation
    val coverSize: Dp = if (orientation == Configuration.ORIENTATION_LANDSCAPE) 180.dp else 250.dp

    // Выносим все строки для Toast в переменные
    val seekErrorMessage = stringResource(R.string.player_seek_error) // Ошибка перемотки
    val playbackErrorMessage = stringResource(R.string.player_playback_error) // Ошибка воспроизведения
    val selectTrackMessage = stringResource(R.string.player_select_track) // Выберите трек
    val firstTrackMessage = stringResource(R.string.player_first_track) // Это первый трек
    val lastTrackMessage = stringResource(R.string.player_last_track) // Это последний трек
    val equalizerMessage = stringResource(R.string.equalizer_comming_soon) // Потом придумаю

    DisposableEffect(Unit) {
        onDispose {
            isActive = false
        }
    }

    BackHandler {
        onBack()
    }

    // Инициализация: если передали аудиофайл, устанавливаем его как текущий
    LaunchedEffect(audioFile) {
        if (audioFile != null) {
            currentAudioFile = audioFile

            // Если глобальный список пуст, загружаем все треки
            if (PlayerState.currentTrackList.isEmpty()) {
                isLoadingTracks = true
                try {
                    val allTracks = withContext(Dispatchers.IO) {
                        db.audioMetadataDao().getAllAudioFilesByName()
                            .map { entity ->
                                AudioFile(
                                    name = entity.title ?: File(entity.path).nameWithoutExtension,
                                    path = entity.path,
                                    extension = File(entity.path).extension,
                                    lastModified = entity.lastModified,
                                    metadata = buildMap {
                                        entity.artist?.let { put("artist", it) }
                                        entity.album?.let { put("album", it) }
                                        entity.sampleRate?.let { put("sampleRate", it.toString()) }
                                        entity.bitsPerSample?.let { put("bitsPerSample", it.toString()) }
                                    }
                                )
                            }
                    }

                    // Находим индекс текущего трека
                    val index = allTracks.indexOfFirst { it.path == audioFile.path }
                    PlayerState.currentTrackList = allTracks
                    PlayerState.currentTrackIndex = if (index >= 0) index else 0

                    trackList = allTracks
                    currentIndex = PlayerState.currentTrackIndex
                } catch (e: Exception) {
                    Log.e(TAG, "Error loading tracks", e)
                } finally {
                    isLoadingTracks = false
                }
            } else {
                // Используем глобальный список
                trackList = PlayerState.currentTrackList
                val index = trackList.indexOfFirst { it.path == audioFile.path }
                currentIndex = if (index >= 0) index else PlayerState.currentTrackIndex
                PlayerState.currentTrackIndex = currentIndex
            }
        }
    }

    // Загрузка списка треков при запуске, если нет текущего
    LaunchedEffect(Unit) {
        if (PlayerState.currentTrackList.isEmpty() && audioFile == null) {
            isLoadingTracks = true
            try {
                val allTracks = withContext(Dispatchers.IO) {
                    db.audioMetadataDao().getAllAudioFilesByName()
                        .map { entity ->
                            AudioFile(
                                name = entity.title ?: File(entity.path).nameWithoutExtension,
                                path = entity.path,
                                extension = File(entity.path).extension,
                                lastModified = entity.lastModified,
                                metadata = buildMap {
                                    entity.artist?.let { put("artist", it) }
                                    entity.album?.let { put("album", it) }
                                    entity.sampleRate?.let { put("sampleRate", it.toString()) }
                                    entity.bitsPerSample?.let { put("bitsPerSample", it.toString()) }
                                }
                            )
                        }
                }

                PlayerState.currentTrackList = allTracks
                trackList = allTracks

                // Если есть сохраненное состояние, пытаемся восстановить
                val playbackState = db.playbackStateDao().getState()
                playbackState?.currentFilePath?.let { path ->
                    trackList.find { it.path == path }?.let { track ->
                        currentAudioFile = track
                        currentIndex = trackList.indexOf(track)
                        PlayerState.currentTrackIndex = currentIndex
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error loading tracks", e)
            } finally {
                isLoadingTracks = false
            }
        } else if (PlayerState.currentTrackList.isNotEmpty() && audioFile == null) {
            // Восстанавливаем из глобального состояния
            trackList = PlayerState.currentTrackList
            currentIndex = PlayerState.currentTrackIndex
            currentAudioFile = trackList.getOrNull(currentIndex)
        }
    }

    // Загрузка метаданных текущего трека
    LaunchedEffect(currentAudioFile) {
        if (currentAudioFile != null) {
            isLoadingMetadata = true
            metadataError = null
            try {
                audioMetadata = withContext(Dispatchers.IO) {
                    db.audioMetadataDao().getMetadata(currentAudioFile!!.path)
                }
                audioMetadata?.duration?.let {
                    totalDuration = it
                }

                // Проверяем, если этот файл в данный момент воспроизводится
                val currentState = AlsaUtils.getPlaybackState()
                if (currentState?.currentFilePath == currentAudioFile!!.path) {
                    progress = if (totalDuration > 0) {
                        (currentState.playbackPosition.toFloat() / totalDuration).coerceIn(0f, 1f)
                    } else {
                        0f
                    }
                } else {
                    progress = 0f
                }
            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    metadataError = context.getString(R.string.player_metadata_error, e.message ?: "") // Ошибка загрузки метаданных: ...
                }
                e.printStackTrace()
            } finally {
                isLoadingMetadata = false
            }
        } else {
            audioMetadata = null
            metadataError = null
            totalDuration = 0L
            progress = 0f
        }
    }

    // Обновление прогресса воспроизведения
    LaunchedEffect(isPlaying) {
        if (isPlaying && currentAudioFile != null && !isSeeking && totalDuration > 0 && isActive) {
            try {
                while (isPlaying && !isSeeking && totalDuration > 0 && isActive) {
                    delay(1000)
                    val currentState = AlsaUtils.getPlaybackState()
                    if (currentState?.currentFilePath == currentAudioFile!!.path) {
                        progress = if (totalDuration > 0) {
                            (currentState.playbackPosition.toFloat() / totalDuration).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                    }

                    if (progress >= 0.99f) {
                        withContext(Dispatchers.IO) {
                            AlsaUtils.stopPlayback()
                        }
                        break
                    }
                }
            } catch (e: CancellationException) {
                Log.d(TAG, "Progress coroutine cancelled")
            } catch (e: Exception) {
                Log.e(TAG, "Error in progress update", e)
            }
        }
    }

    // Обработчик перемотки
    fun handleSeek(newPositionMs: Long, shouldPlay: Boolean = isPlaying) {
        scope.launch(Dispatchers.IO) {
            try {
                if (currentAudioFile != null) {
                    if (shouldPlay) {
                        val success = AlsaUtils.playAudioFile(
                            currentAudioFile!!,
                            currentDevice,
                            newPositionMs,
                            context
                        )

                        withContext(Dispatchers.Main) {
                            if (success) {
                                progress = if (totalDuration > 0) {
                                    (newPositionMs.toFloat() / totalDuration).coerceIn(0f, 1f)
                                } else {
                                    0f
                                }
                            } else {
                                Toast.makeText(context, seekErrorMessage, Toast.LENGTH_SHORT).show()
                            }
                        }
                    } else {
                        // Если не нужно воспроизводить, просто сохраняем позицию
                        AlsaUtils.savePlaybackState(
                            currentAudioFile!!.path,
                            newPositionMs,
                            false
                        )
                        withContext(Dispatchers.Main) {
                            progress = if (totalDuration > 0) {
                                (newPositionMs.toFloat() / totalDuration).coerceIn(0f, 1f)
                            } else {
                                0f
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Seek error", e)
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "$seekErrorMessage: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // Воспроизведение/пауза
    fun handlePlayPause() {
        if (isProcessingAction) return

        isProcessingAction = true
        scope.launch {
            try {
                if (isPlaying) {
                    Log.d(TAG, "Stopping playback")
                    withContext(Dispatchers.IO) {
                        AlsaUtils.stopPlayback()
                    }
                } else {
                    if (currentAudioFile != null) {
                        Log.d(TAG, "Starting playback for: ${currentAudioFile!!.path}")
                        val savedState = AlsaUtils.getPlaybackState()
                        val startPosition =
                            if (savedState?.currentFilePath == currentAudioFile!!.path) {
                                savedState.playbackPosition
                            } else {
                                0L
                            }

                        val success = withContext(Dispatchers.IO) {
                            AlsaUtils.playAudioFile(
                                currentAudioFile!!,
                                currentDevice,
                                startPosition,
                                context
                            )
                        }

                        if (!success) {
                            Toast.makeText(context, playbackErrorMessage, Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        Toast.makeText(context, selectTrackMessage, Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error in handlePlayPause", e)
                if (e !is CancellationException) {
                    Toast.makeText(context, "$playbackErrorMessage: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            } finally {
                isProcessingAction = false
            }
        }
    }

    // Переключение на предыдущий трек
    fun playPreviousTrack() {
        if (trackList.isEmpty() || currentIndex <= 0) {
            Toast.makeText(context, firstTrackMessage, Toast.LENGTH_SHORT).show()
            return
        }

        val previousIndex = currentIndex - 1
        if (previousIndex < trackList.size) {
            val previousTrack = trackList[previousIndex]
            currentAudioFile = previousTrack
            currentIndex = previousIndex
            PlayerState.currentTrackIndex = previousIndex

            // Останавливаем текущее воспроизведение
            scope.launch {
                withContext(Dispatchers.IO) {
                    AlsaUtils.stopPlayback()
                }

                // Даем небольшую задержку для гарантированной остановки
                delay(100)

                // Воспроизводим предыдущий трек
                val success = withContext(Dispatchers.IO) {
                    AlsaUtils.playAudioFile(previousTrack, currentDevice, 0, context)
                }

                if (!success) {
                    Toast.makeText(context, playbackErrorMessage, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // Переключение на следующий трек
    fun playNextTrack() {
        if (trackList.isEmpty() || currentIndex >= trackList.size - 1) {
            Toast.makeText(context, lastTrackMessage, Toast.LENGTH_SHORT).show()
            return
        }

        val nextIndex = currentIndex + 1
        if (nextIndex < trackList.size) {
            val nextTrack = trackList[nextIndex]
            currentAudioFile = nextTrack
            currentIndex = nextIndex
            PlayerState.currentTrackIndex = nextIndex

            // Останавливаем текущее воспроизведение
            scope.launch {
                withContext(Dispatchers.IO) {
                    AlsaUtils.stopPlayback()
                }

                // Даем небольшую задержку для гарантированной остановки
                delay(100)

                // Воспроизводим следующий трек
                val success = withContext(Dispatchers.IO) {
                    AlsaUtils.playAudioFile(nextTrack, currentDevice, 0, context)
                }

                if (!success) {
                    Toast.makeText(context, playbackErrorMessage, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    // Проверяем доступность кнопок
    val hasPrevious = trackList.isNotEmpty() && currentIndex > 0
    val hasNext = trackList.isNotEmpty() && currentIndex < trackList.size - 1

    Box(modifier = modifier.fillMaxSize()) {
        if (isLoadingTracks) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (orientation == Configuration.ORIENTATION_LANDSCAPE) { // ... горизонтальный макет

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Левая часть: обложка и управление
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    // Обложка с фиксированной высотой
                    Box(
                        modifier = Modifier
                            .size(coverSize)
                            .clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = currentAudioFile?.extension?.uppercase() ?: "N/A",
                            fontSize = 24.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    // Кнопки громкости и эквалайзера
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(onClick = onNavigateToVolumeControl) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                contentDescription = stringResource(R.string.player_volume), // Громкость
                                modifier = Modifier.size(36.dp),
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        // Информация о формате
                        FormatInfo(audioMetadata, isLoadingMetadata)

                        IconButton(
                            onClick = {
                                Toast.makeText(context, equalizerMessage, Toast.LENGTH_SHORT).show()
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Default.Equalizer,
                                contentDescription = stringResource(R.string.player_equalizer), // Эквалайзер
                                modifier = Modifier.size(36.dp),
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.width(32.dp))

                // Правая часть: информация и управление
                Column(
                    modifier = Modifier.weight(2f),
                    horizontalAlignment = Alignment.Start
                ) {
                    // Название трека с фиксированной высотой
                    Box(modifier = Modifier.height(60.dp)) {
                        Text(
                            text = audioMetadata?.title ?: currentAudioFile?.name ?: stringResource(R.string.player_no_track), // Нет трека
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    // Информация о треке
                    Box(modifier = Modifier.height(40.dp)) {
                        if (trackList.isNotEmpty()) {
                            Text(
                                text = stringResource(R.string.player_track_counter, currentIndex + 1, trackList.size), // Трек 1 из 10
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                            )
                        }
                    }

                    // Полоса прокрутки
                    Slider(
                        value = if (progress.isNaN()) 0f else progress,
                        onValueChange = { newValue ->
                            isSeeking = true
                            progress = if (newValue.isNaN()) 0f else newValue
                        },
                        onValueChangeFinished = {
                            val safeProgress = if (progress.isNaN()) 0f else progress
                            val newPositionMs = (safeProgress * totalDuration).toLong()
                            scope.launch {
                                try {
                                    if (currentAudioFile != null) {
                                        handleSeek(newPositionMs, isPlaying)
                                    }
                                } catch (e: Exception) {
                                    Log.e(TAG, "Seek error", e)
                                }
                                isSeeking = false
                            }
                        }
                    )

                    // Временные метки
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        val currentTimeMs = if (progress.isNaN()) 0L else (progress * totalDuration).toLong()
                        Text(text = formatTime(currentTimeMs / 1000))
                        Text(text = formatTime(totalDuration / 1000))
                    }

                    Spacer(modifier = Modifier.height(24.dp))

                    // Управление воспроизведением
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        // Кнопка предыдущего трека
                        IconButton(
                            onClick = { playPreviousTrack() },
                            enabled = hasPrevious
                        ) {
                            Icon(
                                imageVector = Icons.Default.SkipPrevious,
                                contentDescription = stringResource(R.string.player_previous_track), // Предыдущий трек
                                modifier = Modifier.size(36.dp),
                                tint = if (hasPrevious) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
                            )
                        }

                        // Основная кнопка Play/Pause
                        Button(
                            onClick = { handlePlayPause() },
                            modifier = Modifier
                                .size(64.dp)
                                .clip(CircleShape),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = Color.White
                            ),
                            enabled = !isProcessingAction && currentAudioFile != null
                        ) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (isPlaying) stringResource(R.string.player_pause) else stringResource(R.string.player_play), // Пауза / Играть
                                modifier = Modifier.size(36.dp)
                            )
                        }

                        // Кнопка следующего трека
                        IconButton(
                            onClick = { playNextTrack() },
                            enabled = hasNext
                        ) {
                            Icon(
                                imageVector = Icons.Default.SkipNext,
                                contentDescription = stringResource(R.string.player_next_track), // Следующий трек
                                modifier = Modifier.size(36.dp),
                                tint = if (hasNext) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
                            )
                        }
                    }
                }
            }
        } else {
            // Вертикальный макет
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Название трека с фиксированной высотой
                Box(modifier = Modifier.height(60.dp)) {
                    Text(
                        text = audioMetadata?.title ?: currentAudioFile?.name ?: stringResource(R.string.player_no_track), // Нет трека
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )
                }

                // Информация о треке
                Box(modifier = Modifier.height(30.dp)) {
                    if (trackList.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.player_track_counter, currentIndex + 1, trackList.size), // Трек 1 из 10
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                        )
                    }
                }

                // Исполнитель с фиксированной высотой
                Box(modifier = Modifier.height(24.dp)) {
                    if (audioMetadata?.artist != null) {
                        Text(
                            text = audioMetadata!!.artist!!,
                            fontSize = 16.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                // Альбом с фиксированной высотой
                Box(modifier = Modifier.height(24.dp)) {
                    if (audioMetadata?.album != null) {
                        Text(
                            text = audioMetadata!!.album!!,
                            fontSize = 14.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Обложка с фиксированным размером
                Box(
                    modifier = Modifier
                        .size(coverSize)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.2f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = currentAudioFile?.extension?.uppercase() ?: "N/A",
                        fontSize = 24.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                }

                Spacer(modifier = Modifier.height(32.dp))

                // Полоса прокрутки
                Slider(
                    value = if (progress.isNaN()) 0f else progress,
                    onValueChange = { newValue ->
                        isSeeking = true
                        progress = if (newValue.isNaN()) 0f else newValue
                    },
                    onValueChangeFinished = {
                        val safeProgress = if (progress.isNaN()) 0f else progress
                        val newPositionMs = (safeProgress * totalDuration).toLong()
                        scope.launch {
                            try {
                                if (currentAudioFile != null) {
                                    AlsaUtils.savePlaybackState(
                                        currentAudioFile!!.path,
                                        newPositionMs,
                                        isPlaying
                                    )

                                    if (isPlaying) {
                                        handleSeek(newPositionMs)
                                    }
                                }
                            } catch (e: Exception) {
                                Log.e(TAG, "Seek error", e)
                            }
                            isSeeking = false
                        }
                    }
                )

                // Временные метки
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val currentTimeMs = if (progress.isNaN()) 0L else (progress * totalDuration).toLong()
                    Text(
                        text = formatTime(currentTimeMs / 1000),
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                    )
                    Text(
                        text = formatTime(totalDuration / 1000),
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                    )
                }

                Spacer(modifier = Modifier.height(32.dp))

                // Управление воспроизведением
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceEvenly
                ) {
                    // Кнопка предыдущего трека
                    IconButton(
                        onClick = { playPreviousTrack() },
                        enabled = hasPrevious
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipPrevious,
                            contentDescription = stringResource(R.string.player_previous_track), // Предыдущий трек
                            modifier = Modifier.size(36.dp),
                            tint = if (hasPrevious) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
                        )
                    }

                    // Основная кнопка Play/Pause
                    Button(
                        onClick = { handlePlayPause() },
                        modifier = Modifier
                            .size(64.dp)
                            .clip(CircleShape),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = Color.White
                        ),
                        enabled = !isProcessingAction && currentAudioFile != null
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (isPlaying) stringResource(R.string.player_pause) else stringResource(R.string.player_play), // Пауза / Играть
                            modifier = Modifier.size(36.dp)
                        )
                    }

                    // Кнопка следующего трека
                    IconButton(
                        onClick = { playNextTrack() },
                        enabled = hasNext
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipNext,
                            contentDescription = stringResource(R.string.player_next_track), // Следующий трек
                            modifier = Modifier.size(36.dp),
                            tint = if (hasNext) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Нижняя панель управления
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Кнопка громкости
                    IconButton(
                        onClick = onNavigateToVolumeControl
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = stringResource(R.string.player_volume), // Громкость
                            modifier = Modifier.size(36.dp),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    // Информация о формате
                    FormatInfo(audioMetadata, isLoadingMetadata)

                    // Кнопка эквалайзера
                    IconButton(
                        onClick = {
                            Toast.makeText(context, equalizerMessage, Toast.LENGTH_SHORT).show()
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Default.Equalizer,
                            contentDescription = stringResource(R.string.player_equalizer), // Эквалайзер
                            modifier = Modifier.size(36.dp),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun FormatInfo(
    audioMetadata: AudioMetadataEntity?,
    isLoadingMetadata: Boolean
) {
    if (audioMetadata != null) {
        val rateText = when {
            audioMetadata.sampleRate >= 1000000 -> "${audioMetadata.sampleRate / 1000000f} МГц"
            audioMetadata.sampleRate >= 1000 -> "${audioMetadata.sampleRate / 1000} кГц"
            else -> "${audioMetadata.sampleRate} Гц"
        }

        Column(
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                text = "$rateText, ${channelText(audioMetadata.channels)}",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            Text(
                text = "${audioMetadata.bitsPerSample}(${audioMetadata.format}) бит",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    } else if (isLoadingMetadata) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.size(50.dp)
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp
            )
        }
    } else {
        // Пустой Box для сохранения места
        Spacer(modifier = Modifier.size(50.dp))
    }
}

// Функция для форматирования времени в MM:SS
@SuppressLint("DefaultLocale")
private fun formatTime(seconds: Long): String {
    val totalSeconds = seconds.toInt()
    val minutes = totalSeconds / 60
    val remainingSeconds = totalSeconds % 60
    return String.format("%02d:%02d", minutes, remainingSeconds)
}

// Функция для правильного склонения слова "канал"
@Composable
private fun channelText(channels: Int): String {
    return when (channels) {
        1 -> stringResource(R.string.audio_mono) // моно
        2 -> stringResource(R.string.audio_stereo) // стерео
        else -> stringResource(R.string.audio_channels, channels) // N каналов
    }
}