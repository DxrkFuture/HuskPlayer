package com.dxrkfuture.alsaplayer

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dxrkfuture.alsaplayer.Utils.AlsaUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.dxrkfuture.alsaplayer.Utils.UsbAudioManager

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VolumeControlScreen(
    modifier: Modifier = Modifier,
    currentDevice: String,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    // Состояния
    var volumeControls by remember { mutableStateOf<Map<String, Map<String, Int>>>(emptyMap()) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var deviceVolume by remember { mutableFloatStateOf(50f) }
    var isUpdating by remember { mutableStateOf(false) }
    var isUsbDevice by remember { mutableStateOf(false) }
    var usbDeviceHandle by remember { mutableLongStateOf(0L) }

    // Получаем строки ресурсов
    val volumeControlTitle = stringResource(R.string.volume_control_title)
    val backText = stringResource(R.string.back)
    val volumeControlsNotFound = stringResource(R.string.volume_controls_not_found)
    val deviceNotSelected = stringResource(R.string.volume_device_not_selected)

    BackHandler { onBack() }

    // Загрузка данных
    LaunchedEffect(currentDevice) {
        if (currentDevice.isEmpty()) {
            errorMessage = deviceNotSelected
            return@LaunchedEffect
        }

        isLoading = true
        errorMessage = null
        isUsbDevice = currentDevice.startsWith("usb_")

        try {
            if (isUsbDevice) {
                // Для USB устройств
                val (controls, volume) = withContext(Dispatchers.IO) {
                    // Получаем USB хэндл через UsbAudioManager
                    val handle = UsbAudioManager.getUsbHandleForDevice(currentDevice)
                    val controls = if (handle != 0L) {
                        AlsaUtils.getUsbVolumeChannels(handle)
                    } else {
                        emptyMap()
                    }
                    val volume = if (handle != 0L) {
                        AlsaUtils.getUsbDeviceVolume(handle)
                    } else {
                        50
                    }
                    usbDeviceHandle = handle
                    Pair(controls, volume)
                }
                volumeControls = controls
                deviceVolume = volume.toFloat()
            } else {
                // Для ALSA устройств
                val (controls, volume) = withContext(Dispatchers.IO) {
                    val controls = AlsaUtils.getVolumeChannels(currentDevice)
                    val volume = AlsaUtils.getDeviceVolume(currentDevice)
                    Pair(controls, volume)
                }
                volumeControls = controls
                deviceVolume = volume.toFloat()
            }
        } catch (e: Exception) {
            errorMessage = context.getString(R.string.volume_loading_error, e.message ?: "")
        } finally {
            isLoading = false
        }
    }

    Scaffold(
        topBar = {
            CenterAlignedTopAppBar(
                title = {
                    Text(
                        text = volumeControlTitle,
                        fontWeight = FontWeight.Medium,
                        fontSize = 18.sp
                    )
                },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = backText,
                            modifier = Modifier.size(24.dp)
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    scrolledContainerColor = MaterialTheme.colorScheme.surface
                )
            )
        },
        containerColor = MaterialTheme.colorScheme.surface
    ) { paddingValues ->
        Box(
            modifier = modifier
                .fillMaxSize()
                .padding(paddingValues)
                .background(MaterialTheme.colorScheme.surface)
        ) {
            when {
                isLoading -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            CircularProgressIndicator(
                                color = MaterialTheme.colorScheme.primary,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(32.dp)
                            )
                            Text(
                                text = stringResource(R.string.loading),
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                errorMessage != null -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        ErrorState(
                            message = errorMessage!!,
                            onRetry = {
                                scope.launch {
                                    isLoading = true
                                    errorMessage = null
                                    try {
                                        volumeControls = withContext(Dispatchers.IO) {
                                            AlsaUtils.getVolumeChannels(currentDevice)
                                        }
                                        val volume = withContext(Dispatchers.IO) {
                                            AlsaUtils.getDeviceVolume(currentDevice)
                                        }
                                        deviceVolume = volume.toFloat()
                                    } catch (e: Exception) {
                                        errorMessage = context.getString(
                                            R.string.volume_loading_error,
                                            e.message ?: ""
                                        )
                                    } finally {
                                        isLoading = false
                                    }
                                }
                            }
                        )
                    }
                }

                else -> {
                    if (isLandscape) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            // Левая колонка - общая громкость (компактная)
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxHeight()
                            ) {
                                DeviceVolumeCardCompact(
                                    volume = deviceVolume,
                                    onVolumeChange = { newVolume ->
                                        deviceVolume = newVolume
                                        scope.launch {
                                            isUpdating = true
                                            try {
                                                withContext(Dispatchers.IO) {
                                                    if (isUsbDevice && usbDeviceHandle != 0L) {
                                                        AlsaUtils.setUsbDeviceVolume(
                                                            usbDeviceHandle,
                                                            newVolume.toInt()
                                                        )
                                                    } else {
                                                        AlsaUtils.setDeviceVolume(
                                                            currentDevice,
                                                            newVolume.toInt()
                                                        )
                                                    }
                                                }
                                            } catch (e: Exception) {
                                                errorMessage = context.getString(
                                                    R.string.volume_error,
                                                    e.message ?: ""
                                                )
                                            } finally {
                                                isUpdating = false
                                            }
                                        }
                                    },
                                    isUpdating = isUpdating
                                )
                            }

                            // Правая колонка - каналы с прокруткой
                            Column(
                                modifier = Modifier
                                    .weight(1.2f)
                                    .fillMaxHeight()
                            ) {
                                if (volumeControls.isEmpty()) {
                                    Box(
                                        modifier = Modifier.fillMaxSize(),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            text = volumeControlsNotFound,
                                            fontSize = 14.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            textAlign = TextAlign.Center
                                        )
                                    }
                                } else {
                                    LazyColumn(
                                        modifier = Modifier.fillMaxSize(),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        volumeControls.forEach { (controlName, channels) ->
                                            item {
                                                ChannelGroupCardCompact(
                                                    controlName = controlName,
                                                    channels = channels,
                                                    onVolumeChange = { channelName, newVolume ->
                                                        scope.launch {
                                                            try {
                                                                withContext(Dispatchers.IO) {
                                                                    if (isUsbDevice && usbDeviceHandle != 0L) {
                                                                        AlsaUtils.setUsbVolumeChannel(
                                                                            usbDeviceHandle,
                                                                            controlName,
                                                                            channelName,
                                                                            newVolume
                                                                        )
                                                                    } else {
                                                                        AlsaUtils.setVolumeChannel(
                                                                            currentDevice,
                                                                            controlName,
                                                                            channelName,
                                                                            newVolume
                                                                        )
                                                                    }
                                                                }
                                                            } catch (e: Exception) {
                                                                errorMessage = context.getString(
                                                                    R.string.volume_error,
                                                                    e.message ?: ""
                                                                )
                                                            }
                                                        }
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        // Вертикальный макет
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            // Общая громкость (компактная)
                            DeviceVolumeCardCompact(
                                volume = deviceVolume,
                                onVolumeChange = { newVolume ->
                                    deviceVolume = newVolume
                                    scope.launch {
                                        isUpdating = true
                                        try {
                                            withContext(Dispatchers.IO) {
                                                if (isUsbDevice && usbDeviceHandle != 0L) {
                                                    AlsaUtils.setUsbDeviceVolume(
                                                        usbDeviceHandle,
                                                        newVolume.toInt()
                                                    )
                                                } else {
                                                    AlsaUtils.setDeviceVolume(
                                                        currentDevice,
                                                        newVolume.toInt()
                                                    )
                                                }
                                            }
                                        } catch (e: Exception) {
                                            errorMessage = context.getString(
                                                R.string.volume_error,
                                                e.message ?: ""
                                            )
                                        } finally {
                                            isUpdating = false
                                        }
                                    }
                                },
                                isUpdating = isUpdating
                            )
                        }

                        // Список каналов
                        if (volumeControls.isEmpty()) {
                            Box(
                                modifier = Modifier.fillMaxSize(),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = volumeControlsNotFound,
                                    fontSize = 14.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )
                            }
                        } else {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                volumeControls.forEach { (controlName, channels) ->
                                    item {
                                        ChannelGroupCardCompact(
                                            controlName = controlName,
                                            channels = channels,
                                            onVolumeChange = { channelName, newVolume ->
                                                scope.launch {
                                                    try {
                                                        withContext(Dispatchers.IO) {
                                                            if (isUsbDevice && usbDeviceHandle != 0L) {
                                                                AlsaUtils.setUsbVolumeChannel(
                                                                    usbDeviceHandle,
                                                                    controlName,
                                                                    channelName,
                                                                    newVolume
                                                                )
                                                            } else {
                                                                AlsaUtils.setVolumeChannel(
                                                                    currentDevice,
                                                                    controlName,
                                                                    channelName,
                                                                    newVolume
                                                                )
                                                            }
                                                        }
                                                    } catch (e: Exception) {
                                                        errorMessage = context.getString(
                                                            R.string.volume_error,
                                                            e.message ?: ""
                                                        )
                                                    }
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
    }
}


@Composable
private fun DeviceVolumeCardCompact(
    volume: Float,
    onVolumeChange: (Float) -> Unit,
    isUpdating: Boolean
) {
    val animatedVolume by animateFloatAsState(
        targetValue = volume,
        animationSpec = tween(durationMillis = 200)
    )

    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Заголовок
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Speaker,
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = stringResource(R.string.volume_device_volume),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Spacer(modifier = Modifier.weight(1f))

                Text(
                    text = "${volume.toInt()}%",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            // Слайдер
            Slider(
                value = animatedVolume,
                onValueChange = onVolumeChange,
                valueRange = 0f..100f,
                modifier = Modifier.fillMaxWidth(),
                colors = SliderDefaults.colors(
                    thumbColor = MaterialTheme.colorScheme.primary,
                    activeTrackColor = MaterialTheme.colorScheme.primary,
                    inactiveTrackColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.3f)
                )
            )

            // Индикаторы уровней
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("0%", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("50%", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("100%", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun ChannelGroupCardCompact(
    controlName: String,
    channels: Map<String, Int>,
    onVolumeChange: (String, Int) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant
        ),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 12.dp, horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Заголовок группы
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = controlName,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Badge(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                ) {
                    Text(
                        text = "${channels.size} ch",
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Medium
                    )
                }
            }

            // Список каналов
            Column(
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                channels.forEach { (channelName, volume) ->
                    ChannelSliderCompact(
                        channelName = channelName,
                        volume = volume.toFloat(),
                        onVolumeChange = { newVolume ->
                            onVolumeChange(channelName, newVolume.toInt())
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ChannelSliderCompact(
    channelName: String,
    volume: Float,
    onVolumeChange: (Float) -> Unit
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = channelName,
                fontSize = 14.sp,
                fontWeight = FontWeight.Normal,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                modifier = Modifier.weight(1f)
            )

            Text(
                text = "${volume.toInt()}%",
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 8.dp)
            )
        }

        Slider(
            value = volume,
            onValueChange = onVolumeChange,
            valueRange = 0f..100f,
            modifier = Modifier.fillMaxWidth(),
            colors = SliderDefaults.colors(
                thumbColor = MaterialTheme.colorScheme.secondary,
                activeTrackColor = MaterialTheme.colorScheme.secondary,
                inactiveTrackColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.2f)
            )
        )
    }
}

@Composable
private fun ErrorState(
    message: String,
    onRetry: () -> Unit
) {
    Column(
        modifier = Modifier.padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Icon(
            imageVector = Icons.Default.ErrorOutline,
            contentDescription = null,
            modifier = Modifier.size(48.dp),
            tint = MaterialTheme.colorScheme.error
        )

        Text(
            text = message,
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center
        )

        Button(
            onClick = onRetry,
            shape = RoundedCornerShape(8.dp),
            modifier = Modifier.height(40.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary
            )
        ) {
            Text(
                text = stringResource(R.string.retry),
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}