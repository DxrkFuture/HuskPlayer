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
import androidx.compose.ui.unit.dp
import com.dxrkfuture.usbhuskplayer.Utils.AppDatabase
import com.dxrkfuture.usbhuskplayer.Utils.AppSettings
import com.dxrkfuture.usbhuskplayer.Utils.AudioDevice
import com.dxrkfuture.usbhuskplayer.Utils.GlobalUtils
import com.dxrkfuture.usbhuskplayer.Utils.MusicFolder
import com.dxrkfuture.usbhuskplayer.Utils.logError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SetupScreen(onComplete: () -> Unit) {
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }
    val scope = rememberCoroutineScope()

    var step by remember { mutableIntStateOf(0) }
    var audioDevices by remember { mutableStateOf<List<AudioDevice>>(emptyList()) }
    var selectedDevice by remember { mutableStateOf<AudioDevice?>(null) }
    var isLoadingDevices by remember { mutableStateOf(true) }
    var musicFolder by remember { mutableStateOf("/storage/emulated/0/Music") }
    var isScanning by remember { mutableStateOf(false) }
    var scanProgress by remember { mutableIntStateOf(0) }
    var scanTotal by remember { mutableIntStateOf(0) }
    var scanDone by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showNormalModeDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        try {
            // getAudioDevices() внутри делает runBlocking — на Main это блокировало UI.
            audioDevices = withContext(Dispatchers.IO) { GlobalUtils.getAudioDevices() }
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
            .windowInsetsPadding(WindowInsets.systemBars)
    ) {
        // Header
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.verticalGradient(
                        listOf(
                            MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                            Color.Transparent
                        )
                    )
                )
                .padding(horizontal = 24.dp, vertical = 36.dp),
            contentAlignment = Alignment.CenterStart
        ) {
            Column {
                Text(
                    text = "Husk Player",
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = "Первоначальная настройка",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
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
                                    else -> MaterialTheme.colorScheme.surfaceContainerHighest
                                }
                            )
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (active || done) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal
                    )
                }
            }
        }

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
                    onSelect = { selectedDevice = it; error = null },
                    onRefresh = {
                        scope.launch {
                            isLoadingDevices = true
                            audioDevices = withContext(Dispatchers.IO) { GlobalUtils.getAudioDevices() }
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
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 24.dp)
            )
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (step == 0) {
                OutlinedButton(
                    onClick = { showNormalModeDialog = true },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Мне только посмотреть")
                }
                Button(
                    onClick = {
                        if (selectedDevice != null) step = 1
                        else error = "Выберите аудиоустройство"
                    },
                    modifier = Modifier.weight(1f),
                    enabled = selectedDevice != null,
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Text("Далее")
                }
            } else {
                if (step > 0 && !isScanning) {
                    OutlinedButton(
                        onClick = { step-- },
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp)
                    ) { Text("Назад") }
                }

                Button(
                    onClick = {
                        when (step) {
                            1 -> {
                                step = 2
                                isScanning = true
                                scanDone = false
                                scope.launch {
                                    try {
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
                                if (scanDone || !isScanning) onComplete()
                            }
                        }
                    },
                    modifier = Modifier.weight(1f),
                    enabled = !isScanning,
                    shape = RoundedCornerShape(12.dp)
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

                if (showNormalModeDialog) {
                    AlertDialog(
                        onDismissRequest = { showNormalModeDialog = false },
                        icon = {
                            Icon(Icons.Default.Speaker, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        },
                        title = { Text("Обычный режим вывода") },
                        text = {
                            Text(
                                "Без подключённого USB ЦАП включится обычный режим — звук пойдёт через динамики телефона или Bluetooth.\n\n" +
                                        "Как только вы подключите USB ЦАП, плеер автоматически перейдёт на ядро USB Husk Audio Core."
                            )
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                showNormalModeDialog = false
                                selectedDevice = audioDevices.firstOrNull { it.id == GlobalUtils.SYSTEM_AUDIO_DEVICE_ID }
                                    ?: AudioDevice(
                                        name = "Динамики / Bluetooth",
                                        id = GlobalUtils.SYSTEM_AUDIO_DEVICE_ID,
                                        description = "Обычный режим",
                                        isAudioDevice = false
                                    )
                                error = null
                                step = 1
                            }) {
                                Text("Понятно, продолжить")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { showNormalModeDialog = false }) {
                                Text("Отмена")
                            }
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
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            "Выберите USB DAC для воспроизведения",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                "Доступные устройства",
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium
            )
            IconButton(onClick = onRefresh, enabled = !isLoading) {
                if (isLoading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else Icon(Icons.Default.Refresh, "Обновить", Modifier.size(20.dp))
            }
        }

        if (devices.isEmpty() && !isLoading) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.4f)
                )
            ) {
                Text(
                    "USB аудиоустройства не найдены. Подключите DAC и нажмите обновить.",
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }

        devices.forEach { device ->
            val isSelected = selected?.id == device.id
            Card(
                modifier = Modifier.fillMaxWidth(),
                onClick = { onSelect(device) },
                shape = RoundedCornerShape(12.dp),
                colors = CardDefaults.cardColors(
                    containerColor = if (isSelected)
                        MaterialTheme.colorScheme.primaryContainer
                    else MaterialTheme.colorScheme.surfaceContainerLow
                ),
                elevation = CardDefaults.cardElevation(0.dp)
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Usb,
                        contentDescription = null,
                        tint = if (isSelected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            device.name,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            device.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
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
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            "Укажите путь к папке с аудиофайлами",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedTextField(
            value = folder,
            onValueChange = onFolderChange,
            label = { Text("Путь к папке") },
            leadingIcon = { Icon(Icons.Default.Folder, null) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
        )
        Text(
            "По умолчанию: /storage/emulated/0/Music",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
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
            Text("Сканирование...", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            if (total > 0) {
                Text(
                    "$progress / $total файлов",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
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
            Text("Готово!", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
            Text(
                "Найдено $total треков",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}