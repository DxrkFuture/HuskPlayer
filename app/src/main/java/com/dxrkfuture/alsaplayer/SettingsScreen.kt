package com.dxrkfuture.alsaplayer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dxrkfuture.alsaplayer.SettingsPages.SettingsFolders
import com.dxrkfuture.alsaplayer.SettingsPages.SettingsPlayback
import com.dxrkfuture.alsaplayer.Utils.AppSettings
import androidx.compose.ui.res.stringResource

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

    Box(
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
                onBack = { currentScreen = "main" },
                onSave = {
                    savedSettings = it
                    currentScreen = "main"
                }
            )

            "folders" -> SettingsFolders(
                modifier = Modifier.fillMaxSize(),
                onBack = { currentScreen = "main" },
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
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(24.dp)
    ) {
        // Кнопка перехода к настройкам воспроизведения
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
            onClick = onNavigateToPlayback
        ) {
            Text(
                text = stringResource(R.string.settings_playback), // Воспроизведение
                fontSize = 18.sp,
                modifier = Modifier.padding(16.dp)
            )
        }

        // Кнопка перехода к настройкам папок
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
            onClick = onNavigateToFolders
        ) {
            Text(
                text = stringResource(R.string.settings_folders), // Папки с медиа
                fontSize = 18.sp,
                modifier = Modifier.padding(16.dp)
            )
        }

        Spacer(modifier = Modifier.weight(1f))

        Button(
            onClick = onNavigateToMain,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.settings_done)) // Готово
        }

        Button(
            onClick = onBackToWelcome,
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp),
                colors = ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.secondary
            )
        ) {
            Text(stringResource(R.string.settings_back_to_welcome)) // Вернуться на стартовый экран
        }
    }
}