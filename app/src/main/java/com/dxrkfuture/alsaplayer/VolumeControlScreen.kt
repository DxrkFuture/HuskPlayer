package com.dxrkfuture.alsaplayer

import android.content.res.Configuration
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dxrkfuture.alsaplayer.Utils.AlsaUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun VolumeControlScreen(
    modifier: Modifier = Modifier,
    currentDevice: String,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var volumeControls by remember { mutableStateOf<Map<String, Map<String, Int>>>(emptyMap()) }
    var isLoadingControls by remember { mutableStateOf(false) }
    var volumeControlsError by remember { mutableStateOf<String?>(null) }
    var deviceVolume by remember { mutableFloatStateOf(50f) }
    val configuration = LocalConfiguration.current

    // Загружаем строковые ресурсы
    val volumeControlTitle = stringResource(R.string.volume_control_title)
    val volumeDeviceVolume = stringResource(R.string.volume_device_volume)
    val backText = stringResource(R.string.back)
    val volumeControlsNotFound = stringResource(R.string.volume_controls_not_found)
    val volumeDeviceNotSelected = stringResource(R.string.volume_device_not_selected)
    val volumeLoadingError = stringResource(R.string.volume_loading_error)
    val volumeChangeError = stringResource(R.string.volume_change_error)
    val volumeError = stringResource(R.string.volume_error)

    // Шаблон для уровня громкости
    val volumeLevelTemplate = stringResource(R.string.volume_level)

    BackHandler {
        onBack()
    }

    // Загрузка контролов и общей громкости устройства
    LaunchedEffect(currentDevice) {
        volumeControlsError = null
        if (currentDevice.isNotEmpty()) {
            isLoadingControls = true
            try {
                // Загрузка контролов
                volumeControls = withContext(Dispatchers.IO) {
                    AlsaUtils.getVolumeChannels(currentDevice)
                }

                // Загрузка общей громкости устройства
                val volume = withContext(Dispatchers.IO) {
                    AlsaUtils.getDeviceVolume(currentDevice)
                }
                deviceVolume = volume.toFloat()

            } catch (e: Exception) {
                // Используем context.getString для получения строки с параметрами
                volumeControlsError = context.getString(R.string.volume_loading_error, e.message ?: "")
                e.printStackTrace()
            } finally {
                isLoadingControls = false
            }
        } else {
            volumeControlsError = volumeDeviceNotSelected
        }
    }

    if (configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
        // Горизонтальный макет
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(24.dp)
        ) {
            // Кнопка возврата и заголовок
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    text = volumeControlTitle,
                    fontWeight = FontWeight.Bold,
                    fontSize = 20.sp
                )
                Spacer(modifier = Modifier.weight(1f))
            }

            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(top = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(24.dp)
            ) {
                // Левая колонка: общая громкость
                Column(modifier = Modifier.weight(1f)) {
                    Card(
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp)
                        ) {
                            Text(
                                text = volumeDeviceVolume,
                                fontWeight = FontWeight.Bold,
                                fontSize = 16.sp
                            )

                            Slider(
                                value = deviceVolume,
                                onValueChange = { deviceVolume = it },
                                onValueChangeFinished = {
                                    scope.launch {
                                        try {
                                            val success = withContext(Dispatchers.IO) {
                                                AlsaUtils.setDeviceVolume(
                                                    currentDevice,
                                                    deviceVolume.toInt()
                                                )
                                            }

                                            if (!success) {
                                                Toast.makeText(
                                                    context,
                                                    volumeChangeError,
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        } catch (e: Exception) {
                                            Toast.makeText(
                                                context,
                                                context.getString(R.string.volume_error, e.message ?: ""),
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    }
                                },
                                valueRange = 0f..100f,
                                modifier = Modifier.padding(top = 8.dp)
                            )

                            Text(
                                text = volumeLevelTemplate.format(deviceVolume.toInt())
                            )
                        }
                    }
                }

                // Правая колонка: детальные настройки
                Column(modifier = Modifier.weight(1f)) {
                    if (volumeControlsError != null) {
                        Text(
                            text = volumeControlsError!!,
                            color = Color.Red,
                            modifier = Modifier.padding(8.dp)
                        )
                    } else when {
                        isLoadingControls ->
                            CircularProgressIndicator(Modifier.padding(16.dp))

                        volumeControls.isEmpty() ->
                            Text(
                                text = volumeControlsNotFound,
                                color = Color.Gray,
                                modifier = Modifier.padding(8.dp)
                            )

                        else ->
                            VolumeControlsSection(
                                volumeControls = volumeControls,
                                currentDevice = currentDevice,
                                modifier = Modifier.fillMaxWidth()
                            )
                    }
                }
            }
        }
    } else {
        Column(
            modifier = modifier
                .fillMaxSize()
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Button(
                onClick = onBack,
                modifier = Modifier.align(Alignment.Start)
            ) {
                Text(text = backText)
            }

            Text(
                text = volumeControlTitle,
                fontWeight = FontWeight.Bold,
                fontSize = 20.sp,
                modifier = Modifier.padding(bottom = 16.dp)
            )

            // Общий регулятор громкости для устройства
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 16.dp)
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp)
                ) {
                    Text(
                        text = volumeDeviceVolume,
                        fontWeight = FontWeight.Bold,
                        fontSize = 16.sp
                    )

                    Slider(
                        value = deviceVolume,
                        onValueChange = { deviceVolume = it },
                        onValueChangeFinished = {
                            scope.launch {
                                try {
                                    val success = withContext(Dispatchers.IO) {
                                        AlsaUtils.setDeviceVolume(
                                            currentDevice,
                                            deviceVolume.toInt()
                                        )
                                    }

                                    if (!success) {
                                        Toast.makeText(
                                            context,
                                            volumeChangeError,
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                } catch (e: Exception) {
                                    Toast.makeText(
                                        context,
                                        context.getString(R.string.volume_error, e.message ?: ""),
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        },
                        valueRange = 0f..100f,
                        modifier = Modifier.padding(top = 8.dp)
                    )

                    Text(
                        text = volumeLevelTemplate.format(deviceVolume.toInt()),
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    )
                }
            }

            if (volumeControlsError != null) {
                Text(
                    text = volumeControlsError!!,
                    color = Color.Red,
                    modifier = Modifier.padding(8.dp)
                )
            } else when {
                isLoadingControls ->
                    CircularProgressIndicator(Modifier.padding(16.dp))

                volumeControls.isEmpty() ->
                    Text(
                        text = volumeControlsNotFound,
                        color = Color.Gray,
                        modifier = Modifier.padding(8.dp)
                    )

                else ->
                    VolumeControlsSection(
                        volumeControls = volumeControls,
                        currentDevice = currentDevice,
                        modifier = Modifier.fillMaxWidth()
                    )
            }
        }
    }
}

@Composable
fun VolumeControlsSection(
    volumeControls: Map<String, Map<String, Int>>,
    currentDevice: String,
    modifier: Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // Загружаем строку для ошибки
    val volumeChangeError = stringResource(R.string.volume_change_error)

    LazyColumn(modifier = modifier) {
        volumeControls.forEach { (controlName, channels) ->
            item {
                Text(
                    text = controlName,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    modifier = Modifier.padding(top = 16.dp, bottom = 8.dp)
                )
            }
            items(channels.toList()) { (channelName, volume) ->
                var currentVol by remember(controlName, channelName) {
                    mutableFloatStateOf(volume.toFloat())
                }
                Column(modifier = Modifier.padding(vertical = 8.dp)) {
                    Text(text = "$channelName: ${currentVol.toInt()}%")
                    Slider(
                        value = currentVol,
                        onValueChange = { currentVol = it },
                        onValueChangeFinished = {
                            scope.launch {
                                val success = AlsaUtils.setVolumeChannel(
                                    currentDevice,
                                    controlName,
                                    channelName,
                                    currentVol.toInt()
                                )

                                if (!success) {
                                    // В случае ошибки возвращаем предыдущее значение
                                    currentVol = volume.toFloat()
                                    Toast.makeText(
                                        context,
                                        volumeChangeError,
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        },
                        valueRange = 0f..100f
                    )
                }
            }
        }
    }
}