package com.dxrkfuture.alsaplayer

import android.app.Activity
import android.content.Context
import android.os.Build
import android.os.Environment
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dxrkfuture.alsaplayer.SettingsPages.SettingsFolders
import com.dxrkfuture.alsaplayer.SettingsPages.SettingsPlayback
import com.dxrkfuture.alsaplayer.Utils.AppSettings
import com.dxrkfuture.alsaplayer.Utils.DebugModule
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.dxrkfuture.alsaplayer.Utils.PermissionUtils
import com.dxrkfuture.alsaplayer.Utils.logDebug
import com.dxrkfuture.alsaplayer.Utils.logError
import com.dxrkfuture.alsaplayer.Utils.rememberPermissionLauncher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun SettingsContent(
    modifier: Modifier = Modifier,
    onBackToWelcome: () -> Unit,
    onNavigateToMain: () -> Unit,
    onSettingsSaved: (AppSettings) -> Unit,
    onBack: () -> Unit
) {
    var currentScreen by remember { mutableStateOf("main") }
    var savedSettings by remember { mutableStateOf<AppSettings?>(null) }

    // Обработчик кнопки "Назад" внутри SettingsScreen
    BackHandler(enabled = currentScreen != "main") {
        if (currentScreen != "main") {
            currentScreen = "main"
        } else {
            onBack()
        }
    }

    Surface(
        modifier = modifier.fillMaxSize()
    ) {
        when (currentScreen) {
            "main" -> MainSettingsScreen(
                modifier = Modifier.fillMaxSize(),
                onBackToWelcome = onBackToWelcome,
                onNavigateToPlayback = { currentScreen = "playback" },
                onNavigateToFolders = { currentScreen = "folders" },
                onNavigateToMain = {
                    savedSettings?.let { onSettingsSaved(it) }
                    onNavigateToMain()
                }
            )

            "playback" -> SettingsPlayback(
                modifier = Modifier.fillMaxSize(),
                onBack = { currentScreen = "main" }, // Кнопка "Назад" в TopAppBar
                onSave = {
                    savedSettings = it
                    currentScreen = "main"
                }
            )

            "folders" -> SettingsFolders(
                modifier = Modifier.fillMaxSize(),
                onBack = { currentScreen = "main" }, // Кнопка "Назад" в TopAppBar
                onSave = {
                    savedSettings = it
                    currentScreen = "main"
                }
            )
        }
    }
}

@Composable
fun MainSettingsScreen(
    modifier: Modifier = Modifier,
    onBackToWelcome: () -> Unit,
    onNavigateToPlayback: () -> Unit,
    onNavigateToFolders: () -> Unit,
    onNavigateToMain: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val debugModule = remember { DebugModule.getInstance() }

    // Используем StateFlow для реактивного состояния
    val debugEnabledState by debugModule.getDebugStateFlow().collectAsState()

    // Локальное состояние для переключателя
    var debugEnabled by remember { mutableStateOf(false) }
    var isInitializing by remember { mutableStateOf(true) }
    var hasInitialized by remember { mutableStateOf(false) }

    val debug_log_path_toast = stringResource(R.string.debug_log_path_toast)
    val error_start_debug_mess = stringResource(R.string.error_start_debug)
    var debug_permissions_not_grant_mess =  stringResource(R.string.debug_permissions_not_grant)
    val scrollState = rememberScrollState()

    // Launcher для разрешений (существующий код)
    val permissionLauncher = rememberPermissionLauncher(
        onPermissionGranted = {
            scope.launch {
                val success = debugModule.setDebugEnabled(true, context)
                if (success) {
                    logDebug("Debug mode enabled after permission granted")
                    val logPath = debugModule.getLogFilePath()
                    Toast.makeText(
                        context,
                        "$debug_log_path_toast\n$logPath",
                        Toast.LENGTH_LONG
                    ).show()
                    debugEnabled = debugModule.isDebugEnabled()
                } else {
                    logError("Failed to enable debug mode even with permissions")
                    debugEnabled = debugModule.isDebugEnabled()
                    Toast.makeText(
                        context,
                        error_start_debug_mess,
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        },
        onPermissionDenied = {
            scope.launch {
                debugModule.setDebugEnabled(false, context)
                debugEnabled = debugModule.isDebugEnabled()
                logDebug("Permissions denied, debug mode disabled")
                Toast.makeText(
                    context,
                    debug_permissions_not_grant_mess,
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    )

    // Инициализируем DebugModule один раз
    LaunchedEffect(Unit) {
        if (!hasInitialized) {
            try {
                debugModule.initialize(context)
                hasInitialized = true
                debugModule.refreshDebugState()
                debugEnabled = debugModule.isDebugEnabled()
                logDebug("SettingsScreen initialized, debug mode: $debugEnabled")
            } catch (e: Exception) {
                logError("Failed to initialize DebugModule in SettingsScreen", e)
            } finally {
                isInitializing = false
            }
        }
    }

    // Следим за изменениями в StateFlow
    LaunchedEffect(debugEnabledState) {
        if (hasInitialized && debugEnabled != debugEnabledState) {
            debugEnabled = debugEnabledState
            logDebug("Debug state changed from Flow: $debugEnabledState")
        }
    }

    // Если еще инициализируем, показываем индикатор загрузки
    if (isInitializing) {
        Box(
            modifier = modifier.fillMaxSize(),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator()
        }
        return
    }

    // Оборачиваем в Surface для правильной работы Material Design
    Surface(
        modifier = modifier.fillMaxSize()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp)
        ) {
            // Содержимое с вертикальным скроллом
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(scrollState)
                    .padding(vertical = 8.dp)
            ) {
                // Кнопка перехода к настройкам воспроизведения
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                    onClick = onNavigateToPlayback
                ) {
                    Text(
                        text = stringResource(R.string.settings_playback),
                        fontSize = 16.sp,
                        modifier = Modifier.padding(16.dp)
                    )
                }

                // Кнопка перехода к настройкам папок
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
                    onClick = onNavigateToFolders
                ) {
                    Text(
                        text = stringResource(R.string.settings_folders),
                        fontSize = 16.sp,
                        modifier = Modifier.padding(16.dp)
                    )
                }

                Spacer(modifier = Modifier.height(16.dp))

                // Переключатель отладки
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = stringResource(R.string.settings_debug),
                                fontSize = 16.sp
                            )

                            Switch(
                                checked = debugEnabled,
                                onCheckedChange = { isChecked ->
                                    debugEnabled = isChecked
                                    scope.launch {
                                        if (isChecked) {
                                            if (debugModule.hasWritePermissions(context)) {
                                                val success = debugModule.setDebugEnabled(true, context)
                                                if (success) {
                                                    logDebug("Debug mode enabled")
                                                    val logPath = debugModule.getLogFilePath()
                                                    Toast.makeText(
                                                        context,
                                                        "$debug_log_path_toast\n$logPath",
                                                        Toast.LENGTH_LONG
                                                    ).show()
                                                } else {
                                                    logError("Failed to enable debug mode")
                                                    debugEnabled = debugModule.isDebugEnabled()
                                                    Toast.makeText(
                                                        context,
                                                        error_start_debug_mess,
                                                        Toast.LENGTH_SHORT
                                                    ).show()
                                                }
                                            } else {
                                                val permissions = PermissionUtils.getRequiredPermissions()
                                                permissionLauncher.launch(permissions)
                                            }
                                        } else {
                                            val success = debugModule.setDebugEnabled(false, context)
                                            if (success) {
                                                logDebug("Debug mode disabled")
                                            } else {
                                                logError("Failed to disable debug mode")
                                                debugEnabled = debugModule.isDebugEnabled()
                                            }
                                        }
                                    }
                                }
                            )
                        }

                        // Информация о разрешениях
                        if (debugEnabled) {
                            Spacer(modifier = Modifier.height(8.dp))
                            Text(
                                text = stringResource(R.string.grant_permissions_message),
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(32.dp))
            }

            // Кнопки внизу экрана (фиксированные)
            Column(
                modifier = Modifier.padding(vertical = 16.dp)
            ) {
                Button(
                    onClick = onNavigateToMain,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                ) {
                    Text(stringResource(R.string.settings_done))
                }

                Spacer(modifier = Modifier.height(8.dp))

                Button(
                    onClick = onBackToWelcome,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.secondary
                    )
                ) {
                    Text(stringResource(R.string.settings_back_to_welcome))
                }
            }
        }
    }
}