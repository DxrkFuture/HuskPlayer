package com.dxrkfuture.alsaplayer

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.ImeAction
import com.dxrkfuture.alsaplayer.Utils.AlsaUtils

enum class LibraryTab {
    ALL_TRACKS, ARTISTS, ALBUMS
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryScreen(
    modifier: Modifier = Modifier,
    onTrackSelected: (AudioFile) -> Unit,
    onBack: () -> Unit
) {
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    var viewMode by remember { mutableStateOf("All") }
    var selectedArtist by remember { mutableStateOf<String?>(null) }
    var selectedAlbum by remember { mutableStateOf<String?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var sortOption by remember { mutableStateOf("NAME") }
    var activeSearch by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableStateOf(LibraryTab.ALL_TRACKS) }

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
                selectedTab = LibraryTab.ALL_TRACKS
            }
            else -> onBack()
        }
    }

    BackHandler {
        handleBack()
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
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            Column(
                modifier = Modifier.fillMaxSize()
            ) {
                // Показываем переключатель вкладок только в основном режиме
                if (viewMode == "All" && !activeSearch) {
                    SingleChoiceSegmentedButtonRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        SegmentedButton(
                            selected = selectedTab == LibraryTab.ALL_TRACKS,
                            onClick = { selectedTab = LibraryTab.ALL_TRACKS },
                            shape = SegmentedButtonDefaults.itemShape(index = 0, count = 3)
                        ) {
                            Text("Все треки")
                        }
                        SegmentedButton(
                            selected = selectedTab == LibraryTab.ARTISTS,
                            onClick = { selectedTab = LibraryTab.ARTISTS },
                            shape = SegmentedButtonDefaults.itemShape(index = 1, count = 3)
                        ) {
                            Text("Исполнители")
                        }
                        SegmentedButton(
                            selected = selectedTab == LibraryTab.ALBUMS,
                            onClick = { selectedTab = LibraryTab.ALBUMS },
                            shape = SegmentedButtonDefaults.itemShape(index = 2, count = 3)
                        ) {
                            Text("Альбомы")
                        }
                    }
                }

                // Контент в зависимости от выбранной вкладки
                when {
                    isLoading -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                    errorMessage != null -> {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                text = errorMessage,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(16.dp)
                            )
                        }
                    }
                    else -> {
                        when (viewMode) {
                            "AuthorDetail" -> TracksList(
                                tracks = tracks,
                                title = selectedArtist ?: "Исполнитель",
                                onTrackSelected = onTrackSelected
                            )
                            "AlbumDetail" -> TracksList(
                                tracks = tracks,
                                title = selectedAlbum ?: "Альбом",
                                onTrackSelected = onTrackSelected
                            )
                            "Search" -> SearchContent(
                                tracks = tracks,
                                searchQuery = searchQuery,
                                onTrackSelected = onTrackSelected
                            )
                            else -> { // "All"
                                when (selectedTab) {
                                    LibraryTab.ALL_TRACKS -> TracksList(
                                        tracks = tracks,
                                        title = "Все треки (${tracks.size})",
                                        onTrackSelected = onTrackSelected
                                    )
                                    LibraryTab.ARTISTS -> ArtistsList(
                                        artists = artists,
                                        onArtistSelected = { artist ->
                                            selectedArtist = artist
                                            viewMode = "AuthorDetail"
                                        }
                                    )
                                    LibraryTab.ALBUMS -> AlbumsList(
                                        albums = albums,
                                        onAlbumSelected = { album ->
                                            selectedAlbum = album
                                            viewMode = "AlbumDetail"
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

    // Сохранение состояния при изменениях
    LaunchedEffect(viewMode, selectedArtist, selectedAlbum, searchQuery, sortOption) {
        stateManager.persistState()
    }
}

@Composable
fun TracksList(
    tracks: List<AudioFile>,
    title: String,
    onTrackSelected: (AudioFile) -> Unit
) {
    if (tracks.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Нет треков")
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            item {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
            items(tracks) { track ->
                TrackCard(track, onTrackSelected)
            }
        }
    }
}

@Composable
fun ArtistsList(
    artists: List<String>,
    onArtistSelected: (String) -> Unit
) {
    if (artists.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Нет исполнителей")
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            item {
                Text(
                    text = "Исполнители (${artists.size})",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
            items(artists) { artist ->
                ArtistCard(artist, onArtistSelected)
            }
        }
    }
}

@Composable
fun AlbumsList(
    albums: List<String>,
    onAlbumSelected: (String) -> Unit
) {
    if (albums.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Нет альбомов")
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            item {
                Text(
                    text = "Альбомы (${albums.size})",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )
            }
            items(albums) { album ->
                AlbumCard(album, onAlbumSelected)
            }
        }
    }
}

@Composable
fun SearchContent(
    tracks: List<AudioFile>,
    searchQuery: String,
    onTrackSelected: (AudioFile) -> Unit
) {
    if (searchQuery.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Введите запрос для поиска")
        }
    } else if (tracks.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text("Ничего не найдено по запросу \"$searchQuery\"")
        }
    } else {
        TracksList(
            tracks = tracks,
            title = "Результаты поиска (${tracks.size})",
            onTrackSelected = onTrackSelected
        )
    }
}

@Composable
fun ArtistCard(
    artist: String,
    onArtistSelected: (String) -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clickable { onArtistSelected(artist) },
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Text(
            text = artist,
            modifier = Modifier.padding(16.dp),
            fontWeight = FontWeight.Medium
        )
    }
}

@Composable
fun AlbumCard(
    album: String,
    onAlbumSelected: (String) -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clickable { onAlbumSelected(album) },
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Text(
            text = album,
            modifier = Modifier.padding(16.dp),
            fontWeight = FontWeight.Medium
        )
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
            navigationIcon = { }
        )
    } else {
        TopAppBar(
            title = {
                Text(
                    title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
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
fun TrackCard(audio: AudioFile, onTrackSelected: (AudioFile) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clickable {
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