package com.dxrkfuture.usbhuskplayer

import android.annotation.SuppressLint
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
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
            .clickable(onClick = onExpand),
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

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false
        )
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.surface)
                .pointerInput(Unit) {
                    detectVerticalDragGestures { _, dragAmount ->
                        if (dragAmount > 80f) onDismiss()
                    }
                }
                .statusBarsPadding()
                .navigationBarsPadding()
        ) {
            // Top bar
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Default.KeyboardArrowDown, "Свернуть")
                }
                Spacer(Modifier.weight(1f))
                Box {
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
                    }
                }
            }

            if (isLandscape) {
                Row(
                    Modifier
                        .fillMaxSize()
                        .padding(horizontal = 24.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    CoverBlock(cover, Modifier
                        .fillMaxHeight(0.85f)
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
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(horizontal = 28.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Spacer(Modifier.height(48.dp))

                    CoverBlock(
                        cover,
                        Modifier
                            .fillMaxWidth()
                            .aspectRatio(1f)
                            .widthIn(max = 360.dp)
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
                }
            }
        }
    }

    if (showMetadata && metadata != null) {
        MetadataDialog(meta = metadata!!, onDismiss = { showMetadata = false })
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
                MetaRow(
                    "Частота",
                    when {
                        meta.sampleRate >= 1000 -> "${meta.sampleRate / 1000} кГц"
                        else -> "${meta.sampleRate} Гц"
                    }
                )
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