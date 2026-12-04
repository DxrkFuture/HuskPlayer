package com.dxrkfuture.usbhuskplayer.streaming

import android.graphics.Bitmap
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Radio
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.dxrkfuture.usbhuskplayer.CompactFilterChip
import com.dxrkfuture.usbhuskplayer.LocalBottomContentPadding
import com.dxrkfuture.usbhuskplayer.R
import com.dxrkfuture.usbhuskplayer.Utils.AppLanguageManager
import com.dxrkfuture.usbhuskplayer.Utils.AudioFile
import com.dxrkfuture.usbhuskplayer.Utils.ImageUtils
import com.dxrkfuture.usbhuskplayer.Utils.PlayerController
import com.dxrkfuture.usbhuskplayer.ui.components.HairlineDivider
import com.dxrkfuture.usbhuskplayer.ui.theme.LocalDynamicAccent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val CODEC_FLAC_HIRES_KEY = "__FLAC_HIRES__"

private val defaultCodecs = listOf(
    RadioFacetItem("MP3", "MP3"),
    RadioFacetItem("AAC", "AAC"),
    RadioFacetItem("AAC+", "AAC+"),
    RadioFacetItem("FLAC", "FLAC"),
    RadioFacetItem("OGG", "OGG"),
    RadioFacetItem("OPUS", "OPUS")
)

private val defaultCountries = listOf(
    RadioFacetItem("RU", "Russia"),
    RadioFacetItem("US", "United States"),
    RadioFacetItem("DE", "Germany"),
    RadioFacetItem("GB", "United Kingdom"),
    RadioFacetItem("FR", "France"),
    RadioFacetItem("NL", "Netherlands"),
    RadioFacetItem("JP", "Japan"),
    RadioFacetItem("CA", "Canada"),
    RadioFacetItem("IT", "Italy"),
    RadioFacetItem("ES", "Spain")
)

private val defaultTags = listOf(
    RadioFacetItem("pop", "pop"),
    RadioFacetItem("rock", "rock"),
    RadioFacetItem("electronic", "electronic"),
    RadioFacetItem("jazz", "jazz"),
    RadioFacetItem("classical", "classical"),
    RadioFacetItem("chillout", "chillout"),
    RadioFacetItem("ambient", "ambient"),
    RadioFacetItem("news", "news"),
    RadioFacetItem("dance", "dance"),
    RadioFacetItem("house", "house")
)

@Composable
fun RadioBrowserScreen(
    onBack: () -> Unit,
    onPlayFromQueue: (AudioFile, List<AudioFile>) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val bottomPadding = LocalBottomContentPadding.current
    val savedSources by StreamRepository.sources.collectAsState()
    val currentTrack by PlayerController.currentTrack.collectAsState()

    val savedUuids = remember(savedSources) {
        savedSources.mapNotNull { it.stationUuid?.takeIf { u -> u.isNotBlank() } }.toSet()
    }
    val savedUrls = remember(savedSources) {
        savedSources.filter { it.type == StreamSourceType.RADIO.dbKey }.map { it.url }.toSet()
    }

    var searchQuery by remember { mutableStateOf("") }
    var sortOrder by remember { mutableStateOf(RadioSortOrder.POPULAR) }
    var selectedCodec by remember { mutableStateOf<RadioFacetItem?>(null) }
    var selectedCountry by remember { mutableStateOf<RadioFacetItem?>(null) }
    var selectedTag by remember { mutableStateOf<RadioFacetItem?>(null) }

    var sortMenuExpanded by remember { mutableStateOf(false) }
    var formatMenuExpanded by remember { mutableStateOf(false) }
    var countryMenuExpanded by remember { mutableStateOf(false) }
    var tagMenuExpanded by remember { mutableStateOf(false) }

    var availableCodecs by remember { mutableStateOf(defaultCodecs) }
    var availableCountries by remember { mutableStateOf(defaultCountries) }
    var availableTags by remember { mutableStateOf(defaultTags) }

    var stations by remember { mutableStateOf<List<RadioStationDto>>(emptyList()) }
    var isLoading by remember { mutableStateOf(true) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var reloadNonce by remember { mutableIntStateOf(0) }

    BackHandler { onBack() }

    // Подгружаем реальные справочники форматов, стран и жанров с Radio Browser API
    LaunchedEffect(Unit) {
        coroutineScope {
            val codecsDef = async { RadioBrowserApi.getCodecs(20) }
            val countriesDef = async { RadioBrowserApi.getCountries(80) }
            val tagsDef = async { RadioBrowserApi.getTags(50) }

            codecsDef.await().getOrNull()?.takeIf { it.isNotEmpty() }?.let { list ->
                availableCodecs = list
            }
            countriesDef.await().getOrNull()?.takeIf { it.isNotEmpty() }?.let { list ->
                availableCountries = list
            }
            tagsDef.await().getOrNull()?.takeIf { it.isNotEmpty() }?.let { list ->
                availableTags = list
            }
        }
    }

    val hasActiveFilters = sortOrder != RadioSortOrder.POPULAR ||
        selectedCodec != null ||
        selectedCountry != null ||
        selectedTag != null

    fun resetFilters() {
        sortOrder = RadioSortOrder.POPULAR
        selectedCodec = null
        selectedCountry = null
        selectedTag = null
    }

    LaunchedEffect(searchQuery, sortOrder, selectedCodec, selectedCountry, selectedTag, reloadNonce) {
        if (searchQuery.isNotBlank()) {
            delay(400L)
        }
        isLoading = true
        errorMessage = null

        val q = searchQuery.trim()
        val isHiResPreset = selectedCodec?.key == CODEC_FLAC_HIRES_KEY
        val codecParam = when {
            isHiResPreset -> "FLAC"
            else -> selectedCodec?.key.orEmpty()
        }
        val bitrateMin = if (isHiResPreset) 900 else 0
        val countryParam = selectedCountry?.key.orEmpty()
        val tagParam = selectedTag?.key.orEmpty()

        val result: Result<List<RadioStationDto>> = when {
            q.isEmpty() && !hasActiveFilters -> {
                RadioBrowserApi.getTopStations(30)
            }
            isHiResPreset -> {
                val hiResAttempt = RadioBrowserApi.searchStations(
                    name = q,
                    tag = tagParam,
                    codec = "FLAC",
                    countryCode = countryParam,
                    bitrateMin = bitrateMin,
                    sortOrder = sortOrder,
                    limit = 40
                )
                if (hiResAttempt.isSuccess && hiResAttempt.getOrNull().orEmpty().isEmpty()) {
                    RadioBrowserApi.searchStations(
                        name = q,
                        tag = tagParam,
                        codec = "FLAC",
                        countryCode = countryParam,
                        sortOrder = sortOrder,
                        limit = 40
                    )
                } else {
                    hiResAttempt
                }
            }
            else -> {
                val primary = RadioBrowserApi.searchStations(
                    name = q,
                    tag = tagParam,
                    codec = codecParam,
                    countryCode = countryParam,
                    sortOrder = sortOrder,
                    limit = 40
                )
                if (q.isNotEmpty() && tagParam.isEmpty() && primary.isSuccess && primary.getOrNull().orEmpty().isEmpty()) {
                    RadioBrowserApi.searchStations(
                        tag = q,
                        codec = codecParam,
                        countryCode = countryParam,
                        sortOrder = sortOrder,
                        limit = 40
                    )
                } else {
                    primary
                }
            }
        }

        isLoading = false
        result.onSuccess { list ->
            stations = list
        }.onFailure { err ->
            errorMessage = StreamHttpClients.formatNetworkError(context, err)
        }
    }

    Column(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    stringResource(R.string.radio_browser_title),
                    style = MaterialTheme.typography.titleLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    if (isLoading) {
                        stringResource(R.string.radio_searching)
                    } else {
                        stringResource(R.string.radio_stations_count, stations.size)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                )
            }
        }

        OutlinedTextField(
            value = searchQuery,
            onValueChange = { searchQuery = it },
            placeholder = { Text(stringResource(R.string.radio_search_placeholder)) },
            leadingIcon = { Icon(Icons.Default.Search, null, modifier = Modifier.size(20.dp)) },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(onClick = { searchQuery = "" }) {
                        Icon(
                            Icons.Default.Clear,
                            stringResource(R.string.common_clear),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 4.dp)
        )

        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 1. Sort by
            item {
                Box {
                    CompactFilterChip(
                        selected = sortOrder != RadioSortOrder.POPULAR,
                        label = if (sortOrder == RadioSortOrder.POPULAR) {
                            stringResource(R.string.radio_sort_by)
                        } else {
                            stringResource(sortOrder.labelRes)
                        },
                        leadingIcon = {
                            Icon(
                                Icons.AutoMirrored.Filled.Sort,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                        },
                        trailingIcon = {
                            Icon(
                                Icons.Default.KeyboardArrowDown,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                        },
                        onClick = { sortMenuExpanded = true }
                    )
                    DropdownMenu(
                        expanded = sortMenuExpanded,
                        onDismissRequest = { sortMenuExpanded = false },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    ) {
                        RadioSortOrder.entries.forEach { option ->
                            DropdownMenuItem(
                                text = { Text(stringResource(option.labelRes)) },
                                trailingIcon = if (option == sortOrder) {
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
                                    sortOrder = option
                                }
                            )
                        }
                    }
                }
            }

            // 2. Format (codec)
            item {
                Box {
                    CompactFilterChip(
                        selected = selectedCodec != null,
                        label = selectedCodec?.label ?: stringResource(R.string.radio_filter_format),
                        trailingIcon = {
                            Icon(
                                Icons.Default.KeyboardArrowDown,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                        },
                        onClick = { formatMenuExpanded = true }
                    )
                    DropdownMenu(
                        expanded = formatMenuExpanded,
                        onDismissRequest = { formatMenuExpanded = false },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.heightIn(max = 360.dp)
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.radio_filter_all_formats)) },
                            trailingIcon = if (selectedCodec == null) {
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
                                selectedCodec = null
                            }
                        )
                        val hiResItem = RadioFacetItem(
                            CODEC_FLAC_HIRES_KEY,
                            stringResource(R.string.radio_filter_flac_hires)
                        )
                        DropdownMenuItem(
                            text = { Text(hiResItem.label) },
                            trailingIcon = if (selectedCodec?.key == CODEC_FLAC_HIRES_KEY) {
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
                                selectedCodec = hiResItem
                            }
                        )
                        availableCodecs.forEach { codec ->
                            FacetDropdownItem(
                                item = codec,
                                isSelected = selectedCodec?.key == codec.key,
                                onClick = {
                                    formatMenuExpanded = false
                                    selectedCodec = codec
                                }
                            )
                        }
                    }
                }
            }

            // 3. Country
            item {
                Box {
                    CompactFilterChip(
                        selected = selectedCountry != null,
                        label = selectedCountry?.label ?: stringResource(R.string.radio_filter_country),
                        trailingIcon = {
                            Icon(
                                Icons.Default.KeyboardArrowDown,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                        },
                        onClick = { countryMenuExpanded = true }
                    )
                    DropdownMenu(
                        expanded = countryMenuExpanded,
                        onDismissRequest = { countryMenuExpanded = false },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.heightIn(max = 360.dp)
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.radio_filter_all_countries)) },
                            trailingIcon = if (selectedCountry == null) {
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
                                countryMenuExpanded = false
                                selectedCountry = null
                            }
                        )
                        availableCountries.forEach { country ->
                            FacetDropdownItem(
                                item = country,
                                isSelected = selectedCountry?.key == country.key,
                                onClick = {
                                    countryMenuExpanded = false
                                    selectedCountry = country
                                }
                            )
                        }
                    }
                }
            }

            // 4. Genre
            item {
                Box {
                    CompactFilterChip(
                        selected = selectedTag != null,
                        label = selectedTag?.label?.replaceFirstChar { it.uppercase() }
                            ?: stringResource(R.string.radio_filter_genre),
                        trailingIcon = {
                            Icon(
                                Icons.Default.KeyboardArrowDown,
                                contentDescription = null,
                                modifier = Modifier.size(15.dp)
                            )
                        },
                        onClick = { tagMenuExpanded = true }
                    )
                    DropdownMenu(
                        expanded = tagMenuExpanded,
                        onDismissRequest = { tagMenuExpanded = false },
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier.heightIn(max = 360.dp)
                    ) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.radio_filter_all_genres)) },
                            trailingIcon = if (selectedTag == null) {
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
                                tagMenuExpanded = false
                                selectedTag = null
                            }
                        )
                        availableTags.forEach { tag ->
                            FacetDropdownItem(
                                item = tag.copy(label = tag.label.replaceFirstChar { it.uppercase() }),
                                isSelected = selectedTag?.key == tag.key,
                                onClick = {
                                    tagMenuExpanded = false
                                    selectedTag = tag
                                }
                            )
                        }
                    }
                }
            }

            if (hasActiveFilters) {
                item {
                    CompactFilterChip(
                        selected = false,
                        label = stringResource(R.string.common_reset),
                        leadingIcon = {
                            Icon(
                                Icons.Default.Close,
                                contentDescription = null,
                                modifier = Modifier.size(14.dp)
                            )
                        },
                        onClick = { resetFilters() }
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
                            errorMessage ?: stringResource(R.string.radio_load_error),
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

            stations.isEmpty() -> {
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(bottom = bottomPadding),
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(
                            Icons.Default.Radio,
                            null,
                            Modifier.size(44.dp),
                            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            stringResource(R.string.radio_empty),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (hasActiveFilters) {
                            Spacer(Modifier.height(8.dp))
                            TextButton(onClick = { resetFilters() }) {
                                Text(stringResource(R.string.library_reset_filters))
                            }
                        }
                    }
                }
            }

            else -> {
                LazyColumn(
                    contentPadding = PaddingValues(top = 4.dp, bottom = bottomPadding),
                    modifier = Modifier.fillMaxSize()
                ) {
                    itemsIndexed(
                        stations,
                        key = { idx, s -> "${s.stationUuid}_${s.streamUrl}_$idx" }
                    ) { index, station ->
                        val isSaved = (station.stationUuid.isNotBlank() && station.stationUuid in savedUuids) ||
                            (station.streamUrl in savedUrls)
                        val isActive = currentTrack?.path == station.streamUrl

                        RadioStationRow(
                            station = station,
                            isActive = isActive,
                            isSaved = isSaved,
                            onPlay = {
                                val audio = station.toAudioFile(context)
                                onPlayFromQueue(audio, listOf(audio))
                            },
                            onToggleSave = {
                                scope.launch {
                                    val added = StreamRepository.saveRadioBrowserStation(context, station)
                                    Toast.makeText(
                                        context,
                                        AppLanguageManager.getString(
                                            context,
                                            if (added) {
                                                R.string.radio_station_added_toast
                                            } else {
                                                R.string.radio_station_removed_toast
                                            }
                                        ),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        )
                        if (index < stations.lastIndex) {
                            HairlineDivider(startIndent = 82.dp, endIndent = 20.dp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FacetDropdownItem(
    item: RadioFacetItem,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    DropdownMenuItem(
        text = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = item.label,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (item.stationCount > 0) {
                    Spacer(Modifier.width(12.dp))
                    Text(
                        text = item.stationCount.toString(),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
                    )
                }
            }
        },
        trailingIcon = if (isSelected) {
            {
                Icon(
                    Icons.Default.Check,
                    null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
            }
        } else null,
        onClick = onClick
    )
}

@Composable
private fun RadioStationRow(
    station: RadioStationDto,
    isActive: Boolean,
    isSaved: Boolean,
    onPlay: () -> Unit,
    onToggleSave: () -> Unit
) {
    val context = LocalContext.current
    val activeAccent = LocalDynamicAccent.current
    var faviconBmp by remember(station.favicon) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(station.favicon) {
        if (station.favicon.isNotBlank()) {
            faviconBmp = withContext(Dispatchers.IO) {
                ImageUtils.getCoverThumbnail(context, station.streamUrl, station.favicon)
            }
        }
    }

    val subtitle = remember(station.codec, station.bitrate, station.country) {
        buildList {
            if (station.codec.isNotBlank()) add(station.codec.uppercase())
            if (station.bitrate > 0) add("${station.bitrate} kbps")
            if (station.country.isNotBlank()) add(station.country)
        }.joinToString(" · ").ifBlank { extractSafeHost(station.streamUrl) }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onPlay)
            .padding(start = 20.dp, end = 8.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(10.dp))
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center
        ) {
            if (faviconBmp != null) {
                Image(
                    bitmap = faviconBmp!!.asImageBitmap(),
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = ContentScale.Crop
                )
            } else {
                Icon(
                    Icons.Default.Radio,
                    null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.size(22.dp)
                )
            }
            if (isActive) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = 0.50f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.GraphicEq,
                        null,
                        tint = activeAccent,
                        modifier = Modifier.size(22.dp)
                    )
                }
            }
        }

        Spacer(Modifier.width(14.dp))

        Column(Modifier.weight(1f)) {
            Text(
                text = station.name.ifBlank { stringResource(R.string.radio_station_untitled) },
                style = MaterialTheme.typography.titleMedium,
                fontWeight = if (isActive) FontWeight.SemiBold else FontWeight.Medium,
                color = if (isActive) activeAccent else MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        IconButton(
            onClick = onToggleSave,
            modifier = Modifier
                .defaultMinSize(minWidth = 44.dp, minHeight = 44.dp)
                .size(44.dp)
        ) {
            if (isSaved) {
                Box(
                    modifier = Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Default.Check,
                        stringResource(R.string.radio_station_added_cd),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                }
            } else {
                Icon(
                    Icons.Default.Add,
                    stringResource(R.string.radio_station_add_cd),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
            }
        }
    }
}
