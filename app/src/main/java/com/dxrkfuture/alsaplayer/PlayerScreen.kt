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

private const val TAG = "PlayerScreen"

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

    // состояние для восстановленного аудиофайла
    var restoredAudioFile by remember { mutableStateOf<AudioFile?>(null) }

    val configuration = LocalConfiguration.current
    val orientation = configuration.orientation
    val coverSize: Dp = if (orientation == Configuration.ORIENTATION_LANDSCAPE) 180.dp else 250.dp

    DisposableEffect(Unit) {
        onDispose {
            isActive = false
        }
    }

    BackHandler {
        onBack()
    }

    // Восстановление состояния при запуске
    LaunchedEffect(Unit) {
        if (audioFile == null) {
            // Пытаемся восстановить из базы данных
            val playbackState = withContext(Dispatchers.IO) {
                db.playbackStateDao().getState()
            }

            playbackState?.currentFilePath?.let { path ->
                val file = File(path)
                if (file.exists()) {
                    restoredAudioFile = AudioFile(
                        name = file.nameWithoutExtension,
                        path = path,
                        extension = file.extension,
                        lastModified = file.lastModified()
                    )
                }
            }
        }
    }

    val currentAudioFile = audioFile ?: restoredAudioFile

    LaunchedEffect(currentAudioFile) {
        if (currentAudioFile != null) {
            isLoadingMetadata = true
            metadataError = null
            try {
                audioMetadata = withContext(Dispatchers.IO) {
                    db.audioMetadataDao().getMetadata(currentAudioFile.path)
                }
                audioMetadata?.duration?.let {
                    totalDuration = it
                }

                // Check if this file is currently playing
                val currentState = AlsaUtils.getPlaybackState()
                if (currentState?.currentFilePath == currentAudioFile.path) {
                    progress =
                        (currentState.playbackPosition.toFloat() / totalDuration).coerceIn(0f, 1f)
                } else {
                    progress = 0f
                }
            } catch (e: Exception) {
                metadataError = "Ошибка загрузки метаданных: ${e.message}"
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

    LaunchedEffect(isPlaying) {
        if (isPlaying && currentAudioFile != null && !isSeeking && totalDuration > 0 && isActive) {
            try {
                while (isPlaying && !isSeeking && totalDuration > 0 && isActive) {
                    delay(1000)
                    val currentState = AlsaUtils.getPlaybackState()
                    if (currentState?.currentFilePath == currentAudioFile.path) {
                        progress =
                            (currentState.playbackPosition.toFloat() / totalDuration).coerceIn(
                                0f,
                                1f
                            )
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
                            currentAudioFile,
                            currentDevice,
                            newPositionMs,
                            context
                        )

                        withContext(Dispatchers.Main) {
                            if (success) {
                                progress =
                                    (newPositionMs.toFloat() / totalDuration).coerceIn(0f, 1f)
                            } else {
                                Toast.makeText(context, "Ошибка перемотки", Toast.LENGTH_SHORT)
                                    .show()
                            }
                        }
                    } else {
                        // Если не нужно воспроизводить, просто сохраняем позицию
                        AlsaUtils.savePlaybackState(
                            currentAudioFile.path,
                            newPositionMs,
                            false
                        )
                        withContext(Dispatchers.Main) {
                            progress = (newPositionMs.toFloat() / totalDuration).coerceIn(0f, 1f)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Seek error", e)
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Ошибка перемотки: ${e.message}", Toast.LENGTH_SHORT)
                        .show()
                }
            }
        }
    }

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
                        Log.d(TAG, "Starting playback for: ${currentAudioFile.path}")
                        val savedState = AlsaUtils.getPlaybackState()
                        val startPosition =
                            if (savedState?.currentFilePath == currentAudioFile.path) {
                                savedState.playbackPosition
                            } else {
                                0L
                            }

                        val success = withContext(Dispatchers.IO) {
                            AlsaUtils.playAudioFile(
                                currentAudioFile,
                                currentDevice,
                                startPosition,
                                context
                            )
                        }

                        if (!success) {
                            Toast.makeText(
                                context,
                                "Ошибка воспроизведения",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    } else {
                        Toast.makeText(context, "Выберите трек", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error in handlePlayPause", e)
                if (e !is CancellationException) {
                    Toast.makeText(context, "Ошибка: ${e.message}", Toast.LENGTH_SHORT).show()
                }
            } finally {
                isProcessingAction = false
            }
        }
    }

    Box(
        modifier = modifier.fillMaxSize()
    ) {
        if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
            // Горизонтальный макет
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
                                contentDescription = "Громкость",
                                modifier = Modifier.size(36.dp),
                                tint = MaterialTheme.colorScheme.onSurface
                            )
                        }

                        // Информация о формате
                        FormatInfo(audioMetadata, isLoadingMetadata)

                        IconButton(
                            onClick = {
                                Toast.makeText(context, "Потом придумаю", Toast.LENGTH_SHORT).show()
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Default.Equalizer,
                                contentDescription = "Эквалайзер",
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
                            text = currentAudioFile?.name ?: "Нет трека",
                            fontWeight = FontWeight.Bold,
                            fontSize = 20.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    // Полоса прокрутки
                    Slider(
                        value = progress,
                        onValueChange = { newValue ->
                            isSeeking = true
                            progress = newValue
                        },
                        onValueChangeFinished = {
                            val newPositionMs = (progress * totalDuration).toLong()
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
                        Text(text = formatTime(((progress * totalDuration / 1000f).toLong())))
                        Text(text = formatTime((totalDuration / 1000f).toLong()))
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
                            onClick = {
                                Toast.makeText(context, "Потом придумаю", Toast.LENGTH_SHORT).show()
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Default.SkipPrevious,
                                contentDescription = "Предыдущий трек",
                                modifier = Modifier.size(36.dp),
                                tint = MaterialTheme.colorScheme.onSurface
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
                            enabled = !isProcessingAction
                        ) {
                            Icon(
                                imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                contentDescription = if (isPlaying) "Пауза" else "Играть",
                                modifier = Modifier.size(36.dp)
                            )
                        }

                        // Кнопка следующего трека
                        IconButton(
                            onClick = {
                                Toast.makeText(context, "Потом придумаю", Toast.LENGTH_SHORT).show()
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Default.SkipNext,
                                contentDescription = "Следующий трек",
                                modifier = Modifier.size(36.dp),
                                tint = MaterialTheme.colorScheme.onSurface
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
                        text = audioMetadata?.title ?: currentAudioFile?.name ?: "Нет трека",
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.fillMaxWidth(),
                        color = MaterialTheme.colorScheme.onSurface,
                        textAlign = TextAlign.Center
                    )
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
                    value = progress,
                    onValueChange = { newValue ->
                        isSeeking = true
                        progress = newValue
                    },
                    onValueChangeFinished = {
                        val newPositionMs = (progress * totalDuration).toLong()
                        scope.launch {
                            try {
                                if (currentAudioFile != null) {
                                    AlsaUtils.savePlaybackState(
                                        currentAudioFile.path,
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
                    Text(
                        text = formatTime((progress * totalDuration / 1000f).toLong()),
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                    )
                    Text(
                        text = formatTime((totalDuration / 1000f).toLong()),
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
                        onClick = {
                            Toast.makeText(context, "Потом придумаю", Toast.LENGTH_SHORT).show()
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipPrevious,
                            contentDescription = "Предыдущий трек",
                            modifier = Modifier.size(36.dp),
                            tint = MaterialTheme.colorScheme.onSurface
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
                        enabled = !isProcessingAction
                    ) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (isPlaying) "Пауза" else "Играть",
                            modifier = Modifier.size(36.dp)
                        )
                    }

                    // Кнопка следующего трека
                    IconButton(
                        onClick = {
                            Toast.makeText(context, "Потом придумаю", Toast.LENGTH_SHORT).show()
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Default.SkipNext,
                            contentDescription = "Следующий трек",
                            modifier = Modifier.size(36.dp),
                            tint = MaterialTheme.colorScheme.onSurface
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
                            contentDescription = "Громкость",
                            modifier = Modifier.size(36.dp),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    // Информация о формате
                    FormatInfo(audioMetadata, isLoadingMetadata)

                    // Кнопка эквалайзера
                    IconButton(
                        onClick = {
                            Toast.makeText(context, "Потом придумаю", Toast.LENGTH_SHORT).show()
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Default.Equalizer,
                            contentDescription = "Эквалайзер",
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

// Функции formatTime и channelText остаются без изменений

// Функция для форматирования времени в MM:SS
@SuppressLint("DefaultLocale")
private fun formatTime(seconds: Long): String {
    val totalSeconds = seconds.toInt()
    val minutes = totalSeconds / 60
    val remainingSeconds = totalSeconds % 60
    return String.format("%02d:%02d", minutes, remainingSeconds)
}

// Функция для правильного склонения слова "канал"
private fun channelText(channels: Int): String {
    return when (channels) {
        1 -> "моно"
        2 -> "стерео"
        else -> {
            if (channels % 10 == 1 && channels % 100 != 11) "$channels канал"
            else if (channels % 10 in 2..4 && channels % 100 !in 12..14) "$channels канала"
            else "$channels каналов"
        }
    }
}