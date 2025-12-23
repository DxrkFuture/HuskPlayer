package com.dxrkfuture.alsaplayer

import android.content.res.Configuration
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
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

                println("Loaded volume controls: ${volumeControls.size}")
            } catch (e: Exception) {
                volumeControlsError = "Ошибка загрузки: ${e.message}"
                e.printStackTrace()
            } finally {
                isLoadingControls = false
            }
        } else {
            volumeControlsError = "Устройство не выбрано"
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
                Button(onClick = onBack) {
                    Text("Назад")
                }
                Spacer(modifier = Modifier.weight(1f))
                Text(
                    "Настройки громкости",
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
                                "Общая громкость устройства",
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
                                                    "Не удалось изменить громкость",
                                                    Toast.LENGTH_SHORT
                                                ).show()
                                            }
                                        } catch (e: Exception) {
                                            Toast.makeText(
                                                context,
                                                "Ошибка: ${e.message}",
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                    }
                                },
                                valueRange = 0f..100f,
                                modifier = Modifier.padding(top = 8.dp)
                            )

                            Text("Уровень: ${deviceVolume.toInt()}%")
                        }
                    }
                }

                // Правая колонка: детальные настройки
                Column(modifier = Modifier.weight(1f)) {
                    if (volumeControlsError != null) {
                        Text(
                            volumeControlsError!!,
                            color = Color.Red,
                            modifier = Modifier.padding(8.dp)
                        )
                    } else when {
                        isLoadingControls ->
                            CircularProgressIndicator(Modifier.padding(16.dp))

                        volumeControls.isEmpty() ->
                            Text(
                                "Контролы не найдены",
                                color = Color.Gray,
                                modifier = Modifier.padding(8.dp)
                            )

                        else ->
                            VolumeControlsSection(
                                volumeControls,
                                currentDevice,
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
            // Кнопка возврата
            Button(
                onClick = onBack,
                modifier = Modifier
                    .align(Alignment.Start)
            ) {
                Text("Назад")
            }

            Text(
                "Настройки громкости",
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
                        "Общая громкость устройства",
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
                                            "Не удалось изменить громкость",
                                            Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                } catch (e: Exception) {
                                    Toast.makeText(
                                        context,
                                        "Ошибка: ${e.message}",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                }
                            }
                        },
                        valueRange = 0f..100f,
                        modifier = Modifier.padding(top = 8.dp)
                    )

                    Text(
                        "Уровень: ${deviceVolume.toInt()}%",
                        modifier = Modifier.align(Alignment.CenterHorizontally)
                    )
                }
            }

            if (volumeControlsError != null) {
                Text(volumeControlsError!!, color = Color.Red, modifier = Modifier.padding(8.dp))
            } else when {
                isLoadingControls ->
                    CircularProgressIndicator(Modifier.padding(16.dp))

                volumeControls.isEmpty() ->
                    Text(
                        "Контролы не найдены",
                        color = Color.Gray,
                        modifier = Modifier.padding(8.dp)
                    )

                else ->
                    VolumeControlsSection(
                        volumeControls,
                        currentDevice,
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

    LazyColumn(modifier) {
        volumeControls.forEach { (controlName, channels) ->
            item {
                Text(
                    controlName,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp,
                    modifier = Modifier.padding(top = 16.dp, bottom = 8.dp)
                )
            }
            items(channels.toList()) { (channelName, volume) ->
                var currentVol by remember(controlName, channelName) {
                    mutableFloatStateOf(volume.toFloat())
                }
                Column(Modifier.padding(vertical = 8.dp)) {
                    Text("$channelName: ${currentVol.toInt()}%")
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
                                        "Не удалось изменить громкость",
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