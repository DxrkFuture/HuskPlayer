package com.dxrkfuture.alsaplayer

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dxrkfuture.alsaplayer.Utils.AlsaUtils
import com.dxrkfuture.alsaplayer.Utils.AppDatabase
import com.dxrkfuture.alsaplayer.Utils.AudioFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.sp

enum class LibraryTab {
    ALL_TRACKS, ARTISTS, ALBUMS
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryContent(
    modifier: Modifier = Modifier,
    onTrackSelected: (AudioFile) -> Unit,
    onBack: () -> Unit
) {
    var viewMode by remember { mutableStateOf("All") }
    var selectedArtist by remember { mutableStateOf<String?>(null) }
    var selectedAlbum by remember { mutableStateOf<String?>(null) }
    var searchQuery by remember { mutableStateOf("") }
    var sortOption by remember { mutableStateOf("NAME") }
    var activeSearch by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableStateOf(LibraryTab.ALL_TRACKS) }

    // Строки ресурсов для библиотеки
    val allTracksText = stringResource(R.string.library_all_tracks)
    val artistsText = stringResource(R.string.library_artists)
    val albumsText = stringResource(R.string.library_albums)
    val searchText = stringResource(R.string.library_search)
    val enterQueryText = stringResource(R.string.library_enter_query)
    val noResultsText = stringResource(R.string.library_no_results)
    val searchResultsText = stringResource(R.string.library_search_results)
    val allTracksCountText = stringResource(R.string.library_all_tracks_count)
    val artistText = stringResource(R.string.library_artist)
    val albumText = stringResource(R.string.library_album)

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
                viewMode = "All" // Важно: возвращаемся в основной режим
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

    Box(
        modifier = modifier.fillMaxSize()
    ) {
        Column(
            modifier = Modifier.fillMaxSize()
        ) {
            // Панель поиска и сортировки (если нужна)
            if (activeSearch) {
                SearchBar(
                    searchQuery = searchQuery,
                    onSearchQueryChanged = {
                        searchQuery = it
                        // Когда вводим текст в поиск, автоматически переключаемся в режим поиска
                        if (it.isNotEmpty()) {
                            viewMode = "Search"
                        } else {
                            viewMode = "All"
                        }
                    },
                    onClose = {
                        activeSearch = false
                        searchQuery = ""
                        viewMode = "All"
                    }
                )
            }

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
                        Text(allTracksText)
                    }
                    SegmentedButton(
                        selected = selectedTab == LibraryTab.ARTISTS,
                        onClick = { selectedTab = LibraryTab.ARTISTS },
                        shape = SegmentedButtonDefaults.itemShape(index = 1, count = 3)
                    ) {
                        Text(artistsText)
                    }
                    SegmentedButton(
                        selected = selectedTab == LibraryTab.ALBUMS,
                        onClick = { selectedTab = LibraryTab.ALBUMS },
                        shape = SegmentedButtonDefaults.itemShape(index = 2, count = 3)
                    ) {
                        Text(albumsText)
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
                            title = selectedArtist ?: artistText,
                            onTrackSelected = onTrackSelected
                        )
                        "AlbumDetail" -> TracksList(
                            tracks = tracks,
                            title = selectedAlbum ?: albumText,
                            onTrackSelected = onTrackSelected
                        )
                        "Search" -> {
                            // Показываем результаты поиска
                            if (searchQuery.isEmpty()) {
                                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text(enterQueryText)
                                }
                            } else if (tracks.isEmpty()) {
                                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text(noResultsText.format(searchQuery))
                                }
                            } else {
                                TracksList(
                                    tracks = tracks,
                                    title = searchResultsText.format(tracks.size),
                                    onTrackSelected = onTrackSelected
                                )
                            }
                        }
                        else -> { // "All"
                            when (selectedTab) {
                                LibraryTab.ALL_TRACKS -> TracksList(
                                    tracks = tracks,
                                    title = allTracksCountText.format(tracks.size),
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

        // Кнопка поиска в правом нижнем углу
        if (!activeSearch) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = 16.dp, end = 16.dp),
                contentAlignment = Alignment.BottomEnd
            ) {
                FloatingActionButton(
                    onClick = {
                        activeSearch = true
                        // При активации поиска устанавливаем пустой запрос
                        searchQuery = ""
                    }
                ) {
                    Icon(Icons.Default.Search, searchText)
                }
            }
        }
    }
}

@Composable
fun SearchBar(
    searchQuery: String,
    onSearchQueryChanged: (String) -> Unit,
    onClose: () -> Unit
) {
    // Строки ресурсов для поиска
    val searchHint = stringResource(R.string.library_search_hint)
    val clearText = stringResource(R.string.library_clear)
    val closeSearchText = stringResource(R.string.library_close_search)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        OutlinedTextField(
            value = searchQuery,
            onValueChange = onSearchQueryChanged,
            modifier = Modifier.weight(1f),
            placeholder = { Text(searchHint) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(
                onSearch = { /* Можно добавить обработку нажатия Enter */ }
            ),
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { onSearchQueryChanged("") }) {
                        Icon(Icons.Default.Close, clearText)
                    }
                }
            }
        )

        IconButton(onClick = onClose) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, closeSearchText)
        }
    }
}

@Composable
fun TracksList(
    tracks: List<AudioFile>,
    title: String,
    onTrackSelected: (AudioFile) -> Unit
) {
    // Строки ресурсов для списка треков
    val noTracksText = stringResource(R.string.library_no_tracks)

    if (tracks.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(noTracksText)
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
    // Строки ресурсов для списка исполнителей
    val noArtistsText = stringResource(R.string.library_no_artists)
    val artistsCountText = stringResource(R.string.library_artists_count)

    if (artists.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(noArtistsText)
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            item {
                Text(
                    text = artistsCountText.format(artists.size),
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
    // Строки ресурсов для списка альбомов
    val noAlbumsText = stringResource(R.string.library_no_albums)
    val albumsCountText = stringResource(R.string.library_albums_count)

    if (albums.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Text(noAlbumsText)
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            item {
                Text(
                    text = albumsCountText.format(albums.size),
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

    // Загружаем строку ресурса вне LaunchedEffect
    val loadErrorTemplate = stringResource(R.string.library_load_error)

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
                // Используем ранее загруженный шаблон
                errorMessage = loadErrorTemplate.format(e.message ?: "")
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
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    // Строки ресурсов для карточки трека
    val unknownArtistText = stringResource(R.string.library_unknown_artist)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clickable {
                scope.launch(Dispatchers.IO) {
                    AlsaUtils.savePlaybackState(audio.path, 0, false)
                }

                // Обновляем состояние плеера
                // Находим текущий список треков в зависимости от режима
                // Для простоты будем использовать текущие данные из rememberLibraryDataLoader
                // Нужно передать их в PlayerState

                // В реальном приложении нужно передать текущий список треков
                // Здесь используем упрощенный подход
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
                    text = audio.metadata["artist"] ?: unknownArtistText,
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