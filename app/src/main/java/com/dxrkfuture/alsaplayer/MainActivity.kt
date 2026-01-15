package com.dxrkfuture.alsaplayer

import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.dxrkfuture.alsaplayer.Utils.AlsaUtils
import com.dxrkfuture.alsaplayer.Utils.AppDatabase
import com.dxrkfuture.alsaplayer.Utils.AppSettings
import com.dxrkfuture.alsaplayer.Utils.AudioFile
import com.dxrkfuture.alsaplayer.ui.theme.AlsaPlayerTheme
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.dxrkfuture.alsaplayer.Utils.DebugModule
import com.dxrkfuture.alsaplayer.Utils.PermissionUtils
import com.dxrkfuture.alsaplayer.Utils.logDebug
import com.dxrkfuture.alsaplayer.Utils.logError
import com.dxrkfuture.alsaplayer.Utils.logInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {


    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { permissions ->
        val granted = permissions.entries.all { it.value }
        logDebug("Permissions granted: $granted")
    }

    private val requestManageStorageLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        logDebug("MANAGE_EXTERNAL_STORAGE permission result")
        checkPermissions()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)


        // Инициализируем DebugModule
        DebugModule.getInstance().initialize(applicationContext)

        // Инициализируем базу данных AlsaUtils
        AlsaUtils.initDatabase(applicationContext)

        // Запрашиваем разрешения при запуске
        checkPermissions()

        logInfo("Application started")
        enableEdgeToEdge()
        setContent {
            AlsaPlayerTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    AlsaPlayerApp()
                }
            }
        }
    }

    private fun checkPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager()) {
                // Запрашиваем MANAGE_EXTERNAL_STORAGE через системные настройки
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                intent.data = Uri.parse("package:$packageName")
                requestManageStorageLauncher.launch(intent)
            } else {
                requestOtherPermissions()
            }
        } else {
            requestOtherPermissions()
        }
    }

    private fun requestOtherPermissions() {
        val permissions = PermissionUtils.getRequiredPermissions()
        if (permissions.isNotEmpty()) {
            requestPermissionLauncher.launch(permissions)
        }
    }
}

enum class Screen {
    WELCOME, LIBRARY, PLAYER, SETTINGS, VOLUME_CONTROL
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlsaPlayerApp(modifier: Modifier = Modifier) {
    var currentScreen by remember { mutableStateOf(Screen.WELCOME) }
    var selectedAudioFile by remember { mutableStateOf<AudioFile?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }
    val configuration = LocalConfiguration.current

    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    // Стек навигации
    val navigationStack = remember { mutableListOf<Screen>() }
    var backPressTime by remember { mutableLongStateOf(0L) }

    // Состояния для настроек
    var settings by remember { mutableStateOf<AppSettings?>(null) }
    var selectedAudioDeviceId by remember { mutableStateOf<String?>(null) }

    // DebugModule и состояние отладки
    val debugModule = remember { DebugModule.getInstance() }
    val debugStateFlow = debugModule.getDebugStateFlow()
    val isDebugMode by debugStateFlow.collectAsState(initial = false)

    // Полный путь к лог-файлу (для копирования)
    val debugLogPathFull by remember(isDebugMode) {
        derivedStateOf {
            if (isDebugMode) {
                debugModule.getLogFilePath() // Полный путь
            } else {
                null
            }
        }
    }

    // Укороченный путь для отображения
    val debugLogPathDisplay by remember(isDebugMode) {
        derivedStateOf {
            if (isDebugMode) {
                debugModule.getDisplayLogFilePath() // Укороченный путь
            } else {
                null
            }
        }
    }

    val exitMessage = stringResource(R.string.exit_confirm_message)

    // Функция для загрузки настроек из базы данных
    suspend fun loadSettings() {
        try {
            val settings = withContext(Dispatchers.IO) {
                db.appSettingsDao().getSettings()
            }
            settings?.let {
                selectedAudioDeviceId = it.deviceId
            }
        } catch (e: Exception) {
            logError("Failed to load settings", e)
        }
    }

    // Загружаем настройки при инициализации
    LaunchedEffect(Unit) {
        scope.launch {
            loadSettings()

            // Обновляем состояние отладки из базы данных
            debugModule.refreshDebugState()
            logDebug("Navigation drawer initialized, debug mode: $isDebugMode")
        }
    }

    // Функция для перехода на экран с сохранением в стек
    fun navigateTo(screen: Screen) {
        navigationStack.add(currentScreen)
        currentScreen = screen
    }

    // Функция для возврата назад
    fun goBack() {
        if (navigationStack.isNotEmpty()) {
            val lastIndex = navigationStack.size - 1
            currentScreen = navigationStack.removeAt(lastIndex)
        } else {
            // Если стек пуст, проверяем двойное нажатие для выхода
            val currentTime = System.currentTimeMillis()
            if (currentTime - backPressTime > 2000) {
                // Первое нажатие - показываем сообщение
                Toast.makeText(
                    context,
                    exitMessage,
                    Toast.LENGTH_SHORT
                ).show()
                backPressTime = currentTime
            } else {
                // Второе нажатие в течение 2 секунд - выходим
                (context as? ComponentActivity)?.finish()
            }
        }
    }

    // Обработчик кнопки "Назад" для всего приложения
    BackHandler(enabled = true) {
        goBack()
    }

    // Обновление настроек при изменении
    fun updateSettings(newSettings: AppSettings) {
        scope.launch {
            db.appSettingsDao().saveSettings(newSettings)
            settings = newSettings
            // ОБНОВЛЯЕМ ID устройства сразу после сохранения
            selectedAudioDeviceId = newSettings.deviceId
            logDebug("Settings updated, new device: ${newSettings.deviceId}")
        }
    }

    // Автоматический переход на плеер при наличии последнего трека
    LaunchedEffect(settings) {
        if (settings?.lastPlayedFile?.isNotEmpty() == true && currentScreen == Screen.WELCOME) {
            navigateTo(Screen.PLAYER)
        }
    }

    // Состояние для выдвижной панели навигации
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)

    // Функция для перехода на экран с закрытием панели навигации
    fun navigateWithDrawer(screen: Screen) {
        scope.launch {
            drawerState.close()
        }
        navigateTo(screen)
    }

    // Функция для открытия/закрытия меню
    fun toggleMenu() {
        scope.launch {
            if (drawerState.isClosed) {
                drawerState.open()
            } else {
                drawerState.close()
            }
        }
    }

    // Определяем ширину drawer в зависимости от ориентации
    val drawerWidth: Dp = if (isLandscape) {
        (configuration.screenWidthDp * 0.3).dp // 30% ширины экрана
    } else {
        (configuration.screenWidthDp * 0.8).dp // 80% ширины экрана
    }

    // При изменении экрана SETTINGS обновляем настройки при возврате
    LaunchedEffect(currentScreen) {
        if (currentScreen == Screen.LIBRARY || currentScreen == Screen.PLAYER) {
            // Когда возвращаемся с экрана настроек на главные экраны,
            // обновляем настройки
            scope.launch {
                loadSettings()
            }
        }
    }

    // Определяем, какой экран отображать
    when (currentScreen) {
        Screen.WELCOME -> WelcomeScreen(
            modifier = modifier,
            onNavigateToSettings = { navigateTo(Screen.SETTINGS) },
            onNavigateToPlayer = { navigateTo(Screen.LIBRARY) }
        )

        Screen.VOLUME_CONTROL -> VolumeControlScreen(
            modifier = modifier,
            currentDevice = selectedAudioDeviceId ?: "",
            onBack = { goBack() }
        )

        // Для экранов с Drawer используем правильный подход
        Screen.LIBRARY, Screen.PLAYER, Screen.SETTINGS -> {
            // Используем DismissibleNavigationDrawer с правильными настройками
            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
                    // Задаем фиксированную ширину для drawer
                    Box(
                        modifier = Modifier
                            .width(drawerWidth)
                            .fillMaxHeight()
                    ) {
                        NavigationDrawerContent(
                            currentScreen = currentScreen,
                            onItemSelected = { screen ->
                                if (currentScreen != screen) {
                                    navigateWithDrawer(screen)
                                }
                            },
                            onClose = {
                                scope.launch {
                                    drawerState.close()
                                }
                            },
                            selectedAudioDeviceId = selectedAudioDeviceId,
                            isDebugMode = isDebugMode,
                            debugLogPath = debugLogPathDisplay,
                            debugLogPathFull = debugLogPathFull
                        )
                    }
                },
                scrimColor = Color.Transparent,
                gesturesEnabled = true,
                modifier = Modifier.fillMaxSize()
            ) {
                // Общий Scaffold для всех экранов с Drawer
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = {
                                when (currentScreen) {
                                    Screen.LIBRARY -> Text(stringResource(R.string.navigation_library)) // Библиотека
                                    Screen.PLAYER -> Text(stringResource(R.string.navigation_player)) // Плеер
                                    Screen.SETTINGS -> Text(stringResource(R.string.navigation_settings)) // Настройки
                                    else -> Text("")
                                }
                            },
                            navigationIcon = {
                                IconButton(onClick = { toggleMenu() }) {
                                    Icon(
                                        imageVector = Icons.Default.Menu,
                                        contentDescription = stringResource(R.string.menu) // Меню
                                    )
                                }
                            }
                        )
                    }
                ) { innerPadding ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(innerPadding)
                    ) {
                        when (currentScreen) {
                            Screen.LIBRARY -> LibraryContent(
                                onTrackSelected = { audioFile ->
                                    selectedAudioFile = audioFile
                                    navigateTo(Screen.PLAYER)
                                    updateSettings(
                                        AppSettings(
                                            deviceId = selectedAudioDeviceId ?: "",
                                            musicFolder = settings?.musicFolder ?: "",
                                            lastPlayedFile = audioFile.path
                                        )
                                    )
                                },
                                onBack = { goBack() }
                            )

                            Screen.PLAYER -> PlayerContent(
                                audioFile = selectedAudioFile,
                                currentDevice = selectedAudioDeviceId ?: "",
                                onNavigateToVolumeControl = { navigateTo(Screen.VOLUME_CONTROL) },
                                onBack = { goBack() }
                            )

                            Screen.SETTINGS -> SettingsContent(
                                onBackToWelcome = {
                                    navigationStack.clear()
                                    currentScreen = Screen.WELCOME
                                },
                                onNavigateToMain = {
                                    // ПЕРЕЗАГРУЖАЕМ НАСТРОЙКИ ПЕРЕД ВОЗВРАТОМ
                                    scope.launch {
                                        loadSettings()
                                    }
                                    navigateTo(Screen.LIBRARY)
                                },
                                onSettingsSaved = { newSettings ->
                                    updateSettings(newSettings)
                                },
                                onBack = {
                                    // ПЕРЕЗАГРУЖАЕМ НАСТРОЙКИ ПЕРЕД ВОЗВРАТОМ
                                    scope.launch {
                                        loadSettings()
                                    }
                                    goBack()
                                }
                            )

                            else -> {}
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun NavigationDrawerContent(
    currentScreen: Screen,
    onItemSelected: (Screen) -> Unit,
    onClose: () -> Unit,
    selectedAudioDeviceId: String? = null,
    isDebugMode: Boolean = false,
    debugLogPath: String? = null,      // Укороченный путь для отображения
    debugLogPathFull: String? = null   // Полный путь для копирования
) {
    val context = LocalContext.current
    val packageInfo = remember {
        try {
            context.packageManager.getPackageInfo(context.packageName, 0)
        } catch (e: Exception) {
            null
        }
    }
    val appVersion = packageInfo?.versionName ?: "Beta"
    val scope = rememberCoroutineScope()
    val copy_success_mess = stringResource(R.string.copy_success)

    Surface(
        color = Color(0xCC000000),
        modifier = Modifier.fillMaxSize()
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 16.dp, vertical = 24.dp)
        ) {
            // Верхняя часть: заголовок и навигация
            Column(
                modifier = Modifier.weight(1f)
            ) {
                // Заголовок приложения
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.headlineMedium,
                    color = Color.White,
                    modifier = Modifier
                        .padding(top = 16.dp, bottom = 8.dp)
                        .fillMaxWidth(),
                    fontWeight = FontWeight.Bold
                )

                // Пункты навигации
                NavigationDrawerItem(
                    label = {
                        Text(
                            stringResource(R.string.navigation_library),
                            color = Color.White,
                            fontSize = 16.sp
                        )
                    },
                    selected = currentScreen == Screen.LIBRARY,
                    onClick = {
                        onItemSelected(Screen.LIBRARY)
                        onClose()
                    },
                    modifier = Modifier.padding(vertical = 8.dp),
                    colors = NavigationDrawerItemDefaults.colors(
                        selectedContainerColor = Color.White.copy(alpha = 0.2f),
                        selectedTextColor = Color.White,
                        unselectedContainerColor = Color.Transparent,
                        unselectedTextColor = Color.White.copy(alpha = 0.9f),
                        selectedIconColor = Color.White,
                        unselectedIconColor = Color.White.copy(alpha = 0.8f)
                    ),
                    icon = {
                        Icon(
                            imageVector = Icons.Filled.LibraryMusic,
                            contentDescription = stringResource(R.string.navigation_library),
                            modifier = Modifier.size(24.dp)
                        )
                    }
                )

                NavigationDrawerItem(
                    label = {
                        Text(
                            stringResource(R.string.navigation_player),
                            color = Color.White,
                            fontSize = 16.sp
                        )
                    },
                    selected = currentScreen == Screen.PLAYER,
                    onClick = {
                        onItemSelected(Screen.PLAYER)
                        onClose()
                    },
                    modifier = Modifier.padding(vertical = 8.dp),
                    colors = NavigationDrawerItemDefaults.colors(
                        selectedContainerColor = Color.White.copy(alpha = 0.2f),
                        selectedTextColor = Color.White,
                        unselectedContainerColor = Color.Transparent,
                        unselectedTextColor = Color.White.copy(alpha = 0.9f),
                        selectedIconColor = Color.White,
                        unselectedIconColor = Color.White.copy(alpha = 0.8f)
                    ),
                    icon = {
                        Icon(
                            imageVector = Icons.Filled.PlayCircle,
                            contentDescription = stringResource(R.string.navigation_player),
                            modifier = Modifier.size(24.dp)
                        )
                    }
                )

                NavigationDrawerItem(
                    label = {
                        Text(
                            stringResource(R.string.navigation_settings),
                            color = Color.White,
                            fontSize = 16.sp
                        )
                    },
                    selected = currentScreen == Screen.SETTINGS,
                    onClick = {
                        onItemSelected(Screen.SETTINGS)
                        onClose()
                    },
                    modifier = Modifier.padding(vertical = 8.dp),
                    colors = NavigationDrawerItemDefaults.colors(
                        selectedContainerColor = Color.White.copy(alpha = 0.2f),
                        selectedTextColor = Color.White,
                        unselectedContainerColor = Color.Transparent,
                        unselectedTextColor = Color.White.copy(alpha = 0.9f),
                        selectedIconColor = Color.White,
                        unselectedIconColor = Color.White.copy(alpha = 0.8f)
                    ),
                    icon = {
                        Icon(
                            imageVector = Icons.Filled.Settings,
                            contentDescription = stringResource(R.string.navigation_settings),
                            modifier = Modifier.size(24.dp)
                        )
                    }
                )
            }

            // Нижняя часть: информационный блок
            Column(
                modifier = Modifier.padding(top = 16.dp)
            ) {
                // Разделительная линия
                Divider(
                    color = Color.White.copy(alpha = 0.2f),
                    thickness = 1.dp,
                    modifier = Modifier.padding(bottom = 16.dp)
                )

                // Информация об аудиоустройстве (всегда отображается)
                Column(
                    modifier = Modifier.padding(bottom = 16.dp)
                ) {
                    Text(
                        text = if (selectedAudioDeviceId.isNullOrEmpty()) {
                            stringResource(R.string.audio_device_not_selected)
                        } else {
                            stringResource(R.string.nav_audio_device, selectedAudioDeviceId)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (selectedAudioDeviceId.isNullOrEmpty()) {
                            Color.White.copy(alpha = 0.6f)
                        } else {
                            Color.White.copy(alpha = 0.9f)
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // Информация об отладке (только если включена)
                if (isDebugMode) {
                    Column(
                        modifier = Modifier.padding(bottom = 16.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(bottom = 8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Filled.BugReport,
                                contentDescription = null,
                                tint = Color(0xFF4CAF50),
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.debug_mode_on),
                                style = MaterialTheme.typography.bodyMedium,
                                color = Color(0xFF4CAF50),
                                fontWeight = FontWeight.Medium
                            )
                        }

                        // Абзац с путем к логам и кнопкой копирования
                        if (!debugLogPath.isNullOrEmpty()) {
                            Column {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(start = 24.dp, bottom = 4.dp)
                                ) {
                                    Text(
                                        text = stringResource(R.string.debug_mode_description, debugLogPath),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = Color.White.copy(alpha = 0.7f),
                                        modifier = Modifier.weight(1f),
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )

                                    // Кнопка копирования (копирует полный путь)
                                    if (!debugLogPathFull.isNullOrEmpty()) {
                                        IconButton(
                                            onClick = {
                                                scope.launch {
                                                    copyToClipboard(context, debugLogPathFull,
                                                        copy_success_mess
                                                    )
                                                }
                                            },
                                            modifier = Modifier.size(20.dp)
                                        ) {
                                            Icon(
                                                imageVector = Icons.Filled.ContentCopy,
                                                contentDescription = stringResource(R.string.copy_to_clipboard),
                                                tint = Color.White.copy(alpha = 0.7f),
                                                modifier = Modifier.size(16.dp)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Версия приложения
                Text(
                    text = stringResource(R.string.app_version, appVersion),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.6f),
                    modifier = Modifier.padding(bottom = 8.dp)
                )

                // Информация о разработчике
                Text(
                    text = stringResource(R.string.about_developer),
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.5f)
                )
            }
        }
    }
}

// Функция для копирования в буфер обмена
private suspend fun copyToClipboard(context: android.content.Context, text: String, successMessage: String) {
    try {
        val clipboard = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE)
                as android.content.ClipboardManager
        val clip = android.content.ClipData.newPlainText("ALSA Player Log Path", text)
        clipboard.setPrimaryClip(clip)

        // Показываем Toast в основном потоке
        withContext(Dispatchers.Main) {
            Toast.makeText(context, successMessage, Toast.LENGTH_SHORT).show()
        }
    } catch (e: Exception) {
        logError("Failed to copy to clipboard", e)
    }
}