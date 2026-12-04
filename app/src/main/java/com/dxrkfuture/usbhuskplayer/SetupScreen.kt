package com.dxrkfuture.usbhuskplayer

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import com.dxrkfuture.usbhuskplayer.Utils.AppDatabase
import com.dxrkfuture.usbhuskplayer.Utils.AppLanguage
import com.dxrkfuture.usbhuskplayer.Utils.AppLanguageManager
import com.dxrkfuture.usbhuskplayer.Utils.AppSettings
import com.dxrkfuture.usbhuskplayer.Utils.AudioDevice
import com.dxrkfuture.usbhuskplayer.Utils.BackupManager
import com.dxrkfuture.usbhuskplayer.Utils.GlobalUtils
import com.dxrkfuture.usbhuskplayer.Utils.MusicFolder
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

    var step by rememberSaveable { mutableIntStateOf(0) }
    var audioDevices by remember { mutableStateOf<List<AudioDevice>>(emptyList()) }
    var selectedDeviceId by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedDevice by remember { mutableStateOf<AudioDevice?>(null) }
    var isLoadingDevices by remember { mutableStateOf(true) }
    var musicFolder by rememberSaveable { mutableStateOf("/storage/emulated/0/Music") }
    var isScanning by remember { mutableStateOf(false) }
    var scanProgress by remember { mutableIntStateOf(0) }
    var scanTotal by remember { mutableIntStateOf(0) }
    var scanDone by remember { mutableStateOf(false) }
    var isRestoring by remember { mutableStateOf(false) }
    var restoreMessage by remember { mutableStateOf<String?>(null) }
    var autoRestoreAttempted by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var showNormalModeDialog by remember { mutableStateOf(false) }

    val currentLanguage = remember(context) { AppLanguageManager.getCurrentLanguage(context) }

    BackHandler(enabled = step > 0 && !isScanning && !isRestoring) {
        step--
        error = null
    }

    val importZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            scope.launch {
                isRestoring = true
                restoreMessage = AppLanguageManager.getString(context, R.string.setup_restoring_zip)
                error = null
                val result = BackupManager.importFromZipUri(context, uri)
                isRestoring = false
                restoreMessage = null
                result.onSuccess { summary ->
                    Toast.makeText(
                        context,
                        AppLanguageManager.getString(
                            context,
                            R.string.setup_restore_zip_success,
                            summary.tracksCount,
                            summary.playlistsCount
                        ),
                        Toast.LENGTH_LONG
                    ).show()
                    onComplete()
                }.onFailure { e ->
                    error = e.message ?: AppLanguageManager.getString(context, R.string.setup_restore_zip_error)
                }
            }
        }
    }

    fun tryAutoRestoreFromFolder() {
        if (autoRestoreAttempted || isRestoring || isScanning) return
        if (!BackupManager.hasAutoBackup(context)) return
        autoRestoreAttempted = true
        scope.launch {
            isRestoring = true
            restoreMessage = AppLanguageManager.getString(context, R.string.setup_restoring_folder)
            error = null
            val result = BackupManager.restoreFromBackupFolder(context)
            isRestoring = false
            restoreMessage = null
            result.onSuccess { summary ->
                Toast.makeText(
                    context,
                    AppLanguageManager.getString(
                        context,
                        R.string.setup_restore_folder_success,
                        summary.tracksCount
                    ),
                    Toast.LENGTH_LONG
                ).show()
                onComplete()
            }.onFailure { e ->
                error = AppLanguageManager.getString(
                    context,
                    R.string.setup_restore_auto_error,
                    e.message ?: ""
                )
            }
        }
    }

    val lifecycleOwner = context as? LifecycleOwner
    DisposableEffect(lifecycleOwner) {
        if (lifecycleOwner == null) {
            onDispose { }
        } else {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    tryAutoRestoreFromFolder()
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose {
                lifecycleOwner.lifecycle.removeObserver(observer)
            }
        }
    }

    LaunchedEffect(Unit) {
        tryAutoRestoreFromFolder()
        try {
            val devices = withContext(Dispatchers.IO) { GlobalUtils.getAudioDevices() }
            audioDevices = devices
            val restored = selectedDeviceId?.let { savedId ->
                devices.firstOrNull { it.id == savedId }
            }
            val chosen = restored ?: devices.firstOrNull { it.id.startsWith("usb_") }
            selectedDevice = chosen
            selectedDeviceId = chosen?.id
        } catch (e: Exception) {
            error = AppLanguageManager.getString(
                context,
                R.string.setup_devices_load_error,
                e.message ?: ""
            )
        } finally {
            isLoadingDevices = false
        }
    }

    val stepLabels = listOf(
        stringResource(R.string.setup_step_language),
        stringResource(R.string.setup_step_device),
        stringResource(R.string.setup_step_folder),
        stringResource(R.string.setup_step_scan)
    )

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
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )
                Text(
                    text = stringResource(R.string.setup_subtitle),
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
            stepLabels.forEachIndexed { i, label ->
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
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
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
            if (isRestoring) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 48.dp)
                ) {
                    CircularProgressIndicator(Modifier.size(56.dp), strokeWidth = 4.dp)
                    Text(
                        text = restoreMessage ?: stringResource(R.string.setup_restoring_generic),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = stringResource(R.string.setup_restoring_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                AnimatedVisibility(visible = step == 0, enter = fadeIn() + slideInVertically()) {
                    LanguageStep(
                        selected = currentLanguage,
                        onSelect = { language ->
                            if (language != currentLanguage) {
                                error = null
                                AppLanguageManager.setLanguage(context, language)
                            }
                        }
                    )
                }
                AnimatedVisibility(visible = step == 1, enter = fadeIn() + slideInVertically()) {
                    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        Card(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            colors = CardDefaults.cardColors(
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                            )
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(14.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Icon(
                                    Icons.Default.Restore,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        stringResource(R.string.setup_backup_card_title),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                    Text(
                                        stringResource(R.string.setup_backup_card_subtitle),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                OutlinedButton(
                                    onClick = {
                                        importZipLauncher.launch(
                                            arrayOf(
                                                "application/zip",
                                                "application/x-zip-compressed",
                                                "application/x-zip",
                                                "application/octet-stream",
                                                "*/*"
                                            )
                                        )
                                    },
                                    enabled = !isScanning && !isRestoring,
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
                                ) {
                                    Text(stringResource(R.string.setup_import_backup))
                                }
                            }
                        }

                        DeviceStep(
                            devices = audioDevices,
                            selected = selectedDevice,
                            isLoading = isLoadingDevices,
                            onSelect = {
                                selectedDevice = it
                                selectedDeviceId = it.id
                                error = null
                            },
                            onRefresh = {
                                scope.launch {
                                    isLoadingDevices = true
                                    val devices = withContext(Dispatchers.IO) { GlobalUtils.getAudioDevices() }
                                    audioDevices = devices
                                    if (selectedDevice == null || devices.none { it.id == selectedDevice?.id }) {
                                        val next = devices.firstOrNull { it.id.startsWith("usb_") }
                                        selectedDevice = next
                                        selectedDeviceId = next?.id
                                    }
                                    isLoadingDevices = false
                                }
                            }
                        )
                    }
                }
                AnimatedVisibility(visible = step == 2, enter = fadeIn() + slideInVertically()) {
                    FolderStep(folder = musicFolder, onFolderChange = { musicFolder = it })
                }
                AnimatedVisibility(visible = step == 3, enter = fadeIn() + slideInVertically()) {
                    ScanStep(
                        isScanning = isScanning,
                        progress = scanProgress,
                        total = scanTotal,
                        done = scanDone
                    )
                }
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
            if (step > 0 && !isScanning && !isRestoring) {
                OutlinedButton(
                    onClick = { step--; error = null },
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(12.dp)
                ) { Text(stringResource(R.string.common_back)) }
            }

            Button(
                onClick = {
                    when (step) {
                        0 -> {
                            error = null
                            step = 1
                        }
                        1 -> {
                            val hasConnectedUsbDac = audioDevices.any { it.id.startsWith("usb_") }
                            val selectedIsUsbDac = selectedDevice?.id?.startsWith("usb_") == true

                            when {
                                hasConnectedUsbDac && selectedIsUsbDac -> {
                                    error = null
                                    step = 2
                                }
                                !hasConnectedUsbDac ||
                                    selectedDevice == null ||
                                    selectedDevice?.id == GlobalUtils.SYSTEM_AUDIO_DEVICE_ID -> {
                                    error = null
                                    showNormalModeDialog = true
                                }
                                else -> {
                                    error = AppLanguageManager.getString(
                                        context,
                                        R.string.setup_select_device_error
                                    )
                                }
                            }
                        }
                        2 -> {
                            val trimmedFolder = musicFolder.trim()
                            val dir = java.io.File(trimmedFolder)
                            if (trimmedFolder.isEmpty() || !dir.exists() || !dir.isDirectory) {
                                error = AppLanguageManager.getString(
                                    context,
                                    R.string.setup_folder_not_exists
                                )
                                return@Button
                            }
                            if (!com.dxrkfuture.usbhuskplayer.Utils.PermissionUtils.checkReadStoragePermissions(context)) {
                                error = AppLanguageManager.getString(
                                    context,
                                    R.string.setup_storage_permission_error
                                )
                                return@Button
                            }
                            error = null
                            step = 3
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
                                    BackupManager.syncFolderBackup(context)
                                    scanDone = true
                                } catch (e: Exception) {
                                    logError("Scan error", e)
                                    error = AppLanguageManager.getString(
                                        context,
                                        R.string.setup_scan_error,
                                        e.message ?: ""
                                    )
                                } finally {
                                    isScanning = false
                                }
                            }
                        }
                        3 -> {
                            if (scanDone || !isScanning) onComplete()
                        }
                    }
                },
                modifier = Modifier.weight(1f),
                enabled = !isScanning && !isRestoring && !(step == 1 && isLoadingDevices),
                shape = RoundedCornerShape(12.dp)
            ) {
                Text(
                    when {
                        isRestoring -> stringResource(R.string.setup_restoring_button)
                        step == 3 && isScanning -> stringResource(R.string.setup_scanning_button)
                        step == 3 -> stringResource(R.string.common_done)
                        else -> stringResource(R.string.common_next)
                    }
                )
            }
        }
    }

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
            title = { Text(stringResource(R.string.setup_normal_mode_title)) },
            text = { Text(stringResource(R.string.setup_normal_mode_message)) },
            confirmButton = {
                TextButton(onClick = {
                    showNormalModeDialog = false
                    val sysDevice = audioDevices.firstOrNull { it.id == GlobalUtils.SYSTEM_AUDIO_DEVICE_ID }
                        ?: AudioDevice(
                            name = AppLanguageManager.getString(context, R.string.device_system_name),
                            id = GlobalUtils.SYSTEM_AUDIO_DEVICE_ID,
                            description = AppLanguageManager.getString(context, R.string.device_system_short_desc),
                            isAudioDevice = false
                        )
                    selectedDevice = sysDevice
                    selectedDeviceId = sysDevice.id
                    error = null
                    step = 2
                }) {
                    Text(stringResource(R.string.setup_normal_mode_confirm))
                }
            },
            dismissButton = {
                TextButton(onClick = { showNormalModeDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
            }
        )
    }
}

@Composable
private fun LanguageStep(
    selected: AppLanguage,
    onSelect: (AppLanguage) -> Unit
) {
    val options = listOf(
        Triple(
            AppLanguage.SYSTEM,
            stringResource(R.string.language_system_default),
            stringResource(R.string.language_system_description)
        ),
        Triple(
            AppLanguage.ENGLISH,
            stringResource(R.string.language_english_native),
            stringResource(R.string.language_english_description)
        ),
        Triple(
            AppLanguage.RUSSIAN,
            stringResource(R.string.language_russian_native),
            stringResource(R.string.language_russian_description)
        )
    )

    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(R.string.setup_language_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            stringResource(R.string.setup_language_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Spacer(Modifier.height(4.dp))

        options.forEach { (language, title, subtitle) ->
            val isSelected = selected == language
            Card(
                modifier = Modifier.fillMaxWidth(),
                onClick = { onSelect(language) },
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
                        imageVector = if (language == AppLanguage.SYSTEM) {
                            Icons.Default.SettingsSuggest
                        } else {
                            Icons.Default.Language
                        },
                        contentDescription = null,
                        tint = if (isSelected) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(24.dp)
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            title,
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (isSelected) {
                        Icon(
                            Icons.Default.CheckCircle,
                            contentDescription = stringResource(R.string.common_selected),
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
private fun DeviceStep(
    devices: List<AudioDevice>,
    selected: AudioDevice?,
    isLoading: Boolean,
    onSelect: (AudioDevice) -> Unit,
    onRefresh: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(R.string.setup_device_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            stringResource(R.string.setup_device_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                stringResource(R.string.setup_available_devices),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.Medium
            )
            IconButton(onClick = onRefresh, enabled = !isLoading) {
                if (isLoading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else Icon(Icons.Default.Refresh, stringResource(R.string.common_refresh), Modifier.size(20.dp))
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
                    stringResource(R.string.setup_no_usb_devices),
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
                        if (device.id.startsWith("usb_")) Icons.Default.Usb else Icons.Default.Speaker,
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
                            contentDescription = stringResource(R.string.common_selected),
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
            stringResource(R.string.setup_folder_title),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold
        )
        Text(
            stringResource(R.string.setup_folder_subtitle),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedTextField(
            value = folder,
            onValueChange = onFolderChange,
            label = { Text(stringResource(R.string.setup_folder_label)) },
            leadingIcon = { Icon(Icons.Default.Folder, null) },
            modifier = Modifier.fillMaxWidth(),
            singleLine = true,
            shape = RoundedCornerShape(12.dp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
        )
        Text(
            stringResource(R.string.setup_folder_default_hint),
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
            Text(
                stringResource(R.string.setup_scanning_title),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            if (total > 0) {
                Text(
                    stringResource(R.string.setup_scanning_files_progress, progress, total),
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
            Text(
                stringResource(R.string.setup_scan_done_title),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                stringResource(R.string.setup_scan_done_tracks, total),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}
