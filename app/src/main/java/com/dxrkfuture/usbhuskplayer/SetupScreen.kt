package com.dxrkfuture.usbhuskplayer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dxrkfuture.usbhuskplayer.Utils.AppDatabase
import com.dxrkfuture.usbhuskplayer.Utils.AppSettings
import com.dxrkfuture.usbhuskplayer.Utils.AudioDevice
import com.dxrkfuture.usbhuskplayer.Utils.GlobalUtils
import com.dxrkfuture.usbhuskplayer.Utils.MusicFolder
import com.dxrkfuture.usbhuskplayer.Utils.logDebug
import com.dxrkfuture.usbhuskplayer.Utils.logError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupScreen(onComplete: () -> Unit) {
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }
    val scope = rememberCoroutineScope()

    var step by remember { mutableIntStateOf(0) }           // 0=device, 1=folder, 2=scan
    var audioDevices by remember { mutableStateOf<List<AudioDevice>>(emptyList()) }
    var selectedDevice by remember { mutableStateOf<AudioDevice?>(null) }
    var isLoadingDevices by remember { mutableStateOf(true) }
    var musicFolder by remember { mutableStateOf("/storage/emulated/0/Music") }
    var isScanning by remember { mutableStateOf(false) }
    var scanProgress by remember { mutableIntStateOf(0) }
    var scanTotal by remember { mutableIntStateOf(0) }
    var scanDone by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    // Load devices
    LaunchedEffect(Unit) {
        try {
            audioDevices = GlobalUtils.getAudioDevices()
        } catch (e: Exception) {
            error = "Ошибка загрузки устройств: ${e.message}"
        } finally {
            isLoadingDevices = false
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        // Header
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.15f),
                            Color.Transparent
                        )
                    )
                )
                .padding(horizontal = 24.dp, vertical = 40.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Column {
                Text(
                    text = "Husk Player",
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Первоначальная настройка",
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }

        // Step indicator
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf("Устройство", "Папка", "Сканирование").forEachIndexed { i, label ->
                val active = step == i
                val done = step > i
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(
                                when {
                                    done -> MaterialTheme.colorScheme.primary
                                    active -> MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                                    else -> MaterialTheme.colorScheme.surfaceVariant
                                }
                            )
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = label,
                        fontSize = 11.sp,
                        color = if (active || done) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f),
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
        }

        // Content
        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 8.dp)
        ) {
            AnimatedVisibility(visible = step == 0, enter = fadeIn() + slideInVertically()) {
                DeviceStep(
                    devices = audioDevices,
                    selected = selectedDevice,
                    isLoading = isLoadingDevices,
                    onSelect = { selectedDevice = it },
                    onRefresh = {
                        scope.launch {
                            isLoadingDevices = true
                            audioDevices = GlobalUtils.getAudioDevices()
                            isLoadingDevices = false
                        }
                    }
                )
            }
            AnimatedVisibility(visible = step == 1, enter = fadeIn() + slideInVertically()) {
                FolderStep(folder = musicFolder, onFolderChange = { musicFolder = it })
            }
            AnimatedVisibility(visible = step == 2, enter = fadeIn() + slideInVertically()) {
                ScanStep(
                    isScanning = isScanning,
                    progress = scanProgress,
                    total = scanTotal,
                    done = scanDone
                )
            }
        }

        error?.let {
            Text(
                text = it,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 24.dp)
            )
        }

        // Actions
        // Actions
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (step == 0) {
                // Шаг выбора устройства: две кнопки
                Button(
                    onClick = {
                        // Выбрано "Мне только посмотреть" – пропускаем выбор устройства
                        selectedDevice = null
                        step = 1
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Мне только посмотреть")
                }
                Button(
                    onClick = {
                        // Обычное "Далее" с выбранным устройством
                        if (selectedDevice != null) step = 1
                        else error = "Выберите аудиоустройство"
                    },
                    modifier = Modifier.weight(1f),
                    enabled = selectedDevice != null
                ) {
                    Text("Далее")
                }
            } else {
                // Шаги 1 и 2: стандартные кнопки "Назад" и "Далее"/"Готово"
                if (step > 0 && !isScanning) {
                    OutlinedButton(
                        onClick = { step-- },
                        modifier = Modifier.weight(1f)
                    ) { Text("Назад") }
                }

                Button(
                    onClick = {
                        when (step) {
                            1 -> {
                                // Переход к сканированию
                                step = 2
                                isScanning = true
                                scanDone = false
                                scope.launch {
                                    try {
                                        // Сохраняем настройки, учитывая возможность null-устройства
                                        val deviceId = selectedDevice?.id ?: "default"
                                        val settings = AppSettings(
                                            id = 0,
                                            deviceId = deviceId,
                                            musicFolder = musicFolder,
                                            lastPlayedFile = "",
                                            debug = false
                                        )
                                        withContext(Dispatchers.IO) {
                                            db.appSettingsDao().saveSettings(settings)
                                            db.musicFolderDao().deleteAll()
                                            db.musicFolderDao().insert(MusicFolder(musicFolder))
                                        }
                                        GlobalUtils.scanMusicLibraryOptimized(
                                            musicFolder = musicFolder,
                                            onProgress = { cur, total ->
                                                scanProgress = cur
                                                scanTotal = total
                                            },
                                            onBatchProcessed = {}
                                        )
                                        scanDone = true
                                        isScanning = false
                                    } catch (e: Exception) {
                                        logError("Scan error", e)
                                        isScanning = false
                                        error = "Ошибка сканирования: ${e.message}"
                                    }
                                }
                            }
                            2 -> {
                                if (scanDone) onComplete()
                                else if (!isScanning) onComplete()
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = !isScanning && when (step) {
                        1 -> true // для перехода на сканирование всегда можно, даже без выбранного устройства
                        else -> true
                    }
                ) {
                    Text(
                        when {
                            step == 2 && isScanning -> "Сканирование..."
                            step == 2 -> "Готово"
                            step == 1 -> "Далее"
                            else -> "Далее"
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun DeviceStep(
    devices: List<AudioDevice>,
    selected: AudioDevice?,
    isLoading: Boolean,
    onSelect: (AudioDevice) -> Unit,
    onRefresh: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "Аудиоустройство",
            fontWeight = FontWeight.SemiBold,
            fontSize = 18.sp,
            modifier = Modifier.padding(bottom = 4.dp)
        )
        Text(
            "Выберите USB DAC для воспроизведения",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text("Доступные устройства", fontSize = 13.sp, fontWeight = FontWeight.Medium)
            IconButton(onClick = onRefresh, enabled = !isLoading) {
                if (isLoading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else Icon(Icons.Default.Refresh, "Обновить", Modifier.size(20.dp))
            }
        }

        if (devices.isEmpty() && !isLoading) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f)
                )
            ) {
                Text(
                    "USB аудиоустройства не найдены. Подключите DAC и нажмите обновить.",
                    modifier = Modifier.padding(16.dp),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }

        devices.forEach { device ->
            val isSelected = selected?.id == device.id
            Card(
                modifier = Modifier.fillMaxWidth(),
                onClick = { onSelect(device) },
                colors = CardDefaults.cardColors(
                    containerColor = if (isSelected)
                        MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                )
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Usb,
                        contentDescription = null,
                        tint = if (isSelected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(device.name, fontWeight = FontWeight.Medium, fontSize = 15.sp)
                        Text(
                            device.description,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                        )
                    }
                    if (isSelected) {
                        Icon(
                            Icons.Default.CheckCircle,
                            contentDescription = "Выбрано",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderStep(folder: String, onFolderChange: (String) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            "Папка с музыкой",
            fontWeight = FontWeight.SemiBold,
            fontSize = 18.sp,
            modifier = Modifier.padding(bottom = 4.dp)
        )
        Text(
            "Укажите путь к папке с аудиофайлами",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
        )
        OutlinedTextField(
            value = folder,
            onValueChange = onFolderChange,
            label = { Text("Путь к папке") },
            leadingIcon = { Icon(Icons.Default.Folder, null) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
        )
        Text(
            "По умолчанию: /storage/emulated/0/Music",
            fontSize = 11.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.4f)
        )
    }
}

@Composable
private fun ScanStep(isScanning: Boolean, progress: Int, total: Int, done: Boolean) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Spacer(Modifier.height(16.dp))
        if (isScanning) {
            CircularProgressIndicator(Modifier.size(64.dp), strokeWidth = 4.dp)
            Text("Сканирование...", fontWeight = FontWeight.SemiBold)
            if (total > 0) {
                Text(
                    "$progress / $total файлов",
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )
                LinearProgressIndicator(
                    progress = { if (total > 0) progress.toFloat() / total else 0f },
                    modifier = Modifier.fillMaxWidth()
                )
            }
        } else if (done) {
            Icon(
                Icons.Default.CheckCircle,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(64.dp)
            )
            Text("Готово!", fontWeight = FontWeight.SemiBold, fontSize = 20.sp)
            Text(
                "Найдено $total треков",
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )
        }
    }
}