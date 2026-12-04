package com.dxrkfuture.usbhuskplayer

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.dxrkfuture.usbhuskplayer.Utils.AppDatabase
import com.dxrkfuture.usbhuskplayer.Utils.AudioMetadataEntity
import com.dxrkfuture.usbhuskplayer.Utils.GlobalUtils
import com.dxrkfuture.usbhuskplayer.Utils.ImageUtils
import com.dxrkfuture.usbhuskplayer.Utils.PlayerController
import com.dxrkfuture.usbhuskplayer.Utils.logError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Full Player tab — adaptive portrait / landscape.
 * Specs & processing path open as scrollable dialogs.
 */
@Composable
fun NowPlayingScreen(deviceId: String) {
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }
    val scope = rememberCoroutineScope()
    val config = LocalConfiguration.current
    val isLandscape = config.screenWidthDp > config.screenHeightDp

    val currentTrack by PlayerController.currentTrack.collectAsState()
    val isPlaying by PlayerController.isPlaying.collectAsState()

    var cover by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    var metadata by remember { mutableStateOf<AudioMetadataEntity?>(null) }

    var showSpecs by remember { mutableStateOf(false) }
    var showPath by remember { mutableStateOf(false) }
    var showLyrics by remember { mutableStateOf(false) }
    var resampleSummary by remember { mutableStateOf<String?>(null) }

    val track = currentTrack

    LaunchedEffect(track?.path) {
        if (track == null) {
            cover = null
            metadata = null
            return@LaunchedEffect
        }
        withContext(Dispatchers.IO) {
            metadata = db.audioMetadataDao().getMetadata(track.path)
            cover = ImageUtils.getCoverForPlayer(context, track.path, track.metadata["coverPath"])

            val saved = db.resampleSettingsDao().getSettings()
            if (saved == null) {
                resampleSummary = null
            } else {
                val targetSr = saved.sampleRateMap.entries.firstOrNull { it.value != 0 }?.value
                val targetBits = saved.bitDepthMap.entries.firstOrNull { it.value != 0 }?.value
                val targetFmt = saved.formatMap.entries.firstOrNull {
                    !it.value.isNullOrBlank() && it.value != "0"
                }?.value
                resampleSummary = when {
                    targetSr == null && targetBits == null && targetFmt == null -> null
                    else -> buildString {
                        targetSr?.let { append(context.getString(R.string.audio_hz_value, it)) }
                        targetBits?.let {
                            if (isNotEmpty()) append(" / ")
                            append(context.getString(R.string.track_info_bits_value, it))
                        }
                        targetFmt?.let {
                            if (isNotEmpty()) append(" / ")
                            append(it)
                        }
                    }
                }
            }
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
    ) {
        if (track == null) {
            EmptyPlayerState()
            return@Box
        }

        if (isLandscape) {
            LandscapePlayer(
                cover = cover,
                title = track.name,
                artist = displayArtist(track.metadata["artist"]),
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
                },
                onSpecs = { showSpecs = true },
                onPath = { showPath = true },
                onLyrics = { showLyrics = true }
            )
        } else {
            PortraitPlayer(
                cover = cover,
                title = track.name,
                artist = displayArtist(track.metadata["artist"]),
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
                },
                onSpecs = { showSpecs = true },
                onPath = { showPath = true },
                onLyrics = { showLyrics = true }
            )
        }
    }

    if (showSpecs) {
        InfoSheetDialog(
            title = stringResource(R.string.track_info_specs_title),
            icon = Icons.Default.Info,
            onDismiss = { showSpecs = false }
        ) {
            val meta = metadata
            val sr = meta?.sampleRate
                ?: track?.metadata?.get("sampleRate")?.toIntOrNull()
                ?: 0
            val bits = meta?.bitsPerSample
                ?: track?.metadata?.get("bitsPerSample")?.toIntOrNull()
                ?: 0
            val channels = meta?.channels ?: 0
            val codec = meta?.codec ?: "—"
            val format = meta?.format ?: track?.extension?.ifBlank { "—" } ?: "—"
            val bitRate = meta?.bitRate?.takeIf { it > 0 }
            val duration = meta?.duration
                ?: track?.metadata?.get("duration")?.toLongOrNull()
                ?: 0L

            SpecRow(stringResource(R.string.track_info_field_sample_rate), formatSampleRate(sr))
            SpecRow(
                stringResource(R.string.track_info_field_bit_depth),
                if (bits > 0) stringResource(R.string.track_info_bits_value, bits) else "—"
            )
            SpecRow(stringResource(R.string.track_info_field_channels), if (channels > 0) "$channels" else "—")
            SpecRow(stringResource(R.string.track_info_field_codec), codec)
            SpecRow(stringResource(R.string.track_info_field_format), format)
            SpecRow(
                stringResource(R.string.track_info_field_bitrate),
                bitRate?.let { stringResource(R.string.track_info_bitrate_value, (it / 1000).toInt()) } ?: "—"
            )
            SpecRow(
                stringResource(R.string.track_info_field_duration),
                if (duration > 0) formatDuration(duration) else "—"
            )
            meta?.album?.let { SpecRow(stringResource(R.string.track_info_field_album), displayAlbum(it)) }
            meta?.year?.takeIf { it > 0 }?.let { SpecRow(stringResource(R.string.track_info_field_year), "$it") }
            SpecRow(stringResource(R.string.track_info_field_path), track?.path ?: "—")
        }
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

    if (showLyrics) {
        InfoSheetDialog(
            title = stringResource(R.string.player_lyrics_title),
            icon = Icons.Default.Description,
            onDismiss = { showLyrics = false }
        ) {
            Text(
                stringResource(R.string.player_lyrics_unavailable),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun PortraitPlayer(
    cover: android.graphics.Bitmap?,
    title: String,
    artist: String,
    isPlaying: Boolean,
    onPrev: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onSpecs: () -> Unit,
    onPath: () -> Unit,
    onLyrics: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp)
            .padding(bottom = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Spacer(Modifier.height(16.dp))

        CoverArt(
            cover = cover,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .widthIn(max = 340.dp)
        )

        Spacer(Modifier.height(24.dp))

        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            minLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth()
        )
        Text(
            artist,
            style = MaterialTheme.typography.bodyLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            minLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp)
        )

        Spacer(Modifier.height(20.dp))

        PlaybackSeekBar(showTimeLabels = true, modifier = Modifier.fillMaxWidth())

        Spacer(Modifier.height(12.dp))

        TransportControls(
            isPlaying = isPlaying,
            onPrev = onPrev,
            onToggle = onToggle,
            onNext = onNext
        )

        Spacer(Modifier.height(20.dp))

        InfoActionRow(onLyrics = onLyrics, onSpecs = onSpecs, onPath = onPath)
    }
}

@Composable
private fun LandscapePlayer(
    cover: android.graphics.Bitmap?,
    title: String,
    artist: String,
    isPlaying: Boolean,
    onPrev: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    onSpecs: () -> Unit,
    onPath: () -> Unit,
    onLyrics: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        CoverArt(
            cover = cover,
            modifier = Modifier
                .fillMaxHeight()
                .aspectRatio(1f)
                .widthIn(max = 280.dp)
        )

        Spacer(Modifier.width(20.dp))

        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight(),
            verticalArrangement = Arrangement.Center
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                minLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                artist,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                minLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp)
            )

            Spacer(Modifier.height(12.dp))

            PlaybackSeekBar(showTimeLabels = true, modifier = Modifier.fillMaxWidth())

            Spacer(Modifier.height(8.dp))

            TransportControls(
                isPlaying = isPlaying,
                onPrev = onPrev,
                onToggle = onToggle,
                onNext = onNext,
                compact = true
            )

            Spacer(Modifier.height(12.dp))

            InfoActionRow(onLyrics = onLyrics, onSpecs = onSpecs, onPath = onPath)
        }
    }
}

@Composable
private fun CoverArt(cover: android.graphics.Bitmap?, modifier: Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(16.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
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
                Modifier.size(56.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
            )
        }
    }
}

@Composable
private fun TransportControls(
    isPlaying: Boolean,
    onPrev: () -> Unit,
    onToggle: () -> Unit,
    onNext: () -> Unit,
    compact: Boolean = false
) {
    val btn = if (compact) 48.dp else 52.dp
    val play = if (compact) 56.dp else 64.dp
    val icon = if (compact) 28.dp else 32.dp
    val playIcon = if (compact) 28.dp else 32.dp

    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(
            onClick = onPrev,
            enabled = PlayerController.hasPrev(),
            modifier = Modifier.size(btn)
        ) {
            Icon(
                Icons.Default.SkipPrevious,
                stringResource(R.string.player_previous),
                Modifier.size(icon),
                tint = if (PlayerController.hasPrev())
                    MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
            )
        }

        FilledIconButton(
            onClick = onToggle,
            modifier = Modifier.size(play),
            shape = CircleShape,
            colors = IconButtonDefaults.filledIconButtonColors(
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
            )
        ) {
            Icon(
                if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                stringResource(if (isPlaying) R.string.player_pause else R.string.player_play),
                Modifier.size(playIcon)
            )
        }

        IconButton(
            onClick = onNext,
            enabled = PlayerController.hasNext(),
            modifier = Modifier.size(btn)
        ) {
            Icon(
                Icons.Default.SkipNext,
                stringResource(R.string.player_next),
                Modifier.size(icon),
                tint = if (PlayerController.hasNext())
                    MaterialTheme.colorScheme.onSurface
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
            )
        }
    }
}

@Composable
private fun InfoActionRow(
    onLyrics: () -> Unit,
    onSpecs: () -> Unit,
    onPath: () -> Unit
) {
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onLyrics) {
            Icon(
                Icons.Default.Description,
                contentDescription = stringResource(R.string.player_lyrics_title),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        IconButton(onClick = onSpecs) {
            Icon(
                Icons.Default.Info,
                contentDescription = stringResource(R.string.player_specs_cd),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        IconButton(onClick = onPath) {
            Icon(
                Icons.Default.Tune,
                contentDescription = stringResource(R.string.player_processing_cd),
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun EmptyPlayerState() {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(
                Icons.Default.MusicNote,
                null,
                Modifier.size(56.dp),
                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f)
            )
            Spacer(Modifier.height(12.dp))
            Text(
                stringResource(R.string.player_empty_title),
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)
            )
            Text(
                stringResource(R.string.player_empty_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f),
                modifier = Modifier.padding(top = 4.dp)
            )
        }
    }
}