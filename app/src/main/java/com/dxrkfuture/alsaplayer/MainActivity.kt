package com.dxrkfuture.alsaplayer

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.dxrkfuture.alsaplayer.Utils.AlsaUtils
import com.dxrkfuture.alsaplayer.Utils.AppDatabase
import com.dxrkfuture.alsaplayer.Utils.AppSettings
import com.dxrkfuture.alsaplayer.Utils.AudioFile
import com.dxrkfuture.alsaplayer.ui.theme.AlsaPlayerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.content.res.Configuration
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.runtime.mutableIntStateOf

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

@Composable
fun AlsaPlayerApp(modifier: Modifier = Modifier) {
    var currentScreen by remember { mutableStateOf(Screen.WELCOME) }
    var selectedAudioFile by remember { mutableStateOf<AudioFile?>(null) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }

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
        scope.launch {
            settings = withContext(Dispatchers.IO) {
                db.appSettingsDao().getSettings()
            }
        }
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
            withContext(Dispatchers.IO) {
                db.appSettingsDao().saveSettings(newSettings)
            }
            settings = newSettings
        }
    }

    // Автоматический переход на плеер при наличии последнего трека
    LaunchedEffect(settings) {
        if (settings?.lastPlayedFile?.isNotEmpty() == true && currentScreen == Screen.WELCOME) {
            navigateTo(Screen.PLAYER)
        }
    }

    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    // Показываем Toast при необходимости
    if (showExitToast) {
        LaunchedEffect(showExitToast) {
            Toast.makeText(context, exitToastMessage, Toast.LENGTH_SHORT).show()
        }
    }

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

        Screen.LIBRARY, Screen.PLAYER, Screen.SETTINGS -> {
            if (isLandscape) {
                // Горизонтальная ориентация - боковая панель слева
                Row(modifier = Modifier.fillMaxSize()) {
                    NavigationSideBar(
                        currentScreen = currentScreen,
                        onNavigate = { screen ->
                            if (currentScreen != screen) {
                                navigateTo(screen)
                            }
                        }
                    )

                    Box(modifier = Modifier.weight(1f)) {
                        when (currentScreen) {
                            Screen.LIBRARY -> LibraryScreen(
                                modifier = Modifier.fillMaxSize(),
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

                            Screen.PLAYER -> PlayerScreen(
                                modifier = Modifier.fillMaxSize(),
                                audioFile = selectedAudioFile,
                                currentDevice = settings?.deviceId ?: "",
                                onNavigateToVolumeControl = { navigateTo(Screen.VOLUME_CONTROL) },
                                onBack = { goBack() }
                            )

                            Screen.SETTINGS -> SettingsScreen(
                                modifier = Modifier.fillMaxSize(),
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
            } else {
                // Вертикальная ориентация - нижняя панель
                Scaffold(
                    bottomBar = {
                        BottomNavigationBar(
                            currentScreen = currentScreen,
                            onNavigate = { screen ->
                                if (currentScreen != screen) {
                                    navigateTo(screen)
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
                            Screen.LIBRARY -> LibraryScreen(
                                modifier = Modifier.fillMaxSize(),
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

                            Screen.PLAYER -> PlayerScreen(
                                modifier = Modifier.fillMaxSize(),
                                audioFile = selectedAudioFile,
                                currentDevice = settings?.deviceId ?: "",
                                onNavigateToVolumeControl = { navigateTo(Screen.VOLUME_CONTROL) },
                                onBack = { goBack() }
                            )

                            Screen.SETTINGS -> SettingsScreen(
                                modifier = Modifier.fillMaxSize(),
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
fun NavigationSideBar(
    currentScreen: Screen,
    onNavigate: (Screen) -> Unit,
    modifier: Modifier = Modifier
) {
    NavigationRail(
        modifier = modifier.width(80.dp),
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
    ) {
        Column(
            modifier = Modifier.fillMaxHeight(),
            verticalArrangement = Arrangement.Center
        ) {
            NavigationRailItem(
                icon = {
                    Icon(
                        imageVector = Icons.Default.Home,
                        contentDescription = "Библиотека"
                    )
                },
                selected = currentScreen == Screen.LIBRARY,
                onClick = { onNavigate(Screen.LIBRARY) }
            )

            NavigationRailItem(
                icon = {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = "Плеер"
                    )
                },
                selected = currentScreen == Screen.PLAYER,
                onClick = { onNavigate(Screen.PLAYER) }
            )

            NavigationRailItem(
                icon = {
                    Icon(
                        imageVector = Icons.Default.Settings,
                        contentDescription = "Настройки"
                    )
                },
                selected = currentScreen == Screen.SETTINGS,
                onClick = { onNavigate(Screen.SETTINGS) }
            )
        }
    }
}

@Composable
fun BottomNavigationBar(
    currentScreen: Screen,
    onNavigate: (Screen) -> Unit,
    modifier: Modifier = Modifier
) {
    BottomAppBar(
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = modifier
            .fillMaxWidth()
            .height(56.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly
        ) {
            NavigationIcon(
                icon = Icons.Default.Home,
                contentDescription = "Библиотека",
                isSelected = currentScreen == Screen.LIBRARY,
                onClick = { onNavigate(Screen.LIBRARY) }
            )
            NavigationIcon(
                icon = Icons.Default.PlayArrow,
                contentDescription = "Плеер",
                isSelected = currentScreen == Screen.PLAYER,
                onClick = { onNavigate(Screen.PLAYER) }
            )
            NavigationIcon(
                icon = Icons.Default.Settings,
                contentDescription = "Настройки",
                isSelected = currentScreen == Screen.SETTINGS,
                onClick = { onNavigate(Screen.SETTINGS) }
            )
        }
    }
}

@Composable
fun NavigationIcon(
    icon: ImageVector,
    contentDescription: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    IconButton(
        onClick = onClick,
        modifier = modifier
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (isSelected)
                MaterialTheme.colorScheme.primary
            else
                MaterialTheme.colorScheme.onSurface
        )
    }
}