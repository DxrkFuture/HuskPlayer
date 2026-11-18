package com.dxrkfuture.usbhuskplayer

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.dxrkfuture.usbhuskplayer.Utils.AppDatabase
import com.dxrkfuture.usbhuskplayer.Utils.AudioFile
import com.dxrkfuture.usbhuskplayer.Utils.AudioMetadataEntity
import com.dxrkfuture.usbhuskplayer.Utils.GlobalUtils
import com.dxrkfuture.usbhuskplayer.Utils.ImageUtils
import com.dxrkfuture.usbhuskplayer.Utils.PlayerController
import com.dxrkfuture.usbhuskplayer.Utils.PlaylistSummary
import com.dxrkfuture.usbhuskplayer.ui.theme.HiResAmberDark
import com.dxrkfuture.usbhuskplayer.ui.theme.HiResAmberLight
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

private enum class LibrarySort(val label: String) {
    NAME("По имени"),
    DATE("По дате"),
    QUALITY("По качеству")
}

private val libraryTabs = listOf("Треки", "Избранное", "Плейлисты")

/**
 * Remembers the Tracks tab scroll position so leaving the tab/screen and
 * coming back does not jump the list back to the top.
 */
object LibraryScrollMemory {
    var tracksIndex: Int = 0
    var tracksOffset: Int = 0

    private val _scrollToCurrentTrigger = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val scrollToCurrentTrigger = _scrollToCurrentTrigger.asSharedFlow()

    fun requestScrollToCurrentOrTop() {
        _scrollToCurrentTrigger.tryEmit(Unit)
    }
}

@Composable
fun LibraryScreen(
    deviceId: String = "",
    onPlayFromQueue: (AudioFile, List<AudioFile>) -> Unit
) {
    val scope = rememberCoroutineScope()
    val pagerState = rememberPagerState(initialPage = 0) { libraryTabs.size }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        TabRow(
            selectedTabIndex = pagerState.currentPage,
            containerColor = MaterialTheme.colorScheme.background,
            contentColor = MaterialTheme.colorScheme.primary,
            divider = {
                HorizontalDivider(
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                )
            }
        ) {
            libraryTabs.forEachIndexed { index, title ->
                Tab(
                    selected = pagerState.currentPage == index,
                    onClick = { scope.launch { pagerState.animateScrollToPage(index) } },
                    text = {
                        Text(
                            title,
                            fontWeight = if (pagerState.currentPage == index) FontWeight.SemiBold else FontWeight.Normal
                        )
                    }
                )
            }
        }

        HorizontalPager(
            state = pagerState,
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) { page ->
            when (page) {
                0 -> TracksTabContent(
                    deviceId = deviceId,
                    onPlayFromQueue = onPlayFromQueue
                )
                1 -> FavoritesTabContent(
                    deviceId = deviceId,
                    onPlayFromQueue = onPlayFromQueue
                )
                2 -> PlaylistsTabContent(
                    deviceId = deviceId,
                    onPlayFromQueue = onPlayFromQueue
                )
            }
        }
    }
}

@Composable
private fun TracksTabContent(
    deviceId: String,
    onPlayFromQueue: (AudioFile, List<AudioFile>) -> Unit
) {
    val scope = rememberCoroutineScope()
    val allTracks by PlayerController.libraryTracks.collectAsState()
    val currentTrack by PlayerController.currentTrack.collectAsState()
    val listState = rememberLazyListState(
        initialFirstVisibleItemIndex = LibraryScrollMemory.tracksIndex,
        initialFirstVisibleItemScrollOffset = LibraryScrollMemory.tracksOffset
    )
    val bottomPadding = LocalBottomContentPadding.current

    // Persist the visible position while the user scrolls.
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { (idx, off) ->
                LibraryScrollMemory.tracksIndex = idx
                LibraryScrollMemory.tracksOffset = off
            }
    }

    var sortMode by rememberSaveable { mutableStateOf(LibrarySort.NAME) }
    var sortMenuExpanded by remember { mutableStateOf(false) }
    var onlyHiRes by rememberSaveable { mutableStateOf(false) }
    var selectedFormat by rememberSaveable { mutableStateOf<String?>(null) }
    var formatMenuExpanded by remember { mutableStateOf(false) }

    val availableFormats = remember(allTracks) {
        allTracks.mapNotNull { it.extension.trim().uppercase().takeIf { ext -> ext.isNotEmpty() } }
            .distinct()
            .sorted()
    }

    val displayedTracks = remember(allTracks, sortMode, onlyHiRes, selectedFormat) {
        val filtered = allTracks.filter { track ->
            val sr = track.metadata["sampleRate"]?.toIntOrNull() ?: 0
            val bits = track.metadata["bitsPerSample"]?.toIntOrNull() ?: 0
            val passHiRes = !onlyHiRes || (sr > 48000 || bits > 16)
            val passFormat = selectedFormat == null ||
                    track.extension.equals(selectedFormat, ignoreCase = true)
            passHiRes && passFormat
        }
        when (sortMode) {
            LibrarySort.NAME -> filtered.sortedBy { it.name.lowercase() }
            LibrarySort.DATE -> filtered.sortedByDescending { it.lastModified }
            LibrarySort.QUALITY -> filtered.sortedByDescending { track ->
                val sr = track.metadata["sampleRate"]?.toIntOrNull() ?: 0
                val bits = track.metadata["bitsPerSample"]?.toIntOrNull() ?: 0
                sr.toLong() * bits.coerceAtLeast(16)
            }
        }
    }

    val currentTrackPath = currentTrack?.path
    val currentIndex = remember(displayedTracks, currentTrackPath) {
        if (currentTrackPath == null) -1
        else displayedTracks.indexOfFirst { it.path == currentTrackPath }
    }
    val isCurrentVisible by remember(currentIndex) {
        derivedStateOf {
            currentIndex < 0 ||
                listState.layoutInfo.visibleItemsInfo.any { it.index == currentIndex }
        }
    }

    // Re-tapping the Library tab: scroll to the playing track (or to the top).
    LaunchedEffect(displayedTracks, currentTrackPath) {
        LibraryScrollMemory.scrollToCurrentTrigger.collectLatest {
            val idx = if (currentTrackPath != null) {
                displayedTracks.indexOfFirst { it.path == currentTrackPath }
            } else -1
            listState.animateScrollToItem(if (idx >= 0) idx else 0)
        }
    }

    Column(Modifier.fillMaxSize()) {
        if (allTracks.isNotEmpty()) {
            LazyRow(
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                item {
                    Box {
                        FilterChip(
                            selected = sortMode != LibrarySort.NAME,
                            onClick = { sortMenuExpanded = true },
                            label = { Text(sortMode.label) },
                            leadingIcon = {
                                Icon(
                                    Icons.AutoMirrored.Filled.Sort,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            trailingIcon = {
                                Icon(
                                    Icons.Default.ArrowDropDown,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        )
                        DropdownMenu(
                            expanded = sortMenuExpanded,
                            onDismissRequest = { sortMenuExpanded = false },
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            LibrarySort.entries.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(option.label) },
                                    trailingIcon = if (option == sortMode) {
                                        {
                                            Icon(
                                                Icons.Default.Check,
                                                null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    } else null,
                                    onClick = {
                                        sortMenuExpanded = false
                                        sortMode = option
                                        scope.launch { listState.scrollToItem(0) }
                                    }
                                )
                            }
                        }
                    }
                }

                item {
                    FilterChip(
                        selected = onlyHiRes,
                        onClick = { onlyHiRes = !onlyHiRes },
                        label = { Text("Hi-Res") },
                        leadingIcon = if (onlyHiRes) {
                            { Icon(Icons.Default.Check, null, Modifier.size(16.dp)) }
                        } else null
                    )
                }

                item {
                    Box {
                        FilterChip(
                            selected = selectedFormat != null,
                            onClick = { formatMenuExpanded = true },
                            label = {
                                Text(selectedFormat?.let { "Формат: $it" } ?: "Все форматы")
                            },
                            trailingIcon = {
                                Icon(
                                    Icons.Default.ArrowDropDown,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        )
                        DropdownMenu(
                            expanded = formatMenuExpanded,
                            onDismissRequest = { formatMenuExpanded = false },
                            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                        ) {
                            DropdownMenuItem(
                                text = { Text("Все форматы") },
                                trailingIcon = if (selectedFormat == null) {
                                    {
                                        Icon(
                                            Icons.Default.Check,
                                            null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                } else null,
                                onClick = {
                                    formatMenuExpanded = false
                                    selectedFormat = null
                                }
                            )
                            availableFormats.forEach { fmt ->
                                DropdownMenuItem(
                                    text = { Text(fmt) },
                                    trailingIcon = if (selectedFormat == fmt) {
                                        {
                                            Icon(
                                                Icons.Default.Check,
                                                null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        }
                                    } else null,
                                    onClick = {
                                        formatMenuExpanded = false
                                        selectedFormat = fmt
                                    }
                                )
                            }
                        }
                    }
                }
            }
        }

        when {
            allTracks.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        Icons.Default.MusicNote,
                        null,
                        Modifier.size(48.dp),
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f)
                    )
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Нет треков",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)
                    )
                    Text(
                        "Добавьте папку в настройках",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f),
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }

            displayedTracks.isEmpty() -> Box(
                Modifier
                    .fillMaxSize()
                    .padding(bottom = bottomPadding),
                contentAlignment = Alignment.Center
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        "Нет треков по выбранным фильтрам",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(Modifier.height(8.dp))
                    TextButton(onClick = {
                        onlyHiRes = false
                        selectedFormat = null
                    }) {
                        Text("Сбросить фильтры")
                    }
                }
            }

            else -> {
                // FastScroller sits OVER the list on the right without shifting track items
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    LazyColumn(
                        state = listState,
                        contentPadding = PaddingValues(
                            start = 12.dp,
                            top = 2.dp,
                            end = 12.dp,
                            bottom = bottomPadding
                        ),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                        modifier = Modifier.fillMaxSize()
                    ) {
                        itemsIndexed(displayedTracks, key = { _, t -> t.path }) { _, track ->
                            LotusTrackRow(
                                track = track,
                                isActive = currentTrack?.path == track.path,
                                deviceId = deviceId,
                                onClick = { onPlayFromQueue(track, displayedTracks) }
                            )
                        }
                    }

                    if (displayedTracks.size > 15) {
                        LibraryFastScroller(
                            listState = listState,
                            tracks = displayedTracks,
                            sortMode = sortMode,
                            bottomPadding = bottomPadding,
                            modifier = Modifier
                                .align(Alignment.CenterEnd)
                                .fillMaxHeight()
                        )
                    }

                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 16.dp, bottom = bottomPadding + 12.dp)
                    ) {
                        AnimatedVisibility(
                            visible = currentIndex >= 0 && !isCurrentVisible,
                            enter = fadeIn() + scaleIn(),
                            exit = fadeOut() + scaleOut()
                        ) {
                            SmallFloatingActionButton(
                                onClick = {
                                    if (currentIndex >= 0) {
                                        scope.launch {
                                            listState.animateScrollToItem(currentIndex)
                                        }
                                    }
                                }
                            ) {
                                Icon(
                                    Icons.Default.MyLocation,
                                    contentDescription = "К текущему треку"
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
private fun FavoritesTabContent(
    deviceId: String,
    onPlayFromQueue: (AudioFile, List<AudioFile>) -> Unit
) {
    val allTracks by PlayerController.libraryTracks.collectAsState()
    val favPaths by PlayerController.favoritePaths.collectAsState()
    val currentTrack by PlayerController.currentTrack.collectAsState()
    val bottomPadding = LocalBottomContentPadding.current

    val favoriteTracks = remember(allTracks, favPaths) {
        allTracks.filter { it.path in favPaths }
    }

    if (favoriteTracks.isEmpty()) {
        Box(
            Modifier
                .fillMaxSize()
                .padding(bottom = bottomPadding),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    Icons.Default.FavoriteBorder,
                    null,
                    Modifier.size(48.dp),
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f)
                )
                Spacer(Modifier.height(12.dp))
                Text(
                    "Нет избранных треков",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                )
                Text(
                    "Добавляй треки через меню ⋮ или экран плеера",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f),
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
    } else {
        LazyColumn(
            contentPadding = PaddingValues(
                start = 12.dp,
                top = 6.dp,
                end = 12.dp,
                bottom = bottomPadding
            ),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            itemsIndexed(favoriteTracks, key = { _, t -> t.path }) { _, track ->
                LotusTrackRow(
                    track = track,
                    isActive = currentTrack?.path == track.path,
                    deviceId = deviceId,
                    onClick = { onPlayFromQueue(track, favoriteTracks) }
                )
            }
        }
    }
}

@Composable
private fun PlaylistsTabContent(
    deviceId: String,
    onPlayFromQueue: (AudioFile, List<AudioFile>) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val playlists by PlayerController.playlists.collectAsState()
    val currentTrack by PlayerController.currentTrack.collectAsState()
    val bottomPadding = LocalBottomContentPadding.current

    var openedPlaylist by remember { mutableStateOf<PlaylistSummary?>(null) }
    var playlistTracks by remember { mutableStateOf<List<AudioFile>>(emptyList()) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var playlistToRename by remember { mutableStateOf<PlaylistSummary?>(null) }

    LaunchedEffect(openedPlaylist?.id, playlists) {
        val pl = openedPlaylist
        if (pl != null) {
            val fresh = playlists.find { it.id == pl.id }
            if (fresh == null) {
                openedPlaylist = null
                playlistTracks = emptyList()
            } else {
                openedPlaylist = fresh
                playlistTracks = PlayerController.getPlaylistTracks(fresh.id, context)
            }
        }
    }

    val activePlaylist = openedPlaylist
    if (activePlaylist != null) {
        BackHandler { openedPlaylist = null }

        Column(Modifier.fillMaxSize()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { openedPlaylist = null }) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, "К плейлистам")
                }
                Column(Modifier.weight(1f)) {
                    Text(
                        activePlaylist.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        "${playlistTracks.size} треков",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (playlistTracks.isNotEmpty()) {
                    IconButton(onClick = {
                        onPlayFromQueue(playlistTracks.first(), playlistTracks)
                    }) {
                        Icon(
                            Icons.Default.PlayArrow,
                            "Воспроизвести всё",
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))

            if (playlistTracks.isEmpty()) {
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(bottom = bottomPadding),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "В плейлисте пока пусто",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                LazyColumn(
                    contentPadding = PaddingValues(
                        start = 12.dp,
                        top = 4.dp,
                        end = 12.dp,
                        bottom = bottomPadding
                    ),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    modifier = Modifier.fillMaxSize()
                ) {
                    itemsIndexed(playlistTracks, key = { _, t -> t.path }) { _, track ->
                        LotusTrackRow(
                            track = track,
                            isActive = currentTrack?.path == track.path,
                            deviceId = deviceId,
                            playlistId = activePlaylist.id,
                            onRemovedFromPlaylist = {
                                scope.launch {
                                    playlistTracks = PlayerController.getPlaylistTracks(activePlaylist.id, context)
                                }
                            },
                            onClick = { onPlayFromQueue(track, playlistTracks) }
                        )
                    }
                }
            }
        }
    } else {
        LazyColumn(
            contentPadding = PaddingValues(
                start = 16.dp,
                top = 12.dp,
                end = 16.dp,
                bottom = bottomPadding
            ),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            item {
                OutlinedButton(
                    onClick = { showCreateDialog = true },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Создать плейлист")
                }
            }

            if (playlists.isEmpty()) {
                item {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 48.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Icon(
                                Icons.Default.QueueMusic,
                                null,
                                Modifier.size(44.dp),
                                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f)
                            )
                            Spacer(Modifier.height(8.dp))
                            Text(
                                "Плейлистов пока нет",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(playlists, key = { it.id }) { pl ->
                    var plMenu by remember { mutableStateOf(false) }
                    Card(
                        onClick = { openedPlaylist = pl },
                        shape = RoundedCornerShape(14.dp),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                        ),
                        elevation = CardDefaults.cardElevation(0.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(44.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    Icons.Default.QueueMusic,
                                    null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    pl.name,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    "${pl.trackCount} треков",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Box {
                                IconButton(onClick = { plMenu = true }) {
                                    Icon(Icons.Default.MoreVert, "Меню плейлиста")
                                }
                                DropdownMenu(
                                    expanded = plMenu,
                                    onDismissRequest = { plMenu = false },
                                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                                ) {
                                    DropdownMenuItem(
                                        text = { Text("Переименовать") },
                                        leadingIcon = { Icon(Icons.Default.Edit, null) },
                                        onClick = {
                                            plMenu = false
                                            playlistToRename = pl
                                        }
                                    )
                                    DropdownMenuItem(
                                        text = { Text("Удалить", color = MaterialTheme.colorScheme.error) },
                                        leadingIcon = {
                                            Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error)
                                        },
                                        onClick = {
                                            plMenu = false
                                            scope.launch {
                                                PlayerController.deletePlaylist(pl.id, context)
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        PlaylistNameDialog(
            title = "Новый плейлист",
            initialName = "",
            confirmLabel = "Создать",
            onDismiss = { showCreateDialog = false },
            onConfirm = { name ->
                showCreateDialog = false
                scope.launch {
                    PlayerController.createPlaylist(name, context)
                }
            }
        )
    }

    playlistToRename?.let { target ->
        PlaylistNameDialog(
            title = "Переименовать плейлист",
            initialName = target.name,
            confirmLabel = "Сохранить",
            onDismiss = { playlistToRename = null },
            onConfirm = { name ->
                playlistToRename = null
                scope.launch {
                    PlayerController.renamePlaylist(target.id, name, context)
                }
            }
        )
    }
}

@Composable
private fun PlaylistNameDialog(
    title: String,
    initialName: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var name by remember { mutableStateOf(initialName) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text("Название") },
                singleLine = true,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            )
        },
        confirmButton = {
            TextButton(
                onClick = { if (name.isNotBlank()) onConfirm(name.trim()) },
                enabled = name.isNotBlank()
            ) {
                Text(confirmLabel)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

@Composable
fun AddToPlaylistDialog(
    track: AudioFile,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val playlists by PlayerController.playlists.collectAsState()
    var showNewInput by remember { mutableStateOf(false) }
    var newName by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Добавить в плейлист") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (showNewInput) {
                    OutlinedTextField(
                        value = newName,
                        onValueChange = { newName = it },
                        label = { Text("Название плейлиста") },
                        singleLine = true,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End
                    ) {
                        TextButton(onClick = { showNewInput = false }) { Text("Назад") }
                        TextButton(
                            enabled = newName.isNotBlank(),
                            onClick = {
                                val targetName = newName.trim()
                                scope.launch {
                                    val newId = PlayerController.createPlaylist(targetName, context)
                                    if (newId > 0) {
                                        PlayerController.addTrackToPlaylist(newId, track.path, context)
                                        Toast.makeText(context, "Добавлено в «$targetName»", Toast.LENGTH_SHORT).show()
                                    }
                                    onDismiss()
                                }
                            }
                        ) { Text("Создать и добавить") }
                    }
                } else {
                    TextButton(
                        onClick = { showNewInput = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(Icons.Default.Add, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("Новый плейлист")
                    }
                    if (playlists.isNotEmpty()) {
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            playlists.forEach { pl ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            scope.launch {
                                                PlayerController.addTrackToPlaylist(pl.id, track.path, context)
                                                Toast.makeText(context, "Добавлено в «${pl.name}»", Toast.LENGTH_SHORT).show()
                                                onDismiss()
                                            }
                                        }
                                        .padding(horizontal = 10.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        Icons.Default.QueueMusic,
                                        null,
                                        Modifier.size(18.dp),
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        pl.name,
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        "${pl.trackCount}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("Закрыть") }
        }
    )
}

@Composable
private fun LibraryFastScroller(
    listState: LazyListState,
    tracks: List<AudioFile>,
    sortMode: LibrarySort,
    bottomPadding: Dp,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var trackHeightPx by remember { mutableIntStateOf(1) }
    var isDragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var activeIndex by remember { mutableIntStateOf(0) }

    val thumbHeightDp = 44.dp
    val thumbHeightPx = with(density) { thumbHeightDp.toPx() }
    val bottomPadPx = with(density) { bottomPadding.toPx() }

    val listFraction by remember {
        derivedStateOf {
            val total = (tracks.size - listState.layoutInfo.visibleItemsInfo.size).coerceAtLeast(1)
            (listState.firstVisibleItemIndex.toFloat() / total).coerceIn(0f, 1f)
        }
    }

    val currentFraction = if (isDragging) dragFraction else listFraction
    val usableHeightPx = (trackHeightPx - thumbHeightPx - bottomPadPx).coerceAtLeast(1f)
    val thumbOffsetPx = (currentFraction * usableHeightPx).roundToInt()

    val bubbleLabel = remember(activeIndex, tracks, sortMode) {
        val t = tracks.getOrNull(activeIndex) ?: return@remember ""
        when (sortMode) {
            LibrarySort.NAME -> {
                val ch = t.name.trim().firstOrNull()?.uppercaseChar() ?: '#'
                if (ch.isLetter()) ch.toString() else "#"
            }
            LibrarySort.QUALITY -> {
                val sr = t.metadata["sampleRate"]?.toIntOrNull() ?: 0
                if (sr >= 1000) "${sr / 1000}k" else "${activeIndex + 1}"
            }
            LibrarySort.DATE -> "#${activeIndex + 1}"
        }
    }

    fun jumpToFraction(yPx: Float) {
        val frac = ((yPx - thumbHeightPx / 2f) / usableHeightPx).coerceIn(0f, 1f)
        dragFraction = frac
        val targetIdx = (frac * tracks.lastIndex).roundToInt().coerceIn(0, tracks.lastIndex)
        activeIndex = targetIdx
        scope.launch {
            listState.scrollToItem(targetIdx)
        }
    }

    Box(
        modifier = modifier
            .width(30.dp)
            .onSizeChanged { trackHeightPx = it.height }
            .pointerInput(tracks.size) {
                detectTapGestures { offset ->
                    jumpToFraction(offset.y)
                }
            }
            .pointerInput(tracks.size) {
                detectVerticalDragGestures(
                    onDragStart = { offset ->
                        isDragging = true
                        jumpToFraction(offset.y)
                    },
                    onDragEnd = { isDragging = false },
                    onDragCancel = { isDragging = false },
                    onVerticalDrag = { change, _ ->
                        change.consume()
                        jumpToFraction(change.position.y)
                    }
                )
            }
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset { IntOffset(x = with(density) { (-3).dp.roundToPx() }, y = thumbOffsetPx) }
                .width(5.dp)
                .height(thumbHeightDp)
                .clip(RoundedCornerShape(50))
                .background(
                    if (isDragging) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.42f)
                )
        )

        AnimatedVisibility(
            visible = isDragging && bubbleLabel.isNotEmpty(),
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopEnd)
                .offset {
                    IntOffset(
                        x = with(density) { (-28).dp.roundToPx() },
                        y = (thumbOffsetPx - with(density) { 4.dp.roundToPx() }).coerceAtLeast(0)
                    )
                }
        ) {
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primaryContainer,
                shadowElevation = 4.dp,
                modifier = Modifier.size(48.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Text(
                        bubbleLabel,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun LotusTrackRow(
    track: AudioFile,
    isActive: Boolean,
    onClick: () -> Unit,
    deviceId: String = "",
    showMenu: Boolean = true,
    playlistId: Long? = null,
    onRemovedFromPlaylist: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val favPaths by PlayerController.favoritePaths.collectAsState()
    val isFavorite = track.path in favPaths

    var cover by remember(track.path) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var menuExpanded by remember { mutableStateOf(false) }
    var showInfoDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var showPlaylistDialog by remember { mutableStateOf(false) }

    LaunchedEffect(track.path) {
        cover = withContext(Dispatchers.IO) {
            ImageUtils.getCoverThumbnail(context, track.path, track.metadata["coverPath"])
        }
    }

    val sampleRate = track.metadata["sampleRate"]?.toIntOrNull() ?: 0
    val bitDepth = track.metadata["bitsPerSample"]?.toIntOrNull() ?: 0
    val durationMs = track.metadata["duration"]?.toLongOrNull() ?: 0L

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(
                if (isActive) MaterialTheme.colorScheme.surfaceContainerLow
                else MaterialTheme.colorScheme.surface
            )
            .clickable(onClick = onClick)
            .padding(vertical = 8.dp, horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(54.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center
        ) {
            if (cover != null) {
                Image(
                    bitmap = cover!!.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                Icon(
                    Icons.Default.MusicNote,
                    null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f),
                    modifier = Modifier.size(24.dp)
                )
            }
        }

        Spacer(Modifier.width(12.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = track.name,
                    style = MaterialTheme.typography.titleMedium,
                    color = if (isActive) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    modifier = Modifier
                        .weight(1f)
                        .basicMarquee()
                )
                if (durationMs > 0) {
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = formatDuration(durationMs),
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontFeatureSettings = "tnum"
                        ),
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f)
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = track.metadata["artist"] ?: "Неизвестный",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (sampleRate > 0 || bitDepth > 0) {
                    Spacer(Modifier.width(8.dp))
                    QualityChip(sampleRate, bitDepth)
                }
            }
        }

        if (showMenu) {
            Box(Modifier.padding(start = 2.dp)) {
                IconButton(
                    onClick = { menuExpanded = true },
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        Icons.Default.MoreVert,
                        "Меню",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                DropdownMenu(
                    expanded = menuExpanded,
                    onDismissRequest = { menuExpanded = false },
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                ) {
                    DropdownMenuItem(
                        text = { Text("Воспроизвести") },
                        leadingIcon = { Icon(Icons.Default.PlayArrow, null) },
                        onClick = {
                            menuExpanded = false
                            onClick()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Играть следующим") },
                        leadingIcon = { Icon(Icons.Default.PlaylistPlay, null) },
                        onClick = {
                            menuExpanded = false
                            PlayerController.playNextInQueue(track)
                            Toast.makeText(context, "Будет воспроизведён следующим", Toast.LENGTH_SHORT).show()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("В очередь") },
                        leadingIcon = { Icon(Icons.Default.QueueMusic, null) },
                        onClick = {
                            menuExpanded = false
                            PlayerController.addToQueue(track)
                            Toast.makeText(context, "Добавлено в конец очереди", Toast.LENGTH_SHORT).show()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text(if (isFavorite) "Убрать из избранного" else "В избранное") },
                        leadingIcon = {
                            Icon(
                                if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                null,
                                tint = if (isFavorite) MaterialTheme.colorScheme.error
                                else LocalContentColor.current
                            )
                        },
                        onClick = {
                            menuExpanded = false
                            scope.launch {
                                val added = PlayerController.toggleFavorite(track.path, context)
                                Toast.makeText(
                                    context,
                                    if (added) "Добавлено в избранное" else "Убрано из избранного",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("Добавить в плейлист") },
                        leadingIcon = { Icon(Icons.Default.PlaylistAdd, null) },
                        onClick = {
                            menuExpanded = false
                            showPlaylistDialog = true
                        }
                    )
                    if (playlistId != null) {
                        DropdownMenuItem(
                            text = { Text("Убрать из плейлиста") },
                            leadingIcon = { Icon(Icons.Default.PlaylistRemove, null) },
                            onClick = {
                                menuExpanded = false
                                scope.launch {
                                    PlayerController.removeTrackFromPlaylist(playlistId, track.path, context)
                                    onRemovedFromPlaylist?.invoke()
                                }
                            }
                        )
                    }
                    DropdownMenuItem(
                        text = { Text("Информация о файле") },
                        leadingIcon = { Icon(Icons.Default.Info, null) },
                        onClick = {
                            menuExpanded = false
                            showInfoDialog = true
                        }
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(vertical = 4.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                    )
                    DropdownMenuItem(
                        text = { Text("Удалить", color = MaterialTheme.colorScheme.error) },
                        leadingIcon = {
                            Icon(Icons.Default.Delete, null, tint = MaterialTheme.colorScheme.error)
                        },
                        onClick = {
                            menuExpanded = false
                            showDeleteDialog = true
                        }
                    )
                }
            }
        }
    }

    if (showInfoDialog) {
        TrackFileInfoDialog(track = track, onDismiss = { showInfoDialog = false })
    }

    if (showPlaylistDialog) {
        AddToPlaylistDialog(track = track, onDismiss = { showPlaylistDialog = false })
    }

    if (showDeleteDialog) {
        DeleteTrackDialog(
            track = track,
            onDismiss = { showDeleteDialog = false },
            onConfirm = { deleteFile ->
                showDeleteDialog = false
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
fun TrackFileInfoDialog(track: AudioFile, onDismiss: () -> Unit) {
    val context = LocalContext.current
    var meta by remember { mutableStateOf<AudioMetadataEntity?>(null) }
    var fileSizeBytes by remember { mutableLongStateOf(0L) }

    LaunchedEffect(track.path) {
        withContext(Dispatchers.IO) {
            meta = AppDatabase.getDatabase(context).audioMetadataDao().getMetadata(track.path)
            val f = File(track.path)
            fileSizeBytes = meta?.fileSize?.takeIf { it > 0 }
                ?: if (f.exists()) f.length() else 0L
        }
    }

    InfoSheetDialog(
        title = "Информация о файле",
        icon = Icons.Default.Info,
        onDismiss = onDismiss
    ) {
        val m = meta
        SpecRow("Название", m?.title?.ifBlank { track.name } ?: track.name)
        SpecRow("Исполнитель", m?.artist?.ifBlank { null } ?: track.metadata["artist"] ?: "—")
        m?.album?.takeIf { it.isNotBlank() }?.let { SpecRow("Альбом", it) }
        m?.genre?.takeIf { it.isNotBlank() }?.let { SpecRow("Жанр", it) }
        m?.year?.takeIf { it > 0 }?.let { SpecRow("Год", it.toString()) }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
        SpecRow("Частота", formatSampleRate(m?.sampleRate ?: track.metadata["sampleRate"]?.toIntOrNull() ?: 0))
        val bits = m?.bitsPerSample ?: track.metadata["bitsPerSample"]?.toIntOrNull() ?: 0
        SpecRow("Битность", if (bits > 0) "$bits бит" else "—")
        SpecRow("Каналы", formatChannels(m?.channels ?: 0))
        m?.codec?.takeIf { it.isNotBlank() }?.let { SpecRow("Кодек", it.uppercase()) }
        m?.format?.takeIf { it.isNotBlank() }?.let { SpecRow("Формат сэмплов", it) }
        m?.bitRate?.takeIf { it > 0 }?.let { SpecRow("Битрейт", "${it / 1000} кбит/с") }
        val dur = m?.duration ?: track.metadata["duration"]?.toLongOrNull() ?: 0L
        if (dur > 0) SpecRow("Длительность", formatDuration(dur))
        if (fileSizeBytes > 0) {
            val mb = fileSizeBytes / (1024.0 * 1024.0)
            SpecRow("Размер", String.format(java.util.Locale.US, "%.2f МБ", mb))
        }
        SpecRow("Путь", track.path)
    }
}

@Composable
fun DeleteTrackDialog(
    track: AudioFile,
    onDismiss: () -> Unit,
    onConfirm: (deleteFile: Boolean) -> Unit
) {
    var deleteFromDisk by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Удалить трек?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    "«${track.name}» будет убран из библиотеки плеера.",
                    style = MaterialTheme.typography.bodyMedium
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { deleteFromDisk = !deleteFromDisk }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = deleteFromDisk,
                        onCheckedChange = { deleteFromDisk = it }
                    )
                    Spacer(Modifier.width(6.dp))
                    Text(
                        "Также удалить файл с устройства",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onConfirm(deleteFromDisk) },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error)
            ) {
                Text("Удалить")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Отмена") }
        }
    )
}

@Composable
fun QualityChip(sampleRate: Int, bitDepth: Int) {
    if (sampleRate == 0 && bitDepth == 0) return
    val isDark = isSystemInDarkTheme()
    val hiRes = sampleRate > 48000 || bitDepth > 16
    val label = buildString {
        if (bitDepth > 0) append("${bitDepth}bit")
        if (sampleRate > 0) {
            if (isNotEmpty()) append("/")
            append(
                when {
                    sampleRate >= 352800 -> "352.8"
                    sampleRate >= 192000 -> "192"
                    sampleRate >= 176400 -> "176.4"
                    sampleRate >= 96000 -> "96"
                    sampleRate >= 88200 -> "88.2"
                    sampleRate >= 48000 -> "48"
                    else -> "44.1"
                }
            )
        }
    }

    val hiResColor = if (isDark) HiResAmberDark else HiResAmberLight
    Surface(
        shape = RoundedCornerShape(5.dp),
        color = if (hiRes) hiResColor.copy(alpha = 0.14f)
        else MaterialTheme.colorScheme.surfaceContainerHighest,
        border = if (hiRes) BorderStroke(0.5.dp, hiResColor.copy(alpha = 0.35f)) else null
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontFeatureSettings = "tnum"
            ),
            fontWeight = if (hiRes) FontWeight.SemiBold else FontWeight.Medium,
            color = if (hiRes) hiResColor
            else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f),
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

fun formatDuration(ms: Long): String {
    val min = TimeUnit.MILLISECONDS.toMinutes(ms)
    val sec = TimeUnit.MILLISECONDS.toSeconds(ms) % 60
    return "%d:%02d".format(min, sec)
}