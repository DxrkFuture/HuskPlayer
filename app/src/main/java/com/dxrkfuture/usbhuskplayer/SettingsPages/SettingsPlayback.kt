package com.dxrkfuture.usbhuskplayer.SettingsPages

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dxrkfuture.usbhuskplayer.R
import com.dxrkfuture.usbhuskplayer.Utils.GlobalUtils
import com.dxrkfuture.usbhuskplayer.Utils.AppDatabase
import com.dxrkfuture.usbhuskplayer.Utils.AppSettings
import com.dxrkfuture.usbhuskplayer.Utils.AudioDevice
import com.dxrkfuture.usbhuskplayer.Utils.BitDepthConverter
import com.dxrkfuture.usbhuskplayer.Utils.ResampleSettings
import com.dxrkfuture.usbhuskplayer.Utils.ResampleSettingsEntity
import com.dxrkfuture.usbhuskplayer.Utils.SampleRateConverter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsPlayback(
    onBack: () -> Unit,
    onSave: (AppSettings) -> Unit,
    modifier: Modifier
) {
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }
    val scope = rememberCoroutineScope()

    // Состояния
    var selectedDevice by remember { mutableStateOf<AudioDevice?>(null) }
    var audioDevices by remember { mutableStateOf<List<AudioDevice>>(emptyList()) }
    var isLoadingDevices by remember { mutableStateOf(true) }
    var isRefreshing by remember { mutableStateOf(false) }
    var resampleSettings by remember {
        mutableStateOf(ResampleSettings.getDefault(context))
    }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }
    var bufferSize by remember { mutableStateOf("1024") }
    var expandedCategory by remember { mutableStateOf<Int?>(null) }

    // Функция загрузки устройств (перемещена из LaunchedEffect)
    fun loadDevices() {
        scope.launch {
            isRefreshing = true
            errorMessage = null
            try {
                audioDevices = GlobalUtils.getAudioDevices()
                // Восстанавливаем выбранное устройство
                val savedDeviceId = withContext(Dispatchers.IO) {
                    db.appSettingsDao().getSettings()?.deviceId
                }
                selectedDevice = audioDevices.firstOrNull { it.id == savedDeviceId }
            } catch (e: Exception) {
                errorMessage = context.getString(R.string.devices_load_error, e.message?.take(50) ?: "")
            } finally {
                isLoadingDevices = false
                isRefreshing = false
            }
        }
    }

    // Загрузка данных
    LaunchedEffect(Unit) {
        scope.launch {
            try {
                // Загружаем настройки
                val settings = withContext(Dispatchers.IO) {
                    db.appSettingsDao().getSettings()
                }
                settings?.let {
                    bufferSize = it.bufferSize.toString()
                }

                // Загружаем настройки ресемплинга
                val resampleSettingsEntity = withContext(Dispatchers.IO) {
                    db.resampleSettingsDao().getSettings()
                }
                resampleSettingsEntity?.let {
                    resampleSettings = ResampleSettings(
                        sampleRateMap = it.sampleRateMap,
                        bitDepthMap = it.bitDepthMap,
                        formatMap = it.formatMap
                    )
                }

                // Загружаем устройства
                loadDevices()
            } catch (e: Exception) {
                errorMessage = context.getString(R.string.settings_load_error, e.message ?: "")
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.settings_playback_title),
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            )
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            // Прокручиваемая часть с настройками
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 72.dp) // Отступ снизу для кнопок
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Карточка выбора устройства
                DeviceSelectionCard(
                    devices = audioDevices,
                    selectedDevice = selectedDevice,
                    isLoading = isLoadingDevices,
                    isRefreshing = isRefreshing,
                    onDeviceSelected = { device ->
                        selectedDevice = device
                    },
                    onRefresh = { loadDevices() }
                )

                // Карточка настройки буфера
                BufferSettingsCard(
                    bufferSize = bufferSize,
                    onBufferSizeChange = { bufferSize = it }
                )

                // Карточка ресемплинга
                ResamplingSettingsCard(
                    resampleSettings = resampleSettings,
                    expandedCategory = expandedCategory,
                    onCategoryClick = { category ->
                        expandedCategory = if (expandedCategory == category) null else category
                    },
                    onSampleRateChange = { key, value ->
                        val newMap = resampleSettings.sampleRateMap.toMutableMap()
                        newMap[key] = SampleRateConverter.stringToValue(context, value)
                        resampleSettings = resampleSettings.copy(sampleRateMap = newMap)
                    },
                    onBitDepthChange = { key, value ->
                        val newMap = resampleSettings.bitDepthMap.toMutableMap()
                        newMap[key] = BitDepthConverter.stringToValue(context, value)
                        resampleSettings = resampleSettings.copy(bitDepthMap = newMap)
                    },
                    onFormatChange = { key, value ->
                        val newMap = resampleSettings.formatMap.toMutableMap()
                        newMap[key] = value
                        resampleSettings = resampleSettings.copy(formatMap = newMap)
                    }
                )
            }

            // Зафиксированные кнопки внизу
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .background(
                        MaterialTheme.colorScheme.surface.copy(alpha = 0.95f)
                    )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    OutlinedButton(
                        onClick = onBack,
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        Text(
                            text = stringResource(R.string.back),
                            fontWeight = FontWeight.Medium,
                            fontSize = 16.sp
                        )
                    }

                    Button(
                        onClick = {
                            scope.launch(Dispatchers.IO) {
                                isSaving = true
                                try {
                                    val bufferSizeInt = try {
                                        bufferSize.toInt().coerceIn(512, 65536)
                                    } catch (e: NumberFormatException) {
                                        1024
                                    }

                                    val newSettings = AppSettings(
                                        deviceId = selectedDevice?.id ?: "",
                                        musicFolder = "",
                                        lastPlayedFile = "",
                                        bufferSize = bufferSizeInt
                                    )
                                    db.appSettingsDao().saveSettings(newSettings)

                                    val resampleSettingsEntity = ResampleSettingsEntity(
                                        id = 0,
                                        sampleRateMap = resampleSettings.sampleRateMap,
                                        bitDepthMap = resampleSettings.bitDepthMap,
                                        formatMap = resampleSettings.formatMap
                                    )
                                    db.resampleSettingsDao().saveSettings(resampleSettingsEntity)

                                    withContext(Dispatchers.Main) {
                                        onSave(newSettings)
                                    }
                                } catch (e: Exception) {
                                    errorMessage = context.getString(R.string.save_error, e.message ?: "")
                                } finally {
                                    isSaving = false
                                }
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .height(48.dp),
                        enabled = selectedDevice != null && !isSaving,
                        shape = RoundedCornerShape(12.dp)
                    ) {
                        if (isSaving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.save),
                                fontWeight = FontWeight.Medium,
                                fontSize = 16.sp
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceSelectionCard(
    devices: List<AudioDevice>,
    selectedDevice: AudioDevice?,
    isLoading: Boolean,
    isRefreshing: Boolean,
    onDeviceSelected: (AudioDevice) -> Unit,
    onRefresh: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.audio_device),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier.size(40.dp)
                ) {
                    if (isRefreshing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = stringResource(R.string.refresh),
                            tint = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            if (isLoading) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(100.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        CircularProgressIndicator(
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = stringResource(R.string.searching_devices),
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else if (devices.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(100.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.SpeakerPhone,
                            contentDescription = null,
                            modifier = Modifier.size(40.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = stringResource(R.string.no_audio_devices_found),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 300.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(devices) { device ->
                        DeviceItem(
                            device = device,
                            isSelected = selectedDevice?.id == device.id,
                            onClick = { onDeviceSelected(device) }
                        )
                    }
                }
            }

            selectedDevice?.let { device ->
                Divider(
                    modifier = Modifier.padding(vertical = 8.dp),
                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f)
                            ),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    Spacer(modifier = Modifier.width(12.dp))

                    Column {
                        Text(
                            text = device.name,
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            text = device.id,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceItem(
    device: AudioDevice,
    isSelected: Boolean,
    onClick: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceVariant
        },
        onClick = onClick
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(CircleShape)
                    .background(
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.surface
                        }
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Speaker,
                    contentDescription = null,
                    tint = if (isSelected) MaterialTheme.colorScheme.onPrimary
                    else MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp)
                )
            }

            Spacer(modifier = Modifier.width(16.dp))

            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = device.name,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer
                    else MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = device.id,
                    fontSize = 12.sp,
                    color = if (isSelected) MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.7f)
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (isSelected) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}

@Composable
private fun BufferSettingsCard(
    bufferSize: String,
    onBufferSizeChange: (String) -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.buffer_settings),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Icon(
                    imageVector = Icons.Default.Timer,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
            }

            OutlinedTextField(
                value = bufferSize,
                onValueChange = { newValue ->
                    if (newValue.all { it.isDigit() }) {
                        onBufferSizeChange(newValue)
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                label = {
                    Text(
                        text = stringResource(R.string.buffer_size_label),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                },
                shape = RoundedCornerShape(12.dp)
            )

            Text(
                text = stringResource(R.string.buffer_size_description),
                fontSize = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 20.sp
            )
        }
    }
}

@Composable
private fun ResamplingSettingsCard(
    resampleSettings: ResampleSettings,
    expandedCategory: Int?,
    onCategoryClick: (Int) -> Unit,
    onSampleRateChange: (String, String) -> Unit,
    onBitDepthChange: (String, String) -> Unit,
    onFormatChange: (String, String) -> Unit
) {
    val context = LocalContext.current

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.resampling),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Icon(
                    imageVector = Icons.Default.Tune,
                    contentDescription = null,
                    modifier = Modifier.size(24.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
            }

            // Частота дискретизации
            ResampleCategory(
                title = stringResource(R.string.sample_rate),
                icon = Icons.Default.Speed,
                isExpanded = expandedCategory == 0,
                onClick = { onCategoryClick(0) },
                content = {
                    resampleSettings.sampleRateMap.forEach { (key, value) ->
                        ResampleOptionItem(
                            title = key,
                            currentValue = SampleRateConverter.valueToString(context, value),
                            options = listOf(
                                stringResource(R.string.original),
                                stringResource(R.string.samplerate_441),
                                stringResource(R.string.samplerate_48),
                                stringResource(R.string.samplerate_882),
                                stringResource(R.string.samplerate_96),
                                stringResource(R.string.samplerate_1764),
                                stringResource(R.string.samplerate_192),
                                stringResource(R.string.samplerate_3528),
                                stringResource(R.string.samplerate_384)
                            ),
                            onValueChange = { newValue ->
                                onSampleRateChange(key, newValue)
                            }
                        )
                    }
                }
            )

            // Битовая глубина
            ResampleCategory(
                title = stringResource(R.string.bit_depth),
                icon = Icons.Default.DataArray,
                isExpanded = expandedCategory == 1,
                onClick = { onCategoryClick(1) },
                content = {
                    resampleSettings.bitDepthMap.forEach { (key, value) ->
                        ResampleOptionItem(
                            title = key,
                            currentValue = BitDepthConverter.valueToString(context, value),
                            options = listOf(
                                stringResource(R.string.original),
                                stringResource(R.string.bitdepth_16),
                                stringResource(R.string.bitdepth_24),
                                stringResource(R.string.bitdepth_32)
                            ),
                            onValueChange = { newValue ->
                                onBitDepthChange(key, newValue)
                            }
                        )
                    }
                }
            )

            // Формат
            ResampleCategory(
                title = stringResource(R.string.format),
                icon = Icons.Default.FormatShapes,
                isExpanded = expandedCategory == 2,
                onClick = { onCategoryClick(2) },
                content = {
                    resampleSettings.formatMap.forEach { (key, value) ->
                        ResampleOptionItem(
                            title = key,
                            currentValue = value,
                            options = listOf(
                                stringResource(R.string.original),
                                "S16_LE",
                                "S24_LE",
                                "S24_3LE",
                                "S32_LE"
                            ),
                            onValueChange = { newValue ->
                                onFormatChange(key, newValue)
                            }
                        )
                    }
                }
            )
        }
    }
}

@Composable
private fun ResampleCategory(
    title: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    isExpanded: Boolean,
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onClick() }
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp)
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Text(
                        text = title,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }

                Icon(
                    imageVector = if (isExpanded) Icons.Default.ExpandLess
                    else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            if (isExpanded) {
                Divider(
                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f)
                )
                Column(
                    modifier = Modifier.padding(16.dp)
                ) {
                    content()
                }
            }
        }
    }
}

@Composable
private fun ResampleOptionItem(
    title: String,
    currentValue: String,
    options: List<String>,
    onValueChange: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = true }
                    .padding(16.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = currentValue,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(end = 8.dp)
                    )
                    Icon(
                        imageVector = Icons.Default.ArrowDropDown,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }

            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                modifier = Modifier.width(200.dp)
            ) {
                options.forEach { option ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = option,
                                fontSize = 14.sp
                            )
                        },
                        onClick = {
                            onValueChange(option)
                            expanded = false
                        },
                        trailingIcon = if (option == currentValue) {
                            {
                                Icon(
                                    imageVector = Icons.Default.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        } else null
                    )
                }
            }
        }
    }
}

@Composable
private fun ActionButtonsCard(
    canSave: Boolean,
    onSave: () -> Unit,
    onBack: () -> Unit
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = stringResource(R.string.save_settings),
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedButton(
                onClick = onBack,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.back),
                    fontWeight = FontWeight.Medium,
                    fontSize = 16.sp
                )
            }

            Button(
                onClick = onSave,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                enabled = canSave,
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(
                    text = stringResource(R.string.save),
                    fontWeight = FontWeight.Medium,
                    fontSize = 16.sp
                )
            }
        }
    }
}