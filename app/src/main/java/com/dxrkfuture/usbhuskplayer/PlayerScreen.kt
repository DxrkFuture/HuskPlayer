package com.dxrkfuture.usbhuskplayer

import android.annotation.SuppressLint
import android.content.res.Configuration
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dxrkfuture.usbhuskplayer.Utils.GlobalUtils
import com.dxrkfuture.usbhuskplayer.Utils.AppDatabase
import com.dxrkfuture.usbhuskplayer.Utils.AudioFile
import com.dxrkfuture.usbhuskplayer.Utils.AudioMetadataEntity
import com.dxrkfuture.usbhuskplayer.Utils.ImageUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.cancellation.CancellationException
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import com.dxrkfuture.usbhuskplayer.Utils.logDebug
import com.dxrkfuture.usbhuskplayer.Utils.logError
import com.dxrkfuture.usbhuskplayer.Utils.logWarn

private const val TAG = "PlayerScreen"

// Глобальное состояние для хранения текущего списка треков
object PlayerState {
    var currentTrackList: List<AudioFile> = emptyList()
    var currentTrackIndex: Int = 0
}

@Composable
fun PlayerContent(
    modifier: Modifier = Modifier,
    audioFile: AudioFile?,
    currentDevice: String,
    onNavigateToVolumeControl: () -> Unit,
    onBack: () -> Unit,
    onNavigateToTestAudio: (AudioFile) -> Unit  // Добавлен параметр для навигации
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val db = remember { AppDatabase.getDatabase(context) }
    val isPlaying by GlobalUtils.isPlaying.collectAsState()

    var progress by remember { mutableFloatStateOf(0f) }
    var totalDuration by remember { mutableLongStateOf(0L) }
    var isSeeking by remember { mutableStateOf(false) }
    var audioMetadata by remember { mutableStateOf<AudioMetadataEntity?>(null) }
    var metadataError by remember { mutableStateOf<String?>(null) }
    var isLoadingMetadata by remember { mutableStateOf(false) }
    var isProcessingAction by remember { mutableStateOf(false) }
    var isActive by remember { mutableStateOf(true) }

    // Состояние для текущего трека и обложки
    var currentAudioFile by remember { mutableStateOf<AudioFile?>(null) }
    var coverBitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }

    val playerCoverCache = mutableMapOf<String, android.graphics.Bitmap?>()

    // Флаг для отслеживания восстановления состояния
    var hasRestoredState by remember { mutableStateOf(false) }

    // Состояние для списка треков
    var trackList by remember { mutableStateOf<List<AudioFile>>(emptyList()) }
    var currentIndex by remember { mutableStateOf(0) }
    var isLoadingTracks by remember { mutableStateOf(false) }

    val configuration = LocalConfiguration.current
    val orientation = configuration.orientation

    // Адаптивные размеры
    val screenWidth = configuration.screenWidthDp.dp
    val screenHeight = configuration.screenHeightDp.dp

    // Динамические размеры для обложки
    val coverSize: Dp = when {
        orientation == Configuration.ORIENTATION_LANDSCAPE -> screenHeight * 0.7f
        screenWidth < 400.dp -> screenWidth * 0.8f // Малый экран
        screenWidth < 600.dp -> screenWidth * 0.75f // Средний экран
        else -> 380.dp // Большой экран (фиксированный максимум)
    }

    // Отступы адаптивные
    val paddingSize = when {
        screenWidth < 400.dp -> 16.dp
        else -> 24.dp
    }

    // Размер кнопок адаптивный
    val smallButtonSize = when {
        screenWidth < 400.dp -> 32.dp
        else -> 36.dp
    }

    val largeButtonSize = when {
        screenWidth < 400.dp -> 56.dp
        else -> 64.dp
    }

    // Загрузка обложки для текущего трека
    LaunchedEffect(currentAudioFile, audioMetadata, coverSize) {
        if (currentAudioFile != null) {
            val metadata = audioMetadata
            coverBitmap = withContext(Dispatchers.IO) {
                // Проверяем кэш
                playerCoverCache[currentAudioFile!!.path] ?: run {
                    // Используем функцию для плеера (средний размер)
                    val bitmap = ImageUtils.getCoverForPlayer(
                        context = context,
                        audioPath = currentAudioFile!!.path,
                        coverPath = metadata?.coverPath
                    )
                    // Сохраняем в кэш
                    bitmap?.let { playerCoverCache[currentAudioFile!!.path] = it }
                    bitmap
                }
            }
        } else {
            coverBitmap = null
        }
    }



    // Выносим все строки для Toast в переменные
    val seekErrorMessage = stringResource(R.string.player_seek_error)
    val playbackErrorMessage = stringResource(R.string.player_playback_error)
    val selectTrackMessage = stringResource(R.string.player_select_track)
    val firstTrackMessage = stringResource(R.string.player_first_track)
    val lastTrackMessage = stringResource(R.string.player_last_track)
    val equalizerMessage = stringResource(R.string.equalizer_comming_soon)
    val testingMessage = stringResource(R.string.player_testing_mode)

    DisposableEffect(Unit) {
        onDispose {
            isActive = false
            // Очищаем кэш обложек
            playerCoverCache.clear()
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
                                    // Добавляем coverPath для быстрого доступа
                                    entity.coverPath?.let { put("coverPath", it) }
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

                        // Загружаем обложку для восстановленного трека
                        val metadata = db.audioMetadataDao().getMetadata(savedTrack.path)
                        if (metadata != null) {
                            audioMetadata = metadata

                            // Загружаем обложку в кэш (используем средний размер для плеера)
                            withContext(Dispatchers.IO) {
                                val bitmap = ImageUtils.getCoverForPlayer(
                                    context = context,
                                    audioPath = savedTrack.path,
                                    coverPath = metadata.coverPath
                                )
                                bitmap?.let { playerCoverCache[savedTrack.path] = it }
                            }
                        }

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
                val playbackState = GlobalUtils.getPlaybackState()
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

                // Загружаем обложку для текущего трека
                withContext(Dispatchers.IO) {
                    val bitmap = ImageUtils.getCoverBitmap(
                        context = context,
                        audioPath = currentAudioFile!!.path,
                        coverPath = audioMetadata?.coverPath,
                        coverMimeType = audioMetadata?.coverMimeType
                    )
                    bitmap?.let { playerCoverCache[currentAudioFile!!.path] = it }
                    coverBitmap = bitmap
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
            coverBitmap = null
            logDebug("Нет текущего аудиофайла, метаданные очищены")
        }
    }

    LaunchedEffect(currentAudioFile) {
        // Можно добавить логику для ограничения размера кэша
        if (playerCoverCache.size > 50) {
            // Удаляем самые старые записи
            val keysToRemove = playerCoverCache.keys.take(playerCoverCache.size - 30)
            keysToRemove.forEach { playerCoverCache.remove(it) }
        }
    }

    // Обновление прогресса воспроизведения
    LaunchedEffect(isPlaying) {
        if (isPlaying && currentAudioFile != null && !isSeeking && totalDuration > 0 && isActive) {
            try {
                while (isPlaying && !isSeeking && totalDuration > 0 && isActive) {
                    delay(1000)
                    val currentState = GlobalUtils.getPlaybackState()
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
                            GlobalUtils.stopPlayback()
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

                    // Получаем актуальный deviceId из базы
                    val settings = db.appSettingsDao().getSettings()
                    val deviceId = settings?.deviceId
                    if (deviceId.isNullOrEmpty()) {
                        withContext(Dispatchers.Main) {
                            Toast.makeText(context, "Не выбрано аудиоустройство", Toast.LENGTH_SHORT).show()
                        }
                        return@launch
                    }

                    // Сохраняем состояние
                    GlobalUtils.savePlaybackState(
                        currentAudioFile!!.path,
                        newPositionMs,
                        shouldPlay
                    )

                    if (shouldPlay) {
                        val success = GlobalUtils.playAudioFile(
                            currentAudioFile!!,
                            deviceId,  // используем deviceId из базы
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
                        // Если не нужно воспроизводить, просто обновляем прогресс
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
                // Получаем актуальные настройки из базы
                val settings = withContext(Dispatchers.IO) {
                    db.appSettingsDao().getSettings()
                }
                val deviceId = settings?.deviceId
                if (deviceId.isNullOrEmpty()) {
                    Toast.makeText(context, "Не выбрано аудиоустройство. Перейдите в настройки.", Toast.LENGTH_LONG).show()
                    return@launch
                }

                if (isPlaying) {
                    logDebug("Остановка воспроизведения")
                    withContext(Dispatchers.IO) {
                        GlobalUtils.stopPlayback()
                    }
                    logDebug("Воспроизведение остановлено")
                } else {
                    if (currentAudioFile != null) {
                        logDebug("Запуск воспроизведения для: ${currentAudioFile!!.path}")

                        val savedState = GlobalUtils.getPlaybackState()
                        val startPosition = if (savedState?.currentFilePath == currentAudioFile!!.path) {
                            savedState.playbackPosition
                        } else {
                            0L
                        }

                        logDebug("Старт с позиции: ${startPosition}ms")

                        val success = withContext(Dispatchers.IO) {
                            GlobalUtils.playAudioFile(
                                currentAudioFile!!,
                                deviceId,  // используем deviceId из базы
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
            GlobalUtils.savePlaybackState(previousTrack.path, 0, true)

            currentAudioFile = previousTrack
            currentIndex = previousIndex
            PlayerState.currentTrackIndex = previousIndex

            // Останавливаем текущее воспроизведение и воспроизводим предыдущий трек
            scope.launch {
                withContext(Dispatchers.IO) {
                    GlobalUtils.stopPlayback()
                }

                delay(100)

                val success = withContext(Dispatchers.IO) {
                    GlobalUtils.playAudioFile(previousTrack, currentDevice, 0, context)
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
            GlobalUtils.savePlaybackState(nextTrack.path, 0, true)

            currentAudioFile = nextTrack
            currentIndex = nextIndex
            PlayerState.currentTrackIndex = nextIndex

            // Останавливаем текущее воспроизведение и воспроизводим следующий трек
            scope.launch {
                withContext(Dispatchers.IO) {
                    GlobalUtils.stopPlayback()
                }

                delay(100)

                val success = withContext(Dispatchers.IO) {
                    GlobalUtils.playAudioFile(nextTrack, currentDevice, 0, context)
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

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        MaterialTheme.colorScheme.surface,
                        MaterialTheme.colorScheme.surfaceContainerLowest
                    )
                )
            )
    ) {
        if (isLoadingTracks) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
            // УЛУЧШЕННЫЙ ГОРИЗОНТАЛЬНЫЙ МАКЕТ
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // ЛЕВАЯ ЧАСТЬ - ОБЛОЖКА И КНОПКИ УПРАВЛЕНИЯ
                Column(
                    modifier = Modifier
                        .weight(0.45f)
                        .fillMaxHeight()
                        .padding(end = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)
                ) {
                    // Обложка (уменьшенная для горизонтального режима)
                    Box(
                        modifier = Modifier
                            .size(screenHeight * 0.5f)
                            .clip(RoundedCornerShape(12.dp)),
                        contentAlignment = Alignment.Center
                    ) {
                        if (coverBitmap != null) {
                            Image(
                                bitmap = coverBitmap!!.asImageBitmap(),
                                contentDescription = stringResource(R.string.player_album_cover),
                                modifier = Modifier.fillMaxSize(),
                                contentScale = ContentScale.Crop
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(
                                        Brush.verticalGradient(
                                            colors = listOf(
                                                MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                                                MaterialTheme.colorScheme.secondary.copy(alpha = 0.1f)
                                            )
                                        )
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MusicNote,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(48.dp)
                                )
                            }
                        }
                    }

                    // КНОПКИ УПРАВЛЕНИЯ (компактный ряд)
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = onNavigateToVolumeControl,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                                contentDescription = stringResource(R.string.player_volume),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }

                        IconButton(
                            onClick = { playPreviousTrack() },
                            enabled = hasPrevious,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.SkipPrevious,
                                contentDescription = stringResource(R.string.player_previous_track),
                                tint = if (hasPrevious) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
                            )
                        }

                        Button(
                            onClick = { handlePlayPause() },
                            modifier = Modifier.size(52.dp),
                            shape = CircleShape,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.primary,
                                contentColor = Color.White
                            ),
                            enabled = !isProcessingAction && currentAudioFile != null
                        ) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (isPlaying) stringResource(R.string.player_pause)
                                else stringResource(R.string.player_play),
                                modifier = Modifier.size(28.dp)
                            )
                        }

                        IconButton(
                            onClick = { playNextTrack() },
                            enabled = hasNext,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.SkipNext,
                                contentDescription = stringResource(R.string.player_next_track),
                                tint = if (hasNext) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
                            )
                        }

                        // Кнопка тестирования декодирования (новая)
                        IconButton(
                            onClick = {
                                currentAudioFile?.let {
                                    logDebug("Testing decoding for: ${it.name}")
                                    Toast.makeText(context, testingMessage, Toast.LENGTH_SHORT).show()
                                    onNavigateToTestAudio(it)
                                }
                            },
                            enabled = currentAudioFile != null,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                painter = painterResource(R.drawable.ic_test), // Используйте свою иконку
                                contentDescription = stringResource(R.string.player_test_decode),
                                tint = if (currentAudioFile != null)
                                    MaterialTheme.colorScheme.tertiary
                                else
                                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
                            )
                        }

                        IconButton(
                            onClick = {
                                Toast.makeText(context, equalizerMessage, Toast.LENGTH_SHORT).show()
                            },
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Equalizer,
                                contentDescription = stringResource(R.string.player_equalizer),
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }

                // ПРАВАЯ ЧАСТЬ - ИНФОРМАЦИЯ И ПРОГРЕСС
                Column(
                    modifier = Modifier
                        .weight(0.55f)
                        .fillMaxHeight()
                        .padding(vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)
                ) {
                    // НАЗВАНИЕ ТРЕКА (с фиксированной высотой)
                    Column(
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = audioMetadata?.title ?: currentAudioFile?.name ?: stringResource(R.string.player_no_track),
                            style = MaterialTheme.typography.titleLarge.copy(fontSize = 20.sp),
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth()
                        )

                        if (trackList.isNotEmpty()) {
                            Text(
                                text = stringResource(R.string.player_track_counter, currentIndex + 1, trackList.size),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }
                    }

                    // ИНФОРМАЦИЯ ОБ ИСПОЛНИТЕЛЕ И АЛЬБОМЕ
                    if (audioMetadata?.artist != null || audioMetadata?.album != null) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            if (audioMetadata!!.artist != null) {
                                Text(
                                    text = audioMetadata!!.artist!!,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.9f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            if (audioMetadata!!.album != null) {
                                Text(
                                    text = audioMetadata!!.album!!,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    } else {
                        Spacer(modifier = Modifier.height(8.dp))
                    }

                    // ПРОГРЕСС ВОСПРОИЗВЕДЕНИЯ
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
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
                            },
                            modifier = Modifier.fillMaxWidth()
                        )

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            val currentTimeMs = if (progress.isNaN()) 0L else (progress * totalDuration).toLong()
                            Text(
                                text = formatTime(currentTimeMs / 1000),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                            )
                            Text(
                                text = formatTime(totalDuration / 1000),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                            )
                        }
                    }

                    // ФОРМАТ АУДИО
                    if (audioMetadata != null) {
                        Box(
                            modifier = Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.CenterStart
                        ) {
                            val rateText = when {
                                audioMetadata!!.sampleRate >= 1000000 -> "${audioMetadata!!.sampleRate / 1000000f} MHz"
                                audioMetadata!!.sampleRate >= 1000 -> "${audioMetadata!!.sampleRate / 1000} kHz"
                                else -> "${audioMetadata!!.sampleRate} Hz"
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MusicNote,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(
                                    text = "${audioMetadata!!.bitsPerSample} bit • $rateText • ${channelText(audioMetadata!!.channels)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                                )
                            }
                        }
                    }
                }
            }
        } else {
            // Вертикальный макет (портретный) - без изменений
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingSize),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(20.dp)
            ) {
                // Название трека и счетчик (фиксированная высота)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(60.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Text(
                        text = audioMetadata?.title ?: currentAudioFile?.name ?: stringResource(R.string.player_no_track),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center
                    )

                    if (trackList.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = stringResource(R.string.player_track_counter, currentIndex + 1, trackList.size),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                        )
                    }
                }

                // Обложка с информацией (занимает максимально доступное пространство)
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(horizontal = paddingSize),
                    contentAlignment = Alignment.Center
                ) {
                    CoverWithInfo(
                        coverBitmap = coverBitmap,
                        coverSize = coverSize,
                        audioMetadata = audioMetadata,
                        currentAudioFile = currentAudioFile,
                        isLoadingMetadata = isLoadingMetadata,
                        showInfoOverlay = true
                    )
                }

                // Прогресс воспроизведения (фиксированная высота)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(80.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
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
                                    logError("Vertical slider seek error", e)
                                }
                                isSeeking = false
                            }
                        }
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        val currentTimeMs = if (progress.isNaN()) 0L else (progress * totalDuration).toLong()
                        Text(
                            text = formatTime(currentTimeMs / 1000),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                        )
                        Text(
                            text = formatTime(totalDuration / 1000),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                        )
                    }
                }

                // Основные кнопки управления (фиксированная высота)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(80.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Кнопка предыдущего трека
                    IconButton(
                        onClick = { playPreviousTrack() },
                        enabled = trackList.isNotEmpty() && currentIndex > 0,
                        modifier = Modifier.size(largeButtonSize)
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipPrevious,
                            contentDescription = stringResource(R.string.player_previous_track),
                            tint = if (trackList.isNotEmpty() && currentIndex > 0)
                                MaterialTheme.colorScheme.primary
                            else
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
                        )
                    }

                    // Основная кнопка Play/Pause
                    Button(
                        onClick = { handlePlayPause() },
                        modifier = Modifier.size(largeButtonSize * 1.2f),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = Color.White
                        ),
                        enabled = !isProcessingAction && currentAudioFile != null
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (isPlaying)
                                stringResource(R.string.player_pause)
                            else
                                stringResource(R.string.player_play),
                            modifier = Modifier.size(largeButtonSize * 0.6f)
                        )
                    }

                    // Кнопка следующего трека
                    IconButton(
                        onClick = { playNextTrack() },
                        enabled = trackList.isNotEmpty() && currentIndex < trackList.size - 1,
                        modifier = Modifier.size(largeButtonSize)
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipNext,
                            contentDescription = stringResource(R.string.player_next_track),
                            tint = if (trackList.isNotEmpty() && currentIndex < trackList.size - 1)
                                MaterialTheme.colorScheme.primary
                            else
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
                        )
                    }
                }

                // Дополнительные кнопки и информация (фиксированная высота)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(80.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Кнопка громкости
                    IconButton(
                        onClick = onNavigateToVolumeControl,
                        modifier = Modifier.size(smallButtonSize * 1.5f)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.VolumeUp,
                            contentDescription = stringResource(R.string.player_volume),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }

                    // Информация о формате
                    FormatInfo(
                        audioMetadata = audioMetadata,
                        isLoadingMetadata = isLoadingMetadata,
                        modifier = Modifier.weight(1f)
                    )


                    // Кнопка тестирования декодирования (новая)
                    IconButton(
                        onClick = {
                            currentAudioFile?.let {
                                logDebug("Testing decoding for: ${it.name}")
                                Toast.makeText(context, testingMessage, Toast.LENGTH_SHORT).show()
                                onNavigateToTestAudio(it)
                            }
                        },
                        enabled = currentAudioFile != null,
                        modifier = Modifier.size(smallButtonSize * 1.3f)
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_test), // Используйте свою иконку
                            contentDescription = stringResource(R.string.player_test_decode),
                            tint = if (currentAudioFile != null)
                                MaterialTheme.colorScheme.tertiary
                            else
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
                        )
                    }


                    // Кнопка эквалайзера
                    IconButton(
                        onClick = {
                            logDebug("Equalizer button clicked")
                            Toast.makeText(context,
                                equalizerMessage,
                                Toast.LENGTH_SHORT
                            ).show()
                        },
                        modifier = Modifier.size(smallButtonSize * 1.5f)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Equalizer,
                            contentDescription = stringResource(R.string.player_equalizer),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CoverWithInfo(
    coverBitmap: android.graphics.Bitmap?,
    coverSize: Dp,
    audioMetadata: AudioMetadataEntity?,
    currentAudioFile: AudioFile?,
    isLoadingMetadata: Boolean,
    showInfoOverlay: Boolean = false
) {
    Box(
        modifier = Modifier
            .size(coverSize)
            .clip(RoundedCornerShape(16.dp)),
        contentAlignment = Alignment.Center
    ) {
        // Условный фон с помощью Box вместо Modifier.background
        if (coverBitmap == null) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.2f),
                                MaterialTheme.colorScheme.secondary.copy(alpha = 0.1f)
                            )
                        ),
                        RoundedCornerShape(16.dp)
                    )
            )
        }

        if (coverBitmap != null) {
            Image(
                bitmap = coverBitmap.asImageBitmap(),
                contentDescription = stringResource(R.string.player_album_cover),
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )

            if (showInfoOverlay && (audioMetadata?.artist != null || audioMetadata?.album != null)) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawWithCache {
                            val gradient = Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f)),
                                startY = size.height * 0.6f,
                                endY = size.height
                            )
                            onDrawWithContent {
                                drawContent()
                                drawRect(gradient)
                            }
                        }
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.BottomStart)
                        .padding(16.dp),
                    verticalArrangement = Arrangement.Bottom
                ) {
                    if (audioMetadata?.artist != null) {
                        Text(
                            text = audioMetadata.artist!!,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (audioMetadata?.album != null) {
                        Text(
                            text = audioMetadata.album!!,
                            fontSize = 12.sp,
                            color = Color.White.copy(alpha = 0.8f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        } else {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Круг с иконкой музыки
                Box(
                    modifier = Modifier
                        .size(coverSize * 0.4f)
                        .clip(CircleShape)
                        .background(
                            Brush.radialGradient(
                                colors = listOf(
                                    MaterialTheme.colorScheme.primary,
                                    MaterialTheme.colorScheme.secondary
                                )
                            )
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.MusicNote,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(coverSize * 0.2f)
                    )
                }

                // Формат файла
                Text(
                    text = currentAudioFile?.extension?.uppercase() ?: "N/A",
                    fontSize = (coverSize.value * 0.05).sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )

                // Информация об авторе и альбоме (если есть)
                if (!isLoadingMetadata) {
                    if (audioMetadata?.artist != null) {
                        Text(
                            text = audioMetadata.artist!!,
                            fontSize = (coverSize.value * 0.035).sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }

                    if (audioMetadata?.album != null) {
                        Text(
                            text = audioMetadata.album!!,
                            fontSize = (coverSize.value * 0.03).sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }

        // Индикатор воспроизведения (только если трек загружен)
        if (currentAudioFile != null) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(12.dp)
            ) {
                // Простой кружок вместо Canvas для индикатора
                Box(
                    modifier = Modifier
                        .size(10.dp)
                        .clip(CircleShape)
                        .background(
                            color = MaterialTheme.colorScheme.primary,
                            shape = CircleShape
                        )
/*                        .border(
                            width = 2.dp,
                            color = Color.White,
                            shape = CircleShape
                        )*/
                )
            }
        }
    }
}



@Composable
fun FormatInfo(
    audioMetadata: AudioMetadataEntity?,
    isLoadingMetadata: Boolean,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier,
        contentAlignment = Alignment.Center
    ) {
        if (audioMetadata != null) {
            val rateText = when {
                audioMetadata.sampleRate >= 1000000 -> "${audioMetadata.sampleRate / 1000000f} MHz"
                audioMetadata.sampleRate >= 1000 -> "${audioMetadata.sampleRate / 1000} kHz"
                else -> "${audioMetadata.sampleRate} Hz"
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                // Иконка формата
                Icon(
                    imageVector = Icons.Default.MusicNote,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                    modifier = Modifier.size(12.dp)
                )

                Spacer(modifier = Modifier.width(6.dp))

                // Компактный текст формата
                Text(
                    text = "${audioMetadata.bitsPerSample} bit • $rateText • ${channelText(audioMetadata.channels)}",
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        } else if (isLoadingMetadata) {
            CircularProgressIndicator(
                modifier = Modifier.size(12.dp),
                strokeWidth = 1.5.dp
            )
        }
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