package com.dxrkfuture.usbhuskplayer.SettingsPages

import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dxrkfuture.usbhuskplayer.R
import com.dxrkfuture.usbhuskplayer.Utils.GlobalUtils
import com.dxrkfuture.usbhuskplayer.Utils.AppDatabase
import com.dxrkfuture.usbhuskplayer.Utils.AppSettings
import com.dxrkfuture.usbhuskplayer.Utils.MusicFolder
import com.dxrkfuture.usbhuskplayer.Utils.PermissionUtils
import com.dxrkfuture.usbhuskplayer.Utils.logDebug
import com.dxrkfuture.usbhuskplayer.Utils.logError
import kotlinx.coroutines.*
import java.io.File

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsFolders(
    onBack: () -> Unit,
    onSave: (AppSettings) -> Unit,
    modifier: Modifier
) {
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }
    val scope = rememberCoroutineScope()

    // Состояния
    var musicFolders by remember { mutableStateOf<List<String>>(emptyList()) }
    var newFolderPath by remember { mutableStateOf("") }
    var isScanning by remember { mutableStateOf(false) }
    var scanProgress by remember { mutableStateOf(0f) }
    var currentScanningFolder by remember { mutableStateOf<String?>(null) }
    var processedFiles by remember { mutableIntStateOf(0) }
    var totalFiles by remember { mutableIntStateOf(0) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }

    // Состояние для отмены сканирования
    var scanJob by remember { mutableStateOf<Job?>(null) }

    // Загрузка сохраненных папок
    LaunchedEffect(Unit) {
        scope.launch {
            try {
                val folders = withContext(Dispatchers.IO) {
                    db.musicFolderDao().getAll().map { it.path }
                }
                musicFolders = folders
            } catch (e: Exception) {
                errorMessage = context.getString(R.string.error_loading_folders, e.message ?: "")
            }
        }
    }

    // Функция для подсчета файлов (быстрая версия)
    suspend fun countAudioFilesFast(folder: String): Int = withContext(Dispatchers.IO) {
        return@withContext try {
            val supportedExtensions = setOf("mp3", "wav", "dsf", "flac", "ogg", "m4a", "aac")
            val folderFile = File(folder)

            if (!folderFile.exists() || !folderFile.isDirectory) {
                return@withContext 0
            }

            var count = 0
            // Используем более быстрый рекурсивный обход
            fun scanDirectory(dir: File) {
                if (!isActive) return

                val files = dir.listFiles() ?: return

                for (file in files) {
                    if (!isActive) return

                    if (file.isDirectory) {
                        scanDirectory(file)
                    } else {
                        val ext = file.extension.lowercase()
                        if (ext in supportedExtensions) {
                            count++
                        }
                    }
                }
            }

            scanDirectory(folderFile)
            count
        } catch (e: Exception) {
            logError("Ошибка подсчета файлов в $folder", e)
            0
        }
    }

    // НОВАЯ функция для быстрого сканирования
    fun startScanning() {
        scanJob?.cancel()

        scanJob = scope.launch {
            if (!PermissionUtils.checkReadStoragePermissions(context)) {
                errorMessage = context.getString(R.string.storage_permission_required)
                return@launch
            }

            isScanning = true
            scanProgress = 0f
            processedFiles = 0
            totalFiles = 0
            errorMessage = null

            try {
                // Шаг 1: Сохранение папок в БД
                withContext(Dispatchers.IO) {
                    db.musicFolderDao().deleteAll()
                    musicFolders.forEach { folder ->
                        db.musicFolderDao().insert(MusicFolder(folder))
                    }
                }

                // Шаг 2: Подсчет общего количества файлов (быстрый подсчет)
                val folderStats = mutableListOf<Pair<String, Int>>()
                for (folder in musicFolders) {
                    currentScanningFolder = folder
                    val count = countAudioFilesFast(folder)
                    folderStats.add(folder to count)
                    totalFiles += count

                    // Небольшая пауза между папками, чтобы UI мог обновиться
                    if (isActive) {
                        delay(50)
                    }
                }

                logDebug("Найдено файлов: $totalFiles в ${musicFolders.size} папках")

                if (totalFiles == 0) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(context, "Аудиофайлы не найдены", Toast.LENGTH_SHORT).show()
                    }
                    isScanning = false
                    return@launch
                }

                // Шаг 3: Создаем общий счетчик обработанных файлов
                var globalProcessedCount = 0

                // Обрабатываем каждую папку
                for ((folderPath, folderFileCount) in folderStats) {
                    if (!isActive) break

                    currentScanningFolder = folderPath

                    // Создаем mutable state для отслеживания прогресса внутри папки
                    var folderProcessedCount by mutableStateOf(0)

                    // Используем оптимизированное сканирование из AlsaUtils
                    // Передаем обновленный колбэк, который вызывается при обработке каждого файла
                    GlobalUtils.scanMusicLibraryOptimized(
                        musicFolder = folderPath,
                        onProgress = { currentInFolder, totalInFolder ->
                            // Обновляем прогресс внутри папки
                            folderProcessedCount = currentInFolder

                            // Рассчитываем глобальный прогресс
                            val previouslyProcessed = globalProcessedCount
                            processedFiles = previouslyProcessed + currentInFolder

                            // Обновляем прогресс-бар (максимум 1.0)
                            val progress = if (totalFiles > 0) {
                                processedFiles.toFloat() / totalFiles
                            } else {
                                0f
                            }
                            scanProgress = progress.coerceIn(0f, 1f)
                        },
                        onBatchProcessed = { batch ->
                            // После обработки батча ничего не делаем - прогресс уже обновлен через onProgress
                        },
                        coroutineScope = this
                    )

                    // После завершения папки обновляем глобальный счетчик
                    globalProcessedCount += folderFileCount
                    processedFiles = globalProcessedCount

                    // Обновляем прогресс после завершения папки
                    val progress = if (totalFiles > 0) {
                        globalProcessedCount.toFloat() / totalFiles
                    } else {
                        0f
                    }
                    scanProgress = progress.coerceIn(0f, 1f)

                    logDebug("Папка $folderPath завершена. Обработано: $folderFileCount файлов")
                }

                // Шаг 4: Очистка БД от треков, которых больше нет ни в одной папке.
                // Делаем это ОДИН раз после сканирования всех папок, иначе треки
                // первой папки удаляются при сканировании второй.
                val allValidPaths = withContext(Dispatchers.IO) {
                    musicFolders.flatMap { folder ->
                        GlobalUtils.getAudioFiles(folder).map { it.path }
                    }
                }
                GlobalUtils.cleanupOrphanedTracks(allValidPaths)

                // Завершение
                scanProgress = 1f
                processedFiles = totalFiles

                withContext(Dispatchers.Main) {
                    Toast.makeText(context,
                        "Сканирование завершено. Найдено $totalFiles файлов",
                        Toast.LENGTH_SHORT
                    ).show()
                }

            } catch (e: CancellationException) {
                logDebug("Сканирование отменено пользователем")
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Сканирование отменено", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                logError("Ошибка при сканировании", e)
                errorMessage = "Ошибка сканирования: ${e.message ?: "неизвестная ошибка"}"
            } finally {
                isScanning = false
                currentScanningFolder = null
            }
        }
    }

    // Упрощенная функция остановки
    fun stopScanning() {
        scanJob?.cancel()
        isScanning = false
        currentScanningFolder = null
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = stringResource(R.string.settings_folders),
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.back),
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            )
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 72.dp)
                    .padding(horizontal = 16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Карточка добавления папки
                AddFolderCard(
                    currentPath = newFolderPath,
                    onPathChange = { newFolderPath = it },
                    onAdd = {
                        if (newFolderPath.isNotBlank() && !musicFolders.contains(newFolderPath)) {
                            musicFolders = musicFolders + newFolderPath
                            newFolderPath = ""
                        } else if (musicFolders.contains(newFolderPath)) {
                            errorMessage = context.getString(R.string.folder_already_added)
                        }
                    },
                    isDisabled = isScanning
                )

                // Список папок
                FolderListCard(
                    folders = musicFolders,
                    onRemove = { folder ->
                        musicFolders = musicFolders.filter { it != folder }
                    },
                    isDisabled = isScanning
                )

                // Прогресс сканирования
                if (isScanning) {
                    ScanProgressCard(
                        progress = scanProgress,
                        currentFolder = currentScanningFolder,
                        processedFiles = processedFiles,
                        totalFiles = totalFiles,
                        onStop = { stopScanning() }
                    )
                }

                // Сообщения об ошибках
                errorMessage?.let { message ->
                    ErrorCard(
                        message = message,
                        onDismiss = { errorMessage = null }
                    )
                }

                // Кнопки действий
                ActionButtons(
                    isScanning = isScanning,
                    hasFolders = musicFolders.isNotEmpty(),
                    onScan = { startScanning() },
                    onStop = { stopScanning() },
                    onBack = onBack,
                    onSave = {
                        scope.launch {
                            isSaving = true
                            try {
                                val newSettings = withContext(Dispatchers.IO) {
                                    db.musicFolderDao().deleteAll()
                                    musicFolders.forEach { folder ->
                                        db.musicFolderDao().insert(MusicFolder(folder))
                                    }
                                    val existing = db.appSettingsDao().getSettings()
                                    val updated = (existing ?: AppSettings()).copy(
                                        musicFolder = musicFolders.firstOrNull() ?: ""
                                    )
                                    db.appSettingsDao().saveSettings(updated)
                                    updated
                                }
                                onSave(newSettings)

                                Toast.makeText(context, "Settings saved", Toast.LENGTH_SHORT).show()
                            } catch (e: Exception) {
                                errorMessage = context.getString(R.string.error_saving, e.message ?: "")
                            } finally {
                                isSaving = false
                            }
                        }
                    },
                    isSaving = isSaving
                )
            }
        }
    }
}

@Composable
private fun ActionButtons(
    isScanning: Boolean,
    hasFolders: Boolean,
    onScan: () -> Unit,
    onStop: () -> Unit,
    onBack: () -> Unit,
    onSave: () -> Unit,
    isSaving: Boolean
) {
    Column(
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (hasFolders && !isScanning) {
            Button(
                onClick = onScan,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary
                )
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Search,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = stringResource(R.string.scan_folders),
                        fontWeight = FontWeight.Medium,
                        fontSize = 16.sp
                    )
                }
            }
        }

        if (isScanning) {
            Button(
                onClick = onStop,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                )
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Stop,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = stringResource(R.string.stop_scanning),
                        fontWeight = FontWeight.Medium,
                        fontSize = 16.sp
                    )
                }
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedButton(
                onClick = onBack,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = RoundedCornerShape(12.dp),
                enabled = !isScanning && !isSaving
            ) {
                Text(
                    text = stringResource(R.string.back),
                    fontWeight = FontWeight.Medium,
                    fontSize = 16.sp
                )
            }

            Button(
                onClick = onSave,
                modifier = Modifier
                    .weight(1f)
                    .height(48.dp),
                shape = RoundedCornerShape(12.dp),
                enabled = hasFolders && !isScanning && !isSaving
            ) {
                if (isSaving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                } else {
                    Text(
                        text = stringResource(R.string.save),
                        fontWeight = FontWeight.Medium,
                        fontSize = 16.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun ScanProgressCard(
    progress: Float,
    currentFolder: String?,
    processedFiles: Int,
    totalFiles: Int,
    onStop: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Прогресс бар
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = stringResource(R.string.scanning_in_progress),
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.primary
                )

                // Ограничиваем прогресс 100%
                val safeProgress = progress.coerceIn(0f, 1f)

                LinearProgressIndicator(
                    progress = { safeProgress },
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.primary,
                    trackColor = MaterialTheme.colorScheme.primaryContainer
                )

                Text(
                    text = "${(safeProgress * 100).toInt()}%",
                    fontSize = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Статистика
            Column(
                verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                currentFolder?.let { folder ->
                    Text(
                        text = stringResource(R.string.current_folder, folder.substringAfterLast('/')),
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // Показываем корректные числа
                val safeProcessed = processedFiles.coerceAtMost(totalFiles)

                Text(
                    text = stringResource(R.string.files_processed, safeProcessed, totalFiles),
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun AddFolderCard(
    currentPath: String,
    onPathChange: (String) -> Unit,
    onAdd: () -> Unit,
    isDisabled: Boolean
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Text(
                text = stringResource(R.string.add_folder),
                fontSize = 18.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )

            OutlinedTextField(
                value = currentPath,
                onValueChange = onPathChange,
                modifier = Modifier.fillMaxWidth(),
                label = {
                    Text(
                        text = stringResource(R.string.music_folder_path),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                placeholder = {
                    Text(
                        text = stringResource(R.string.example_folder_path),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Default.FolderOpen,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                },
                isError = false,
                enabled = !isDisabled,
                shape = RoundedCornerShape(12.dp)
            )

            Button(
                onClick = onAdd,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp),
                enabled = currentPath.isNotBlank() && !isDisabled,
                shape = RoundedCornerShape(12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = stringResource(R.string.add_folder),
                        fontWeight = FontWeight.Medium,
                        fontSize = 16.sp
                    )
                }
            }
        }
    }
}

@Composable
private fun FolderListCard(
    folders: List<String>,
    onRemove: (String) -> Unit,
    isDisabled: Boolean
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.added_folders),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )

                Badge {
                    Text(
                        text = "${folders.size}",
                        fontWeight = FontWeight.Bold
                    )
                }
            }

            if (folders.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(100.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.FolderOff,
                            contentDescription = null,
                            modifier = Modifier.size(40.dp),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = stringResource(R.string.no_folders_added),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier.heightIn(max = 300.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    items(folders) { folder ->
                        FolderItem(
                            path = folder,
                            onRemove = onRemove,
                            isDisabled = isDisabled
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderItem(
    path: String,
    onRemove: (String) -> Unit,
    isDisabled: Boolean
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Folder,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(24.dp)
            )

            Spacer(modifier = Modifier.width(16.dp))

            Column(
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    text = path.substringAfterLast('/').ifEmpty { path },
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1
                )
                Text(
                    text = path,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1
                )
            }

            IconButton(
                onClick = { onRemove(path) },
                enabled = !isDisabled,
                modifier = Modifier.size(40.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = stringResource(R.string.remove),
                    tint = MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun ErrorCard(
    message: String,
    onDismiss: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.errorContainer
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Default.Error,
                contentDescription = null,
                modifier = Modifier.size(24.dp),
                tint = MaterialTheme.colorScheme.error
            )

            Spacer(modifier = Modifier.width(12.dp))

            Text(
                text = message,
                modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.onErrorContainer,
                fontSize = 14.sp
            )

            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(32.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = stringResource(R.string.close),
                    tint = MaterialTheme.colorScheme.onErrorContainer
                )
            }
        }
    }
}