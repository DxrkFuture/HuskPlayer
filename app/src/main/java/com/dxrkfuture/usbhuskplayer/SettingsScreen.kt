package com.dxrkfuture.usbhuskplayer

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.dxrkfuture.usbhuskplayer.Utils.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun SettingsScreen(
    onNavigatePlayer: () -> Unit,
    onNavigateContent: () -> Unit,
    onNavigateAbout: () -> Unit,
    onNavigateDebug: () -> Unit
) {
    val bottomPadding = LocalBottomContentPadding.current

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        Column(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Spacer(Modifier.height(8.dp))
            SettingsGroup("Плеер") {
                SettingsItem(
                    icon = Icons.Default.Headset,
                    title = "Плеер и аудио",
                    subtitle = "Устройство, буфер, передискретизация",
                    onClick = onNavigatePlayer
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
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
                    subtitle = "Версия, разработчик, ссылки",
                    onClick = onNavigateAbout
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                )
                SettingsItem(
                    icon = Icons.Default.BugReport,
                    title = "Отладка",
                    subtitle = "Логирование, диагностика",
                    onClick = onNavigateDebug
                )
            }
            Spacer(Modifier.height(bottomPadding))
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

@Composable
private fun SettingsItem(
    icon: ImageVector,
    title: String,
    subtitle: String,
    iconTint: Color = MaterialTheme.colorScheme.primary,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        color = Color.Transparent,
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
                tint = iconTint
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
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val bottomPadding = LocalBottomContentPadding.current

    var audioDevices by remember { mutableStateOf<List<AudioDevice>>(emptyList()) }
    var selectedDeviceId by remember { mutableStateOf("") }
    var isLoadingDevices by remember { mutableStateOf(true) }

    var savedBufferSize by remember { mutableIntStateOf(1000) }
    var bufferInput by remember { mutableStateOf("1000") }
    var bufferHasFocus by remember { mutableStateOf(false) }

    var resampleSettings by remember { mutableStateOf(ResampleSettings.getDefault(context)) }
    var resamplingExpanded by remember { mutableStateOf(false) }

    val activeDeviceId by GlobalUtils.selectedDeviceId.collectAsState()

    LaunchedEffect(activeDeviceId) {
        if (activeDeviceId.isNotBlank()) {
            selectedDeviceId = activeDeviceId
        }
    }

    fun loadDevices() {
        scope.launch {
            isLoadingDevices = true
            val devices = withContext(Dispatchers.IO) { GlobalUtils.getAudioDevices() }
            audioDevices = devices
            isLoadingDevices = false
        }
    }

    fun selectDevice(device: AudioDevice) {
        selectedDeviceId = device.id
        scope.launch {
            withContext(Dispatchers.IO) {
                val current = db.appSettingsDao().getSettings()
                db.appSettingsDao().saveSettings(
                    (current ?: AppSettings(0, device.id, "", "", false)).copy(
                        deviceId = device.id
                    )
                )
            }
            PlayerController.switchOutputDevice(device.id, context)
        }
        val modeHint = if (device.id.startsWith("usb_")) "USB Husk Audio Core" else "Обычный режим"
        Toast.makeText(context, "$modeHint: ${device.name}", Toast.LENGTH_SHORT).show()
    }

    fun applyBuffer(showToast: Boolean = true) {
        val parsed = bufferInput.toIntOrNull()
        val clamped = (parsed ?: savedBufferSize).coerceIn(50, 2000)
        bufferInput = clamped.toString()
        if (clamped != savedBufferSize || parsed == null) {
            savedBufferSize = clamped
            GlobalUtils.setBufferMs(clamped)
            if (showToast) {
                Toast.makeText(context, "Буфер: $clamped мс", Toast.LENGTH_SHORT).show()
            }
        }
    }

    fun saveResample(updated: ResampleSettings) {
        resampleSettings = updated
        scope.launch(Dispatchers.IO) {
            db.resampleSettingsDao().saveSettings(
                ResampleSettingsEntity(
                    0,
                    updated.sampleRateMap,
                    updated.bitDepthMap,
                    updated.formatMap
                )
            )
        }
    }

    LaunchedEffect(Unit) {
        val settings = withContext(Dispatchers.IO) { db.appSettingsDao().getSettings() }
        val buf = (settings?.bufferSize ?: 1000).coerceIn(50, 2000)
        savedBufferSize = buf
        bufferInput = buf.toString()
        if (!settings?.deviceId.isNullOrBlank()) {
            selectedDeviceId = settings!!.deviceId
        }
        isLoadingDevices = true
        audioDevices = withContext(Dispatchers.IO) { GlobalUtils.getAudioDevices() }
        isLoadingDevices = false

        val savedResample = withContext(Dispatchers.IO) { db.resampleSettingsDao().getSettings() }
        savedResample?.let {
            resampleSettings = ResampleSettings(it.sampleRateMap, it.bitDepthMap, it.formatMap)
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
                title = { Text("Плеер и аудио") },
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
                    // Static card header — no duplicated DAC name
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            Icons.Default.Usb,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "Выбор устройства",
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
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
                            "USB-устройства не найдены. Подключите ЦАП и нажмите обновить.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }

                    audioDevices.forEach { device ->
                        val isSelected = selectedDeviceId == device.id
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { selectDevice(device) }
                                .padding(horizontal = 4.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = isSelected,
                                onClick = { selectDevice(device) }
                            )
                            Spacer(Modifier.width(8.dp))
                            Column(Modifier.weight(1f)) {
                                Text(
                                    device.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (isSelected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurface
                                )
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
            val bufferDirty = bufferInput.toIntOrNull()?.coerceIn(50, 2000) != savedBufferSize ||
                    bufferInput != savedBufferSize.toString()

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = bufferInput,
                    onValueChange = { newVal ->
                        if (newVal.all { it.isDigit() } && newVal.length <= 4) {
                            bufferInput = newVal
                        }
                    },
                    label = { Text("Размер буфера (мс, 50–2000)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Number,
                        imeAction = ImeAction.Done
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            applyBuffer(showToast = true)
                            focusManager.clearFocus()
                            keyboardController?.hide()
                        }
                    ),
                    trailingIcon = {
                        if (bufferDirty) {
                            IconButton(
                                onClick = {
                                    applyBuffer(showToast = true)
                                    focusManager.clearFocus()
                                    keyboardController?.hide()
                                }
                            ) {
                                Icon(
                                    Icons.Default.Check,
                                    contentDescription = "Применить",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .onFocusChanged { state ->
                            if (bufferHasFocus && !state.isFocused) {
                                applyBuffer(showToast = false)
                            }
                            bufferHasFocus = state.isFocused
                        },
                    shape = RoundedCornerShape(12.dp)
                )
            }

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
                    Icon(
                        Icons.Default.Tune,
                        null,
                        Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(12.dp))
                    Text("Настройки передискретизации", Modifier.weight(1f))
                    Icon(
                        if (resamplingExpanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        null
                    )
                }
            }

            if (resamplingExpanded) {
                val rateOptions = remember {
                    listOf(
                        0 to "Оригинал",
                        44100 to "44.1 кГц",
                        48000 to "48 кГц",
                        88200 to "88.2 кГц",
                        96000 to "96 кГц",
                        176400 to "176.4 кГц",
                        192000 to "192 кГц",
                        352800 to "352.8 кГц",
                        384000 to "384 кГц"
                    )
                }
                val bitOptions = remember {
                    listOf(
                        0 to "Оригинал",
                        16 to "16 бит",
                        24 to "24 бита",
                        32 to "32 бита"
                    )
                }
                val formatOptions = remember {
                    listOf("Оригинал", "S16_LE", "S24_LE", "S24_3LE", "S32_LE")
                }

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
                            "Частоты дискретизации",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        resampleSettings.sampleRateMap.entries.forEach { (label, value) ->
                            val currentLabel = rateOptions.firstOrNull { it.first == value }?.second
                                ?: "$value Гц"
                            ResampleDropdownRow(
                                label = label,
                                currentDisplay = currentLabel,
                                options = rateOptions.map { it.second },
                                onSelectIndex = { idx ->
                                    val newRate = rateOptions[idx].first
                                    saveResample(
                                        resampleSettings.copy(
                                            sampleRateMap = resampleSettings.sampleRateMap
                                                .toMutableMap()
                                                .apply { put(label, newRate) }
                                        )
                                    )
                                }
                            )
                        }

                        HorizontalDivider(
                            Modifier.padding(vertical = 4.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )

                        Text(
                            "Битность",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        resampleSettings.bitDepthMap.entries.forEach { (label, value) ->
                            val currentLabel = bitOptions.firstOrNull { it.first == value }?.second
                                ?: "$value бит"
                            ResampleDropdownRow(
                                label = label,
                                currentDisplay = currentLabel,
                                options = bitOptions.map { it.second },
                                onSelectIndex = { idx ->
                                    val newBits = bitOptions[idx].first
                                    saveResample(
                                        resampleSettings.copy(
                                            bitDepthMap = resampleSettings.bitDepthMap
                                                .toMutableMap()
                                                .apply { put(label, newBits) }
                                        )
                                    )
                                }
                            )
                        }

                        HorizontalDivider(
                            Modifier.padding(vertical = 4.dp),
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)
                        )

                        Text(
                            "Формат сэмплов",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        resampleSettings.formatMap.entries.forEach { (label, value) ->
                            val currentDisplay = if (value == "0" || value.equals("Original", ignoreCase = true)) {
                                "Оригинал"
                            } else value
                            ResampleDropdownRow(
                                label = label,
                                currentDisplay = currentDisplay,
                                options = formatOptions,
                                onSelectIndex = { idx ->
                                    val chosen = formatOptions[idx]
                                    saveResample(
                                        resampleSettings.copy(
                                            formatMap = resampleSettings.formatMap
                                                .toMutableMap()
                                                .apply { put(label, chosen) }
                                        )
                                    )
                                }
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(bottomPadding))
        }
    }
}

@Composable
private fun ResampleDropdownRow(
    label: String,
    currentDisplay: String,
    options: List<String>,
    onSelectIndex: (Int) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            label,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium
        )

        Box {
            Surface(
                onClick = { expanded = true },
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        currentDisplay,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Spacer(Modifier.width(4.dp))
                    Icon(
                        Icons.Default.ArrowDropDown,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.primary
                    )
                }
            }

            DropdownMenu(
                expanded = expanded,
                onDismissRequest = { expanded = false },
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
            ) {
                options.forEachIndexed { idx, option ->
                    DropdownMenuItem(
                        text = { Text(option) },
                        trailingIcon = if (option == currentDisplay) {
                            {
                                Icon(
                                    Icons.Default.Check,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(18.dp)
                                )
                            }
                        } else null,
                        onClick = {
                            expanded = false
                            onSelectIndex(idx)
                        }
                    )
                }
            }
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
    val bottomPadding = LocalBottomContentPadding.current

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
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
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
                modifier = Modifier.padding(bottom = (bottomPadding - 16.dp).coerceAtLeast(0.dp)),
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
                                val allValidPaths = withContext(Dispatchers.IO) {
                                    folders.flatMap { f -> GlobalUtils.getAudioFiles(f).map { it.path } }
                                }
                                GlobalUtils.cleanupOrphanedTracks(allValidPaths)
                                PlayerController.restoreFromDb(context, forceRefresh = true)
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
            Spacer(Modifier.height(bottomPadding + 68.dp))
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
                                db.musicFolderDao().insert(MusicFolder(newFolder))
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
    val bottomPadding = LocalBottomContentPadding.current

    var mascotTapCount by remember { mutableIntStateOf(0) }
    var showLicenseDialog by remember { mutableStateOf(false) }

    val batModeUnlocked = mascotTapCount >= 5
    val mascotScale by animateFloatAsState(
        targetValue = if (mascotTapCount % 2 == 1) 1.12f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "mascotBounce"
    )

    val appVersion = remember {
        try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "1.0"
        } catch (e: Exception) {
            "1.0"
        }
    }

    fun openUrl(url: String) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: Exception) {
            Toast.makeText(context, "Не удалось открыть ссылку", Toast.LENGTH_SHORT).show()
        }
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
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
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(16.dp))

            Box(
                Modifier
                    .size(96.dp)
                    .graphicsLayer {
                        scaleX = mascotScale
                        scaleY = mascotScale
                    }
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null
                    ) {
                        mascotTapCount++
                        if (mascotTapCount == 5) {
                            Toast.makeText(
                                context,
                                "Bit-Perfect Bat Mode activated!",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    painter = painterResource(id = R.drawable.husklogo),
                    contentDescription = "Husk Player mascot",
                    modifier = Modifier.size(96.dp),
                    tint = if (batModeUnlocked) MaterialTheme.colorScheme.tertiary
                    else MaterialTheme.colorScheme.primary
                )
            }

            Spacer(Modifier.height(12.dp))
            Text(
                "Husk Player",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold
            )
            Text(
                "Версия $appVersion · Разработчик: dxrkfuture",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            if (batModeUnlocked) {
                Spacer(Modifier.height(8.dp))
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.tertiary.copy(alpha = 0.16f)
                ) {
                    Text(
                        "USB Bit-Perfect Audio Enthusiast",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.tertiary,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                    )
                }
            }

            Spacer(Modifier.height(24.dp))

            SettingsGroup("Поддержка и проект") {
                SettingsItem(
                    icon = Icons.Default.Favorite,
                    iconTint = MaterialTheme.colorScheme.error,
                    title = "Buy Me a Coffee",
                    subtitle = "Поддержать разработку · donate.stream/dxrkfuture",
                    onClick = { openUrl("https://donate.stream/dxrkfuture") }
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                )
                SettingsItem(
                    icon = Icons.Default.Code,
                    title = "GitHub репозиторий",
                    subtitle = "Исходный код и релизы",
                    onClick = { openUrl("https://github.com/dxrkfuture/USB-Husk-Player") }
                )
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                )
                SettingsItem(
                    icon = Icons.Default.Description,
                    title = "Лицензия и компоненты",
                    subtitle = "FFmpeg, libusb, TagLib",
                    onClick = { showLicenseDialog = true }
                )
                if (BuildConfig.IS_BETA || isDebugEnabled) {
                    HorizontalDivider(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                    )
                    SettingsItem(
                        icon = Icons.Default.BugReport,
                        title = "Сообщить о баге",
                        subtitle = "Отправить отчёт и лог на почту",
                        onClick = {
                            val emailIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "vnd.android.cursor.dir/email"
                                putExtra(Intent.EXTRA_EMAIL, arrayOf("admin@dxrkfuture.ru"))
                                putExtra(
                                    Intent.EXTRA_SUBJECT,
                                    "Bug Report: Husk Player $appVersion"
                                )
                                val body = buildString {
                                    append("Устройство: ${android.os.Build.MODEL} (Android ${android.os.Build.VERSION.RELEASE})\n")
                                    append("Версия: $appVersion\n\n")
                                    append("Описание проблемы:\n")
                                }
                                putExtra(Intent.EXTRA_TEXT, body)
                                if (isDebugEnabled) {
                                    val logPath = debugModule.getLogFilePath()
                                    val file = logPath?.let { File(it) }
                                    if (file?.exists() == true) {
                                        val uri = FileProvider.getUriForFile(
                                            context,
                                            "${context.packageName}.fileprovider",
                                            file
                                        )
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                }
                            }
                            try {
                                context.startActivity(
                                    Intent.createChooser(emailIntent, "Отправить отчёт через...")
                                )
                            } catch (_: Exception) {
                                Toast.makeText(context, "Не найдено почтовое приложение", Toast.LENGTH_SHORT).show()
                            }
                        }
                    )
                }
            }

            Spacer(Modifier.height(bottomPadding))
        }
    }

    if (showLicenseDialog) {
        AlertDialog(
            onDismissRequest = { showLicenseDialog = false },
            title = { Text("Лицензия и компоненты") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "USB Husk Player — аудиоплеер с прямым выводом звука на USB DAC в обход системного микшера Android.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
                    Text(
                        "Используемые библиотеки с открытым кодом:",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "• FFmpeg (LGPL 2.1+) — декодирование и libswresample\n" +
                                "• libusb 1.0 (LGPL 2.1+) — прямой изохронный USB Audio вывод\n" +
                                "• TagLib (LGPL / MPL) — чтение метаданных и обложек",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = { showLicenseDialog = false }) { Text("Закрыть") }
            }
        )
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
    val bottomPadding = LocalBottomContentPadding.current

    var logPath by remember { mutableStateOf<String?>(null) }
    var showClearConfirmation by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        logPath = debugModule.getLogFilePath()
    }

    Scaffold(
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0, 0, 0, 0),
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
                            fontFamily = FontFamily.Monospace
                        )

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    try {
                                        val file = logPath?.let { File(it) }
                                        if (file?.exists() == true) {
                                            val uri = FileProvider.getUriForFile(
                                                context,
                                                "${context.packageName}.fileprovider",
                                                file
                                            )
                                            val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                                type = "text/plain"
                                                putExtra(Intent.EXTRA_STREAM, uri)
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                            }
                                            context.startActivity(
                                                Intent.createChooser(shareIntent, "Отправить лог")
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
            Spacer(Modifier.height(bottomPadding))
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