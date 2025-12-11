package com.dxrkfuture.alsaplayer.SettingsPages

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dxrkfuture.alsaplayer.Utils.AlsaUtils
import com.dxrkfuture.alsaplayer.Utils.AppDatabase
import com.dxrkfuture.alsaplayer.Utils.AppSettings
import com.dxrkfuture.alsaplayer.Utils.AudioDevice
import com.dxrkfuture.alsaplayer.Utils.ResampleSettings
import com.dxrkfuture.alsaplayer.Utils.ResampleSettingsEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun ResampleSettingItem(
    title: String,
    currentValue: String,
    options: List<String>,
    onValueChanged: (String) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = true }
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(text = title, fontWeight = FontWeight.Medium)

            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = currentValue,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(end = 8.dp)
                )
                Icon(
                    imageVector = Icons.Default.ArrowDropDown,
                    contentDescription = "Выбрать значение"
                )
            }
        }

        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false }
        ) {
            options.forEach { option ->
                DropdownMenuItem(
                    text = { Text(text = option) },
                    onClick = {
                        onValueChanged(option)
                        expanded = false
                    }
                )
            }
        }
    }
}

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

    var selectedDeviceId by remember { mutableStateOf("") }
    var selectedDevice by remember { mutableStateOf<AudioDevice?>(null) }
    var audioDevices by remember { mutableStateOf<List<AudioDevice>>(emptyList()) }
    var isLoadingDevices by remember { mutableStateOf(true) }
    var isRefreshing by remember { mutableStateOf(false) }
    var resampleSettings by remember { mutableStateOf(ResampleSettings()) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }

    // загрузка устройств
    fun loadDevices() {
        scope.launch {
            isRefreshing = true
            errorMessage = null
            try {
                audioDevices = AlsaUtils.getAudioDevices()
                selectedDevice = audioDevices.firstOrNull { it.id == selectedDeviceId }
            } catch (e: Exception) {
                errorMessage = "Ошибка: ${e.message?.take(50)}..."
            } finally {
                isLoadingDevices = false
                isRefreshing = false
            }
        }
    }

    // начальная загрузка
    LaunchedEffect(Unit) {
        scope.launch {
            try {
                val settings = withContext(Dispatchers.IO) {
                    db.appSettingsDao().getSettings()
                }
                settings?.let { selectedDeviceId = it.deviceId }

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

                loadDevices()
            } catch (e: Exception) {
                errorMessage = "Ошибка загрузки настроек: ${e.message}"
            }
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize()
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "Настройки воспроизведения",
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )

            // --- Аудио устройство ---
            Card(
                modifier = Modifier.fillMaxWidth(),
                elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Аудио устройство",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(text = "Доступные устройства", fontSize = 14.sp)
                        IconButton(onClick = { loadDevices() }) {
                            if (isRefreshing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    strokeWidth = 2.dp
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = "Обновить",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }

                    if (isLoadingDevices) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.padding(vertical = 16.dp)
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                            Text("Поиск устройств...", fontSize = 14.sp)
                        }
                    } else if (audioDevices.isEmpty()) {
                        Text(
                            text = "Аудио устройства не найдены",
                            fontSize = 14.sp,
                            color = Color.Red,
                            modifier = Modifier.padding(vertical = 16.dp)
                        )
                    } else {
                        // Ограничиваем высоту списка и добавляем внутренний скролл
                        androidx.compose.foundation.layout.Box(
                            modifier = Modifier
                                .height(200.dp) // Ограничиваем высоту
                                .fillMaxWidth()
                        ) {
                            androidx.compose.foundation.lazy.LazyColumn(
                                modifier = Modifier.fillMaxSize()
                            ) {
                                items(audioDevices) { device ->
                                    Card(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clickable {
                                                selectedDevice = device
                                                selectedDeviceId = device.id
                                            }
                                            .padding(vertical = 4.dp),
                                        colors = CardDefaults.cardColors(
                                            containerColor =
                                            if (selectedDevice?.id == device.id)
                                                MaterialTheme.colorScheme.primaryContainer
                                            else
                                                MaterialTheme.colorScheme.surface
                                        )
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(12.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            RadioButton(
                                                selected = selectedDevice?.id == device.id,
                                                onClick = {
                                                    selectedDevice = device
                                                    selectedDeviceId = device.id
                                                }
                                            )
                                            Column(modifier = Modifier.padding(start = 8.dp)) {
                                                Text(
                                                    text = device.name,
                                                    fontSize = 14.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = device.id,
                                                    fontSize = 12.sp,
                                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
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

            // --- Передискретизация ---
            Card(
                modifier = Modifier.fillMaxWidth(),
                elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Передискретизация",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(bottom = 16.dp)
                    )

                    Text(
                        text = "Частота дискретизации",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    resampleSettings.sampleRateMap.forEach { (key, value) ->
                        ResampleSettingItem(
                            title = key,
                            currentValue = value,
                            options = listOf(
                                "Оригинал", "44.1 кГц", "48 кГц",
                                "88.2 кГц", "96 кГц", "176.4 кГц",
                                "192 кГц", "352.8 кГц", "384 кГц"
                            ),
                            onValueChanged = { newValue ->
                                val newMap = resampleSettings.sampleRateMap.toMutableMap()
                                newMap[key] = newValue
                                resampleSettings = resampleSettings.copy(sampleRateMap = newMap)
                            }
                        )
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    Text(
                        text = "Битность",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    resampleSettings.bitDepthMap.forEach { (key, value) ->
                        ResampleSettingItem(
                            title = key,
                            currentValue = value,
                            options = listOf("Оригинал", "16 бит", "24 бит", "32 бит"),
                            onValueChanged = { newValue ->
                                val newMap = resampleSettings.bitDepthMap.toMutableMap()
                                newMap[key] = newValue
                                resampleSettings = resampleSettings.copy(bitDepthMap = newMap)
                            }
                        )
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    Text(
                        text = "Формат",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    resampleSettings.formatMap.forEach { (key, value) ->
                        ResampleSettingItem(
                            title = key,
                            currentValue = value,
                            options = listOf("Оригинал", "S16_LE", "S24_LE", "S24_3LE", "S32_LE"),
                            onValueChanged = { newValue ->
                                val newMap = resampleSettings.formatMap.toMutableMap()
                                newMap[key] = newValue
                                resampleSettings = resampleSettings.copy(formatMap = newMap)
                            }
                        )
                    }
                }
            }

            errorMessage?.let {
                Text(
                    text = it,
                    color = Color.Red,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
            }

            // Кнопки управления
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Button(
                    onClick = onBack,
                    modifier = Modifier.weight(1f),
                    enabled = !isSaving
                ) {
                    Text("Назад")
                }

                Button(
                    onClick = {
                        scope.launch(Dispatchers.IO) {
                            isSaving = true
                            try {
                                if (selectedDeviceId.isNotEmpty()) {
                                    val newSettings = AppSettings(
                                        deviceId = selectedDeviceId,
                                        musicFolder = "",
                                        lastPlayedFile = ""
                                    )
                                    db.appSettingsDao().saveSettings(newSettings)

                                    val resampleSettingsEntity = ResampleSettingsEntity(
                                        id = 0,
                                        sampleRateMap = resampleSettings.sampleRateMap,
                                        bitDepthMap = resampleSettings.bitDepthMap,
                                        formatMap = resampleSettings.formatMap
                                    )
                                    db.resampleSettingsDao().saveSettings(resampleSettingsEntity)

                                    withContext(Dispatchers.Main) { onSave(newSettings) }
                                }
                            } catch (_: Exception) {
                            } finally {
                                isSaving = false
                            }
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    if (isSaving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text("Сохранить")
                    }
                }
            }
        }
    }
}