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
            val devices = withContext(Dispatchers.IO) { GlobalUtils.getAudioDevices() }
            audioDevices = devices
            // Автовыбор первого подключённого USB ЦАП, если он есть
            selectedDevice = devices.firstOrNull { it.id.startsWith("usb_") }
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
                            val devices = withContext(Dispatchers.IO) { GlobalUtils.getAudioDevices() }
                            audioDevices = devices
                            if (selectedDevice == null || devices.none { it.id == selectedDevice?.id }) {
                                selectedDevice = devices.firstOrNull { it.id.startsWith("usb_") }
                            }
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
            if (step > 0 && !isScanning) {
                OutlinedButton(
                    onClick = { step--; error = null },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) { Text("Назад") }
            }

            Button(
                onClick = {
                    when (step) {
                        0 -> {
                            val hasConnectedUsbDac = audioDevices.any { it.id.startsWith("usb_") }
                            val selectedIsUsbDac = selectedDevice?.id?.startsWith("usb_") == true

                            when {
                                // ЦАП реально подключён и выбран — переходим сразу на шаг папки
                                hasConnectedUsbDac && selectedIsUsbDac -> {
                                    error = null
                                    step = 1
                                }
                                // ЦАП не подключён ИЛИ выбран системный вывод — показываем предупреждение
                                !hasConnectedUsbDac ||
                                    selectedDevice == null ||
                                    selectedDevice?.id == GlobalUtils.SYSTEM_AUDIO_DEVICE_ID -> {
                                    error = null
                                    showNormalModeDialog = true
                                }
                                else -> {
                                    error = "Выберите аудиоустройство"
                                }
                            }
                        }
                        1 -> {
                            val trimmedFolder = musicFolder.trim()
                            val dir = java.io.File(trimmedFolder)
                            if (trimmedFolder.isEmpty() || !dir.exists() || !dir.isDirectory) {
                                error = "Указанная папка не существует"
                                return@Button
                            }
                            if (!com.dxrkfuture.usbhuskplayer.Utils.PermissionUtils.checkReadStoragePermissions(context)) {
                                error = "Нет разрешения на доступ к файлам. Выдайте его в настройках системы."
                                return@Button
                            }
                            error = null
                            step = 2
                            isScanning = true
                            scanDone = false
                            scope.launch {
                                try {
                                    val deviceId = selectedDevice?.id ?: GlobalUtils.SYSTEM_AUDIO_DEVICE_ID
                                    val settings = AppSettings(
                                        id = 0,
                                        deviceId = deviceId,
                                        musicFolder = trimmedFolder,
                                        lastPlayedFile = "",
                                        debug = false
                                    )
                                    withContext(Dispatchers.IO) {
                                        db.appSettingsDao().saveSettings(settings)
                                        db.musicFolderDao().deleteAll()
                                        db.musicFolderDao().insert(MusicFolder(trimmedFolder))
                                    }
                                    GlobalUtils.scanMusicLibraryOptimized(
                                        musicFolder = trimmedFolder,
                                        onProgress = { cur, total ->
                                            scanProgress = cur
                                            scanTotal = total
                                        },
                                        onBatchProcessed = {}
                                    )
                                    scanDone = true
                                } catch (e: Exception) {
                                    logError("Scan error", e)
                                    error = "Ошибка сканирования: ${e.message}"
                                } finally {
                                    isScanning = false
                                }
                            }
                        }
                        2 -> {
                            if (scanDone || !isScanning) onComplete()
                        }
                    }
                },
                modifier = Modifier.weight(1f),
                enabled = !isScanning && !(step == 0 && isLoadingDevices),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(
                    when {
                        step == 2 && isScanning -> "Сканирование..."
                        step == 2 -> "Готово"
                        else -> "Далее"
                    }
                )
            }
        }
    }

    // Диалог вынесен на верхний уровень — корректно отображается на step == 0
    if (showNormalModeDialog) {
        AlertDialog(
            onDismissRequest = { showNormalModeDialog = false },
            icon = {
                Icon(
                    Icons.Default.Speaker,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary
                )
            },
            title = { Text("USB ЦАП не подключён") },
            text = {
                Text(
                    "Сейчас будет использоваться только вывод на динамики или Bluetooth. " +
                        "Ядро USB Husk Audio Core не активировано, пока не подключён USB ЦАП.\n\n" +
                        "Как только вы подключите ЦАП, плеер автоматически переключится на Husk Audio Core."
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