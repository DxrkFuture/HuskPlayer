package com.dxrkfuture.usbhuskplayer

import android.widget.Toast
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
import android.graphics.drawable.Icon
import androidx.annotation.DrawableRes
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import java.io.File
import com.dxrkfuture.usbhuskplayer.BuildConfig


private enum class SettingsPage { MAIN, PLAYER_AUDIO, CONTENT, ABOUT, DEBUG }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen() {
    var page by remember { mutableStateOf(SettingsPage.MAIN) }

    when (page) {
        SettingsPage.MAIN -> SettingsMain(
            onPlayerAudio = { page = SettingsPage.PLAYER_AUDIO },
            onContent = { page = SettingsPage.CONTENT },
            onAbout = { page = SettingsPage.ABOUT },
            onDebug = { page = SettingsPage.DEBUG }
        )
        SettingsPage.PLAYER_AUDIO -> PlayerAudioSettings(onBack = { page = SettingsPage.MAIN })
        SettingsPage.CONTENT -> ContentSettings(onBack = { page = SettingsPage.MAIN })
        SettingsPage.ABOUT -> AboutPage(onBack = { page = SettingsPage.MAIN })
        SettingsPage.DEBUG -> DebugSettings(onBack = { page = SettingsPage.MAIN })
    }
}


@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsMain(
    onPlayerAudio: () -> Unit,
    onContent: () -> Unit,
    onAbout: () -> Unit,
    onDebug: () -> Unit
) {
    Scaffold(
        topBar = { TopAppBar(title = { Text("Настройки") }) }
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Spacer(Modifier.height(8.dp))
            SettingsGroup("Плеер") {
                SettingsItem(
                    icon = Icons.Default.Headset,
                    title = "Плеер и аудио",
                    subtitle = "Устройство, буфер, передискретизация",
                    onClick = onPlayerAudio
                )
                SettingsItem(
                    icon = Icons.Default.LibraryMusic,
                    title = "Контент",
                    subtitle = "Папки с музыкой",
                    onClick = onContent
                )
            }
            SettingsGroup("Приложение") {
                SettingsItem(
                    icon = Icons.Default.Info,
                    title = "О приложении",
                    subtitle = "Версия, разработчик",
                    onClick = onAbout
                )
                SettingsItem(
                    icon = Icons.Default.BugReport,
                    title = "Отладка",
                    subtitle = "Логирование, диагностика",
                    onClick = onDebug
                )
            }
        }
    }
}

@Composable
private fun SettingsGroup(title: String, content: @Composable ColumnScope.() -> Unit) {
    Column {
        Text(
            title.uppercase(),
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.primary,
            letterSpacing = 1.sp,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
        )
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(0.4f))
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
            Icon(icon, null, Modifier.size(22.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(0.5f))
            }
            Icon(Icons.AutoMirrored.Filled.ArrowForwardIos, null, Modifier.size(14.dp),
                tint = MaterialTheme.colorScheme.onSurface.copy(0.3f))
        }
    }
}

// ─── Player & Audio ──────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlayerAudioSettings(onBack: () -> Unit) {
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
            val devices = GlobalUtils.getAudioDevices()
            audioDevices = devices
            isLoadingDevices = false
            // После обновления списка устройств — восстанавливаем выбранное,
            // если selectedDevice уже был задан (например после первой загрузки).
            // Это нужно на случай нажатия кнопки «Обновить».
            val current = selectedDevice
            if (current != null) {
                selectedDevice = devices.find { it.id == current.id } ?: current
            }
        }
    }

    LaunchedEffect(Unit) {
        val settings = withContext(Dispatchers.IO) { db.appSettingsDao().getSettings() }
        bufferSize = settings?.bufferSize?.toString() ?: "1024"

        // Загружаем устройства и сразу восстанавливаем сохранённый выбор
        isLoadingDevices = true
        val devices = withContext(Dispatchers.IO) { GlobalUtils.getAudioDevices() }
        audioDevices = devices
        isLoadingDevices = false

        // Восстанавливаем выбранное устройство из базы данных
        val savedDeviceId = settings?.deviceId
        if (!savedDeviceId.isNullOrBlank()) {
            selectedDevice = devices.find { it.id == savedDeviceId }
            if (selectedDevice == null) {
                logDebug("Saved deviceId '$savedDeviceId' not found in current device list")
            }
        }

        val saved = withContext(Dispatchers.IO) { db.resampleSettingsDao().getSettings() }
        saved?.let { resampleSettings = ResampleSettings(it.sampleRateMap, it.bitDepthMap, it.formatMap) }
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
                    if (isSaving) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                    else TextButton(onClick = {
                        scope.launch {
                            isSaving = true
                            try {
                                val dev = selectedDevice ?: run { isSaving = false; return@launch }
                                val buf = bufferSize.toIntOrNull() ?: 1024
                                val current = withContext(Dispatchers.IO) { db.appSettingsDao().getSettings() }
                                withContext(Dispatchers.IO) {
                                    db.appSettingsDao().saveSettings(
                                        (current ?: AppSettings(0, dev.id, "", "", false)).copy(
                                            deviceId = dev.id,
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
                                Toast.makeText(context, "Сохранено", Toast.LENGTH_SHORT).show()
                            } finally {
                                isSaving = false
                            }
                        }
                    }) { Text("Сохранить") }
                }
            )
        }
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

            // Device selection
            SectionTitle("Аудиоустройство")
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            selectedDevice?.name ?: "Не выбрано",
                            Modifier.weight(1f),
                            fontWeight = FontWeight.Medium
                        )
                        IconButton(onClick = { loadDevices() }, enabled = !isLoadingDevices) {
                            if (isLoadingDevices) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                            else Icon(Icons.Default.Refresh, "Обновить", Modifier.size(20.dp))
                        }
                    }
                    if (audioDevices.isEmpty() && !isLoadingDevices) {
                        Text(
                            "Устройства не найдены",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(0.5f)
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
                                Text(device.name, fontSize = 14.sp)
                                Text(device.description, fontSize = 11.sp,
                                    color = MaterialTheme.colorScheme.onSurface.copy(0.5f))
                            }
                        }
                    }
                }
            }

            // Buffer size
            SectionTitle("Буфер воспроизведения")
            OutlinedTextField(
                value = bufferSize,
                onValueChange = { bufferSize = it },
                label = { Text("Размер буфера (сэмплы)") },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )

            // Resampling
            SectionTitle("Передискретизация")
            Card(
                onClick = { resamplingExpanded = !resamplingExpanded },
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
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
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("Частоты дискретизации", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        resampleSettings.sampleRateMap.entries.forEach { (label, value) ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(label, Modifier.weight(1f), fontSize = 14.sp)
                                Text(
                                    if (value == 0) "Оригинал" else "$value Гц",
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        HorizontalDivider()
                        Text("Битность", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        resampleSettings.bitDepthMap.entries.forEach { (label, value) ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Text(label, Modifier.weight(1f), fontSize = 14.sp)
                                Text(
                                    if (value == 0) "Оригинал" else "$value бит",
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(16.dp))
        }
    }
}

// ─── Content ─────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ContentSettings(onBack: () -> Unit) {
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
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
                }
            )
        },
        floatingActionButton = {
            FloatingActionButton(onClick = { showAddDialog = true }) {
                Icon(Icons.Default.Add, "Добавить папку")
            }
        }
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
                Card(Modifier.fillMaxWidth()) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Folder, null, Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            path,
                            Modifier.weight(1f),
                            fontSize = 13.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        IconButton(onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) { db.musicFolderDao().delete(path) }
                                folders = folders.filter { it != path }
                            }
                        }) {
                            Icon(Icons.Default.Delete, "Удалить",
                                tint = MaterialTheme.colorScheme.error.copy(0.7f))
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))

            // Scan button
            if (isScanning) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(0.6f)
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
                                        onProgress = { cur, total -> scanProgress = cur; scanTotal = total },
                                        onBatchProcessed = {}
                                    )
                                }
                                PlayerController.restoreFromDb(context)
                            } finally {
                                isScanning = false
                            }
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Icon(Icons.Default.Refresh, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("Обновить библиотеку")
                }
            }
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
                    modifier = Modifier.fillMaxWidth()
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
            dismissButton = { TextButton(onClick = { showAddDialog = false }) { Text("Отмена") } }
        )
    }
}

// ─── About ───────────────────────────────────────────────────────────────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AboutPage(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    // Получаем состояние дебага из твоего модуля
    val debugModule = remember { DebugModule.getInstance() }
    val isDebugEnabled by debugModule.getDebugStateFlow().collectAsState()

    val appVersion = remember {
        try { context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0" }
        catch (e: Exception) { "1.0" }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("О приложении") },
                navigationIcon = {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") }
                }
            )
        }
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState()), // Добавил скролл на всякий случай
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            // Логотип
            Box(Modifier.size(96.dp).padding(4.dp), contentAlignment = Alignment.Center) {
                Icon(
                    painter = painterResource(id = R.drawable.husklogo),
                    contentDescription = null,
                    modifier = Modifier.size(96.dp),
                    tint = MaterialTheme.colorScheme.primary
                )
            }

            Spacer(Modifier.height(16.dp))
            Text("Husk Player", fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text("Версия $appVersion", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface.copy(0.5f))

            Spacer(Modifier.height(32.dp))
            Text("dxrkfuture", fontSize = 16.sp, fontWeight = FontWeight.Medium)
            Text("Разработчик", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurface.copy(0.5f))

            Spacer(Modifier.height(24.dp))

            // Кнопка Доната
            OutlinedButton(onClick = {
                val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse("https://donate.stream/dxrkfuture"))
                try { context.startActivity(intent) } catch (e: Exception) { }
            }) {
                Icon(Icons.Default.Favorite, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error)
                Spacer(Modifier.width(8.dp))
                Text("Buy Me a Coffee")
            }

            // КНОПКА "СООБЩИТЬ О БАГЕ"
            // Показываем её либо в бета-версии, либо если включена отладка
            if (BuildConfig.IS_BETA || isDebugEnabled) {
                Spacer(Modifier.height(12.dp))
                TextButton(onClick = {
                    val emailIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                        type = "vnd.android.cursor.dir/email"
                        putExtra(android.content.Intent.EXTRA_EMAIL, arrayOf("admin@dxrkfuture.ru"))
                        putExtra(android.content.Intent.EXTRA_SUBJECT, "Bug Report: Husk Player $appVersion")

                        val body = StringBuilder()
                        body.append("Устройство: ${android.os.Build.MODEL} (Android ${android.os.Build.VERSION.RELEASE})\n")
                        body.append("Версия: $appVersion\n\n")
                        body.append("Описание проблемы:\n")

                        putExtra(android.content.Intent.EXTRA_TEXT, body.toString())

                        // Если дебаг включен — пробуем прикрепить файл лога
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
                        context.startActivity(android.content.Intent.createChooser(emailIntent, "Отправить отчет через..."))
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
private fun DebugSettings(onBack: () -> Unit) {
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
                }
            )
        }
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

            // Переключатель отладки
            Card(Modifier.fillMaxWidth()) {
                Row(
                    Modifier.padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Включить отладку", fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        Text(
                            "Запись логов в файл",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(0.5f)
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
                // Путь к лог-файлу
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Файл лога", fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            logPath ?: "Недоступно",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(0.7f),
                            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            // Кнопка поделиться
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
                                            val shareIntent = android.content.Intent(android.content.Intent.ACTION_SEND).apply {
                                                type = "text/plain"
                                                putExtra(android.content.Intent.EXTRA_STREAM, uri)
                                                addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }
                                            context.startActivity(android.content.Intent.createChooser(shareIntent, "Отправить лог"))
                                        } else {
                                            Toast.makeText(context, "Лог-файл не найден", Toast.LENGTH_SHORT).show()
                                        }
                                    } catch (e: Exception) {
                                        Toast.makeText(context, "Ошибка: ${e.message}", Toast.LENGTH_LONG).show()
                                        logError("Share log failed", e)
                                    }
                                }
                            ) {
                                Icon(Icons.Default.Share, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Поделиться")
                            }

                            // Кнопка очистить
                            Button(
                                onClick = { showClearConfirmation = true },
                                enabled = logPath != null && File(logPath!!).exists(),
                                modifier = Modifier.weight(1f),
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

                // Предупреждение о производительности
                Card(
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.errorContainer ?: MaterialTheme.colorScheme.secondaryContainer
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Default.Warning, null, Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.error)
                        Spacer(Modifier.width(12.dp))
                        Text(
                            "Включение отладки может снизить производительность и заполнить память устройства. Используйте только при необходимости.",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(0.7f)
                        )
                    }
                }
            }
        }
    }

    // Диалог подтверждения очистки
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
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary,
        letterSpacing = 1.sp,
        modifier = Modifier.padding(top = 8.dp, bottom = 2.dp)
    )
}