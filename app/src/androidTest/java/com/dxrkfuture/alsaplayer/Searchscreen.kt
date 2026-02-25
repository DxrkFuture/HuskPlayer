package com.dxrkfuture.usbhuskplayer

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.MusicNote
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dxrkfuture.usbhuskplayer.Utils.AppDatabase
import com.dxrkfuture.usbhuskplayer.Utils.AudioFile
import com.dxrkfuture.usbhuskplayer.Utils.ImageUtils
import com.dxrkfuture.usbhuskplayer.Utils.PlayerController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private enum class SearchFilter(val label: String) {
    ALL("Все"), TRACKS("Композиции"), ALBUMS("Альбомы"), ARTISTS("Исполнители"), PLAYLISTS("Плейлисты")
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SearchScreen(onTrackSelected: (AudioFile) -> Unit) {
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }

    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(SearchFilter.ALL) }
    var results by remember { mutableStateOf<List<AudioFile>>(emptyList()) }
    var isSearching by remember { mutableStateOf(false) }

    val currentTrack by PlayerController.currentTrack.collectAsState()
    val isPlaying by PlayerController.isPlaying.collectAsState()

    LaunchedEffect(query, filter) {
        if (query.isBlank()) { results = emptyList(); return@LaunchedEffect }
        isSearching = true
        results = withContext(Dispatchers.IO) {
            val sort = when (filter) {
                SearchFilter.ALBUMS -> "ALBUM"
                SearchFilter.ARTISTS -> "ARTIST"
                else -> "NAME"
            }
            db.audioMetadataDao().search(
                query.trim()
            )
                .let { list ->
                    when (sort) {
                        "ALBUM"  -> list.sortedBy { it.album.lowercase() }
                        "ARTIST" -> list.sortedBy { it.artist.lowercase() }
                        else     -> list.sortedBy { it.title.lowercase() }
                    }
                }
                .map { e ->
                    AudioFile(
                        name = e.title.ifBlank { e.path.substringAfterLast('/') },
                        path = e.path,
                        extension = e.path.substringAfterLast('.', ""),
                        lastModified = e.lastModified,
                        metadata = buildMap {
                            if (e.artist.isNotBlank()) put("artist", e.artist)
                            if (e.album.isNotBlank())  put("album", e.album)
                            e.coverPath?.let { put("coverPath", it) }
                            put("sampleRate",    e.sampleRate.toString())
                            put("bitsPerSample", e.bitsPerSample.toString())
                            put("duration",      e.duration.toString())
                        }
                    )
                }
        }
        isSearching = false
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        Spacer(Modifier.height(16.dp))

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            placeholder = { Text("Поиск треков, альбомов, исполнителей...") },
            leadingIcon = { Icon(Icons.Default.Search, null) },
            trailingIcon = {
                AnimatedVisibility(query.isNotEmpty()) {
                    IconButton(onClick = { query = "" }) {
                        Icon(Icons.Default.Clear, "Очистить")
                    }
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
            shape = RoundedCornerShape(14.dp),
            singleLine = true
        )

        Spacer(Modifier.height(10.dp))

        ScrollableTabRow(
            selectedTabIndex = filter.ordinal,
            modifier = Modifier.fillMaxWidth(),
            edgePadding = 12.dp,
            divider = {},
            containerColor = MaterialTheme.colorScheme.background
        ) {
            SearchFilter.entries.forEach { f ->
                Tab(
                    selected = filter == f,
                    onClick = { filter = f },
                    text = { Text(f.label, fontSize = 13.sp) }
                )
            }
        }

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))

        when {
            isSearching -> Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
            query.isBlank() -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(Icons.Default.Search, null, Modifier.size(56.dp),
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f))
                    Spacer(Modifier.height(8.dp))
                    Text("Введите запрос", color = MaterialTheme.colorScheme.onSurface.copy(0.35f))
                }
            }
            results.isEmpty() -> Box(Modifier.fillMaxSize(), Alignment.Center) {
                Text("Ничего не найдено", color = MaterialTheme.colorScheme.onSurface.copy(0.4f))
            }
            else -> LazyColumn(contentPadding = PaddingValues(bottom = 8.dp)) {
                itemsIndexed(results, key = { _, t -> t.path }) { idx, track ->
                    SearchResultRow(
                        track = track,
                        isActive = currentTrack?.path == track.path,
                        isCurrentlyPlaying = currentTrack?.path == track.path && isPlaying,
                        onClick = { onTrackSelected(track) }
                    )
                    if (idx < results.size - 1)
                        HorizontalDivider(
                            Modifier.padding(start = 76.dp),
                            0.4.dp,
                            MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f)
                        )
                }
            }
        }
    }
}

@Composable
private fun SearchResultRow(
    track: AudioFile, isActive: Boolean, isCurrentlyPlaying: Boolean, onClick: () -> Unit
) {
    val context = LocalContext.current
    var cover by remember(track.path) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(track.path) {
        cover = withContext(Dispatchers.IO) {
            ImageUtils.getCoverThumbnail(context, track.path, track.metadata["coverPath"])
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .background(
                if (isActive) MaterialTheme.colorScheme.primaryContainer.copy(0.1f)
                else MaterialTheme.colorScheme.background
            )
            .padding(16.dp, 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(48.dp).clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant),
            Alignment.Center
        ) {
            if (cover != null)
                Image(cover!!.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else
                Icon(Icons.Default.MusicNote, null, Modifier.size(22.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(0.3f))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(track.name, fontSize = 15.sp,
                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Normal,
                color = if (isActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onBackground,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            val sub = listOfNotNull(track.metadata["artist"], track.metadata["album"]).joinToString(" · ")
            if (sub.isNotEmpty())
                Text(sub, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(0.5f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
        }
    }
}