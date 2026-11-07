package com.dxrkfuture.usbhuskplayer

import android.annotation.SuppressLint
import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dxrkfuture.usbhuskplayer.Utils.AppDatabase
import com.dxrkfuture.usbhuskplayer.Utils.AudioMetadataEntity
import com.dxrkfuture.usbhuskplayer.Utils.ImageUtils
import com.dxrkfuture.usbhuskplayer.Utils.PlayerController
import com.dxrkfuture.usbhuskplayer.Utils.logError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ─── Mini Player (Lotus floating card) ───────────────────────────────────────

@Composable
fun MiniPlayer(
    deviceId: String,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val currentTrack by PlayerController.currentTrack.collectAsState()
    val isPlaying by PlayerController.isPlaying.collectAsState()
    val scope = rememberCoroutineScope()
    val onExpandState by rememberUpdatedState(onExpand)

    if (currentTrack == null) return

    val track = currentTrack!!
    var cover by remember(track.path) { mutableStateOf<android.graphics.Bitmap?>(null) }

    LaunchedEffect(track.path) {
        cover = withContext(Dispatchers.IO) {
            ImageUtils.getCoverThumbnail(context, track.path, track.metadata["coverPath"])
        }
    }

    // Floating card over list — no full-width bar behind it
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .clickable(onClick = onExpand)
            // Свайп вверх по мини-плееру → развернуть
            .pointerInput(Unit) {
                val threshold = 40.dp.toPx()
                var total = 0f
                detectVerticalDragGestures(
                    onDragStart = { total = 0f },
                    onDragEnd = {
                        if (total < -threshold) onExpandState()
                        total = 0f
                    },
                    onDragCancel = { total = 0f },
                    onVerticalDrag = { change, amount ->
                        change.consume()
                        total += amount
                    }
                )
            },
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.92f),
        tonalElevation = 0.dp,
        shadowElevation = 2.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center
            ) {
                if (cover != null) {
                    Image(
                        cover!!.asImageBitmap(),
                        null,
                        Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Icon(
                        Icons.Default.MusicNote,
                        null,
                        Modifier.size(22.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(Modifier.weight(1f)) {
                Text(
                    track.name,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    track.metadata["artist"] ?: "Неизвестный",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }

            IconButton(
                onClick = {
                    scope.launch {
                        try {
                            PlayerController.togglePlayPause(deviceId, context)
                        } catch (e: Exception) {
                            logError("toggle error", e)
                        }
                    }
                },
                modifier = Modifier.size(44.dp)
            ) {
                Icon(
                    if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    if (isPlaying) "Пауза" else "Воспроизвести",
                    modifier = Modifier.size(28.dp),
                    tint = MaterialTheme.colorScheme.onSurface
                )
            }

            IconButton(
                onClick = {
                    scope.launch {
                        try {
                            PlayerController.playNext(deviceId, context)
                        } catch (e: Exception) {
                            logError("next error", e)
                        }
                    }
                },
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    Icons.Default.SkipNext,
                    "Следующий",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

// ─── Expanded Player (Lotus clean full player) ───────────────────────────────

@SuppressLint("DefaultLocale")
@Composable
fun ExpandedPlayer(
    deviceId: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }
    val currentTrack by PlayerController.currentTrack.collectAsState()
    val isPlaying by PlayerController.isPlaying.collectAsState()
    val scope = rememberCoroutineScope()
    val config = LocalConfiguration.current
    val isLandscape = config.screenWidthDp > config.screenHeightDp

    var cover by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var metadata by remember { mutableStateOf<AudioMetadataEntity?>(null) }
    var showMenu by remember { mutableStateOf(false) }
    var showMetadata by remember { mutableStateOf(false) }
    var showPath by remember { mutableStateOf(false) }
    val dragOffset = remember { Animatable(0f) }

    val track = currentTrack ?: run {
        onDismiss()
        return
    }

    LaunchedEffect(track.path) {
        withContext(Dispatchers.IO) {
            metadata = db.audioMetadataDao().getMetadata(track.path)
            cover = ImageUtils.getCoverForPlayer(context, track.path, track.metadata["coverPath"])
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { translationY = dragOffset.value }
            .background(MaterialTheme.colorScheme.surface)
            // Свайп вниз: экран едет за пальцем, отпустили далеко — сворачиваем
            .pointerInput(Unit) {
                val dismissThreshold = 120.dp.toPx()
                detectVerticalDragGestures(
                    onDragEnd = {
                        if (dragOffset.value > dismissThreshold) {
                            // уезжающую вниз анимацию доигрывает AnimatedVisibility снаружи
                            onDismiss()
                        } else {
                            scope.launch { dragOffset.animateTo(0f, tween(150)) }
                        }
                    },
                    onDragCancel = { scope.launch { dragOffset.animateTo(0f, tween(150)) } },
                    onVerticalDrag = { change, amount ->
                        change.consume()
                        scope.launch {
                            dragOffset.snapTo((dragOffset.value + amount).coerceAtLeast(0f))
                        }
                    }
                )
            }
    ) {
        // Top bar: "свернуть" по центру, меню справа
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.align(Alignment.Center)
            ) {
                Icon(Icons.Default.KeyboardArrowDown, "Свернуть", Modifier.size(32.dp))
            }
            Box(Modifier.align(Alignment.CenterEnd)) {
                IconButton(onClick = { showMenu = !showMenu }) {
                    Icon(Icons.Default.MoreVert, "Меню")
                }
                DropdownMenu(expanded = showMenu, onDismissRequest = { showMenu = false }) {
                    DropdownMenuItem(
                        text = { Text("Подробнее") },
                        onClick = {
                            showMenu = false
                            showMetadata = true
                        },
                        leadingIcon = { Icon(Icons.Default.Info, null) }
                    )
                    DropdownMenuItem(
                        text = { Text("Удалить", color = MaterialTheme.colorScheme.error) },
                        onClick = {
                            showMenu = false
                            // TODO: реальное удаление (файл + запись в БД + очередь)
                            Toast.makeText(context, "Удаление пока не реализовано", Toast.LENGTH_SHORT).show()
                        },
                        leadingIcon = {
                            Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error)
                        }
                    )
                }
            }
        }

        if (isLandscape) {
            Row(
                Modifier
                    .fillMaxSize()
                    .padding(start = 24.dp, end = 24.dp, top = 44.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CoverBlock(cover, Modifier
                    .fillMaxHeight(0.95f)
                    .aspectRatio(1f)
                    .clip(RoundedCornerShape(16.dp)))
                Spacer(Modifier.width(32.dp))
                Column(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.Center
                ) {
                    TitleBlock(track.name, track.metadata["artist"] ?: "Неизвестный")
                    Spacer(Modifier.height(20.dp))
                    PlaybackSeekBar(showTimeLabels = true, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(16.dp))
                    TransportRow(
                        isPlaying = isPlaying,
                        onPrev = {
                            scope.launch {
                                try { PlayerController.playPrevious(deviceId, context) }
                                catch (e: Exception) { logError("prev", e) }
                            }
                        },
                        onToggle = {
                            scope.launch {
                                try { PlayerController.togglePlayPause(deviceId, context) }
                                catch (e: Exception) { logError("toggle", e) }
                            }
                        },
                        onNext = {
                            scope.launch {
                                try { PlayerController.playNext(deviceId, context) }
                                catch (e: Exception) { logError("next", e) }
                            }
                        }
                    )
                    Spacer(Modifier.height(12.dp))
                    AudioSpecLine(
                        track = track,
                        metadata = metadata,
                        isPlaying = isPlaying,
                        onOpenPath = { showPath = true },
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    )
                }
            }
        } else {
            // Обложка подстраивается под высоту области, чтобы всё влезало без скролла
            val coverSide = minOf(maxWidth - 56.dp, 360.dp, maxHeight - 390.dp)
                .coerceAtLeast(140.dp)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Spacer(Modifier.height(48.dp))

                CoverBlock(
                    cover,
                    Modifier
                        .size(coverSide)
                        .clip(RoundedCornerShape(20.dp))
                )

                Spacer(Modifier.height(28.dp))

                TitleBlock(track.name, track.metadata["artist"] ?: "Неизвестный")

                Spacer(Modifier.height(24.dp))

                PlaybackSeekBar(
                    showTimeLabels = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Spacer(Modifier.height(20.dp))

                TransportRow(
                    isPlaying = isPlaying,
                    onPrev = {
                        scope.launch {
                            try { PlayerController.playPrevious(deviceId, context) }
                            catch (e: Exception) { logError("prev", e) }
                        }
                    },
                    onToggle = {
                        scope.launch {
                            try { PlayerController.togglePlayPause(deviceId, context) }
                            catch (e: Exception) { logError("toggle", e) }
                        }
                    },
                    onNext = {
                        scope.launch {
                            try { PlayerController.playNext(deviceId, context) }
                            catch (e: Exception) { logError("next", e) }
                        }
                    }
                )

                Spacer(Modifier.height(20.dp))

                AudioSpecLine(
                    track = track,
                    metadata = metadata,
                    isPlaying = isPlaying,
                    onOpenPath = { showPath = true }
                )
            }
        }
    }

    if (showMetadata && metadata != null) {
        MetadataDialog(meta = metadata!!, onDismiss = { showMetadata = false })
    }

    if (showPath) {
        SignalPathDialog(
            track = track,
            metadata = metadata,
            deviceId = deviceId,
            isPlaying = isPlaying,
            onDismiss = { showPath = false }
        )
    }
}

@Composable
private fun CoverBlock(cover: android.graphics.Bitmap?, modifier: Modifier) {
    Box(
        modifier = modifier.background(MaterialTheme.colorScheme.surfaceContainerHighest),
        contentAlignment = Alignment.Center
    ) {
        if (cover != null) {
            Image(
                cover.asImageBitmap(),
                null,
                Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
        } else {
            Icon(
                Icons.Default.MusicNote,
                null,
                Modifier.size(72.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)
            )
        }
    }
}

@Composable
private fun TitleBlock(title: String, artist: String) {
    Column(
        Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            title,
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Spacer(Modifier.height(4.dp))
        Text(
            artist,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun TransportRow(
    isPlaying: Boolean,
    onPrev: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = onPrev,
            enabled = PlayerController.hasPrev(),
            modifier = Modifier.size(56.dp)
        ) {
            Icon(
                Icons.Default.SkipPrevious,
                "Предыдущий",
                Modifier.size(36.dp),
                tint = if (PlayerController.hasPrev())
                    MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
            )
        }

        FilledIconButton(
            onClick = onToggle,
            modifier = Modifier.size(72.dp),
            shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
            )
        ) {
            Icon(
                if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                if (isPlaying) "Пауза" else "Воспроизвести",
                modifier = Modifier.size(36.dp)
            )
        }

        IconButton(
            onClick = onNext,
            enabled = PlayerController.hasNext(),
            modifier = Modifier.size(56.dp)
        ) {
            Icon(
                Icons.Default.SkipNext,
                "Следующий",
                Modifier.size(36.dp),
                tint = if (PlayerController.hasNext())
                    MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
            )
        }
    }
}

@Composable
private fun MetadataDialog(meta: AudioMetadataEntity, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Метаданные") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                MetaRow("Частота", formatSampleRate(meta.sampleRate))
                MetaRow("Битность", "${meta.bitsPerSample} бит")
                MetaRow("Каналы", "${meta.channels}")
                MetaRow("Кодек", meta.codec ?: "—")
                MetaRow("Формат", meta.format)
                meta.bitRate.takeIf { it > 0 }?.let { MetaRow("Битрейт", "${it / 1000} кбит/с") }
                meta.artist?.let { MetaRow("Исполнитель", it) }
                meta.album?.let { MetaRow("Альбом", it) }
                meta.year.takeIf { it > 0 }?.let { MetaRow("Год", "$it") }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("ОК") }
        }
    )
}

@Composable
private fun MetaRow(label: String, value: String) {
    Row(
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            value,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium
        )
    }
}