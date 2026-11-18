package com.dxrkfuture.usbhuskplayer

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dxrkfuture.usbhuskplayer.Utils.AppDatabase
import com.dxrkfuture.usbhuskplayer.Utils.AudioMetadataEntity
import com.dxrkfuture.usbhuskplayer.Utils.GlobalUtils
import com.dxrkfuture.usbhuskplayer.Utils.ImageUtils
import com.dxrkfuture.usbhuskplayer.Utils.PlayerController
import com.dxrkfuture.usbhuskplayer.Utils.RepeatMode
import com.dxrkfuture.usbhuskplayer.Utils.logError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs

// ─── Mini Player ──────────────────────────────────────────────────────────────

@Composable
fun MiniPlayer(
    deviceId: String,
    onExpand: () -> Unit,
    modifier: Modifier = Modifier,
    onVerticalDrag: ((Float) -> Unit)? = null,
    onVerticalDragEnd: ((Float) -> Unit)? = null
) {
    val context = LocalContext.current
    val currentTrack by PlayerController.currentTrack.collectAsState()
    val isPlaying by PlayerController.isPlaying.collectAsState()
    val scope = rememberCoroutineScope()
    val onExpandState by rememberUpdatedState(onExpand)
    val onVerticalDragState by rememberUpdatedState(onVerticalDrag)
    val onVerticalDragEndState by rememberUpdatedState(onVerticalDragEnd)

    if (currentTrack == null) return

    val track = currentTrack!!
    var cover by remember(track.path) { mutableStateOf<Bitmap?>(null) }
    var progressFraction by remember(track.path) { mutableFloatStateOf(0f) }

    val swipeOffsetX = remember { Animatable(0f) }

    LaunchedEffect(track.path) {
        cover = withContext(Dispatchers.IO) {
            ImageUtils.getCoverThumbnail(context, track.path, track.metadata["coverPath"])
        }
    }

    LaunchedEffect(track.path, isPlaying) {
        while (true) {
            val dur = GlobalUtils.getCurrentTrackDurationMs()
                .takeIf { it > 0 }
                ?: track.metadata["duration"]?.toLongOrNull()
                ?: 0L
            val pos = GlobalUtils.getCurrentPositionMs()
            progressFraction = if (dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else 0f
            if (!isPlaying) break
            delay(500L)
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .graphicsLayer { translationX = swipeOffsetX.value }
            .clickable(onClick = onExpand)
            .pointerInput(track.path) {
                val upThreshold = 40.dp.toPx()
                val horizThreshold = 68.dp.toPx()
                var totalDx = 0f
                var totalDy = 0f
                var axisChosen = false
                var horizontalAxis = false
                val velocityTracker = VelocityTracker()

                detectDragGestures(
                    onDragStart = {
                        totalDx = 0f
                        totalDy = 0f
                        axisChosen = false
                        horizontalAxis = false
                        velocityTracker.resetTracking()
                    },
                    onDragEnd = {
                        if (axisChosen && horizontalAxis) {
                            if (totalDx < -horizThreshold && PlayerController.hasNext()) {
                                scope.launch {
                                    try { PlayerController.playNext(deviceId, context) }
                                    catch (e: Exception) { logError("swipe next", e) }
                                }
                            } else if (totalDx > horizThreshold && PlayerController.hasPrev()) {
                                scope.launch {
                                    try { PlayerController.playPrevious(deviceId, context) }
                                    catch (e: Exception) { logError("swipe prev", e) }
                                }
                            }
                            scope.launch { swipeOffsetX.animateTo(0f, tween(160)) }
                        } else if (axisChosen) {
                            val verticalEnd = onVerticalDragEndState
                            if (verticalEnd != null) {
                                verticalEnd(velocityTracker.calculateVelocity().y)
                            } else if (totalDy < -upThreshold) {
                                onExpandState()
                            }
                        }
                        totalDx = 0f
                        totalDy = 0f
                        axisChosen = false
                    },
                    onDragCancel = {
                        if (axisChosen && !horizontalAxis) {
                            onVerticalDragEndState?.invoke(0f)
                        }
                        totalDx = 0f
                        totalDy = 0f
                        axisChosen = false
                        scope.launch { swipeOffsetX.animateTo(0f, tween(160)) }
                    },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        totalDx += dragAmount.x
                        totalDy += dragAmount.y
                        velocityTracker.addPosition(change.uptimeMillis, change.position)
                        if (!axisChosen) {
                            axisChosen = true
                            horizontalAxis = abs(dragAmount.x) > abs(dragAmount.y)
                        }
                        if (horizontalAxis) {
                            scope.launch {
                                swipeOffsetX.snapTo((totalDx * 0.45f).coerceIn(-90f, 90f))
                            }
                        } else {
                            onVerticalDragState?.invoke(dragAmount.y)
                        }
                    }
                )
            },
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.94f),
        tonalElevation = 0.dp,
        shadowElevation = 4.dp
    ) {
        Column(Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(46.dp)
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
                            try { PlayerController.togglePlayPause(deviceId, context) }
                            catch (e: Exception) { logError("toggle error", e) }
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
                            try { PlayerController.playNext(deviceId, context) }
                            catch (e: Exception) { logError("next error", e) }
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

            // 2dp progress strip along the bottom edge of the capsule
            LinearProgressIndicator(
                progress = { progressFraction },
                modifier = Modifier
                    .fillMaxWidth()
                    .height(2.dp),
                color = MaterialTheme.colorScheme.primary,
                trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
            )
        }
    }
}

// ─── Expanded Player ──────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("DefaultLocale")
@Composable
fun ExpandedPlayer(
    deviceId: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }
    val currentTrack by PlayerController.currentTrack.collectAsState()
    val isPlaying by PlayerController.isPlaying.collectAsState()
    val isShuffle by PlayerController.isShuffleEnabled.collectAsState()
    val repeatMode by PlayerController.repeatMode.collectAsState()
    val scope = rememberCoroutineScope()
    val config = LocalConfiguration.current
    val isLandscape = config.screenWidthDp > config.screenHeightDp

    var cover by remember { mutableStateOf<Bitmap?>(null) }
    var dominantColor by remember { mutableStateOf<Color?>(null) }
    var metadata by remember { mutableStateOf<AudioMetadataEntity?>(null) }
    var showMenu by remember { mutableStateOf(false) }
    var showMetadata by remember { mutableStateOf(false) }
    var showPath by remember { mutableStateOf(false) }
    var showQueue by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }

    val track = currentTrack
    LaunchedEffect(track == null) {
        if (track == null) onDismiss()
    }
    if (track == null) return

    val favPaths by PlayerController.favoritePaths.collectAsState()
    val isFavorite = track.path in favPaths
    var showAddToPlaylist by remember { mutableStateOf(false) }


    LaunchedEffect(track.path) {
        withContext(Dispatchers.IO) {
            metadata = db.audioMetadataDao().getMetadata(track.path)
            val bmp = ImageUtils.getCoverForPlayer(context, track.path, track.metadata["coverPath"])
            cover = bmp
            dominantColor = bmp?.let { extractDominantColor(it) }
        }
    }

    val baseSurface = MaterialTheme.colorScheme.surface
    val bottomSurface = MaterialTheme.colorScheme.surfaceContainerLow
    val targetTopTint = dominantColor ?: MaterialTheme.colorScheme.surfaceContainerLow
    val animatedTopTint by animateColorAsState(
        targetValue = targetTopTint,
        animationSpec = tween(durationMillis = 480),
        label = "playerGradientTop"
    )

    val bgBrush = remember(animatedTopTint, baseSurface, bottomSurface) {
        Brush.verticalGradient(
            colors = listOf(
                animatedTopTint,
                baseSurface,
                bottomSurface
            )
        )
    }

    BoxWithConstraints(
        modifier = modifier
            .background(bgBrush)
    ) {
        // Top bar: collapse arrow center, menu right
        Box(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 2.dp)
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
                DropdownMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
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
                        text = { Text("Путь обработки") },
                        onClick = {
                            showMenu = false
                            showPath = true
                        },
                        leadingIcon = { Icon(Icons.Default.Tune, null) }
                    )
                    DropdownMenuItem(
                        text = { Text("Добавить в плейлист") },
                        onClick = {
                            showMenu = false
                            showAddToPlaylist = true
                        },
                        leadingIcon = { Icon(Icons.Default.PlaylistAdd, null) }
                    )
                    DropdownMenuItem(
                        text = { Text("Удалить", color = MaterialTheme.colorScheme.error) },
                        onClick = {
                            showMenu = false
                            showDeleteConfirm = true
                        },
                        leadingIcon = {
                            Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error)
                        }
                    )
                }
            }
        }

        if (isLandscape) {
            // Landscape: cover slightly lifted with spec pill right underneath;
            // right side holds title, seekbar, transport, and Shuffle/Queue/Repeat row.
            val coverSide = minOf(maxHeight - 104.dp, maxWidth * 0.36f).coerceAtLeast(120.dp)
            Row(
                Modifier
                    .fillMaxSize()
                    .padding(start = 24.dp, end = 24.dp, top = 46.dp, bottom = 10.dp),
                verticalAlignment = Alignment.Top
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Top
                ) {
                    CoverBlock(
                        cover,
                        Modifier
                            .size(coverSide)
                            .clip(RoundedCornerShape(16.dp))
                    )
                    Spacer(Modifier.height(10.dp))
                    AudioSpecLine(
                        track = track,
                        metadata = metadata,
                        isPlaying = isPlaying,
                        onOpenPath = { showPath = true }
                    )
                }

                Spacer(Modifier.width(28.dp))

                Column(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight(),
                    verticalArrangement = Arrangement.Center
                ) {
                    TitleBlock(track.name, track.metadata["artist"] ?: "Неизвестный")
                    Spacer(Modifier.height(14.dp))
                    PlaybackSeekBar(showTimeLabels = true, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(10.dp))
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
                    Spacer(Modifier.height(8.dp))
                    SecondaryActionsRow(
                        isShuffle = isShuffle,
                        isFavorite = isFavorite,
                        repeatMode = repeatMode,
                        onToggleShuffle = { PlayerController.toggleShuffle() },
                        onToggleFavorite = {
                            scope.launch {
                                val added = PlayerController.toggleFavorite(track.path, context)
                                Toast.makeText(
                                    context,
                                    if (added) "Добавлено в избранное" else "Убрано из избранного",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        onOpenQueue = { showQueue = true },
                        onCycleRepeat = { PlayerController.cycleRepeatMode() }
                    )
                }
            }
        } else {
            // Portrait: spec pill sits cleanly in the gap between collapse arrow and cover;
            // bottom area under transport holds Shuffle, Queue, and Repeat buttons.
            val coverSide = minOf(maxWidth - 56.dp, 340.dp, maxHeight - 430.dp)
                .coerceAtLeast(140.dp)
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(start = 28.dp, end = 28.dp, top = 46.dp, bottom = 16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                AudioSpecLine(
                    track = track,
                    metadata = metadata,
                    isPlaying = isPlaying,
                    onOpenPath = { showPath = true }
                )

                CoverBlock(
                    cover,
                    Modifier
                        .size(coverSide)
                        .clip(RoundedCornerShape(20.dp))
                )

                Column(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    TitleBlock(track.name, track.metadata["artist"] ?: "Неизвестный")
                    Spacer(Modifier.height(20.dp))
                    PlaybackSeekBar(
                        showTimeLabels = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(14.dp))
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
                    SecondaryActionsRow(
                        isShuffle = isShuffle,
                        isFavorite = isFavorite,
                        repeatMode = repeatMode,
                        onToggleShuffle = { PlayerController.toggleShuffle() },
                        onToggleFavorite = {
                            scope.launch {
                                val added = PlayerController.toggleFavorite(track.path, context)
                                Toast.makeText(
                                    context,
                                    if (added) "Добавлено в избранное" else "Убрано из избранного",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        },
                        onOpenQueue = { showQueue = true },
                        onCycleRepeat = { PlayerController.cycleRepeatMode() }
                    )
                }
            }
        }
    }

    if (showMetadata) {
        TrackFileInfoDialog(track = track, onDismiss = { showMetadata = false })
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

    if (showQueue) {
        QueueBottomSheet(
            deviceId = deviceId,
            onDismiss = { showQueue = false }
        )
    }

    if (showAddToPlaylist) {
        AddToPlaylistDialog(track = track, onDismiss = { showAddToPlaylist = false })
    }

    if (showDeleteConfirm) {
        DeleteTrackDialog(
            track = track,
            onDismiss = { showDeleteConfirm = false },
            onConfirm = { deleteFile ->
                showDeleteConfirm = false
                scope.launch {
                    val devId = deviceId.ifBlank { GlobalUtils.getCurrentDeviceId() ?: "" }
                    PlayerController.removeTrack(
                        track = track,
                        deleteFile = deleteFile,
                        deviceId = devId,
                        context = context
                    )
                    Toast.makeText(
                        context,
                        if (deleteFile) "Файл удалён" else "Удалено из библиотеки",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        )
    }
}

@Composable
private fun SecondaryActionsRow(
    isShuffle: Boolean,
    isFavorite: Boolean,
    repeatMode: RepeatMode,
    onToggleShuffle: () -> Unit,
    onToggleFavorite: () -> Unit,
    onOpenQueue: () -> Unit,
    onCycleRepeat: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onToggleShuffle) {
            Icon(
                Icons.Default.Shuffle,
                contentDescription = "Перемешать",
                tint = if (isShuffle) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        IconButton(onClick = onToggleFavorite) {
            Icon(
                if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                contentDescription = "Избранное",
                tint = if (isFavorite) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        IconButton(onClick = onOpenQueue) {
            Icon(
                Icons.Default.QueueMusic,
                contentDescription = "Очередь",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        IconButton(onClick = onCycleRepeat) {
            Icon(
                when (repeatMode) {
                    RepeatMode.ONE -> Icons.Default.RepeatOne
                    else -> Icons.Default.Repeat
                },
                contentDescription = "Повтор",
                tint = if (repeatMode != RepeatMode.OFF) MaterialTheme.colorScheme.primary
                else MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun QueueBottomSheet(
    deviceId: String,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val queue by PlayerController.trackList.collectAsState()
    val currentIdx by PlayerController.currentIndex.collectAsState()

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 460.dp)
                .padding(horizontal = 16.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    Icons.Default.QueueMusic,
                    null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    "Очередь воспроизведения",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    "${queue.size}",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            LazyColumn(
                contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                itemsIndexed(queue, key = { idx, t -> "${idx}_${t.path}" }) { idx, item ->
                    val isCurrent = idx == currentIdx
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(
                                if (isCurrent) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
                                else Color.Transparent
                            )
                            .clickable {
                                scope.launch {
                                    val devId = deviceId.ifBlank { GlobalUtils.getCurrentDeviceId() ?: "" }
                                    PlayerController.playAtIndex(idx, devId, context)
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isCurrent) {
                            Icon(
                                Icons.Default.GraphicEq,
                                null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        } else {
                            Text(
                                "${idx + 1}",
                                style = MaterialTheme.typography.labelMedium.copy(
                                    fontFeatureSettings = "tnum"
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.width(22.dp)
                            )
                        }
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(
                                item.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (isCurrent) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                item.metadata["artist"] ?: "Неизвестный",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (!isCurrent) {
                            IconButton(
                                onClick = { PlayerController.removeFromQueue(idx) },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    "Убрать из очереди",
                                    modifier = Modifier.size(16.dp),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CoverBlock(cover: Bitmap?, modifier: Modifier) {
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

// ─── Lightweight Cover Art Dominant Color Extractor ───────────────────────────

private fun extractDominantColor(bitmap: Bitmap): Color? {
    return try {
        val scaled = Bitmap.createScaledBitmap(bitmap, 24, 24, true)
        val pixels = IntArray(24 * 24)
        scaled.getPixels(pixels, 0, 24, 0, 0, 24, 24)
        if (scaled != bitmap) scaled.recycle()

        val hsv = FloatArray(3)
        val bucketWeights = FloatArray(12)
        val bucketR = FloatArray(12)
        val bucketG = FloatArray(12)
        val bucketB = FloatArray(12)
        var count = 0

        for (px in pixels) {
            val r = android.graphics.Color.red(px)
            val g = android.graphics.Color.green(px)
            val b = android.graphics.Color.blue(px)
            android.graphics.Color.RGBToHSV(r, g, b, hsv)
            val sat = hsv[1]
            val valB = hsv[2]
            if (valB < 0.14f || (valB > 0.90f && sat < 0.16f) || sat < 0.12f) continue

            val bucket = ((hsv[0] / 30f).toInt()).coerceIn(0, 11)
            val weight = sat * (0.4f + 0.6f * valB)
            bucketWeights[bucket] += weight
            bucketR[bucket] += r * weight
            bucketG[bucket] += g * weight
            bucketB[bucket] += b * weight
            count++
        }

        if (count == 0) return null

        var maxBucket = 0
        for (i in 1 until 12) {
            if (bucketWeights[i] > bucketWeights[maxBucket]) maxBucket = i
        }
        val w = bucketWeights[maxBucket]
        if (w <= 0f) return null

        val avgR = (bucketR[maxBucket] / w).toInt().coerceIn(0, 255)
        val avgG = (bucketG[maxBucket] / w).toInt().coerceIn(0, 255)
        val avgB = (bucketB[maxBucket] / w).toInt().coerceIn(0, 255)

        android.graphics.Color.RGBToHSV(avgR, avgG, avgB, hsv)
        hsv[1] = hsv[1].coerceIn(0.24f, 0.68f)
        hsv[2] = hsv[2].coerceIn(0.22f, 0.40f)
        Color(android.graphics.Color.HSVToColor(hsv))
    } catch (_: Exception) {
        null
    }
}