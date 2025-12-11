package com.dxrkfuture.alsaplayer

import android.content.res.Configuration
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SearchBar
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dxrkfuture.alsaplayer.Utils.AppDatabase
import com.dxrkfuture.alsaplayer.Utils.AudioFile
import com.dxrkfuture.alsaplayer.Utils.LibraryStateEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import com.dxrkfuture.alsaplayer.Utils.AlsaUtils

@Composable
fun LibraryScreen(
    modifier: Modifier = Modifier,
    onTrackSelected: (AudioFile) -> Unit
) {
    val configuration = LocalConfiguration.current
    val orientation = configuration.orientation
    val isLandscape = orientation == Configuration.ORIENTATION_LANDSCAPE

    var viewMode by remember { mutableStateOf("All") }
    var selectedArtist by remember { mutableStateOf<String?>(null) }
    var selectedAlbum by remember { mutableStateOf<String?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var sortOption by remember { mutableStateOf("NAME") }
    var activeSearch by remember { mutableStateOf(false) }

    val stateManager = rememberLibraryStateManager(
        viewMode = viewMode,
        selectedArtist = selectedArtist,
        selectedAlbum = selectedAlbum,
        searchQuery = searchQuery,
        sortOption = sortOption
    )

    val (artists, albums, tracks, isLoading, errorMessage) = rememberLibraryDataLoader(
        viewMode = viewMode,
        selectedArtist = selectedArtist,
        selectedAlbum = selectedAlbum,
        searchQuery = searchQuery,
        sortOption = sortOption
    )

    // Обработчик возврата
    fun handleBack() {
        when {
            activeSearch -> {
                activeSearch = false
                searchQuery = ""
            }
            viewMode != "All" -> {
                viewMode = "All"
                selectedArtist = null
                selectedAlbum = null
            }
        }
    }

    // Определяем заголовок в зависимости от режима
    val screenTitle = when (viewMode) {
        "AuthorDetail" -> selectedArtist ?: "Исполнитель"
        "AlbumDetail" -> selectedAlbum ?: "Альбом"
        "Search" -> "Поиск"
        else -> "Библиотека"
    }

    Scaffold(
        topBar = {
            LibraryTopBar(
                title = screenTitle,
                showBackButton = viewMode != "All",
                onBackClick = ::handleBack,
                searchQuery = searchQuery,
                onSearchQueryChanged = { searchQuery = it },
                onSearchActiveChanged = { active ->
                    activeSearch = active
                    if (active) viewMode = "Search"
                },
                isSearchActive = activeSearch,
                onSortSelected = { sortOption = it }
            )
        }
    ) { innerPadding ->
        if (isLandscape) {
            Row(
                modifier = modifier
                    .fillMaxSize()
                //    .padding(innerPadding)
            ) {
                // Панель навигации (20% ширины)
                NavigationPanel(
                    modifier = Modifier.weight(0.3f),
                    artists = artists,
                    albums = albums,
                    selectedArtist = selectedArtist,
                    selectedAlbum = selectedAlbum,
                    onArtistSelected = { artist ->
                        selectedArtist = artist
                        viewMode = "AuthorDetail"
                    },
                    onAlbumSelected = { album ->
                        selectedAlbum = album
                        viewMode = "AlbumDetail"
                    }
                )

                VerticalDivider(modifier = Modifier.width(1.dp).fillMaxHeight())

                // Основной контент (80% ширины)
                ContentPanel(
                    modifier = Modifier.weight(0.7f),
                    showTiles = false,
                    viewMode = viewMode,
                    artists = artists,
                    albums = albums,
                    tracks = tracks,
                    isLoading = isLoading,
                    errorMessage = errorMessage,
                    onArtistSelected = { artist ->
                        selectedArtist = artist
                        viewMode = "AuthorDetail"
                    },
                    onAlbumSelected = { album ->
                        selectedAlbum = album
                        viewMode = "AlbumDetail"
                    },
                    onTrackSelected = onTrackSelected
                )
            }
        } else {
            ContentPanel(
                modifier = modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                showTiles = true,
                viewMode = viewMode,
                artists = artists,
                albums = albums,
                tracks = tracks,
                isLoading = isLoading,
                errorMessage = errorMessage,
                onArtistSelected = { artist ->
                    selectedArtist = artist
                    viewMode = "AuthorDetail"
                },
                onAlbumSelected = { album ->
                    selectedAlbum = album
                    viewMode = "AlbumDetail"
                },
                onTrackSelected = onTrackSelected
            )
        }
    }

    // Сохранение состояния при изменениях
    LaunchedEffect(viewMode, selectedArtist, selectedAlbum, searchQuery, sortOption) {
        stateManager.persistState()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryTopBar(
    title: String,
    showBackButton: Boolean,
    onBackClick: () -> Unit,
    searchQuery: String,
    onSearchQueryChanged: (String) -> Unit,
    onSearchActiveChanged: (Boolean) -> Unit,
    isSearchActive: Boolean,
    onSortSelected: (String) -> Unit
) {
    if (isSearchActive) {
        TopAppBar(
            title = {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Кнопка назад вместо стрелки
                    IconButton(
                        onClick = {
                            onSearchActiveChanged(false)
                            onSearchQueryChanged("")
                        }
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Назад"
                        )
                    }

                    // Поле поиска
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = onSearchQueryChanged,
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
                        placeholder = { Text("Поиск...") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(
                            onSearch = { onSearchActiveChanged(false) }
                        ),
                        trailingIcon = {
                            if (searchQuery.isNotEmpty()) {
                                IconButton(onClick = { onSearchQueryChanged("") }) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = "Очистить"
                                    )
                                }
                            }
                        },
                        colors = TextFieldDefaults.outlinedTextFieldColors(
                            containerColor = Color.Transparent,
                            unfocusedBorderColor = Color.Transparent
                        )
                    )
                }
            },
            navigationIcon = { } // Скрываем стандартную навигационную иконку
        )
    } else {
        TopAppBar(
            title = { Text(title) },
            navigationIcon = {
                if (showBackButton) {
                    IconButton(onClick = onBackClick) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Назад"
                        )
                    }
                }
            },
            actions = {
                // Кнопка поиска
                IconButton(onClick = { onSearchActiveChanged(true) }) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = "Поиск"
                    )
                }

                // Кнопка сортировки
                SortSelector(onSortSelected = onSortSelected)
            }
        )
    }
}

@Composable
private fun rememberLibraryStateManager(
    viewMode: String,
    selectedArtist: String?,
    selectedAlbum: String?,
    searchQuery: String,
    sortOption: String
): LibraryStateManager {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val db = remember { AppDatabase.getDatabase(context) }

    return remember {
        object : LibraryStateManager {
            override fun persistState() {
                scope.launch(Dispatchers.IO) {
                    db.libraryStateDao().saveState(
                        LibraryStateEntity(
                            viewType = viewMode,
                            selectedArtist = selectedArtist,
                            selectedAlbum = selectedAlbum,
                            searchText = searchQuery,
                            sortOption = sortOption
                        )
                    )
                }
            }
        }
    }
}

interface LibraryStateManager {
    fun persistState()
}

@Composable
private fun rememberLibraryDataLoader(
    viewMode: String,
    selectedArtist: String?,
    selectedAlbum: String?,
    searchQuery: String,
    sortOption: String
): LibraryDataState {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val db = remember { AppDatabase.getDatabase(context) }

    var artists by remember { mutableStateOf(emptyList<String>()) }
    var albums by remember { mutableStateOf(emptyList<String>()) }
    var tracks by remember { mutableStateOf(emptyList<AudioFile>()) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(viewMode, selectedArtist, selectedAlbum, searchQuery, sortOption) {
        scope.launch {
            isLoading = true
            try {
                when (viewMode) {
                    "AuthorDetail" -> selectedArtist?.let { artist ->
                        tracks = withContext(Dispatchers.IO) {
                            db.audioMetadataDao().getByArtist(artist)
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
                                .sortTracks(sortOption)
                        }
                    } ?: run { tracks = emptyList() }

                    "AlbumDetail" -> selectedAlbum?.let { album ->
                        tracks = withContext(Dispatchers.IO) {
                            db.audioMetadataDao().getByAlbum(album)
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
                                .sortTracks(sortOption)
                        }
                    } ?: run { tracks = emptyList() }

                    "Search" -> {
                        if (searchQuery.isNotBlank()) {
                            tracks = withContext(Dispatchers.IO) {
                                db.audioMetadataDao().search(searchQuery, sortOption)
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
                                    .sortTracks(sortOption)
                            }
                        } else {
                            tracks = emptyList()
                        }
                    }

                    else -> { // "All"
                        artists = withContext(Dispatchers.IO) {
                            db.audioMetadataDao().getAllArtists()
                        }
                        albums = withContext(Dispatchers.IO) {
                            db.audioMetadataDao().getAllAlbums()
                        }
                        tracks = withContext(Dispatchers.IO) {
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
                                .sortTracks(sortOption)
                        }
                    }
                }
            } catch (e: Exception) {
                errorMessage = "Ошибка загрузки: ${e.message}"
            } finally {
                isLoading = false
            }
        }
    }

    return LibraryDataState(artists, albums, tracks, isLoading, errorMessage)
}

private fun List<AudioFile>.sortTracks(sortOption: String): List<AudioFile> {
    return when (sortOption) {
        "NAME" -> sortedBy { it.name.lowercase() }
        "DATE" -> sortedByDescending { it.lastModified }
        "ALBUM" -> sortedBy { it.metadata["album"]?.lowercase() ?: "" }
        "ARTIST" -> sortedBy { it.metadata["artist"]?.lowercase() ?: "" }
        else -> this
    }
}

data class LibraryDataState(
    val artists: List<String>,
    val albums: List<String>,
    val tracks: List<AudioFile>,
    val isLoading: Boolean,
    val errorMessage: String?
)


@Composable
fun NavigationPanel(
    modifier: Modifier = Modifier,
    artists: List<String>,
    albums: List<String>,
    selectedArtist: String?,
    selectedAlbum: String?,
    onArtistSelected: (String) -> Unit,
    onAlbumSelected: (String) -> Unit
) {
    Column(modifier = modifier.padding(8.dp)) {
        Text(
            text = "Исполнители",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(8.dp)
        )
        LazyColumn(modifier = Modifier.weight(1f)) {
            items(artists) { artist ->
                NavigationItem(
                    text = artist,
                    isSelected = artist == selectedArtist,
                    onClick = { onArtistSelected(artist) }
                )
            }
        }

        HorizontalDivider(modifier = Modifier.padding(vertical = 8.dp))

        Text(
            text = "Альбомы",
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(8.dp)
        )
        LazyColumn(modifier = Modifier.weight(1f)) {
            items(albums) { album ->
                NavigationItem(
                    text = album,
                    isSelected = album == selectedAlbum,
                    onClick = { onAlbumSelected(album) }
                )
            }
        }
    }
}

@Composable
fun NavigationItem(
    text: String,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(
            containerColor = if (isSelected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            }
        )
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(16.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun ContentPanel(
    modifier: Modifier = Modifier,
    showTiles: Boolean,
    viewMode: String,
    artists: List<String>,
    albums: List<String>,
    tracks: List<AudioFile>,
    isLoading: Boolean,
    errorMessage: String?,
    onArtistSelected: (String) -> Unit,
    onAlbumSelected: (String) -> Unit,
    onTrackSelected: (AudioFile) -> Unit
) {
    Column(modifier = modifier) { // Убрали горизонтальный padding


        // Плитки исполнителей/альбомов (только в портрете и основном режиме)
        if (showTiles && viewMode == "All") {
            if (artists.isNotEmpty()) {
                Text(
                    "Исполнители",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
                LazyRow(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    items(artists) { artist ->
                        ArtistAlbumTile(
                            title = artist,
                            onClick = { onArtistSelected(artist) }
                        )
                    }
                }
            }

            if (albums.isNotEmpty()) {
                Text(
                    "Альбомы",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
                LazyRow(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                ) {
                    items(albums) { album ->
                        ArtistAlbumTile(
                            title = album,
                            onClick = { onAlbumSelected(album) }
                        )
                    }
                }
            }
        }

        // Список треков
        when {
            isLoading -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            }
            errorMessage != null -> {
                Text(
                    text = errorMessage,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.padding(16.dp)
                )
            }
            tracks.isNotEmpty() -> {
                Text(
                    "Треки (${tracks.size})",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
                LazyColumn(modifier = Modifier.weight(1f)) {
                    items(tracks) { track ->
                        TrackCard(track, onTrackSelected)
                    }
                }
            }
            else -> {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text("Библиотека пустая? Возможно в настройка не выбрана папка с музыкой или нету доступных аудиофайлов")
                }
            }
        }
    }
}

@Composable
fun ArtistAlbumTile(
    title: String,
    onClick: () -> Unit
) {
    Card(
        modifier = Modifier
            .padding(end = 8.dp)
            .clickable(onClick = onClick)
    ) {
        Text(
            text = title,
            modifier = Modifier.padding(16.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
fun TrackCard(audio: AudioFile, onTrackSelected: (AudioFile) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clickable {
                // Сохраняем состояние воспроизведения перед переходом
                scope.launch(Dispatchers.IO) {
                    AlsaUtils.savePlaybackState(audio.path, 0, false)
                }
                onTrackSelected(audio)
            },
        elevation = CardDefaults.cardElevation(2.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            // Название трека - сверху
            Text(
                text = audio.name,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            // Информационная строка - снизу
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Исполнитель
                Text(
                    text = audio.metadata["artist"] ?: "Неизвестный исполнитель",
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )

                // Качество звука (если доступно)
                val sampleRate = audio.metadata["sampleRate"]?.toIntOrNull()
                val bitsPerSample = audio.metadata["bitsPerSample"]?.toIntOrNull()
                val qualityText = if (sampleRate != null && bitsPerSample != null) {
                    "${sampleRate / 1000}kHz/${bitsPerSample}bit"
                } else null

                if (qualityText != null) {
                    Text(
                        text = qualityText,
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 8.dp)
                    )
                }

                // Формат файла
                Text(
                    text = audio.extension.uppercase(),
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                )
            }
        }
    }
}

@Composable
fun SortSelector(
    onSortSelected: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }

    Box(modifier = Modifier.wrapContentSize(Alignment.TopStart)) {
        IconButton(onClick = { expanded = true }) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.Sort,
                contentDescription = "Sort options"
            )
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            DropdownMenuItem(
                text = { Text("По названию") },
                onClick = {
                    onSortSelected("NAME")
                    expanded = false
                }
            )
            DropdownMenuItem(
                text = { Text("По дате") },
                onClick = {
                    onSortSelected("DATE")
                    expanded = false
                }
            )
            DropdownMenuItem(
                text = { Text("По альбому") },
                onClick = {
                    onSortSelected("ALBUM")
                    expanded = false
                }
            )
            DropdownMenuItem(
                text = { Text("По исполнителю") },
                onClick = {
                    onSortSelected("ARTIST")
                    expanded = false
                }
            )
        }
    }
}