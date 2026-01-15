package com.dxrkfuture.alsaplayer.SettingsPages

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dxrkfuture.alsaplayer.R
import com.dxrkfuture.alsaplayer.Utils.AlsaUtils
import com.dxrkfuture.alsaplayer.Utils.AppDatabase
import com.dxrkfuture.alsaplayer.Utils.AppSettings
import com.dxrkfuture.alsaplayer.Utils.MusicFolder
import com.dxrkfuture.alsaplayer.Utils.PermissionUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.dxrkfuture.alsaplayer.Utils.logDebug
import com.dxrkfuture.alsaplayer.Utils.logError
import com.dxrkfuture.alsaplayer.Utils.logInfo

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
    val focusManager = LocalFocusManager.current

    var musicFolders by remember { mutableStateOf<List<String>>(emptyList()) }
    var newFolderPath by remember { mutableStateOf("") }
    var isScanning by remember { mutableStateOf(false) }
    var scanProgress by remember { mutableStateOf(0) }
    var currentFolderProcessed by remember { mutableStateOf(0) }
    var currentFolderTotal by remember { mutableStateOf(0) }
    var currentFolderIndex by remember { mutableStateOf(0) }
    var totalFolders by remember { mutableStateOf(0) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }

    // Получаем ВСЕ строки заранее в композабл контексте
    val musicFoldersTitle = stringResource(R.string.music_folders)
    val backText = stringResource(R.string.back)
    val addFolderText = stringResource(R.string.add_folder)
    val musicFolderPathLabel = stringResource(R.string.music_folder_path)
    val exampleFolderPathPlaceholder = stringResource(R.string.example_folder_path)
    val folderIconDesc = stringResource(R.string.folder)
    val pathExamples = stringResource(R.string.path_examples)
    val removeIconDesc = stringResource(R.string.remove)
    val scanFoldersText = stringResource(R.string.scan_folders)
    val scanningText = stringResource(R.string.scanning)
    val saveText = stringResource(R.string.save)
    val scanningFolderText = stringResource(R.string.scanning_folder)

    // Получаем строки ошибок заранее
    val storagePermissionRequired = stringResource(R.string.storage_permission_required)
    val folderAlreadyAdded = stringResource(R.string.folder_already_added)
    val errorSaving = stringResource(R.string.error_saving)
    val errorLoadingFolders = stringResource(R.string.error_loading_folders)
    val scanCompleted = stringResource(R.string.scan_completed)

    // Функция для сканирования папок
    fun scanMusicFolders() {
        scope.launch {
            // Проверяем разрешения перед сканированием
            if (!PermissionUtils.checkReadStoragePermissions(context)) {
                errorMessage = storagePermissionRequired
                isScanning = false
                return@launch
            }

            isScanning = true
            scanProgress = 0
            currentFolderProcessed = 0
            currentFolderTotal = 0
            currentFolderIndex = 0
            totalFolders = musicFolders.size
            errorMessage = null

            var totalFilesProcessed = 0
            val errorToastMessages = mutableListOf<String>()

            try {
                logInfo("Starting scan of ${musicFolders.size} folders")

                // Сохраняем все папки в базу данных
                withContext(Dispatchers.IO) {
                    db.musicFolderDao().deleteAll()
                    musicFolders.forEach { folder ->
                        db.musicFolderDao().insert(MusicFolder(folder))
                        logDebug("Saved folder to DB: $folder")
                    }
                }

                // Сканируем каждую папку
                for ((folderIndex, folderUri) in musicFolders.withIndex()) {
                    currentFolderIndex = folderIndex + 1
                    logInfo("Scanning folder $currentFolderIndex/$totalFolders: $folderUri")

                    try {
                        // Сканируем папку с прогрессом
                        AlsaUtils.scanMusicLibraryWithProgress(folderUri) { current, total ->
                            currentFolderProcessed = current
                            currentFolderTotal = total
                            totalFilesProcessed = current

                            // Расчет прогресса
                            if (totalFolders > 0) {
                                val folderWeight = 100.0 / totalFolders
                                val folderProgress = if (total > 0) {
                                    (current.toDouble() / total) * folderWeight
                                } else {
                                    folderWeight
                                }

                                val completedFoldersProgress = folderIndex * folderWeight
                                scanProgress = (completedFoldersProgress + folderProgress).toInt()
                            }

                            if (scanProgress > 100) scanProgress = 100
                        }

                        logDebug("Folder scan completed: $folderUri")

                    } catch (e: Exception) {
                        // Используем context.resources для получения строк с параметрами
                        val errorMsg = context.resources.getString(
                            R.string.error_scanning_folder,
                            folderUri,
                            e.message ?: ""
                        )
                        errorToastMessages.add(errorMsg)
                        errorMessage = errorMsg
                        logError("Error scanning folder $folderUri", e)

                        // Продолжаем сканирование других папок
                        continue
                    }
                }

                // Завершаем прогресс
                scanProgress = 100

                // Показываем ошибки, если есть
                errorToastMessages.forEach { msg ->
                    Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                }

                // Показываем финальное сообщение
                val finalToastMsg = if (totalFilesProcessed > 0) {
                    context.resources.getString(
                        R.string.scan_completed_with_files,
                        totalFilesProcessed
                    )
                } else {
                    scanCompleted
                }

                Toast.makeText(context, finalToastMsg, Toast.LENGTH_SHORT).show()
                logInfo("Scan completed successfully. Processed $totalFilesProcessed files")

            } catch (e: Exception) {
                val errorMsg = context.resources.getString(
                    R.string.critical_scan_error,
                    e.message ?: ""
                )
                errorMessage = errorMsg
                logError("Critical error in scanMusicFolders", e)
                Toast.makeText(context, errorMsg, Toast.LENGTH_LONG).show()

            } finally {
                isScanning = false
            }
        }
    }

    // Загрузка сохраненных папок
    LaunchedEffect(Unit) {
        scope.launch {
            try {
                val folders = withContext(Dispatchers.IO) {
                    db.musicFolderDao().getAll().map { it.path }
                }
                musicFolders = folders
                totalFolders = folders.size
                logDebug("Loaded ${folders.size} folders from database")
            } catch (e: Exception) {
                errorMessage = context.resources.getString(
                    R.string.error_loading_folders,
                    e.message ?: ""
                )
                logError("Error loading folders from database", e)
            }
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        text = musicFoldersTitle,
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.Default.ArrowBack,
                            contentDescription = backText
                        )
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .padding(innerPadding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                elevation = CardDefaults.cardElevation(defaultElevation = 4.dp)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp)
                ) {
                    Text(
                        text = addFolderText,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(bottom = 16.dp)
                    )

                    // Поле для ввода пути к папке
                    OutlinedTextField(
                        value = newFolderPath,
                        onValueChange = { newFolderPath = it },
                        label = { Text(musicFolderPathLabel) },
                        placeholder = { Text(exampleFolderPathPlaceholder) },
                        leadingIcon = {
                            Icon(Icons.Default.Folder, contentDescription = folderIconDesc)
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(
                            onDone = {
                                if (newFolderPath.isNotBlank()) {
                                    if (!musicFolders.contains(newFolderPath)) {
                                        musicFolders = musicFolders + newFolderPath
                                        totalFolders = musicFolders.size
                                        newFolderPath = ""
                                        focusManager.clearFocus()
                                        logDebug("Added folder: ${musicFolders.last()}")
                                    } else {
                                        errorMessage = folderAlreadyAdded
                                    }
                                }
                            }
                        ),
                        modifier = Modifier.fillMaxWidth()
                    )

                    Text(
                        text = pathExamples,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                        modifier = Modifier.padding(top = 8.dp)
                    )

                    Button(
                        onClick = {
                            if (newFolderPath.isNotBlank()) {
                                if (!musicFolders.contains(newFolderPath)) {
                                    musicFolders = musicFolders + newFolderPath
                                    totalFolders = musicFolders.size
                                    newFolderPath = ""
                                    focusManager.clearFocus()
                                } else {
                                    errorMessage = folderAlreadyAdded
                                }
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 16.dp),
                        enabled = newFolderPath.isNotBlank() && !isScanning
                    ) {
                        Text(addFolderText)
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Список добавленных папок
                    if (musicFolders.isNotEmpty()) {
                        // Для строк с параметрами внутри композабл функции используем stringResource
                        Text(
                            text = stringResource(R.string.added_folders_count, musicFolders.size),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )

                        Box(
                            modifier = Modifier
                                .height(150.dp)
                                .fillMaxWidth()
                        ) {
                            LazyColumn {
                                items(musicFolders) { folder ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = folder.substringAfterLast('/').ifEmpty { folder },
                                                fontSize = 14.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = folder,
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                musicFolders = musicFolders.filter { it != folder }
                                                totalFolders = musicFolders.size
                                                logDebug("Removed folder: $folder")
                                            },
                                            modifier = Modifier.size(24.dp),
                                            enabled = !isScanning
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Close,
                                                contentDescription = removeIconDesc
                                            )
                                        }
                                    }
                                    Divider(modifier = Modifier.padding(vertical = 4.dp))
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Прогресс сканирования
                    if (isScanning) {
                        Column {
                            if (totalFolders > 1) {
                                Text(
                                    text = stringResource(
                                        R.string.folder_progress,
                                        currentFolderIndex,
                                        totalFolders
                                    ),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium
                                )
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = if (currentFolderTotal > 0) {
                                        stringResource(
                                            R.string.files_progress,
                                            currentFolderProcessed,
                                            currentFolderTotal
                                        )
                                    } else {
                                        scanningFolderText
                                    },
                                    fontSize = 14.sp
                                )
                                Text(
                                    text = stringResource(R.string.scan_percentage, scanProgress),
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Spacer(modifier = Modifier.height(8.dp))
                            LinearProgressIndicator(
                                progress = { scanProgress / 100f },
                                modifier = Modifier.fillMaxWidth(),
                                trackColor = MaterialTheme.colorScheme.surfaceVariant,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }

                    Button(
                        onClick = { scanMusicFolders() },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = musicFolders.isNotEmpty() && !isScanning
                    ) {
                        if (isScanning) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                                Text(scanningText)
                            }
                        } else {
                            Text(scanFoldersText)
                        }
                    }
                }
            }

            // Сообщения об ошибках
            errorMessage?.let { error ->
                Text(
                    text = error,
                    color = Color.Red,
                    fontSize = 14.sp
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
                    Text(backText)
                }

                Button(
                    onClick = {
                        scope.launch(Dispatchers.IO) {
                            isSaving = true
                            try {
                                if (musicFolders.isNotEmpty()) {
                                    // Сохраняем все папки
                                    db.musicFolderDao().deleteAll()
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
                                    logInfo("Settings saved successfully")
                                }
                            } catch (e: Exception) {
                                errorMessage = context.resources.getString(
                                    R.string.error_saving,
                                    e.message ?: ""
                                )
                                logError("Error saving settings", e)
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
                        Text(saveText)
                    }
                }
            }
        }
    }
}