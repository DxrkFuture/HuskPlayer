package com.dxrkfuture.alsaplayer

import android.annotation.SuppressLint
import android.content.res.Configuration
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Equalizer
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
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
import com.dxrkfuture.alsaplayer.Utils.logDebug
import com.dxrkfuture.alsaplayer.Utils.logError
import com.dxrkfuture.alsaplayer.Utils.logWarn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.cancellation.CancellationException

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
    val isPlaying by AlsaUtils.isPlaying.collectAsState()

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

    // Флаг для отслеживания восстановления состояния
    var hasRestoredState by remember { mutableStateOf(false) }

    // Состояние для списка треков
    var trackList by remember { mutableStateOf<List<AudioFile>>(emptyList()) }
    var currentIndex by remember { mutableStateOf(0) }
    var isLoadingTracks by remember { mutableStateOf(false) }

    val configuration = LocalConfiguration.current
    val orientation = configuration.orientation
    val coverSize: Dp = if (orientation == Configuration.ORIENTATION_LANDSCAPE) 180.dp else 250.dp

    // Выносим все строки для Toast в переменные
    val seekErrorMessage = stringResource(R.string.player_seek_error)
    val playbackErrorMessage = stringResource(R.string.player_playback_error)
    val selectTrackMessage = stringResource(R.string.player_select_track)
    val firstTrackMessage = stringResource(R.string.player_first_track)
    val lastTrackMessage = stringResource(R.string.player_last_track)
    val equalizerMessage = stringResource(R.string.equalizer_comming_soon)

    DisposableEffect(Unit) {
        onDispose {
            isActive = false
        }
    }

    BackHandler {
        onBack()
    }

    // ВАЖНО: Восстанавливаем состояние из базы данных ПЕРВЫМ делом
    LaunchedEffect(Unit) {
        if (!hasRestoredState) {
            logDebug("=== ВОССТАНОВЛЕНИЕ СОСТОЯНИЯ ПЛЕЕРА ===")

            try {
                // 1. Проверяем состояние воспроизведения из базы
                val playbackState = withContext(Dispatchers.IO) {
                    db.playbackStateDao().getState()
                }

                logDebug("Загруженное состояние из БД: $playbackState")

                // 2. Загружаем все треки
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
                logDebug("Загружено треков: ${allTracks.size}")

                // 3. Восстанавливаем текущий трек
                if (playbackState?.currentFilePath != null) {
                    val savedTrack = allTracks.find { it.path == playbackState.currentFilePath }
                    if (savedTrack != null) {
                        currentAudioFile = savedTrack
                        currentIndex = allTracks.indexOf(savedTrack)
                        PlayerState.currentTrackIndex = currentIndex

                        logDebug("Восстановлен трек из БД: ${savedTrack.name}, индекс: $currentIndex")

                        // Если было воспроизведение, восстанавливаем прогресс
                        if (playbackState.isPlaying) {
                            val metadata = db.audioMetadataDao().getMetadata(savedTrack.path)
                            metadata?.duration?.let {
                                totalDuration = it
                                progress = if (it > 0) {
                                    (playbackState.playbackPosition.toFloat() / it).coerceIn(0f, 1f)
                                } else {
                                    0f
                                }
                            }
                            logDebug("Восстановлено воспроизведение: позиция=${playbackState.playbackPosition}ms")
                        }
                    } else {
                        logDebug("Трек из БД не найден в списке: ${playbackState.currentFilePath}")
                    }
                } else {
                    logDebug("В БД нет сохраненного состояния воспроизведения")
                }

                hasRestoredState = true

            } catch (e: Exception) {
                logError("Ошибка восстановления состояния", e)
            }
        }
    }

    // Если передан audioFile из библиотеки - устанавливаем его
    LaunchedEffect(audioFile) {
        if (audioFile != null && hasRestoredState) {
            logDebug("Установка трека из библиотеки: ${audioFile.name}")

            // Находим трек в общем списке
            val existingTrack = trackList.find { it.path == audioFile.path }
            if (existingTrack != null) {
                currentAudioFile = existingTrack
                currentIndex = trackList.indexOf(existingTrack)
                PlayerState.currentTrackIndex = currentIndex

                // НЕ СБРАСЫВАЕМ прогресс, если уже воспроизводился этот трек
                val playbackState = AlsaUtils.getPlaybackState()
                if (playbackState?.currentFilePath == audioFile.path) {
                    logDebug("Этот трек уже был в воспроизведении, сохраняем прогресс")
                } else {
                    // Если это новый трек, сбрасываем прогресс
                    progress = 0f
                }

                logDebug("Трек из библиотеки установлен: ${existingTrack.name}, индекс: $currentIndex")
            } else {
                logDebug("Трек из библиотеки не найден в общем списке: ${audioFile.name}")
            }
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

                logDebug("Загружены метаданные для: ${currentAudioFile!!.name}, duration: ${totalDuration}ms")

            } catch (e: Exception) {
                withContext(Dispatchers.Main) {
                    metadataError = context.getString(R.string.player_metadata_error, e.message ?: "")
                }
                logError("Ошибка загрузки метаданных для: ${currentAudioFile?.name}", e)
            } finally {
                isLoadingMetadata = false
            }
        } else {
            audioMetadata = null
            metadataError = null
            totalDuration = 0L
            progress = 0f
            logDebug("Нет текущего аудиофайла, метаданные очищены")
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
                        logDebug("Воспроизведение завершено для: ${currentAudioFile!!.name}")
                        withContext(Dispatchers.IO) {
                            AlsaUtils.stopPlayback()
                        }
                        break
                    }
                }
            } catch (e: CancellationException) {
                logDebug("Корутина прогресса отменена")
            } catch (e: Exception) {
                logError("Ошибка в обновлении прогресса", e)
            }
        }
    }

    // Обработчик перемотки
    fun handleSeek(newPositionMs: Long, shouldPlay: Boolean = isPlaying) {
        scope.launch(Dispatchers.IO) {
            try {
                if (currentAudioFile != null) {
                    logDebug("Перемотка на: ${newPositionMs}ms для: ${currentAudioFile!!.name}")

                    // ВАЖНО: Сохраняем состояние ДО воспроизведения
                    AlsaUtils.savePlaybackState(
                        currentAudioFile!!.path,
                        newPositionMs,
                        shouldPlay
                    )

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
                                logDebug("Перемотка успешна, прогресс: $progress")
                            } else {
                                Toast.makeText(context, seekErrorMessage, Toast.LENGTH_SHORT).show()
                                logWarn("Перемотка не удалась для: ${currentAudioFile!!.name}")
                            }
                        }
                    } else {
                        // Если не нужно воспроизводить, просто сохраняем позицию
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
                logError("Ошибка перемотки для: ${currentAudioFile?.name}", e)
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
                    logDebug("Остановка воспроизведения")
                    withContext(Dispatchers.IO) {
                        AlsaUtils.stopPlayback()
                    }
                    logDebug("Воспроизведение остановлено")
                } else {
                    if (currentAudioFile != null) {
                        logDebug("Запуск воспроизведения для: ${currentAudioFile!!.path}")

                        // ВАЖНО: Сохраняем состояние ДО воспроизведения
                        val savedState = AlsaUtils.getPlaybackState()
                        val startPosition = if (savedState?.currentFilePath == currentAudioFile!!.path) {
                            savedState.playbackPosition
                        } else {
                            0L
                        }

                        logDebug("Старт с позиции: ${startPosition}ms")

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
                            logWarn("Не удалось начать воспроизведение для: ${currentAudioFile!!.name}")
                        } else {
                            logDebug("Воспроизведение успешно запущено")
                        }
                    } else {
                        Toast.makeText(context, selectTrackMessage, Toast.LENGTH_SHORT).show()
                        logWarn("Не выбран трек для воспроизведения")
                    }
                }
            } catch (e: Exception) {
                logError("Ошибка в handlePlayPause", e)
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
            logDebug("Нет предыдущего трека")
            return
        }

        val previousIndex = currentIndex - 1
        if (previousIndex < trackList.size) {
            val previousTrack = trackList[previousIndex]
            logDebug("Переключение на предыдущий трек: ${previousTrack.name} (индекс: $previousIndex)")

            // ВАЖНО: Сохраняем новое состояние
            AlsaUtils.savePlaybackState(previousTrack.path, 0, true)

            currentAudioFile = previousTrack
            currentIndex = previousIndex
            PlayerState.currentTrackIndex = previousIndex

            // Останавливаем текущее воспроизведение и воспроизводим предыдущий трек
            scope.launch {
                withContext(Dispatchers.IO) {
                    AlsaUtils.stopPlayback()
                }

                delay(100)

                val success = withContext(Dispatchers.IO) {
                    AlsaUtils.playAudioFile(previousTrack, currentDevice, 0, context)
                }

                if (!success) {
                    Toast.makeText(context, playbackErrorMessage, Toast.LENGTH_SHORT).show()
                    logError("Не удалось воспроизвести предыдущий трек: ${previousTrack.name}")
                } else {
                    logDebug("Предыдущий трек успешно запущен")
                }
            }
        }
    }

    // Переключение на следующий трек
    fun playNextTrack() {
        if (trackList.isEmpty() || currentIndex >= trackList.size - 1) {
            Toast.makeText(context, lastTrackMessage, Toast.LENGTH_SHORT).show()
            logDebug("Нет следующего трека")
            return
        }

        val nextIndex = currentIndex + 1
        if (nextIndex < trackList.size) {
            val nextTrack = trackList[nextIndex]
            logDebug("Переключение на следующий трек: ${nextTrack.name} (индекс: $nextIndex)")

            // ВАЖНО: Сохраняем новое состояние
            AlsaUtils.savePlaybackState(nextTrack.path, 0, true)

            currentAudioFile = nextTrack
            currentIndex = nextIndex
            PlayerState.currentTrackIndex = nextIndex

            // Останавливаем текущее воспроизведение и воспроизводим следующий трек
            scope.launch {
                withContext(Dispatchers.IO) {
                    AlsaUtils.stopPlayback()
                }

                delay(100)

                val success = withContext(Dispatchers.IO) {
                    AlsaUtils.playAudioFile(nextTrack, currentDevice, 0, context)
                }

                if (!success) {
                    Toast.makeText(context, playbackErrorMessage, Toast.LENGTH_SHORT).show()
                    logError("Не удалось воспроизвести следующий трек: ${nextTrack.name}")
                } else {
                    logDebug("Следующий трек успешно запущен")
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
        } else if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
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
                                contentDescription = stringResource(R.string.player_volume),
                                modifier = Modifier.size(36.dp),
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        // Информация о формате
                        FormatInfo(audioMetadata, isLoadingMetadata)

                        IconButton(
                            onClick = {
                                logDebug("Equalizer button clicked")
                                Toast.makeText(context, equalizerMessage, Toast.LENGTH_SHORT).show()
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Default.Equalizer,
                                contentDescription = stringResource(R.string.player_equalizer),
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
                            text = audioMetadata?.title ?: currentAudioFile?.name ?: stringResource(R.string.player_no_track),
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
                                text = stringResource(R.string.player_track_counter, currentIndex + 1, trackList.size),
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
                                    logError("Slider seek error", e)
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
                                contentDescription = stringResource(R.string.player_previous_track),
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
                                contentDescription = if (isPlaying) stringResource(R.string.player_pause) else stringResource(R.string.player_play),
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
                                contentDescription = stringResource(R.string.player_next_track),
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
                        text = audioMetadata?.title ?: currentAudioFile?.name ?: stringResource(R.string.player_no_track),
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
                            text = stringResource(R.string.player_track_counter, currentIndex + 1, trackList.size),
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
                                logError("Vertical slider seek error", e)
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
                            contentDescription = stringResource(R.string.player_previous_track),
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
                            contentDescription = if (isPlaying) stringResource(R.string.player_pause) else stringResource(R.string.player_play),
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
                            contentDescription = stringResource(R.string.player_next_track),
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
                            contentDescription = stringResource(R.string.player_volume),
                            modifier = Modifier.size(36.dp),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    // Информация о формате
                    FormatInfo(audioMetadata, isLoadingMetadata)

                    // Кнопка эквалайзера
                    IconButton(
                        onClick = {
                            logDebug("Equalizer button clicked")
                            Toast.makeText(context, equalizerMessage, Toast.LENGTH_SHORT).show()
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Default.Equalizer,
                            contentDescription = stringResource(R.string.player_equalizer),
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