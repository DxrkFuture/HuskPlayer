package com.dxrkfuture.alsaplayer

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dxrkfuture.alsaplayer.Utils.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

sealed class RootCheckResult {
    data object NoRoot : RootCheckResult()
    data class MissingBinaries(val missing: List<String>) : RootCheckResult()
    data object NeedSettings : RootCheckResult()
    data class Ready(val lastFile: String) : RootCheckResult()
}

@Composable
fun WelcomeScreen(
    modifier: Modifier = Modifier,
    onNavigateToSettings: () -> Unit,
    onNavigateToPlayer: () -> Unit
) {
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }

    var isLoading by remember { mutableStateOf(true) }
    var hasRootAccess by remember { mutableStateOf(false) }
    val missingBinaries by remember { mutableStateOf(emptySet<String>()) }
    var hasSettings by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    // Загружаем строковые ресурсы
    val welcomeTitle = stringResource(R.string.welcome_title)
    val welcomeSubtitle = stringResource(R.string.welcome_subtitle)
    val checkingSystemText = stringResource(R.string.welcome_checking_system)
    val rootNotGrantedText = stringResource(R.string.welcome_root_not_granted)
    val appCannotWorkWithoutRoot = stringResource(R.string.welcome_app_cannot_work_without_root)
    val missingSystemComponents = stringResource(R.string.welcome_missing_system_components)
    val installComponents = stringResource(R.string.welcome_install_components_in_system_bin)
    val rootDetectedText = stringResource(R.string.welcome_root_detected)
    val configurePlayerText = stringResource(R.string.welcome_configure_player)
    val systemReadyText = stringResource(R.string.welcome_system_ready)
    val configureText = stringResource(R.string.welcome_configure)
    val continueText = stringResource(R.string.welcome_continue)
    val settingsText = stringResource(R.string.welcome_settings)
    val errorTemplate = stringResource(R.string.welcome_error)
    val missingBinariesTemplate = stringResource(R.string.welcome_missing_binaries)

    fun checkExecutable(executable: String): Boolean {
        return try {
            Runtime.getRuntime().exec(arrayOf("su", "-c", "which $executable")).waitFor() == 0
        } catch (e: Exception) {
            false
        }
    }

    LaunchedEffect(Unit) {
        isLoading = true
        try {
            val result = withContext(Dispatchers.IO) {
                // Проверка root прав
                val hasRoot = checkRootAccess()
                if (!hasRoot) return@withContext RootCheckResult.NoRoot

                // Проверка зависимостей
                val missing = mutableListOf<String>()
                if (!checkExecutable("ffmpeg")) missing.add("ffmpeg")
                if (!checkExecutable("ffprobe")) missing.add("ffprobe")
                if (!checkExecutable("aplay")) missing.add("aplay")
                if (!checkExecutable("amixer")) missing.add("amixer")

                if (missing.isNotEmpty()) return@withContext RootCheckResult.MissingBinaries(missing)

                // Загрузка настроек
                val settings = db.appSettingsDao().getSettings()
                if (settings == null || settings.deviceId.isEmpty() || settings.musicFolder.isEmpty()) {
                    RootCheckResult.NeedSettings
                } else {
                    RootCheckResult.Ready(settings.lastPlayedFile)
                }
            }

            when (result) {
                is RootCheckResult.NoRoot -> {
                    hasRootAccess = false
                    errorMessage = rootNotGrantedText
                }
                is RootCheckResult.MissingBinaries -> {
                    hasRootAccess = true
                    errorMessage = context.getString(R.string.welcome_missing_binaries, result.missing.joinToString())
                }
                is RootCheckResult.NeedSettings -> {
                    hasRootAccess = true
                    hasSettings = false
                }
                is RootCheckResult.Ready -> {
                    hasRootAccess = true
                    hasSettings = true
                    if (result.lastFile.isNotEmpty()) {
                        onNavigateToPlayer()
                    }
                }
            }
        } catch (e: Exception) {
            errorMessage = context.getString(R.string.welcome_error, e.message ?: "")
        } finally {
            isLoading = false
        }
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
            modifier = Modifier.padding(24.dp)
        ) {
            Text(
                text = welcomeTitle,
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(bottom = 8.dp)
            )

            Text(
                text = welcomeSubtitle,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                modifier = Modifier.padding(bottom = 32.dp)
            )

            if (isLoading) {
                CircularProgressIndicator(modifier = Modifier.padding(16.dp))
                Text(
                    text = checkingSystemText,
                    fontSize = 16.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                )
            } else {
                when {
                    !hasRootAccess -> RootError(
                        errorMessage = errorMessage ?: rootNotGrantedText,
                        appCannotWorkWithoutRoot = appCannotWorkWithoutRoot
                    )
                    errorMessage != null && errorMessage!!.contains("Отсутствуют") ->
                        BinariesError(
                            errorMessage = errorMessage ?: missingSystemComponents,
                            installComponents = installComponents
                        )
                    !hasSettings -> SettingsPrompt(
                        rootDetectedText = rootDetectedText,
                        configurePlayerText = configurePlayerText,
                        configureText = configureText,
                        onNavigate = onNavigateToSettings
                    )
                    else -> ReadyState(
                        systemReadyText = systemReadyText,
                        continueText = continueText,
                        settingsText = settingsText,
                        onPlay = onNavigateToPlayer,
                        onSettings = onNavigateToSettings
                    )
                }
            }
        }
    }
}

private suspend fun checkRootAccess(): Boolean = withContext(Dispatchers.IO) {
    val suPaths = arrayOf(
        "/system/bin/su",
        "/system/xbin/su",
        "/sbin/su",
        "/vendor/bin/su",
        "/su/bin/su"
    )

    for (path in suPaths) {
        try {
            val file = File(path)
            if (file.exists() && file.canExecute()) {
                return@withContext true
            }
        } catch (e: Exception) {
            // Игнорируем ошибки доступа к файлам
        }
    }

    try {
        val process = Runtime.getRuntime().exec(arrayOf("su", "-c", "id"))
        val output = process.inputStream.bufferedReader().readText()
        val exitCode = process.waitFor()
        if (exitCode == 0 && output.contains("uid=0")) {
            return@withContext true
        }
    } catch (e: Exception) {
        // Игнорируем ошибки выполнения команды
    }

    return@withContext false
}

@Composable
private fun RootError(
    errorMessage: String,
    appCannotWorkWithoutRoot: String
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = errorMessage,
            fontSize = 18.sp,
            fontWeight = FontWeight.Medium,
            color = Color.Red,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(bottom = 16.dp)
        )
        Text(
            text = appCannotWorkWithoutRoot,
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun BinariesError(
    errorMessage: String,
    installComponents: String
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = errorMessage,
            fontSize = 18.sp,
            fontWeight = FontWeight.Medium,
            color = Color.Red,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(bottom = 16.dp)
        )

        Text(
            text = installComponents,
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
            textAlign = TextAlign.Center
        )
    }
}

@Composable
private fun SettingsPrompt(
    rootDetectedText: String,
    configurePlayerText: String,
    configureText: String,
    onNavigate: () -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = rootDetectedText,
            fontSize = 18.sp,
            fontWeight = FontWeight.Medium,
            color = Color(0xFF4CAF50),
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(bottom = 16.dp)
        )

        Text(
            text = configurePlayerText,
            fontSize = 14.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(bottom = 24.dp)
        )

        Button(
            onClick = onNavigate,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(configureText, fontSize = 16.sp, fontWeight = FontWeight.Medium)
        }
    }
}

@Composable
private fun ReadyState(
    systemReadyText: String,
    continueText: String,
    settingsText: String,
    onPlay: () -> Unit,
    onSettings: () -> Unit
) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = systemReadyText,
            fontSize = 18.sp,
            fontWeight = FontWeight.Medium,
            color = Color(0xFF4CAF50),
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(bottom = 24.dp)
        )

        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Button(onClick = onPlay, modifier = Modifier.fillMaxWidth()) {
                Text(continueText, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            }

            Button(onClick = onSettings, modifier = Modifier.fillMaxWidth()) {
                Text(settingsText, fontSize = 16.sp, fontWeight = FontWeight.Medium)
            }
        }
    }
}