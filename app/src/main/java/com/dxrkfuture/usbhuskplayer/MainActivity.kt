package com.dxrkfuture.usbhuskplayer

import android.content.BroadcastReceiver
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.dxrkfuture.usbhuskplayer.Utils.GlobalUtils
import com.dxrkfuture.usbhuskplayer.Utils.AppDatabase
import com.dxrkfuture.usbhuskplayer.Utils.AppSettings
import com.dxrkfuture.usbhuskplayer.Utils.AudioFile
import com.dxrkfuture.usbhuskplayer.ui.theme.AlsaPlayerTheme
import kotlinx.coroutines.launch
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import com.dxrkfuture.usbhuskplayer.Utils.DebugModule
import com.dxrkfuture.usbhuskplayer.Utils.PermissionUtils
import com.dxrkfuture.usbhuskplayer.Utils.logDebug
import com.dxrkfuture.usbhuskplayer.Utils.logError
import com.dxrkfuture.usbhuskplayer.Utils.logInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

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

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    val device: UsbDevice? = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    device?.let {
                        logDebug("USB device attached: ${it.deviceName}")
                    }
                }
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    val device: UsbDevice? = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    device?.let {
                        logDebug("USB device detached: ${it.deviceName}")
                    }
                }
                "com.dxrkfuture.usbhuskplayer.USB_PERMISSION" -> {
                    val device: UsbDevice? = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)

                    if (granted && device != null) {
                        logDebug("USB permission granted for: ${device.deviceName}")
                        // Можно показать уведомление или обновить UI
                    } else {
                        logDebug("USB permission denied for: ${device?.deviceName}")
                    }
                }
            }
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        // Очищаем кэши обложек
        // coverCache.clear() // Раскомментируйте если у вас есть coverCache
        // trackMetadataCache.clear() // Раскомментируйте если у вас есть trackMetadataCache
        System.gc()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        when (level) {
            ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN,
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE -> {
                // Очищаем кэши при различных уровнях нехватки памяти
                // coverCache.clear() // Раскомментируйте если у вас есть coverCache
                // trackMetadataCache.clear() // Раскомментируйте если у вас есть trackMetadataCache
                System.gc()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Восстанавливаем состояние из сохраненного экземпляра
        savedInstanceState?.let {
            // Здесь можно восстановить дополнительные состояния если нужно
        }

        // Инициализируем DebugModule
        DebugModule.getInstance().initialize(applicationContext)

        // Инициализируем базу данных AlsaUtils
        GlobalUtils.initDatabase(applicationContext)

        // Запрашиваем разрешения при запуске
        checkPermissions()

        // Регистрируем USB receiver
        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction("com.dxrkfuture.usbhuskplayer.USB_PERMISSION")
        }
        registerReceiver(usbReceiver, filter, RECEIVER_EXPORTED)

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

    override fun onDestroy() {
        super.onDestroy()
        unregisterReceiver(usbReceiver)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // Сохраняем состояние активности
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
    WELCOME, LIBRARY, PLAYER, SETTINGS, VOLUME_CONTROL, TEST_AUDIO
}

// Saver для AudioFile
val AudioFileSaver = Saver<AudioFile?, List<Any>>(
    save = { audioFile ->
        if (audioFile == null) emptyList()
        else listOf(audioFile.path, audioFile.name, audioFile.extension, audioFile.lastModified)
    },
    restore = { list ->
        if (list.isEmpty()) null
        else AudioFile(
            path = list[0] as String,
            name = list[1] as String,
            extension = list[2] as String,
            lastModified = list[3] as Long,
            metadata = emptyMap()
        )
    }
)

// Функция для создания AudioFile из пути
fun createAudioFileFromPath(path: String): AudioFile {
    val file = File(path)
    return AudioFile(
        name = file.nameWithoutExtension,
        path = path,
        extension = file.extension.lowercase(),
        lastModified = file.lastModified()
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlsaPlayerApp(modifier: Modifier = Modifier) {
    // Используем rememberSaveable для сохранения состояния при изменении конфигурации
    var currentScreen by rememberSaveable { mutableStateOf(Screen.WELCOME) }
    var selectedAudioFile by rememberSaveable(stateSaver = AudioFileSaver) { mutableStateOf<AudioFile?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }
    val configuration = LocalConfiguration.current

    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    // Стек навигации с сохранением состояния
    var navigationStack by rememberSaveable { mutableStateOf(listOf<Screen>()) }
    var backPressTime by remember { mutableLongStateOf(0L) }

    // состояние для тестируемого файла
    var testAudioFile by rememberSaveable(stateSaver = AudioFileSaver) {
        mutableStateOf<AudioFile?>(null)
    }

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
        navigationStack = navigationStack + currentScreen
        currentScreen = screen
    }

    // Функция для возврата назад
    fun goBack() {
        if (navigationStack.isNotEmpty()) {
            currentScreen = navigationStack.last()
            navigationStack = navigationStack.dropLast(1)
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
    val drawerWidth = if (isLandscape) {
        320.dp // Фиксированная ширина для ландшафта
    } else {
        280.dp // Фиксированная ширина для портрета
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

        Screen.TEST_AUDIO -> {
            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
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
                        debugLogPathFull = debugLogPathFull,
                        modifier = Modifier.width(drawerWidth)
                    )
                },
                scrimColor = Color.Transparent,
                gesturesEnabled = true,
                modifier = Modifier.fillMaxSize()
            ) {
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = {
                                Text(stringResource(R.string.test_audio_title))
                            },
                            navigationIcon = {
                                IconButton(onClick = { goBack() }) {
                                    Icon(
                                        imageVector = Icons.Default.ArrowBack,
                                        contentDescription = stringResource(R.string.back)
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
                        TestAudioScreen(
                            audioFile = testAudioFile,
                            onBack = { goBack() }
                        )
                    }
                }
            }
        }

        // Для всех экранов с Drawer используем ModalNavigationDrawer
        Screen.LIBRARY, Screen.PLAYER, Screen.SETTINGS -> {
            ModalNavigationDrawer(
                drawerState = drawerState,
                drawerContent = {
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
                        debugLogPathFull = debugLogPathFull,
                        modifier = Modifier.width(drawerWidth)
                    )
                },
                scrimColor = Color.Transparent, // Прозрачный фон вместо затемнения
                gesturesEnabled = true,
                modifier = Modifier.fillMaxSize()
            ) {
                Scaffold(
                    topBar = {
                        TopAppBar(
                            title = {
                                when (currentScreen) {
                                    Screen.LIBRARY -> Text(stringResource(R.string.navigation_library))
                                    Screen.PLAYER -> Text(stringResource(R.string.navigation_player))
                                    Screen.SETTINGS -> Text(stringResource(R.string.navigation_settings))
                                    else -> Text("")
                                }
                            },
                            navigationIcon = {
                                IconButton(onClick = { toggleMenu() }) {
                                    Icon(
                                        imageVector = Icons.Default.Menu,
                                        contentDescription = stringResource(R.string.menu)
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
                        DisplayContent(
                            currentScreen = currentScreen,
                            selectedAudioFile = selectedAudioFile,
                            selectedAudioDeviceId = selectedAudioDeviceId,
                            settings = settings,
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
                            onNavigateToVolumeControl = { navigateTo(Screen.VOLUME_CONTROL) },
                            onBack = { goBack() },
                            onSettingsSaved = { newSettings ->
                                updateSettings(newSettings)
                            },
                            onLoadSettings = { scope.launch { loadSettings() } },
                            onNavigateToTestAudio = { audioFile ->
                                testAudioFile = audioFile
                                navigateTo(Screen.TEST_AUDIO)
                            }
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun DisplayContent(
    currentScreen: Screen,
    selectedAudioFile: AudioFile?,
    selectedAudioDeviceId: String?,
    settings: AppSettings?,
    onTrackSelected: (AudioFile) -> Unit,
    onNavigateToVolumeControl: () -> Unit,
    onBack: () -> Unit,
    onSettingsSaved: (AppSettings) -> Unit,
    onLoadSettings: () -> Unit,
    onNavigateToTestAudio: (AudioFile) -> Unit
) {
    when (currentScreen) {
        Screen.LIBRARY -> LibraryContent(
            onTrackSelected = onTrackSelected,
            onBack = onBack
        )

        Screen.PLAYER -> PlayerContent(
            audioFile = selectedAudioFile,
            currentDevice = selectedAudioDeviceId ?: "",
            onNavigateToVolumeControl = onNavigateToVolumeControl,
            onBack = onBack,
            onNavigateToTestAudio = { audioFile ->
                onNavigateToTestAudio(audioFile)
            }
        )

        Screen.SETTINGS -> SettingsContent(
            onBackToWelcome = { /* обрабатывается в родительском компоненте */ },
            onNavigateToMain = {
                onLoadSettings()
                // Навигация обрабатывается в родительском компоненте
            },
            onSettingsSaved = onSettingsSaved,
            onBack = {
                onLoadSettings()
                onBack()
            }
        )

        else -> {}
    }
}

@Composable
fun NavigationDrawerContent(
    currentScreen: Screen,
    onItemSelected: (Screen) -> Unit,
    onClose: () -> Unit,
    selectedAudioDeviceId: String? = null,
    isDebugMode: Boolean = false,
    debugLogPath: String? = null,
    debugLogPathFull: String? = null,
    modifier: Modifier = Modifier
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

    // Полупрозрачный фон в стиле Material 3
    Surface(
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
        tonalElevation = 16.dp,
        modifier = modifier.fillMaxHeight()
    ) {
        // Добавляем вертикальную прокрутку
        androidx.compose.foundation.rememberScrollState().let { scrollState ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(scrollState)
                    .padding(horizontal = 16.dp, vertical = 24.dp)
            ) {
                // Верхняя часть: заголовок и навигация
                Column {
                    // Заголовок приложения
                    Text(
                        text = stringResource(R.string.app_name),
                        style = MaterialTheme.typography.headlineMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .padding(top = 16.dp, bottom = 24.dp)
                            .fillMaxWidth(),
                        fontWeight = FontWeight.Bold
                    )

                    // Пункты навигации
                    NavigationDrawerItem(
                        label = {
                            Text(
                                stringResource(R.string.navigation_library),
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 16.sp
                            )
                        },
                        selected = currentScreen == Screen.LIBRARY,
                        onClick = {
                            onItemSelected(Screen.LIBRARY)
                            onClose()
                        },
                        modifier = Modifier.padding(vertical = 4.dp),
                        colors = NavigationDrawerItemDefaults.colors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedTextColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            unselectedContainerColor = Color.Transparent,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            selectedIconColor = MaterialTheme.colorScheme.primary,
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant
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
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 16.sp
                            )
                        },
                        selected = currentScreen == Screen.PLAYER,
                        onClick = {
                            onItemSelected(Screen.PLAYER)
                            onClose()
                        },
                        modifier = Modifier.padding(vertical = 4.dp),
                        colors = NavigationDrawerItemDefaults.colors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedTextColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            unselectedContainerColor = Color.Transparent,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            selectedIconColor = MaterialTheme.colorScheme.primary,
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant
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
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 16.sp
                            )
                        },
                        selected = currentScreen == Screen.SETTINGS,
                        onClick = {
                            onItemSelected(Screen.SETTINGS)
                            onClose()
                        },
                        modifier = Modifier.padding(vertical = 4.dp),
                        colors = NavigationDrawerItemDefaults.colors(
                            selectedContainerColor = MaterialTheme.colorScheme.primaryContainer,
                            selectedTextColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            unselectedContainerColor = Color.Transparent,
                            unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            selectedIconColor = MaterialTheme.colorScheme.primary,
                            unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant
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

                Spacer(modifier = Modifier.weight(1f))

                // Нижняя часть: информационный блок
                Column {
                    // Разделительная линия
                    Divider(
                        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.2f),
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
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                            } else {
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.9f)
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
                                    tint = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(R.string.debug_mode_on),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.tertiary,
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
                                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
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
                                                modifier = Modifier.size(24.dp)
                                            ) {
                                                Icon(
                                                    imageVector = Icons.Filled.ContentCopy,
                                                    contentDescription = stringResource(R.string.copy_to_clipboard),
                                                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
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
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                        modifier = Modifier.padding(bottom = 8.dp)
                    )

                    // Информация о разработчике
                    Text(
                        text = stringResource(R.string.about_developer),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                    )
                }
            }
        }
    }
}

// Функция для копирования в буфер обмена
private suspend fun copyToClipboard(context: Context, text: String, successMessage: String) {
    try {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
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