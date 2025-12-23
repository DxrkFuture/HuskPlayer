package com.dxrkfuture.alsaplayer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dxrkfuture.alsaplayer.SettingsPages.SettingsFolders
import com.dxrkfuture.alsaplayer.SettingsPages.SettingsPlayback
import com.dxrkfuture.alsaplayer.Utils.AppSettings

@Composable
fun SettingsScreen(
    modifier: Modifier = Modifier,
    onBackToWelcome: () -> Unit,
    onNavigateToMain: () -> Unit,
    onSettingsSaved: (AppSettings) -> Unit,
    onBack: () -> Unit

) {
    var currentScreen by remember { mutableStateOf("main") }
    var savedSettings by remember { mutableStateOf<AppSettings?>(null) }

    // Состояния для нижней панели
    var bottomBarContent by remember { mutableStateOf<@Composable (() -> Unit)?>(null) }

    // Обработчик кнопки "Назад" внутри SettingsScreen
    BackHandler(enabled = currentScreen != "main") {
        if (currentScreen != "main") {
            currentScreen = "main"
        } else {
            onBack()
        }
    }

    Scaffold(
        modifier = modifier,
        contentWindowInsets = WindowInsets.safeDrawing,
        bottomBar = { bottomBarContent?.invoke() }
    ) { innerPadding ->

        when (currentScreen) {
            "main" -> {
                bottomBarContent = {
                    Button(
                        onClick = {
                            savedSettings?.let { onSettingsSaved(it) }
                            onNavigateToMain()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp)
                            .navigationBarsPadding()
                    ) { Text("Готово") }
                }
                MainSettingsScreen(
                    modifier = Modifier.padding(innerPadding),
                    onBackToWelcome = onBackToWelcome,
                    onNavigateToPlayback = { currentScreen = "playback" },
                    onNavigateToFolders = { currentScreen = "folders" },
                    onNavigateToMain = {
                        savedSettings?.let { onSettingsSaved(it) }
                        onNavigateToMain()
                    }
                )
            }

            "playback" -> {
                bottomBarContent = null // нижние кнопки будет рендерить сам контент
                SettingsPlayback(
                    modifier = Modifier.padding(innerPadding),
                    onBack = { currentScreen = "main" },
                    onSave = {
                        savedSettings = it
                        currentScreen = "main"
                    }
                )
            }

            "folders" -> {
                bottomBarContent = null
                SettingsFolders(
                    modifier = Modifier.padding(innerPadding),
                    onBack = { currentScreen = "main" },
                    onSave = {
                        savedSettings = it
                        currentScreen = "main"
                    }
                )
            }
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
            .padding(24.dp)
    ) {
        Text(
            text = "Настройки",
            fontSize = 24.sp,
            fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(bottom = 16.dp)
        )

        // Кнопка перехода к настройкам воспроизведения
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 8.dp),
            elevation = CardDefaults.cardElevation(defaultElevation = 4.dp),
            onClick = onNavigateToPlayback
        ) {
            Text(
                text = "Воспроизведение",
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
                text = "Папки с медиа",
                fontSize = 18.sp,
                modifier = Modifier.padding(16.dp)
            )
        }
    }
}