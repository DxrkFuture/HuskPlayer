package com.dxrkfuture.alsaplayer

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.material3.TabRowDefaults.tabIndicatorOffset
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dxrkfuture.alsaplayer.Utils.AlsaUtils
import com.dxrkfuture.alsaplayer.Utils.AppDatabase
import com.dxrkfuture.alsaplayer.Utils.AudioFile
import com.dxrkfuture.alsaplayer.Utils.CoverFileManager
import com.dxrkfuture.alsaplayer.Utils.ImageUtils
import com.dxrkfuture.alsaplayer.Utils.NativeAudioPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

enum class LibraryTab {
    ALL_TRACKS, ARTISTS, ALBUMS
}

// Кэш для обложек
val coverCache = mutableMapOf<String, android.graphics.Bitmap?>()

// Кэш для метаданных треков
val trackMetadataCache = mutableMapOf<String, com.dxrkfuture.alsaplayer.Utils.AudioMetadataEntity?>()

// Состояние для поиска с дебаунсом
private val searchFlow = MutableStateFlow("")

data class TrackWithCover(
    val audioFile: AudioFile,
    val coverBitmap: android.graphics.Bitmap?
)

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
    var selectedTabIndex by remember { mutableIntStateOf(0) }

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

    // Дебаунс для поиска
    LaunchedEffect(searchQuery) {
        searchFlow.value = searchQuery
    }

    // Используем оптимизированный загрузчик данных
    val (artistsWithCount, albumsWithCount, tracksWithCovers, isLoading, errorMessage) = rememberLibraryDataLoader(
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
                viewMode = "All"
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
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        MaterialTheme.colorScheme.surface,
                        MaterialTheme.colorScheme.surfaceContainerLow
                    )
                )
            )
    ) {
        Column(
            modifier = Modifier.fillMaxSize()
        ) {
            // Панель поиска и сортировки
            if (activeSearch) {
                SearchBar(
                    searchQuery = searchQuery,
                    onSearchQueryChanged = {
                        searchQuery = it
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
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                ) {

                    // Переключатель вкладок с индикатором
                    TabRow(
                        selectedTabIndex = selectedTabIndex,
                        containerColor = Color.Transparent,
                        contentColor = MaterialTheme.colorScheme.primary,
                        indicator = { tabPositions ->
                            TabRowDefaults.Indicator(
                                modifier = Modifier
                                    .tabIndicatorOffset(tabPositions[selectedTabIndex])
                                    .height(3.dp)
                                    .clip(RoundedCornerShape(3.dp)),
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    ) {
                        listOf(allTracksText, artistsText, albumsText).forEachIndexed { index, title ->
                            val isSelected = selectedTabIndex == index
                            val tabColor by animateColorAsState(
                                targetValue = if (isSelected) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                animationSpec = tween(durationMillis = 200)
                            )

                            Tab(
                                selected = isSelected,
                                onClick = {
                                    selectedTabIndex = index
                                    selectedTab = when (index) {
                                        0 -> LibraryTab.ALL_TRACKS
                                        1 -> LibraryTab.ARTISTS
                                        2 -> LibraryTab.ALBUMS
                                        else -> LibraryTab.ALL_TRACKS
                                    }
                                },
                                icon = {
                                    Icon(
                                        imageVector = when (index) {
                                            0 -> Icons.Default.MusicNote
                                            1 -> Icons.Default.Person
                                            2 -> Icons.Default.Album
                                            else -> Icons.Default.MusicNote
                                        },
                                        contentDescription = title,
                                        tint = tabColor,
                                        modifier = Modifier.size(20.dp)
                                    )
                                },
                                text = {
                                    Text(
                                        text = title,
                                        color = tabColor,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium
                                    )
                                }
                            )
                        }
                    }
                }
            }

            // Контент в зависимости от выбранной вкладки
            when {
                isLoading -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            CircularProgressIndicator(
                                color = MaterialTheme.colorScheme.primary,
                                strokeWidth = 3.dp
                            )
                            Text(
                                text = stringResource(R.string.library_loading),
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                            )
                        }
                    }
                }
                errorMessage != null -> {
                    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Error,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(48.dp)
                            )
                            Text(
                                text = errorMessage,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(horizontal = 24.dp),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
                else -> {
                    when (viewMode) {
                        "AuthorDetail" -> TracksList(
                            tracksWithCovers = tracksWithCovers,
                            title = selectedArtist ?: artistText,
                            onTrackSelected = onTrackSelected
                        )
                        "AlbumDetail" -> TracksList(
                            tracksWithCovers = tracksWithCovers,
                            title = selectedAlbum ?: albumText,
                            onTrackSelected = onTrackSelected
                        )
                        "Search" -> {
                            if (searchQuery.isEmpty()) {
                                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(16.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Search,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f),
                                            modifier = Modifier.size(64.dp)
                                        )
                                        Text(
                                            text = enterQueryText,
                                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                                        )
                                    }
                                }
                            } else if (tracksWithCovers.isEmpty()) {
                                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(16.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.SearchOff,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f),
                                            modifier = Modifier.size(64.dp)
                                        )
                                        Text(
                                            text = noResultsText.format(searchQuery),
                                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.padding(horizontal = 24.dp)
                                        )
                                    }
                                }
                            } else {
                                TracksList(
                                    tracksWithCovers = tracksWithCovers,
                                    title = searchResultsText.format(tracksWithCovers.size),
                                    onTrackSelected = onTrackSelected
                                )
                            }
                        }
                        else -> { // "All"
                            when (selectedTab) {
                                LibraryTab.ALL_TRACKS -> TracksList(
                                    tracksWithCovers = tracksWithCovers,
                                    title = allTracksCountText.format(tracksWithCovers.size),
                                    onTrackSelected = onTrackSelected
                                )
                                LibraryTab.ARTISTS -> ArtistsList(
                                    artists = artistsWithCount,
                                    onArtistSelected = { artist ->
                                        selectedArtist = artist
                                        viewMode = "AuthorDetail"
                                    }
                                )
                                LibraryTab.ALBUMS -> AlbumsList(
                                    albums = albumsWithCount,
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

        // Кнопка поиска
        if (!activeSearch) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(bottom = 24.dp, end = 24.dp),
                contentAlignment = Alignment.BottomEnd
            ) {
                FloatingActionButton(
                    onClick = {
                        activeSearch = true
                        searchQuery = ""
                    },
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = Color.White,
                    modifier = Modifier
                        .size(56.dp)
                        .shadow(8.dp, CircleShape)
                ) {
                    Icon(
                        Icons.Default.Search,
                        searchText,
                        modifier = Modifier.size(24.dp)
                    )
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

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        elevation = CardDefaults.cardElevation(4.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        shape = RoundedCornerShape(16.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Search,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp)
            )

            Spacer(modifier = Modifier.width(12.dp))

            OutlinedTextField(
                value = searchQuery,
                onValueChange = onSearchQueryChanged,
                modifier = Modifier.weight(0.5f),
                placeholder = {
                    Text(
                        text = searchHint,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                    )
                },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(
                    onSearch = { /* Можно добавить обработку нажатия Enter */ }
                ),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    disabledContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                    disabledIndicatorColor = Color.Transparent
                ),
                trailingIcon = {
                    if (searchQuery.isNotEmpty()) {
                        IconButton(
                            onClick = { onSearchQueryChanged("") },
                            modifier = Modifier.size(24.dp)
                        ) {
                            Icon(
                                Icons.Default.Close,
                                clearText,
                                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                            )
                        }
                    }
                }
            )

            Spacer(modifier = Modifier.width(12.dp))

            IconButton(
                onClick = onClose,
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.ArrowBack,
                    closeSearchText,
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
fun TracksList(
    tracksWithCovers: List<TrackWithCover>,
    title: String,
    onTrackSelected: (AudioFile) -> Unit
) {
    // Строки ресурсов для списка треков
    val noTracksText = stringResource(R.string.library_no_tracks)

    if (tracksWithCovers.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.MusicOff,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f),
                    modifier = Modifier.size(64.dp)
                )
                Text(
                    text = noTracksText,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                )
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            contentPadding = PaddingValues(vertical = 8.dp)
        ) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    Text(
                        text = "${tracksWithCovers.size}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold
                    )
                }
            }
            items(
                items = tracksWithCovers,
                key = { it.audioFile.path } // Стабильный ключ для оптимизации
            ) { trackWithCover ->
                TrackCard(trackWithCover, onTrackSelected)
            }
        }
    }
}

@Composable
fun ArtistsList(
    artists: List<ArtistWithTrackCount>,
    onArtistSelected: (String) -> Unit
) {
    // Строки ресурсов для списка исполнителей
    val noArtistsText = stringResource(R.string.library_no_artists)
    val artistsCountText = stringResource(R.string.library_artists_count)

    if (artists.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.PersonOff,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f),
                    modifier = Modifier.size(64.dp)
                )
                Text(
                    text = noArtistsText,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                )
            }
        }
    } else {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            contentPadding = PaddingValues(vertical = 16.dp, horizontal = 16.dp)
        ) {
            item {
                Text(
                    text = artistsCountText.format(artists.size),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(bottom = 8.dp)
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
    albums: List<AlbumWithTrackCount>,
    onAlbumSelected: (String) -> Unit
) {
    // Строки ресурсов для списка альбомов
    val noAlbumsText = stringResource(R.string.library_no_albums)
    val albumsCountText = stringResource(R.string.library_albums_count)

    if (albums.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Album,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f),
                    modifier = Modifier.size(64.dp)
                )
                Text(
                    text = noAlbumsText,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                )
            }
        }
    } else {
        val configuration = LocalConfiguration.current
        val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val columns = if (isLandscape) 3 else 2

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp)
        ) {
            Text(
                text = albumsCountText.format(albums.size),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(vertical = 16.dp)
            )

            LazyVerticalGrid(
                columns = GridCells.Fixed(columns),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize()
            ) {
                items(albums) { album ->
                    AlbumCard(album, onAlbumSelected)
                }
            }
        }
    }
}

@Composable
fun ArtistCard(
    artist: ArtistWithTrackCount,
    onArtistSelected: (String) -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onArtistSelected(artist.name) },
        shape = RoundedCornerShape(12.dp),
        elevation = CardDefaults.cardElevation(2.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.primary,
                                MaterialTheme.colorScheme.secondary
                            )
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = artist.name.take(1).uppercase(),
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = Color.White
                )
            }

            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = artist.name,
                    fontWeight = FontWeight.Medium,
                    fontSize = 16.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )

                Text(
                    text = stringResource(R.string.library_artist_tracks, artist.trackCount),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )
            }

            Icon(
                imageVector = Icons.Default.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
fun AlbumCard(
    album: AlbumWithTrackCount,
    onAlbumSelected: (String) -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .height(200.dp)
            .clickable { onAlbumSelected(album.name) },
        shape = RoundedCornerShape(12.dp),
        elevation = CardDefaults.cardElevation(4.dp)
    ) {
        Box(
            modifier = Modifier.fillMaxSize()
        ) {
            // Фон с градиентом
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                                MaterialTheme.colorScheme.secondary.copy(alpha = 0.7f)
                            )
                        )
                    )
            )

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                // Иконка альбома
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(
                            Color.White.copy(alpha = 0.2f),
                            RoundedCornerShape(8.dp)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.Album,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(32.dp)
                    )
                }

                // Название альбома
                Column {
                    Text(
                        text = album.name,
                        fontWeight = FontWeight.Bold,
                        fontSize = 14.sp,
                        color = Color.White,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )

                    Text(
                        text = stringResource(R.string.library_album_tracks, album.trackCount),
                        fontSize = 10.sp,
                        color = Color.White.copy(alpha = 0.8f)
                    )
                }
            }
        }
    }
}

// Структуры данных для результатов запросов
data class ArtistWithTrackCount(
    val name: String,
    val trackCount: Int
)

data class AlbumWithTrackCount(
    val name: String,
    val trackCount: Int
)

data class LibraryDataState(
    val artists: List<ArtistWithTrackCount>,
    val albums: List<AlbumWithTrackCount>,
    val tracks: List<TrackWithCover>,
    val isLoading: Boolean,
    val errorMessage: String?
)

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

    var artists by remember { mutableStateOf(emptyList<ArtistWithTrackCount>()) }
    var albums by remember { mutableStateOf(emptyList<AlbumWithTrackCount>()) }
    var tracksWithCovers by remember { mutableStateOf(emptyList<TrackWithCover>()) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    val loadErrorTemplate = stringResource(R.string.library_load_error)

    LaunchedEffect(viewMode, selectedArtist, selectedAlbum, sortOption) {
        // Дебаунс для поиска
        kotlinx.coroutines.delay(300)

        scope.launch {
            isLoading = true
            errorMessage = null
            try {
                when (viewMode) {
                    "AuthorDetail", "AlbumDetail", "Search" -> {
                        // Загружаем треки без обложек
                        val tracks = loadTracks(db, viewMode, selectedArtist, selectedAlbum, searchQuery, sortOption)

                        // Кэшируем метаданные
                        tracks.forEach { audioFile ->
                            val metadata = db.audioMetadataDao().getMetadata(audioFile.path)
                            metadata?.let { trackMetadataCache[audioFile.path] = it }
                        }

                        // Сначала показываем треки без обложек
                        tracksWithCovers = tracks.map { TrackWithCover(it, null) }

                        // Затем лениво загружаем обложки в фоне
                        scope.launch(Dispatchers.IO) {
                            val loadedCovers = loadCoversLazy(context, db, tracks)
                            withContext(Dispatchers.Main) {
                                tracksWithCovers = tracks.zip(loadedCovers) { track, cover ->
                                    TrackWithCover(track, cover)
                                }
                            }
                        }
                    }
                    else -> { // "All"
                        // Параллельная загрузка артистов, альбомов и треков
                        val artistsDeferred = scope.async(Dispatchers.IO) {
                            db.audioMetadataDao().getAllArtists()
                                .map { artistName ->
                                    val trackCount = db.audioMetadataDao().getTrackCountByArtist(artistName)
                                    ArtistWithTrackCount(artistName, trackCount)
                                }
                        }

                        val albumsDeferred = scope.async(Dispatchers.IO) {
                            db.audioMetadataDao().getAllAlbums()
                                .map { albumName ->
                                    val trackCount = db.audioMetadataDao().getTrackCountByAlbum(albumName)
                                    AlbumWithTrackCount(albumName, trackCount)
                                }
                        }

                        val tracksDeferred = scope.async(Dispatchers.IO) {
                            loadTracks(db, "All", null, null, "", sortOption)
                        }

                        artists = artistsDeferred.await()
                        albums = albumsDeferred.await()
                        val tracks = tracksDeferred.await()

                        // Кэшируем метаданные
                        tracks.forEach { audioFile ->
                            val metadata = db.audioMetadataDao().getMetadata(audioFile.path)
                            metadata?.let { trackMetadataCache[audioFile.path] = it }
                        }

                        // Сначала показываем треки без обложек
                        tracksWithCovers = tracks.map { TrackWithCover(it, null) }

                        // Затем лениво загружаем обложки в фоне
                        scope.launch(Dispatchers.IO) {
                            val loadedCovers = loadCoversLazy(context, db, tracks)
                            withContext(Dispatchers.Main) {
                                tracksWithCovers = tracks.zip(loadedCovers) { track, cover ->
                                    TrackWithCover(track, cover)
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                errorMessage = loadErrorTemplate.format(e.message ?: "")
            } finally {
                isLoading = false
            }
        }
    }

    return LibraryDataState(artists, albums, tracksWithCovers, isLoading, errorMessage)
}

// Оптимизированная загрузка треков
private suspend fun loadTracks(
    db: AppDatabase,
    viewMode: String,
    selectedArtist: String?,
    selectedAlbum: String?,
    searchQuery: String,
    sortOption: String
): List<AudioFile> = withContext(Dispatchers.IO) {
    val dao = db.audioMetadataDao()

    val entities = when (viewMode) {
        "AuthorDetail" -> selectedArtist?.let { dao.getByArtist(it) } ?: emptyList()
        "AlbumDetail" -> selectedAlbum?.let { dao.getByAlbum(it) } ?: emptyList()
        "Search" -> if (searchQuery.isNotBlank()) dao.search(searchQuery, sortOption) else emptyList()
        else -> dao.getAllAudioFilesByName()
    }

    return@withContext entities.map { entity ->
        AudioFile(
            name = entity.title ?: File(entity.path).nameWithoutExtension,
            path = entity.path,
            extension = File(entity.path).extension,
            lastModified = entity.lastModified,
            metadata = buildMap {
                entity.artist?.let { put("artist", it) }
                entity.album?.let { put("album", it) }
                entity.genre?.let { put("genre", it) }
                entity.composer?.let { put("composer", it) }
                entity.year?.let { put("year", it.toString()) }
                entity.sampleRate?.let { put("sampleRate", it.toString()) }
                entity.channels?.let { put("channels", it.toString()) }
                entity.bitsPerSample?.let { put("bitsPerSample", it.toString()) }
                entity.format?.let { put("format", it) }
                entity.duration?.let { put("duration", it.toString()) }
                entity.bitRate?.let { put("bitRate", it.toString()) }
            }
        )
    }.sortTracks(sortOption)
}

private suspend fun loadCoverFromFile(context: android.content.Context, coverPath: String?): android.graphics.Bitmap? =
    withContext(Dispatchers.IO) {
        if (coverPath.isNullOrEmpty()) return@withContext null

        try {
            val file = File(coverPath)
            if (file.exists() && file.length() > 0) {
                android.graphics.BitmapFactory.decodeFile(coverPath)
            } else {
                null
            }
        } catch (e: Exception) {
            null
        }
    }

// Обновим функцию loadCoversLazy:
private suspend fun loadCoversLazy(
    context: android.content.Context,
    db: AppDatabase,
    tracks: List<AudioFile>
): List<android.graphics.Bitmap?> = withContext(Dispatchers.IO) {
    val dao = db.audioMetadataDao()

    return@withContext tracks.map { audioFile ->
        // Проверяем кэш обложек
        coverCache[audioFile.path]?.let { return@map it }

        // Проверяем кэш метаданных
        val metadata = trackMetadataCache[audioFile.path] ?: run {
            val md = dao.getMetadata(audioFile.path)
            md?.let { trackMetadataCache[audioFile.path] = it }
            md
        }

        val coverBitmap = metadata?.coverPath?.let { coverPath ->
            // Загружаем миниатюру для списка
            ImageUtils.getCoverThumbnail(context, audioFile.path, coverPath)
        } ?: run {
            // Если нет coverPath, пытаемся получить обложку из аудиофайла
            try {
                val coverBytes = NativeAudioPlayer.nativeGetCoverArt(audioFile.path)
                if (coverBytes != null && coverBytes.isNotEmpty()) {
                    // Декодируем и масштабируем до миниатюры
                    val bitmap = android.graphics.BitmapFactory.decodeByteArray(coverBytes, 0, coverBytes.size)
                    if (bitmap != null) {
                        // Масштабируем до размера миниатюры
                        scaleBitmapForThumbnail(bitmap)
                    } else {
                        null
                    }
                } else {
                    null
                }
            } catch (e: Exception) {
                null
            }
        }

        // Сохраняем в кэш
        coverBitmap?.let { coverCache[audioFile.path] = it }
        coverBitmap
    }
}

// Вспомогательная функция для масштабирования до миниатюры
private fun scaleBitmapForThumbnail(bitmap: android.graphics.Bitmap): android.graphics.Bitmap {
    val targetSize = 100 // Размер миниатюры
    return try {
        val width = bitmap.width
        val height = bitmap.height

        if (width <= targetSize && height <= targetSize) {
            return bitmap
        }

        val ratio = width.toFloat() / height.toFloat()
        val newWidth: Int
        val newHeight: Int

        if (width > height) {
            newWidth = targetSize
            newHeight = (targetSize / ratio).toInt()
        } else {
            newHeight = targetSize
            newWidth = (targetSize * ratio).toInt()
        }

        android.graphics.Bitmap.createScaledBitmap(bitmap, newWidth, newHeight, true)
    } catch (e: Exception) {
        bitmap
    }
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

@Composable
fun TrackCard(trackWithCover: TrackWithCover, onTrackSelected: (AudioFile) -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var coverBitmap by remember { mutableStateOf(trackWithCover.coverBitmap) }

    // Обновим TrackCard - функцию загрузки обложки в LaunchedEffect:
    LaunchedEffect(trackWithCover.audioFile.path) {
        if (coverBitmap == null) {
            coverBitmap = withContext(Dispatchers.IO) {
                // Проверяем кэш
                coverCache[trackWithCover.audioFile.path] ?: run {
                    val db = AppDatabase.getDatabase(context)
                    // Проверяем кэш метаданных
                    val metadata = trackMetadataCache[trackWithCover.audioFile.path] ?: run {
                        val md = db.audioMetadataDao().getMetadata(trackWithCover.audioFile.path)
                        md?.let { trackMetadataCache[trackWithCover.audioFile.path] = it }
                        md
                    }

                    val bitmap = metadata?.coverPath?.let { coverPath ->
                        // Загружаем миниатюру
                        ImageUtils.getCoverThumbnail(context, trackWithCover.audioFile.path, coverPath)
                    } ?: run {
                        // Пытаемся получить обложку из аудиофайла
                        try {
                            val coverBytes = NativeAudioPlayer.nativeGetCoverArt(trackWithCover.audioFile.path)
                            if (coverBytes != null && coverBytes.isNotEmpty()) {
                                // Декодируем и масштабируем
                                val tempBitmap = android.graphics.BitmapFactory.decodeByteArray(coverBytes, 0, coverBytes.size)
                                tempBitmap?.let { scaleBitmapForThumbnail(it) }
                            } else {
                                null
                            }
                        } catch (e: Exception) {
                            null
                        }
                    }

                    // Сохраняем в кэш
                    bitmap?.let { coverCache[trackWithCover.audioFile.path] = it }
                    bitmap
                }
            }
        }
    }

    // Строки ресурсов для карточки трека
    val unknownArtistText = stringResource(R.string.library_unknown_artist)
    val unknownAlbumText = stringResource(R.string.library_unknown_album)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .clickable {
                scope.launch(Dispatchers.IO) {
                    AlsaUtils.savePlaybackState(trackWithCover.audioFile.path, 0, false)
                }
                onTrackSelected(trackWithCover.audioFile)
            },
        shape = RoundedCornerShape(12.dp),
        elevation = CardDefaults.cardElevation(2.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow
        )
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Обложка с плейсхолдером
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(
                        brush = if (coverBitmap == null)
                            Brush.verticalGradient(
                                colors = listOf(
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.1f),
                                    MaterialTheme.colorScheme.secondary.copy(alpha = 0.1f)
                                )
                            )
                        else
                            Brush.verticalGradient(listOf(Color.Transparent, Color.Transparent)),
                        shape = RoundedCornerShape(8.dp)
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (coverBitmap != null) {
                    Image(
                        bitmap = coverBitmap!!.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    // Показываем плейсхолдер пока грузится
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            // Информация о треке
            Column(
                modifier = Modifier.weight(1f)
            ) {
                // Название трека
                Text(
                    text = trackWithCover.audioFile.name,
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface
                )

                // Исполнитель и альбом
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Исполнитель
                    Text(
                        text = trackWithCover.audioFile.metadata["artist"] ?: unknownArtistText,
                        fontSize = 14.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )

                    // Качество звука
                    val sampleRate = trackWithCover.audioFile.metadata["sampleRate"]?.toIntOrNull()
                    val bitsPerSample = trackWithCover.audioFile.metadata["bitsPerSample"]?.toIntOrNull()
                    val qualityText = if (sampleRate != null && bitsPerSample != null) {
                        "${sampleRate / 1000}k/${bitsPerSample}b"
                    } else null

                    if (qualityText != null) {
                        Badge(
                            containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f),
                            contentColor = MaterialTheme.colorScheme.primary
                        ) {
                            Text(
                                text = qualityText,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    }

                    Spacer(modifier = Modifier.width(8.dp))

                    // Формат файла
                    Badge(
                        containerColor = MaterialTheme.colorScheme.secondary.copy(alpha = 0.1f),
                        contentColor = MaterialTheme.colorScheme.secondary
                    ) {
                        Text(
                            text = trackWithCover.audioFile.extension.uppercase(),
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold
                        )
                    }
                }

                // Дополнительная информация
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Альбом
                    trackWithCover.audioFile.metadata["album"]?.let { album ->
                        if (album.isNotEmpty()) {
                            Text(
                                text = album,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        } else {
                            Text(
                                text = unknownAlbumText,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    // Длительность
                    trackWithCover.audioFile.metadata["duration"]?.toLongOrNull()?.let { durationMs ->
                        if (durationMs > 0) {
                            Text(
                                text = formatDuration(durationMs),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                                fontWeight = FontWeight.Medium
                            )
                        }
                    }
                }
            }
        }
    }
}

// Функция для форматирования длительности
private fun formatDuration(durationMs: Long): String {
    val totalSeconds = durationMs / 1000
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return String.format("%02d:%02d", minutes, seconds)
}