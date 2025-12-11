package com.dxrkfuture.alsaplayer

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.BottomAppBar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.dxrkfuture.alsaplayer.Utils.AlsaUtils
import com.dxrkfuture.alsaplayer.Utils.AppDatabase
import com.dxrkfuture.alsaplayer.Utils.AppSettings
import com.dxrkfuture.alsaplayer.Utils.AudioFile
import com.dxrkfuture.alsaplayer.ui.theme.AlsaPlayerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

import androidx.compose.foundation.layout.Box
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalConfiguration
import android.content.res.Configuration
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem


class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AlsaUtils.initDatabase(applicationContext)
        enableEdgeToEdge()
        setContent {
            AlsaPlayerTheme {
                Scaffold(modifier = Modifier.fillMaxSize()) { innerPadding ->
                    AlsaPlayerApp(
                        modifier = Modifier.padding(innerPadding)
                    )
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
            currentScreen = Screen.PLAYER
        }
    }

    val configuration = LocalConfiguration.current
    val isLandscape = configuration.orientation == Configuration.ORIENTATION_LANDSCAPE

    when (currentScreen) {
        Screen.WELCOME -> WelcomeScreen(
            modifier = modifier,
            onNavigateToSettings = { currentScreen = Screen.SETTINGS },
            onNavigateToPlayer = { currentScreen = Screen.LIBRARY }
        )

        Screen.VOLUME_CONTROL -> VolumeControlScreen(
            modifier = modifier,
            currentDevice = settings?.deviceId ?: "",
            onBack = { currentScreen = Screen.PLAYER }
        )

        Screen.LIBRARY, Screen.PLAYER, Screen.SETTINGS -> {
            if (isLandscape) {
                // Горизонтальная ориентация - боковая панель слева
                Row {
                    NavigationSideBar(
                        currentScreen = currentScreen,
                        onNavigate = { screen -> currentScreen = screen }
                    )

                    Box(modifier = Modifier.weight(1f)) {
                        when (currentScreen) {
                            Screen.LIBRARY -> LibraryScreen(
                                modifier = Modifier.fillMaxSize(),
                                onTrackSelected = { audioFile ->
                                    selectedAudioFile = audioFile
                                    currentScreen = Screen.PLAYER

                                    // Обновляем настройки с новым треком
                                    updateSettings(
                                        AppSettings(
                                            deviceId = settings?.deviceId ?: "",
                                            musicFolder = settings?.musicFolder ?: "",
                                            lastPlayedFile = audioFile.path
                                        )
                                    )
                                },
                            )

                            Screen.PLAYER -> PlayerScreen(
                                modifier = Modifier.fillMaxSize(),
                                audioFile = selectedAudioFile,
                                currentDevice = settings?.deviceId ?: "",
                                onNavigateToVolumeControl = { currentScreen = Screen.VOLUME_CONTROL }
                            )

                            Screen.SETTINGS -> SettingsScreen(
                                modifier = Modifier.fillMaxSize(),
                                onBackToWelcome = { currentScreen = Screen.WELCOME },
                                onNavigateToMain = { currentScreen = Screen.LIBRARY },
                                onSettingsSaved = { newSettings ->
                                    updateSettings(newSettings)
                                }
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
                            onNavigate = { screen -> currentScreen = screen }
                        )
                    }
                ) { innerPadding ->
                    when (currentScreen) {
                        Screen.LIBRARY -> LibraryScreen(
                            modifier = Modifier.padding(innerPadding),
                            onTrackSelected = { audioFile ->
                                selectedAudioFile = audioFile
                                currentScreen = Screen.PLAYER

                                // Обновляем настройки с новым треком
                                updateSettings(
                                    AppSettings(
                                        deviceId = settings?.deviceId ?: "",
                                        musicFolder = settings?.musicFolder ?: "",
                                        lastPlayedFile = audioFile.path
                                    )
                                )
                            },
                        )

                        Screen.PLAYER -> PlayerScreen(
                            modifier = Modifier.padding(innerPadding),
                            audioFile = selectedAudioFile,
                            currentDevice = settings?.deviceId ?: "",
                            onNavigateToVolumeControl = { currentScreen = Screen.VOLUME_CONTROL }
                        )

                        Screen.SETTINGS -> SettingsScreen(
                            modifier = Modifier.padding(innerPadding),
                            onBackToWelcome = { currentScreen = Screen.WELCOME },
                            onNavigateToMain = { currentScreen = Screen.LIBRARY },
                            onSettingsSaved = { newSettings ->
                                updateSettings(newSettings)
                            }
                        )

                        else -> {}
                    }
                }
            }
        }
    }
}

@Composable
fun NavigationSideBar(
    currentScreen: Screen,
    onNavigate: (Screen) -> Unit
) {
    NavigationRail(
        modifier = Modifier.width(80.dp),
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
    onNavigate: (Screen) -> Unit
) {
    BottomAppBar(
        containerColor = MaterialTheme.colorScheme.primaryContainer,
        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        modifier = Modifier.fillMaxWidth()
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
    onClick: () -> Unit
) {
    IconButton(onClick = onClick) {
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