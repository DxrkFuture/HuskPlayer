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
import java.util.concurrent.TimeUnit

// ─── Mini Player ─────────────────────────────────────────────────────────────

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

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onExpand),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        tonalElevation = 0.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(8.dp))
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
                        Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                    )
                }
            }

            Spacer(Modifier.width(12.dp))

            Column(Modifier.weight(1f)) {
                Text(
                    track.name,
                    style = MaterialTheme.typography.bodyMedium,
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
                            PlayerController.playPrevious(deviceId, context)
                        } catch (e: Exception) {
                            logError("prev error", e)
                        }
                    }
                },
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    Icons.Default.SkipPrevious,
                    "Предыдущий",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            FilledIconButton(
                onClick = {
                    scope.launch {
                        try {
                            PlayerController.togglePlayPause(deviceId, context)
                        } catch (e: Exception) {
                            logError("toggle error", e)
                        }
                    }
                },
                modifier = Modifier.size(44.dp),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                )
            ) {
                Icon(
                    if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                    if (isPlaying) "Пауза" else "Воспроизвести",
                    modifier = Modifier.size(24.dp)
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

// ─── Expanded Player ─────────────────────────────────────────────────────────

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
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .navigationBarsPadding()
                    .statusBarsPadding()
                    .padding(horizontal = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Spacer(Modifier.height(12.dp))

                // Handle
                Box(
                    Modifier
                        .size(36.dp, 4.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f))
                )

                Spacer(Modifier.height(20.dp))

                // Cover
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .aspectRatio(1f)
                        .clip(RoundedCornerShape(20.dp))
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
                            Modifier.size(72.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.25f)
                        )
                    }
                }

                Spacer(Modifier.height(24.dp))

                // Title + menu
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.Top
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            track.name,
                            style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            track.metadata["artist"] ?: "Неизвестный",
                            style = MaterialTheme.typography.bodyLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                    Box {
                        IconButton(onClick = { showMenu = !showMenu }) {
                            Icon(Icons.Default.MoreVert, "Меню")
                        }
                        DropdownMenu(
                            expanded = showMenu,
                            onDismissRequest = { showMenu = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("Подробнее") },
                                onClick = {
                                    showMenu = false
                                    showMetadata = true
                                },
                                leadingIcon = { Icon(Icons.Default.Info, null) }
                            )
                            DropdownMenuItem(
                                text = { Text("Эквалайзер") },
                                onClick = { showMenu = false },
                                leadingIcon = { Icon(Icons.Default.Equalizer, null) }
                            )
                        }
                    }
                }

                Spacer(Modifier.height(20.dp))

                PlaybackSeekBar(
                    showTimeLabels = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp)
                )

                Spacer(Modifier.height(16.dp))

                // Controls
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = {
                            scope.launch {
                                try {
                                    PlayerController.playPrevious(deviceId, context)
                                } catch (e: Exception) {
                                    logError("prev", e)
                                }
                            }
                        },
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
                        onClick = {
                            scope.launch {
                                try {
                                    PlayerController.togglePlayPause(deviceId, context)
                                } catch (e: Exception) {
                                    logError("toggle", e)
                                }
                            }
                        },
                        modifier = Modifier.size(72.dp),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.primary,
                            contentColor = MaterialTheme.colorScheme.onPrimary
                        )
                    ) {
                        Icon(
                            if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            if (isPlaying) "Пауза" else "Воспроизвести",
                            modifier = Modifier.size(36.dp)
                        )
                    }

                    IconButton(
                        onClick = {
                            scope.launch {
                                try {
                                    PlayerController.playNext(deviceId, context)
                                } catch (e: Exception) {
                                    logError("next", e)
                                }
                            }
                        },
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

                Spacer(Modifier.height(28.dp))

                // Secondary actions
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterHorizontally)
                ) {
                    OutlinedButton(
                        onClick = {},
                        shape = RoundedCornerShape(20.dp)
                    ) {
                        Icon(Icons.Default.QueueMusic, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Очередь")
                    }
                    OutlinedButton(
                        onClick = {},
                        shape = RoundedCornerShape(20.dp)
                    ) {
                        Icon(Icons.Default.Lyrics, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Текст")
                    }
                }
            }
        }
    }

    if (showMetadata && metadata != null) {
        MetadataDialog(meta = metadata!!, onDismiss = { showMetadata = false })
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

@SuppressLint("DefaultLocale")
private fun formatMs(ms: Long): String {
    val min = TimeUnit.MILLISECONDS.toMinutes(ms)
    val sec = TimeUnit.MILLISECONDS.toSeconds(ms) % 60
    return "%d:%02d".format(min, sec)
}