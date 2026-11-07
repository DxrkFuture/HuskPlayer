package com.dxrkfuture.usbhuskplayer

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForwardIos
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dxrkfuture.usbhuskplayer.Utils.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import com.dxrkfuture.usbhuskplayer.BuildConfig

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    onNavigatePlayer: () -> Unit,
    onNavigateContent: () -> Unit,
    onNavigateAbout: () -> Unit,
    onNavigateDebug: () -> Unit
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .statusBarsPadding()
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Spacer(Modifier.height(12.dp))
            SettingsGroup("Плеер") {
                SettingsItem(
                    icon = Icons.Default.Headset,
                    title = "Плеер и аудио",
                    subtitle = "Устройство, буфер, передискретизация",
                    onClick = onNavigatePlayer
                )
                SettingsItem(
                    icon = Icons.Default.LibraryMusic,
                    title = "Контент",
                    subtitle = "Папки с музыкой",
                    onClick = onNavigateContent
                )
            }
            SettingsGroup("Приложение") {
                SettingsItem(
                    icon = Icons.Default.Info,
                    title = "О приложении",
                    subtitle = "Версия, разработчик",
                    onClick = onNavigateAbout
                )
                SettingsItem(
                    icon = Icons.Default.BugReport,
                    title = "Отладка",
                    subtitle = "Логирование, диагностика",
                    onClick = onNavigateDebug
                )
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        Text(
            title.uppercase(),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            letterSpacing = 0.8.sp,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 6.dp)
        )
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
            ),
            elevation = CardDefaults.cardElevation(0.dp)
        ) {
            Column(content = content)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsItem(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        color = androidx.compose.ui.graphics.Color.Transparent,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                icon,
                null,
                Modifier.size(22.dp),
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                Icons.AutoMirrored.Filled.ArrowForwardIos,
                null,
                Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
            )
        }
    }
}

// ─── Player & Audio ──────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlayerAudioSettings(onBack: () -> Unit) {
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }
    val scope = rememberCoroutineScope()

    var audioDevices by remember { mutableStateOf<List<AudioDevice>>(emptyList()) }
    var selectedDevice by remember { mutableStateOf<AudioDevice?>(null) }
    var isLoadingDevices by remember { mutableStateOf(true) }
    var bufferSize by remember { mutableStateOf("1024") }
    var resampleSettings by remember { mutableStateOf(ResampleSettings.getDefault(context)) }
    var resamplingExpanded by remember { mutableStateOf(false) }
    var isSaving by remember { mutableStateOf(false) }

    fun loadDevices() {
        scope.launch {
            isLoadingDevices = true
            // FIX: getAudioDevices() внутри делает runBlocking — вызванный из этого
            // scope (Main) он блокировал UI-поток на время опроса USB.
            val devices = withContext(Dispatchers.IO) { GlobalUtils.getAudioDevices() }
            audioDevices = devices
            isLoadingDevices = false
            val current = selectedDevice
            if (current != null) {
                selectedDevice = devices.find { it.id == current.id } ?: current
            }
        }
    }

    LaunchedEffect(Unit) {
        val settings = withContext(Dispatchers.IO) { db.appSettingsDao().getSettings() }
        bufferSize = settings?.bufferSize?.toString() ?: "1024"
        isLoadingDevices = true
        val devices = withContext(Dispatchers.IO) { GlobalUtils.getAudioDevices() }
        audioDevices = devices
        isLoadingDevices = false
        val savedDeviceId = settings?.deviceId
        if (!savedDeviceId.isNullOrBlank()) {
            selectedDevice = devices.find { it.id == savedDeviceId }
        }
        val saved = withContext(Dispatchers.IO) { db.resampleSettingsDao().getSettings() }
        saved?.let {
            resampleSettings = ResampleSettings(it.sampleRateMap, it.bitDepthMap, it.formatMap)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Плеер и аудио") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад")
                    }
                },
                actions = {
                    if (isSaving) {
                        CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    } else {
                        TextButton(onClick = {
                            scope.launch {
                                isSaving = true
                                try {
                                    // FIX: раньше без выбранного устройства «Сохранить» молча
                                    // выходил и терял и буфер, и настройки ресемплинга.
                                    // Теперь устройство необязательно — остаётся прежнее.
                                    // Буфер: нативный слой принимает 50..2000 мс (не сэмплы),
                                    // значение приводим к диапазону и показываем в поле.
                                    val buf = (bufferSize.toIntOrNull() ?: 1024).coerceIn(50, 2000)
                                    bufferSize = buf.toString()
                                    val current = withContext(Dispatchers.IO) {
                                        db.appSettingsDao().getSettings()
                                    }
                                    val devId = selectedDevice?.id ?: current?.deviceId ?: ""
                                    withContext(Dispatchers.IO) {
                                        db.appSettingsDao().saveSettings(
                                            (current ?: AppSettings(0, devId, "", "", false)).copy(
                                                deviceId = devId,
                                                bufferSize = buf
                                            )
                                        )
                                        db.resampleSettingsDao().saveSettings(
                                            ResampleSettingsEntity(
                                                0,
                                                resampleSettings.sampleRateMap,
                                                resampleSettings.bitDepthMap,
                                                resampleSettings.formatMap
                                            )
                                        )
                                    }
                                    // Раньше размер буфера применялся только после перезапуска
                                    // приложения. setBufferMs() клампит, отдаёт в нативный слой
                                    // и сохраняет в БД.
                                    GlobalUtils.setBufferMs(buf)
                                    Toast.makeText(
                                        context,
                                        if (selectedDevice == null) "Сохранено (устройство не выбрано)" else "Сохранено",
                                        Toast.LENGTH_SHORT
                                    ).show()
                                } finally {
                                    isSaving = false
                                }
                            }
                        }) { Text("Сохранить") }
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Spacer(Modifier.height(4.dp))

            SectionTitle("Аудиоустройство")
            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ),
                elevation = CardDefaults.cardElevation(0.dp)
            ) {
                Column(
                    Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            selectedDevice?.name ?: "Не выбрано",
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium
                        )
                        IconButton(onClick = { loadDevices() }, enabled = !isLoadingDevices) {
                            if (isLoadingDevices) {
                                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Default.Refresh, "Обновить", Modifier.size(20.dp))
                            }
                        }
                    }
                    if (audioDevices.isEmpty() && !isLoadingDevices) {
                        Text(
                            "Устройства не найдены",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    audioDevices.forEach { device ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = selectedDevice?.id == device.id,
                                onClick = { selectedDevice = device }
                            )
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text(device.name, style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    device.description,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }

            SectionTitle("Буфер воспроизведения")
            OutlinedTextField(
                value = bufferSize,
                onValueChange = { bufferSize = it },
                label = { Text("Размер буфера (мс, 50–2000)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            )

            SectionTitle("Передискретизация")
            Card(
                onClick = { resamplingExpanded = !resamplingExpanded },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ),
                elevation = CardDefaults.cardElevation(0.dp)
            ) {
                Row(
                    Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Tune, null, Modifier.size(20.dp))
                    Spacer(Modifier.width(12.dp))
                    Text("Настройки передискретизации", Modifier.weight(1f))
                    Icon(
                        if (resamplingExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        null
                    )
                }
            }
            if (resamplingExpanded) {
                Card(
                    Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    elevation = CardDefaults.cardElevation(0.dp)
                ) {
                    Column(
                        Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            "Частоты дискретизации",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            "Тап по значению — цикл: Оригинал → 44.1 → 48 → … → 384",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        val rateCycle = listOf(0, 44100, 48000, 88200, 96000, 176400, 192000, 352800, 384000)
                        val bitCycle = listOf(0, 16, 24, 32)
                        resampleSettings.sampleRateMap.entries.forEach { (label, value) ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val idx = rateCycle.indexOf(value).let { if (it < 0) 0 else it }
                                        val next = rateCycle[(idx + 1) % rateCycle.size]
                                        resampleSettings = resampleSettings.copy(
                                            sampleRateMap = resampleSettings.sampleRateMap.toMutableMap().apply {
                                                put(label, next)
                                            }
                                        )
                                    }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    if (value == 0) "Оригинал" else "$value Гц",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        HorizontalDivider()
                        Text(
                            "Битность",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        resampleSettings.bitDepthMap.entries.forEach { (label, value) ->
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        val idx = bitCycle.indexOf(value).let { if (it < 0) 0 else it }
                                        val next = bitCycle[(idx + 1) % bitCycle.size]
                                        resampleSettings = resampleSettings.copy(
                                            bitDepthMap = resampleSettings.bitDepthMap.toMutableMap().apply {
                                                put(label, next)
                                            }
                                        )
                                    }
                                    .padding(vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    if (value == 0) "Оригинал" else "$value бит",
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

// ─── Content ─────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ContentSettings(onBack: () -> Unit) {
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }
    val scope = rememberCoroutineScope()

    var folders by remember { mutableStateOf<List<String>>(emptyList()) }
    var newFolder by remember { mutableStateOf("") }
    var isScanning by remember { mutableStateOf(false) }
    var scanProgress by remember { mutableIntStateOf(0) }
    var scanTotal by remember { mutableIntStateOf(0) }
    var showAddDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        folders = withContext(Dispatchers.IO) {
            db.musicFolderDao().getAll().map { it.path }
        }
        if (folders.isEmpty()) folders = listOf("/storage/emulated/0/Music")
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Контент") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showAddDialog = true },
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimaryContainer
            ) {
                Icon(Icons.Default.Add, "Добавить папку")
            }
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Spacer(Modifier.height(4.dp))
            SectionTitle("Папки с музыкой")

            folders.forEach { path ->
                Card(
                    Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    elevation = CardDefaults.cardElevation(0.dp)
                ) {
                    Row(
                        Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Folder,
                            null,
                            Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            path,
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        IconButton(onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) { db.musicFolderDao().delete(path) }
                                folders = folders.filter { it != path }
                            }
                        }) {
                            Icon(
                                Icons.Default.Delete,
                                "Удалить",
                                tint = MaterialTheme.colorScheme.error.copy(alpha = 0.7f)
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            if (isScanning) {
                Card(
                    Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    )
                ) {
                    Column(
                        Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(12.dp))
                            Text("Сканирование...")
                        }
                        if (scanTotal > 0) {
                            LinearProgressIndicator(
                                progress = { scanProgress.toFloat() / scanTotal },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                "$scanProgress / $scanTotal треков",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                Button(
                    onClick = {
                        scope.launch {
                            isScanning = true
                            scanProgress = 0
                            scanTotal = 0
                            try {
                                folders.forEach { folder ->
                                    GlobalUtils.scanMusicLibraryOptimized(
                                        folder,
                                        onProgress = { cur, total ->
                                            scanProgress = cur
                                            scanTotal = total
                                        },
                                        onBatchProcessed = {}
                                    )
                                }
                                PlayerController.restoreFromDb(context)
                            } finally {
                                isScanning = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Обновить библиотеку")
                }
            }
            Spacer(Modifier.height(80.dp))
        }
    }

    if (showAddDialog) {
        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            title = { Text("Добавить папку") },
            text = {
                OutlinedTextField(
                    value = newFolder,
                    onValueChange = { newFolder = it },
                    label = { Text("Путь к папке") },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (newFolder.isNotBlank()) {
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                db.musicFolderDao().insert(
                                    com.dxrkfuture.usbhuskplayer.Utils.MusicFolder(newFolder)
                                )
                            }
                            folders = folders + newFolder
                            newFolder = ""
                        }
                        showAddDialog = false
                    }
                }) { Text("Добавить") }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) { Text("Отмена") }
            }
        )
    }
}

// ─── About ───────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val debugModule = remember { DebugModule.getInstance() }
    val isDebugEnabled by debugModule.getDebugStateFlow().collectAsState()

    val appVersion = remember {
        try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0"
        } catch (e: Exception) {
            "1.0"
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("О приложении") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                Modifier
                    .size(96.dp)
                    .padding(4.dp),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = androidx.compose.ui.res.painterResource(id = R.drawable.husklogo),
                    contentDescription = null,
                    modifier = Modifier.size(96.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
            }

            Spacer(Modifier.height(16.dp))
            Text(
                "Husk Player",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                "Версия $appVersion",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(Modifier.height(32.dp))
            Text("dxrkfuture", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium)
            Text(
                "Разработчик",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Spacer(Modifier.height(24.dp))

            OutlinedButton(
                onClick = {
                    val intent = android.content.Intent(
                        android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse("https://donate.stream/dxrkfuture")
                    )
                    try {
                        context.startActivity(intent)
                    } catch (_: Exception) {
                    }
                },
                shape = RoundedCornerShape(20.dp)
            ) {
                Icon(
                    Icons.Default.Favorite,
                    null,
                    Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.error
                )
                Spacer(Modifier.width(8.dp))
                Text("Buy Me a Coffee")
            }

            if (BuildConfig.IS_BETA || isDebugEnabled) {
                Spacer(Modifier.height(12.dp))
                TextButton(onClick = {
                    val emailIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "vnd.android.cursor.dir/email"
                        putExtra(android.content.Intent.EXTRA_EMAIL, arrayOf("admin@dxrkfuture.ru"))
                        putExtra(
                            android.content.Intent.EXTRA_SUBJECT,
                            "Bug Report: Husk Player $appVersion"
                        )
                        val body = StringBuilder()
                        body.append("Устройство: ${android.os.Build.MODEL} (Android ${android.os.Build.VERSION.RELEASE})\n")
                        body.append("Версия: $appVersion\n\n")
                        body.append("Описание проблемы:\n")
                        putExtra(android.content.Intent.EXTRA_TEXT, body.toString())
                        if (isDebugEnabled) {
                            val logPath = debugModule.getLogFilePath()
                            val file = logPath?.let { File(it) }
                            if (file?.exists() == true) {
                                val uri = androidx.core.content.FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.fileprovider",
                                    file
                                )
                                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            }
                        }
                    }
                    try {
                        context.startActivity(
                            android.content.Intent.createChooser(emailIntent, "Отправить отчет через...")
                        )
                    } catch (e: Exception) {
                        Toast.makeText(context, "Не найдено почтовое приложение", Toast.LENGTH_SHORT).show()
                    }
                }) {
                    Icon(Icons.Default.BugReport, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Сообщить о баге")
                }
            }
        }
    }
}

// ─── Debug ─────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DebugSettings(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val debugModule = DebugModule.getInstance()
    val isDebugEnabled by debugModule.getDebugStateFlow().collectAsState()

    var logPath by remember { mutableStateOf<String?>(null) }
    var showClearConfirmation by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        logPath = debugModule.getLogFilePath()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Отладка") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.background
                )
            )
        },
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Spacer(Modifier.height(4.dp))

            Card(
                Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ),
                elevation = CardDefaults.cardElevation(0.dp)
            ) {
                Row(
                    Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Включить отладку",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            "Запись логов в файл",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = isDebugEnabled,
                        onCheckedChange = { enabled ->
                            scope.launch {
                                debugModule.setDebugEnabled(enabled, context)
                                logPath = debugModule.getLogFilePath()
                            }
                        }
                    )
                }
            }

            if (isDebugEnabled) {
                Card(
                    Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ),
                    elevation = CardDefaults.cardElevation(0.dp)
                ) {
                    Column(
                        Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            "Файл лога",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            logPath ?: "Недоступно",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    try {
                                        val file = logPath?.let { File(it) }
                                        if (file?.exists() == true) {
                                            val uri = androidx.core.content.FileProvider.getUriForFile(
                                                context,
                                                "${context.packageName}.fileprovider",
                                                file
                                            )
                                            val shareIntent = android.content.Intent(
                                                android.content.Intent.ACTION_SEND
                                            ).apply {
                                                type = "text/plain"
                                                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                                                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }
                                            context.startActivity(
                                                android.content.Intent.createChooser(shareIntent, "Отправить лог")
                                            )
                                        } else {
                                            Toast.makeText(context, "Лог-файл не найден", Toast.LENGTH_SHORT).show()
                                        }
                                    } catch (e: Exception) {
                                        Toast.makeText(context, "Ошибка: ${e.message}", Toast.LENGTH_LONG).show()
                                        logError("Share log failed", e)
                                    }
                                },
                                shape = RoundedCornerShape(12.dp)
                            ) {
                                Icon(Icons.Default.Share, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Поделиться")
                            }

                            Button(
                                onClick = { showClearConfirmation = true },
                                enabled = logPath != null && File(logPath!!).exists(),
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(12.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.errorContainer,
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer
                                )
                            ) {
                                Icon(Icons.Default.Delete, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Очистить")
                            }
                        }
                    }
                }

                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f)
                    ),
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        Modifier.padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            Icons.Default.Warning,
                            null,
                            Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.error
                        )
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "Включение отладки может снизить производительность. Используйте только при необходимости.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f)
                        )
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }

    if (showClearConfirmation) {
        AlertDialog(
            onDismissRequest = { showClearConfirmation = false },
            title = { Text("Очистить лог") },
            text = { Text("Вы уверены? Лог-файл будет полностью удалён.") },
            confirmButton = {
                TextButton(
                    onClick = {
                        scope.launch {
                            debugModule.clearLogFile()
                            logPath = debugModule.getLogFilePath()
                            showClearConfirmation = false
                            Toast.makeText(context, "Лог очищен", Toast.LENGTH_SHORT).show()
                        }
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    )
                ) {
                    Text("Очистить")
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearConfirmation = false }) {
                    Text("Отмена")
                }
            }
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        letterSpacing = 0.8.sp,
        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
    )
}