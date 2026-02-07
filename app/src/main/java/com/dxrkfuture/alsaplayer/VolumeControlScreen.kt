package com.dxrkfuture.alsaplayer

import android.content.res.Configuration
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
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

    // Получаем строки ресурсов
    val volumeControlTitle = stringResource(R.string.volume_control_title)
    val deviceVolumeLabel = stringResource(R.string.volume_device_volume)
    val backText = stringResource(R.string.back)
    val volumeControlsNotFound = stringResource(R.string.volume_controls_not_found)
    val deviceNotSelected = stringResource(R.string.volume_device_not_selected)
    val volumeLevelTemplate = stringResource(R.string.volume_level)

    BackHandler { onBack() }

    // Загрузка данных
    LaunchedEffect(currentDevice) {
        if (currentDevice.isEmpty()) {
            errorMessage = deviceNotSelected
            return@LaunchedEffect
        }

        isLoading = true
        errorMessage = null

        try {
            // Загружаем контролы громкости и общую громкость параллельно
            val (controls, volume) = withContext(Dispatchers.IO) {
                val controls = AlsaUtils.getVolumeChannels(currentDevice)
                val volume = AlsaUtils.getDeviceVolume(currentDevice)
                Pair(controls, volume)
            }

            volumeControls = controls
            deviceVolume = volume.toFloat()
        } catch (e: Exception) {
            errorMessage = context.getString(R.string.volume_loading_error, e.message ?: "")
        } finally {
            isLoading = false
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = volumeControlTitle,
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = backText
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surfaceColorAtElevation(3.dp)
                )
            )
        },
        containerColor = MaterialTheme.colorScheme.surface
    ) { paddingValues ->
        Box(
            modifier = modifier
                .fillMaxSize()
                .padding(paddingValues)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(
                            MaterialTheme.colorScheme.surface,
                            MaterialTheme.colorScheme.surfaceContainerLow
                        )
                    )
                )
        ) {
            when {
                isLoading -> {
                    Box(
                        modifier = Modifier.fillMaxSize(),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(16.dp)
                        ) {
                            CircularProgressIndicator(
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = stringResource(R.string.loading),
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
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
                                .padding(24.dp),
                            horizontalArrangement = Arrangement.spacedBy(32.dp)
                        ) {
                            // Левая колонка - общая громкость
                            Column(
                                modifier = Modifier.weight(1f)
                            ) {
                                DeviceVolumeCard(
                                    volume = deviceVolume,
                                    onVolumeChange = { newVolume ->
                                        deviceVolume = newVolume
                                        scope.launch {
                                            isUpdating = true
                                            try {
                                                withContext(Dispatchers.IO) {
                                                    AlsaUtils.setDeviceVolume(
                                                        currentDevice,
                                                        newVolume.toInt()
                                                    )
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

                            // Правая колонка - каналы
                            Column(
                                modifier = Modifier.weight(1.5f)
                            ) {
                                ChannelVolumeList(
                                    volumeControls = volumeControls,
                                    currentDevice = currentDevice,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    } else {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp)
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(24.dp)
                        ) {
                            DeviceVolumeCard(
                                volume = deviceVolume,
                                onVolumeChange = { newVolume ->
                                    deviceVolume = newVolume
                                    scope.launch {
                                        isUpdating = true
                                        try {
                                            withContext(Dispatchers.IO) {
                                                AlsaUtils.setDeviceVolume(
                                                    currentDevice,
                                                    newVolume.toInt()
                                                )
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

                            if (volumeControls.isEmpty()) {
                                Box(
                                    modifier = Modifier.fillMaxWidth(),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(16.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.VolumeOff,
                                            contentDescription = null,
                                            modifier = Modifier.size(64.dp),
                                            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
                                        )
                                        Text(
                                            text = volumeControlsNotFound,
                                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                                            textAlign = TextAlign.Center
                                        )
                                    }
                                }
                            } else {
                                ChannelVolumeList(
                                    volumeControls = volumeControls,
                                    currentDevice = currentDevice,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DeviceVolumeCard(
    volume: Float,
    onVolumeChange: (Float) -> Unit,
    isUpdating: Boolean
) {
    val volumeLevelText = stringResource(R.string.volume_level)
    val deviceVolumeLabel = stringResource(R.string.volume_device_volume)

    // Анимированное значение для плавных переходов
    val animatedVolume by animateFloatAsState(
        targetValue = volume,
        animationSpec = tween(durationMillis = 300)
    )

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(
                elevation = 8.dp,
                shape = RoundedCornerShape(20.dp),
                clip = true
            ),
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceColorAtElevation(4.dp)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(24.dp)
        ) {
            // Заголовок с иконкой
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Default.Speaker,
                    contentDescription = null,
                    modifier = Modifier.size(28.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = deviceVolumeLabel,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            // Слайдер громкости
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Default.VolumeMute,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )

                    Slider(
                        value = volume,
                        onValueChange = onVolumeChange,
                        onValueChangeFinished = { /* Параметр уже обработан в onValueChange */ },
                        valueRange = 0f..100f,
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 16.dp),
                        colors = SliderDefaults.colors(
                            thumbColor = MaterialTheme.colorScheme.primary,
                            activeTrackColor = MaterialTheme.colorScheme.primary,
                            inactiveTrackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f)
                        )
                    )

                    Icon(
                        imageVector = Icons.Default.VolumeUp,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                }

                Text(
                    text = volumeLevelText.format(volume.toInt()),
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
    }
}

@Composable
private fun ChannelVolumeList(
    volumeControls: Map<String, Map<String, Int>>,
    currentDevice: String,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        volumeControls.forEach { (controlName, channels) ->
            ChannelGroupCard(
                controlName = controlName,
                channels = channels,
                onVolumeChange = { channelName, newVolume ->
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                AlsaUtils.setVolumeChannel(
                                    currentDevice,
                                    controlName,
                                    channelName,
                                    newVolume
                                )
                            }
                        } catch (e: Exception) {
                            // Ошибка обрабатывается в родительском компоненте
                        }
                    }
                }
            )
        }
    }
}

@Composable
private fun ChannelGroupCard(
    controlName: String,
    channels: Map<String, Int>,
    onVolumeChange: (String, Int) -> Unit
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(
                elevation = 4.dp,
                shape = RoundedCornerShape(16.dp),
                clip = true
            ),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceColorAtElevation(2.dp)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp)
        ) {
            // Заголовок группы
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = controlName,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Badge(
                    containerColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.1f),
                    contentColor = MaterialTheme.colorScheme.primary
                ) {
                    Text(
                        text = "${channels.size} ch",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            // Каналы
            Column(
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                channels.forEach { (channelName, volume) ->
                    var currentVolume by remember(channelName) {
                        mutableFloatStateOf(volume.toFloat())
                    }

                    ChannelSlider(
                        channelName = channelName,
                        volume = currentVolume,
                        onVolumeChange = { newVolume ->
                            currentVolume = newVolume
                            onVolumeChange(channelName, newVolume.toInt())
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun ChannelSlider(
    channelName: String,
    volume: Float,
    onVolumeChange: (Float) -> Unit
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = channelName,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.9f)
            )

            Text(
                text = "${volume.toInt()}%",
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = getVolumeIconForLevel(volume.toInt()),
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )

            Spacer(modifier = Modifier.width(12.dp))

            Slider(
                value = volume,
                onValueChange = onVolumeChange,
                valueRange = 0f..100f,
                modifier = Modifier.weight(1f),
                colors = SliderDefaults.colors(
                    thumbColor = MaterialTheme.colorScheme.secondary,
                    activeTrackColor = MaterialTheme.colorScheme.secondary,
                    inactiveTrackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f)
                )
            )

            Spacer(modifier = Modifier.width(12.dp))

            // Простой индикатор уровня без Canvas
            Box(
                modifier = Modifier
                    .size(24.dp)
                    .clip(RoundedCornerShape(4.dp))
                    .background(
                        MaterialTheme.colorScheme.secondary.copy(
                            alpha = (volume / 100f).coerceIn(0.1f, 1f)
                        )
                    )
            )
        }
    }
}

@Composable
private fun ErrorState(
    message: String,
    onRetry: () -> Unit
) {
    Column(
        modifier = Modifier.padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(24.dp)
    ) {
        Box(
            modifier = Modifier
                .size(120.dp)
                .clip(CircleShape)
                .background(
                    MaterialTheme.colorScheme.errorContainer
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.ErrorOutline,
                contentDescription = null,
                modifier = Modifier.size(48.dp),
                tint = MaterialTheme.colorScheme.error
            )
        }

        Text(
            text = message,
            fontSize = 16.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
            textAlign = TextAlign.Center
        )

        Button(
            onClick = onRetry,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = Color.White
            ),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 32.dp)
        ) {
            Text(
                text = stringResource(R.string.retry),
                fontWeight = FontWeight.Bold
            )
        }
    }
}

private fun getVolumeIconForLevel(level: Int): ImageVector {
    return when {
        level == 0 -> Icons.Default.VolumeMute
        level < 33 -> Icons.Default.VolumeDown
        level < 66 -> Icons.Default.VolumeUp
        else -> Icons.Default.VolumeUp
    }
}