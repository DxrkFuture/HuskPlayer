package com.dxrkfuture.usbhuskplayer.streaming

import android.graphics.Bitmap
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Album
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.annotation.StringRes
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dxrkfuture.usbhuskplayer.LocalBottomContentPadding
import com.dxrkfuture.usbhuskplayer.LotusTrackRow
import com.dxrkfuture.usbhuskplayer.R
import com.dxrkfuture.usbhuskplayer.Utils.AppLanguageManager
import com.dxrkfuture.usbhuskplayer.Utils.AudioFile
import com.dxrkfuture.usbhuskplayer.Utils.ImageUtils
import com.dxrkfuture.usbhuskplayer.Utils.PlayerController
import com.dxrkfuture.usbhuskplayer.Utils.StreamSourceEntity
import com.dxrkfuture.usbhuskplayer.ui.components.HairlineDivider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private sealed class BrowseLevel {
    open val title: String = ""
    @get:StringRes
    open val titleRes: Int? = null

    data class SubsonicRoot(override val title: String) : BrowseLevel()
    data object SubsonicArtists : BrowseLevel() {
        override val titleRes: Int = R.string.remote_artists
    }
    data class SubsonicArtistAlbums(val artistId: String, override val title: String) : BrowseLevel()
    data object SubsonicAlbums : BrowseLevel() {
        override val titleRes: Int = R.string.remote_albums
    }
    data class SubsonicAlbumTracks(val albumId: String, override val title: String) : BrowseLevel()
    data object SubsonicFolders : BrowseLevel() {
        override val titleRes: Int = R.string.remote_folders
    }
    data class SubsonicIndexes(val folderId: String?, override val title: String) : BrowseLevel()
    data class SubsonicDirectory(val dirId: String, override val title: String) : BrowseLevel()

    data class WebDavFolder(val urlOrPath: String, override val title: String) : BrowseLevel()
    data class FtpFolder(val remotePath: String, override val title: String) : BrowseLevel()
}

@Composable
fun RemoteSourceBrowserScreen(
    source: StreamSourceEntity,
    deviceId: String,
    onBackToRoot: () -> Unit,
    onPlayFromQueue: (AudioFile, List<AudioFile>) -> Unit
) {
    val context = LocalContext.current
    val bottomPadding = LocalBottomContentPadding.current
    val currentTrack by PlayerController.currentTrack.collectAsState()
    val sourceType = remember(source.type) { StreamSourceType.fromDb(source.type) }

    val initialLevel = remember(source.id, source.type, source.path) {
        when (sourceType) {
            StreamSourceType.OPENSUBSONIC -> BrowseLevel.SubsonicRoot(source.name)
            StreamSourceType.WEBDAV -> BrowseLevel.WebDavFolder(source.path.ifBlank { "/" }, source.name)
            StreamSourceType.FTP -> BrowseLevel.FtpFolder(source.path.ifBlank { "/" }, source.name)
            StreamSourceType.RADIO -> BrowseLevel.WebDavFolder("/", source.name)
        }
    }

    var stack by remember(source.id) { mutableStateOf(listOf(initialLevel)) }
    val currentLevel = stack.last()

    var items by remember { mutableStateOf<List<RemoteBrowseItem>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var reloadNonce by remember { mutableIntStateOf(0) }

    fun navigateUp() {
        if (stack.size > 1) {
            stack = stack.dropLast(1)
        } else {
            onBackToRoot()
        }
    }

    BackHandler { navigateUp() }

    LaunchedEffect(source.id, currentLevel, reloadNonce) {
        isLoading = true
        errorMessage = null

        val result: Result<List<RemoteBrowseItem>> = when (currentLevel) {
            is BrowseLevel.SubsonicRoot -> Result.success(
                listOf(
                    RemoteBrowseItem.Section(
                        "artists",
                        AppLanguageManager.getString(context, R.string.remote_artists),
                        AppLanguageManager.getString(context, R.string.remote_artists_subtitle)
                    ),
                    RemoteBrowseItem.Section(
                        "albums",
                        AppLanguageManager.getString(context, R.string.remote_albums),
                        AppLanguageManager.getString(context, R.string.remote_albums_subtitle)
                    ),
                    RemoteBrowseItem.Section(
                        "folders",
                        AppLanguageManager.getString(context, R.string.remote_folders),
                        AppLanguageManager.getString(context, R.string.remote_folders_subtitle)
                    )
                )
            )
            is BrowseLevel.SubsonicArtists -> OpenSubsonicClient.getArtists(context, source)
            is BrowseLevel.SubsonicArtistAlbums -> OpenSubsonicClient.getArtistAlbums(context, source, currentLevel.artistId)
            is BrowseLevel.SubsonicAlbums -> OpenSubsonicClient.getAlbumList2(context, source)
            is BrowseLevel.SubsonicAlbumTracks -> OpenSubsonicClient.getAlbumTracks(context, source, currentLevel.albumId)
            is BrowseLevel.SubsonicFolders -> OpenSubsonicClient.getMusicFolders(context, source)
            is BrowseLevel.SubsonicIndexes -> OpenSubsonicClient.getIndexes(context, source, currentLevel.folderId)
            is BrowseLevel.SubsonicDirectory -> OpenSubsonicClient.getMusicDirectory(context, source, currentLevel.dirId)
            is BrowseLevel.WebDavFolder -> WebDavClient.listDirectory(context, source, currentLevel.urlOrPath)
            is BrowseLevel.FtpFolder -> FtpClientManager.listDirectory(context, source, currentLevel.remotePath)
        }

        isLoading = false
        result.onSuccess { list ->
            items = list
        }.onFailure { err ->
            errorMessage = StreamHttpClients.formatNetworkError(context, err)
        }
    }

    val playableTracks = remember(items) {
        items.mapNotNull { (it as? RemoteBrowseItem.Track)?.audioFile }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = { navigateUp() }) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    currentLevel.titleRes?.let { stringResource(it) } ?: currentLevel.title,
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    when {
                        isLoading -> stringResource(R.string.common_loading)
                        playableTracks.isNotEmpty() && playableTracks.size == items.size ->
                            stringResource(R.string.common_tracks_count, playableTracks.size)
                        else -> stringResource(R.string.remote_items_count, items.size)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                )
            }
            if (playableTracks.isNotEmpty() && !isLoading && errorMessage == null) {
                IconButton(onClick = {
                    onPlayFromQueue(playableTracks.first(), playableTracks)
                }) {
                    Icon(
                        Icons.Default.PlayArrow,
                        stringResource(R.string.library_play_all),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
        HairlineDivider()

        when {
            isLoading -> {
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(bottom = bottomPadding),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator()
                }
            }

            errorMessage != null -> {
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(horizontal = 24.dp)
                        .padding(bottom = bottomPadding),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(
                            errorMessage ?: stringResource(R.string.remote_connection_error),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error
                        )
                        Spacer(Modifier.height(12.dp))
                        FilledTonalButton(onClick = { reloadNonce++ }) {
                            Icon(Icons.Default.Refresh, null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(stringResource(R.string.common_retry))
                        }
                    }
                }
            }

            items.isEmpty() -> {
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(bottom = bottomPadding),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Default.FolderOpen,
                            null,
                            Modifier.size(44.dp),
                            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            stringResource(R.string.remote_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            else -> {
                LazyColumn(
                    contentPadding = PaddingValues(top = 4.dp, bottom = bottomPadding),
                    modifier = Modifier.fillMaxSize()
                ) {
                    itemsIndexed(
                        items,
                        key = { idx, item ->
                            when (item) {
                                is RemoteBrowseItem.Section -> "sec_${item.id}"
                                is RemoteBrowseItem.Folder -> "fld_${item.path}_$idx"
                                is RemoteBrowseItem.Artist -> "art_${item.id}_$idx"
                                is RemoteBrowseItem.Album -> "alb_${item.id}_$idx"
                                is RemoteBrowseItem.Track -> "trk_${item.audioFile.path}_$idx"
                            }
                        }
                    ) { index, item ->
                        when (item) {
                            is RemoteBrowseItem.Section -> {
                                BrowseFolderRow(
                                    title = item.name,
                                    subtitle = item.subtitle,
                                    icon = when (item.id) {
                                        "artists" -> Icons.Default.Person
                                        "albums" -> Icons.Default.Album
                                        else -> Icons.Default.Folder
                                    },
                                    coverUrl = null,
                                    onClick = {
                                        val next = when (item.id) {
                                            "artists" -> BrowseLevel.SubsonicArtists
                                            "albums" -> BrowseLevel.SubsonicAlbums
                                            else -> BrowseLevel.SubsonicFolders
                                        }
                                        stack = stack + next
                                    }
                                )
                            }

                            is RemoteBrowseItem.Folder -> {
                                BrowseFolderRow(
                                    title = item.name,
                                    subtitle = item.subtitle,
                                    icon = Icons.Default.Folder,
                                    coverUrl = null,
                                    onClick = {
                                        val next = when {
                                            sourceType == StreamSourceType.OPENSUBSONIC && item.path.startsWith("folder:") -> {
                                                val fId = item.path.removePrefix("folder:")
                                                BrowseLevel.SubsonicIndexes(fId, item.name)
                                            }
                                            sourceType == StreamSourceType.OPENSUBSONIC && item.path.startsWith("dir:") -> {
                                                val dId = item.path.removePrefix("dir:")
                                                BrowseLevel.SubsonicDirectory(dId, item.name)
                                            }
                                            sourceType == StreamSourceType.WEBDAV -> {
                                                BrowseLevel.WebDavFolder(item.path, item.name)
                                            }
                                            else -> {
                                                BrowseLevel.FtpFolder(item.path, item.name)
                                            }
                                        }
                                        stack = stack + next
                                    }
                                )
                            }

                            is RemoteBrowseItem.Artist -> {
                                val sub = if (item.albumCount > 0) {
                                    stringResource(R.string.remote_artist_albums, item.albumCount)
                                } else {
                                    stringResource(R.string.remote_artist_single)
                                }
                                BrowseFolderRow(
                                    title = item.name,
                                    subtitle = sub,
                                    icon = Icons.Default.Person,
                                    coverUrl = OpenSubsonicClient.buildCoverArtUrl(source, item.coverArtId),
                                    onClick = {
                                        stack = stack + BrowseLevel.SubsonicArtistAlbums(item.id, item.name)
                                    }
                                )
                            }

                            is RemoteBrowseItem.Album -> {
                                val tracksLabel = if (item.songCount > 0) {
                                    stringResource(R.string.common_tracks_count, item.songCount)
                                } else ""
                                val sub = buildList {
                                    if (item.artist.isNotBlank()) add(item.artist)
                                    if (item.year > 0) add(item.year.toString())
                                    if (tracksLabel.isNotBlank()) add(tracksLabel)
                                }.joinToString(" · ").ifBlank { stringResource(R.string.remote_album_single) }
                                BrowseFolderRow(
                                    title = item.name,
                                    subtitle = sub,
                                    icon = Icons.Default.Album,
                                    coverUrl = item.coverArtUrl,
                                    onClick = {
                                        stack = stack + BrowseLevel.SubsonicAlbumTracks(item.id, item.name)
                                    }
                                )
                            }

                            is RemoteBrowseItem.Track -> {
                                LotusTrackRow(
                                    track = item.audioFile,
                                    isActive = currentTrack?.path == item.audioFile.path,
                                    deviceId = deviceId,
                                    showMenu = false,
                                    onClick = {
                                        onPlayFromQueue(item.audioFile, playableTracks)
                                    }
                                )
                            }
                        }
                        if (index < items.lastIndex) {
                            HairlineDivider(startIndent = 82.dp, endIndent = 20.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrowseFolderRow(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    coverUrl: String?,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    var coverBmp by remember(coverUrl) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(coverUrl) {
        if (!coverUrl.isNullOrBlank()) {
            coverBmp = withContext(Dispatchers.IO) {
                ImageUtils.getCoverThumbnail(context, coverUrl, coverUrl)
            }
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center
        ) {
            if (coverBmp != null) {
                Image(
                    bitmap = coverBmp!!.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                Icon(
                    icon,
                    null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    modifier = Modifier.size(22.dp)
                )
            }
        }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f)) {
            Text(
                title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle.isNotBlank()) {
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Icon(
            Icons.Default.ChevronRight,
            null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f),
            modifier = Modifier.size(20.dp)
        )
    }
}
