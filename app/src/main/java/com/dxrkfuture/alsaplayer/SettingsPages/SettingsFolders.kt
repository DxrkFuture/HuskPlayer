package com.dxrkfuture.alsaplayer.SettingsPages

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dxrkfuture.alsaplayer.Utils.AlsaUtils
import com.dxrkfuture.alsaplayer.Utils.AppDatabase
import com.dxrkfuture.alsaplayer.Utils.AppSettings
import com.dxrkfuture.alsaplayer.Utils.MusicFolder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun SettingsFolders(
    onBack: () -> Unit,
    onSave: (AppSettings) -> Unit,
    modifier: Modifier
) {
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }
    val scope = rememberCoroutineScope()
    val keyboardController = LocalSoftwareKeyboardController.current

    var musicFolders by remember { mutableStateOf<List<String>>(emptyList()) }
    var newMusicFolder by remember { mutableStateOf("") }
    var isScanning by remember { mutableStateOf(false) }
    var scanProgress by remember { mutableStateOf(0) }
    var totalScannedFiles by remember { mutableStateOf(0) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }

    // Функция для сканирования папок
    fun scanMusicFolders() {
        scope.launch {
            isScanning = true
            scanProgress = 0
            totalScannedFiles = 0

            try {
                // Сначала сохраняем папки
                withContext(Dispatchers.IO) {
                    // Очищаем старые папки
                    db.musicFolderDao().deleteAll()

                    // Сохраняем новые папки
                    musicFolders.forEach { folder ->
                        db.musicFolderDao().insert(MusicFolder(folder))
                    }
                }

                // Затем сканируем каждую папку
                for (folder in musicFolders) {
                    try {
                        // Получаем файлы для прогресса
                        val files = withContext(Dispatchers.IO) {
                            AlsaUtils.getAudioFiles(folder)
                        }
                        totalScannedFiles += files.size

                        // Сканируем библиотеку
                        withContext(Dispatchers.IO) {
                            AlsaUtils.scanMusicLibrary(folder)
                        }

                        // Обновляем прогресс
                        for ((index, _) in files.withIndex()) {
                            scanProgress = ((index + 1).toFloat() / files.size * 100).toInt()
                            delay(10)
                        }
                    } catch (e: Exception) {
                        errorMessage = "Ошибка сканирования $folder: ${e.message}"
                    }
                }

                Toast.makeText(context, "Найдено $totalScannedFiles файлов", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                errorMessage = "Ошибка: ${e.message}"
            } finally {
                isScanning = false
            }
        }
    }

    // Загрузка настроек из базы данных
    LaunchedEffect(Unit) {
        scope.launch {
            try {
                // Загружаем папки из базы
                val folders = withContext(Dispatchers.IO) {
                    db.musicFolderDao().getAll().map { it.path }
                }
                musicFolders = folders
            } catch (e: Exception) {
                errorMessage = "Ошибка загрузки настроек: ${e.message}"
            }
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize()
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = "Настройки папок",
                fontSize = 24.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary
            )

            Card(
                modifier = Modifier.fillMaxWidth(),
                elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp)
                ) {
                    Text(
                        text = "Папки с музыкой",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(bottom = 16.dp)
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = newMusicFolder,
                            onValueChange = { newMusicFolder = it },
                            label = { Text("Путь к папке с музыкой") },
                            modifier = Modifier.weight(1f)
                        )

                        Button(
                            onClick = {
                                if (newMusicFolder.isNotBlank()) {
                                    musicFolders = musicFolders + newMusicFolder
                                    newMusicFolder = ""
                                    keyboardController?.hide()
                                }
                            }
                        ) {
                            Text("Добавить")
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Список выбранных папок
                    if (musicFolders.isNotEmpty()) {
                        Text(
                            text = "Выбранные папки:",
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )

                        LazyColumn(
                            modifier = Modifier
                                .height(150.dp)
                                .fillMaxWidth()
                        ) {
                            items(musicFolders) { folder ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 4.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(
                                        text = folder,
                                        fontSize = 14.sp,
                                        modifier = Modifier.weight(1f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    IconButton(
                                        onClick = {
                                            musicFolders = musicFolders.filter { it != folder }
                                        },
                                        modifier = Modifier.size(24.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Удалить"
                                        )
                                    }
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Прогресс сканирования
                    if (isScanning) {
                        Column {
                            Text(
                                text = "Сканирование... Найдено $totalScannedFiles файлов",
                                fontSize = 14.sp
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            LinearProgressIndicator(
                                progress = { scanProgress / 100f },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text(
                                text = "$scanProgress%",
                                fontSize = 12.sp,
                                modifier = Modifier.align(Alignment.End)
                            )
                        }
                    }

                    Button(
                        onClick = { scanMusicFolders() },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = musicFolders.isNotEmpty() && !isScanning
                    ) {
                        if (isScanning) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Text("Сканировать папки")
                        }
                    }
                }
            }

            // Область ошибок
            errorMessage?.let { error ->
                Text(
                    text = error,
                    color = Color.Red
                )
            }

            // Кнопки управления
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Button(
                    onClick = onBack,
                    modifier = Modifier.weight(1f),
                    enabled = !isSaving
                ) {
                    Text("Назад")
                }

                Button(
                    onClick = {
                        scope.launch(Dispatchers.IO) {
                            isSaving = true
                            try {
                                if (musicFolders.isNotEmpty()) {
                                    // Сохраняем все папки
                                    musicFolders.forEach { folder ->
                                        db.musicFolderDao().insert(MusicFolder(folder))
                                    }

                                    withContext(Dispatchers.Main) {
                                        onSave(AppSettings(
                                            deviceId = "",
                                            musicFolder = musicFolders.first(),
                                            lastPlayedFile = ""
                                        ))
                                    }
                                }
                            } catch (e: Exception) {
                                // Обработка ошибок
                            } finally {
                                isSaving = false
                            }
                        }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    if (isSaving) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp
                        )
                    } else {
                        Text("Сохранить")
                    }
                }
            }
        }
    }
}