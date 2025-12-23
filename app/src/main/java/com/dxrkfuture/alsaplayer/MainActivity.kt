package com.dxrkfuture.alsaplayer

import android.content.res.Configuration
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AlsaUtils.initDatabase(applicationContext)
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

    // Стек навигации для отслеживания истории
    val navigationStack = remember { mutableListOf<Screen>() }

    // Состояние для двойного нажатия "Назад" для выхода
    var backPressTime by remember { mutableLongStateOf(0L) }
    var showExitToast by remember { mutableStateOf(false) }
    var exitToastMessage by remember { mutableStateOf("") }

    // Состояния для настроек
    var settings by remember { mutableStateOf<AppSettings?>(null) }

    // Загрузка настроек из базы данных
    LaunchedEffect(Unit) {
        settings = db.appSettingsDao().getSettings()
    }

    // Функция для перехода на экран с сохранением в стек
    fun navigateTo(screen: Screen) {
        navigationStack.add(currentScreen)
        currentScreen = screen
        // Сбрасываем состояние двойного нажатия при навигации
        showExitToast = false
    }

    // Функция для возврата назад
    fun goBack() {
        if (navigationStack.isNotEmpty()) {
            val lastIndex = navigationStack.size - 1
            currentScreen = navigationStack.removeAt(lastIndex)
            // Сбрасываем состояние двойного нажатия при возврате
            showExitToast = false
        } else {
            // Если стек пуст, проверяем двойное нажатие для выхода
            val currentTime = System.currentTimeMillis()
            if (currentTime - backPressTime > 2000) {
                // Первое нажатие - показываем сообщение
                exitToastMessage = "Нажмите ещё раз для выхода из приложения"
                showExitToast = true
                backPressTime = currentTime

                // Автоматически скрываем сообщение через 2 секунды
                scope.launch {
                    kotlinx.coroutines.delay(2000)
                    showExitToast = false
                }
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

    // Показываем Toast при необходимости
    if (showExitToast) {
        LaunchedEffect(showExitToast) {
            Toast.makeText(context, exitToastMessage, Toast.LENGTH_SHORT).show()
        }
    }

    // Определяем ширину drawer в зависимости от ориентации
    val drawerWidth: Dp = if (isLandscape) {
        (configuration.screenWidthDp * 0.3).dp // 30% ширины экрана
    } else {
        (configuration.screenWidthDp * 0.8).dp // 80% ширины экрана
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
            currentDevice = settings?.deviceId ?: "",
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
                            drawerState = drawerState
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
                                    Screen.LIBRARY -> Text("Библиотека")
                                    Screen.PLAYER -> Text("Плеер")
                                    Screen.SETTINGS -> Text("Настройки")
                                    else -> Text("")
                                }
                            },
                            navigationIcon = {
                                IconButton(onClick = { toggleMenu() }) {
                                    Icon(
                                        imageVector = Icons.Default.Menu,
                                        contentDescription = "Меню"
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
                                            deviceId = settings?.deviceId ?: "",
                                            musicFolder = settings?.musicFolder ?: "",
                                            lastPlayedFile = audioFile.path
                                        )
                                    )
                                },
                                onBack = { goBack() }
                            )

                            Screen.PLAYER -> PlayerContent(
                                audioFile = selectedAudioFile,
                                currentDevice = settings?.deviceId ?: "",
                                onNavigateToVolumeControl = { navigateTo(Screen.VOLUME_CONTROL) },
                                onBack = { goBack() }
                            )

                            Screen.SETTINGS -> SettingsContent(
                                onBackToWelcome = {
                                    navigationStack.clear()
                                    currentScreen = Screen.WELCOME
                                },
                                onNavigateToMain = { navigateTo(Screen.LIBRARY) },
                                onSettingsSaved = { newSettings ->
                                    updateSettings(newSettings)
                                },
                                onBack = { goBack() }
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
    drawerState: DrawerState
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp)
    ) {
        // Заголовок панели навигации
        Text(
            text = "Alsa Player",
            style = MaterialTheme.typography.headlineSmall,
            modifier = Modifier.padding(vertical = 16.dp)
        )

        Spacer(modifier = Modifier.weight(0.5f))

        // Пункты навигации
        NavigationDrawerItem(
            label = { Text("Библиотека") },
            selected = currentScreen == Screen.LIBRARY,
            onClick = {
                onItemSelected(Screen.LIBRARY)
                onClose()
            },
            modifier = Modifier.padding(vertical = 4.dp)
        )

        NavigationDrawerItem(
            label = { Text("Плеер") },
            selected = currentScreen == Screen.PLAYER,
            onClick = {
                onItemSelected(Screen.PLAYER)
                onClose()
            },
            modifier = Modifier.padding(vertical = 4.dp)
        )

        NavigationDrawerItem(
            label = { Text("Настройки") },
            selected = currentScreen == Screen.SETTINGS,
            onClick = {
                onItemSelected(Screen.SETTINGS)
                onClose()
            },
            modifier = Modifier.padding(vertical = 4.dp)
        )

        Spacer(modifier = Modifier.weight(1f))

        // Информация о приложении
        Text(
            text = "Версия 1.4.0",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
            modifier = Modifier.padding(vertical = 16.dp)
        )
    }
}