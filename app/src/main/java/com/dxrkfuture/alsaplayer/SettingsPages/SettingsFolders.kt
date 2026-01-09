package com.dxrkfuture.alsaplayer.SettingsPages

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.documentfile.provider.DocumentFile
import com.dxrkfuture.alsaplayer.R
import com.dxrkfuture.alsaplayer.Utils.AlsaUtils
import com.dxrkfuture.alsaplayer.Utils.AppDatabase
import com.dxrkfuture.alsaplayer.Utils.AppSettings
import com.dxrkfuture.alsaplayer.Utils.MusicFolder
import com.dxrkfuture.alsaplayer.Utils.PermissionUtils
import com.dxrkfuture.alsaplayer.Utils.UriUtils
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

    var musicFolders by remember { mutableStateOf<List<String>>(emptyList()) }
    var isScanning by remember { mutableStateOf(false) }
    var scanProgress by remember { mutableStateOf(0) }
    var currentFolderProcessed by remember { mutableStateOf(0) }
    var currentFolderTotal by remember { mutableStateOf(0) }
    var currentFolderIndex by remember { mutableStateOf(0) }
    var totalFolders by remember { mutableStateOf(0) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var isSaving by remember { mutableStateOf(false) }

    // Launcher для выбора папки (ACTION_OPEN_DOCUMENT_TREE)
    val openDocumentTreeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        uri?.let {
            try {
                // Получаем постоянные права доступа к папке
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )

                // Пытаемся преобразовать URI в реальный путь
                val realPath = UriUtils.getRealPathFromUri(context, uri)

                val folderPath = if (realPath != null) {
                    realPath
                } else {
                    // Если не удалось преобразовать, сохраняем URI как строку
                    uri.toString()
                }

                // Декодируем URL-кодированные символы
                val decodedPath = UriUtils.decodeUriPath(folderPath)

                // Добавляем папку в список, если её ещё нет
                if (!musicFolders.contains(decodedPath)) {
                    musicFolders = musicFolders + decodedPath
                    totalFolders = musicFolders.size
                    logDebug("Added folder: $decodedPath")

                    // Показываем сообщение об успешном добавлении
                    Toast.makeText(
                        context,
                        "Папка добавлена: ${getFolderNameFromPath(decodedPath)}",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            } catch (e: Exception) {
                logError("Error processing selected folder", e)
                errorMessage = "Ошибка при выборе папки: ${e.message}"
            }
        }
    }

    // Функция для сканирования папок с прогрессом (без изменений)
    fun scanMusicFolders() {
        scope.launch {
            isScanning = true
            scanProgress = 0
            currentFolderProcessed = 0
            currentFolderTotal = 0
            currentFolderIndex = 0
            totalFolders = musicFolders.size
            errorMessage = null

            try {
                logInfo("Starting scan of ${musicFolders.size} folders")

                // Сначала сохраняем папки
                withContext(Dispatchers.IO) {
                    db.musicFolderDao().deleteAll()
                    musicFolders.forEach { folder ->
                        db.musicFolderDao().insert(MusicFolder(folder))
                        logDebug("Saved folder to DB: $folder")
                    }
                }

                // Сканируем каждую папку последовательно
                for ((folderIndex, folder) in musicFolders.withIndex()) {
                    currentFolderIndex = folderIndex + 1
                    logInfo("Scanning folder $currentFolderIndex/$totalFolders: $folder")

                    try {
                        // Сканируем библиотеку с прогрессом
                        AlsaUtils.scanMusicLibraryWithProgress(folder) { current, total ->
                            currentFolderProcessed = current
                            currentFolderTotal = total

                            // Правильный расчет прогресса для нескольких папок
                            if (totalFolders > 0 && total > 0) {
                                val completedFoldersProgress = (folderIndex * 100) / totalFolders
                                val currentFolderProgress = ((current * 100) / total) / totalFolders
                                scanProgress = completedFoldersProgress + currentFolderProgress
                            } else if (totalFolders == 1 && total > 0) {
                                scanProgress = (current * 100) / total
                            } else if (total == 0) {
                                scanProgress = ((folderIndex + 1) * 100) / totalFolders
                            }

                            if (scanProgress > 100) scanProgress = 100
                        }

                        logDebug("Folder scan completed: $folder")

                    } catch (e: Exception) {
                        val errorMsg = context.getString(
                            R.string.folder_scan_error,
                            getFolderNameFromPath(folder),
                            e.message ?: "Unknown error"
                        )
                        errorMessage = errorMsg
                        logError("Error scanning folder $folder", e)

                        if (folderIndex < musicFolders.size - 1) {
                            Toast.makeText(context, errorMsg, Toast.LENGTH_SHORT).show()
                        }
                    }
                }

                // Завершаем прогресс
                scanProgress = 100

                val finalToastMsg = if (currentFolderProcessed > 0) {
                    context.getString(R.string.folder_scan_complete, currentFolderProcessed)
                } else {
                    "Сканирование завершено"
                }

                Toast.makeText(context, finalToastMsg, Toast.LENGTH_SHORT).show()
                logInfo("Scan completed successfully. Processed $currentFolderProcessed files")

            } catch (e: Exception) {
                val errorMsg = context.getString(
                    R.string.general_error,
                    e.message ?: "Unknown error"
                )
                errorMessage = errorMsg
                logError("Critical error in scanMusicFolders", e)
                Toast.makeText(context, errorMsg, Toast.LENGTH_LONG).show()

            } finally {
                isScanning = false
            }
        }
    }

    // Загрузка настроек из базы данных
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
                errorMessage = context.getString(R.string.settings_load_error, e.message ?: "")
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
                        text = stringResource(R.string.settings_folders_title),
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Bold
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            imageVector = Icons.Default.ArrowBack,
                            contentDescription = stringResource(R.string.back)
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
                        text = stringResource(R.string.music_folders),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        modifier = Modifier.padding(bottom = 16.dp)
                    )

                    // Заголовок для выбора папки
                    Text(
                        text = "Выберите папку с музыкой",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )

                    // Кнопка выбора папки
                    Button(
                        onClick = {
                            // Проверяем разрешения для Android 10 и ниже
                            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                                if (!PermissionUtils.checkLogWritePermissions(context)) {
                                    // Запрашиваем разрешения
                                    errorMessage = "Необходимо предоставить разрешения на доступ к хранилищу"
                                    return@Button
                                }
                            }
                            openDocumentTreeLauncher.launch(null)
                        },
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !isScanning
                    ) {
                        Icon(
                            imageVector = Icons.Default.FolderOpen,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Выбрать папку")
                    }

                    Text(
                        text = "Системный диалог выбора папки откроется для выбора директории с музыкой",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                        modifier = Modifier.padding(top = 8.dp)
                    )

                    Spacer(modifier = Modifier.height(16.dp))

                    // Список выбранных папок
                    if (musicFolders.isNotEmpty()) {
                        Text(
                            text = stringResource(R.string.selected_folders),
                            fontSize = 16.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(bottom = 8.dp)
                        )

                        Box(
                            modifier = Modifier
                                .height(150.dp)
                                .fillMaxWidth()
                        ) {
                            val scrollState = rememberScrollState()
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(scrollState)
                            ) {
                                musicFolders.forEach { folder ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(vertical = 4.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                text = getFolderNameFromPath(folder),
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
                                                contentDescription = stringResource(R.string.remove)
                                            )
                                        }
                                    }
                                    Divider(modifier = Modifier.padding(vertical = 4.dp))
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(16.dp))

                    // Прогресс сканирования (без изменений)
                    if (isScanning) {
                        Column {
                            if (totalFolders > 1) {
                                Text(
                                    text = "Папка $currentFolderIndex из $totalFolders",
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
                                        "Файлов: $currentFolderProcessed из $currentFolderTotal"
                                    } else {
                                        "Сканирование папки..."
                                    },
                                    fontSize = 14.sp
                                )
                                Text(
                                    text = "$scanProgress%",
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
                                Text(stringResource(R.string.scanning))
                            }
                        } else {
                            Text(stringResource(R.string.scan_folders))
                        }
                    }
                }
            }

            // Область ошибок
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
                    Text(stringResource(R.string.back))
                }

                Button(
                    onClick = {
                        scope.launch(Dispatchers.IO) {
                            isSaving = true
                            try {
                                if (musicFolders.isNotEmpty()) {
                                    // Сохраняем все папки (они уже преобразованы в пути)
                                    db.musicFolderDao().deleteAll()
                                    musicFolders.forEach { folder ->
                                        // Убедимся, что путь декодирован
                                        val decodedFolder = UriUtils.decodeUriPath(folder)
                                        db.musicFolderDao().insert(MusicFolder(decodedFolder))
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
                                errorMessage = context.getString(R.string.save_error, e.message ?: "")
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
                        Text(stringResource(R.string.save))
                    }
                }
            }
        }
    }
}

// Вспомогательная функция для получения имени папки
private fun getFolderNameFromPath(path: String): String {
    return try {
        // Декодируем URL-кодированные символы
        val decodedPath = UriUtils.decodeUriPath(path)

        if (decodedPath.contains("/")) {
            decodedPath.substringAfterLast("/").ifEmpty { decodedPath }
        } else {
            decodedPath
        }
    } catch (e: Exception) {
        path
    }
}

// Вспомогательные функции
@SuppressLint("Range")
private fun getRealPathFromUri(context: Context, uri: Uri): String? {
    return try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            // Для Android 10+ используем ContentResolver
            val cursor = context.contentResolver.query(uri, null, null, null, null)
            cursor?.use {
                if (it.moveToFirst()) {
                    val displayName = it.getString(it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME))
                    displayName
                } else {
                    null
                }
            } ?: uri.path
        } else {
            // Для старых версий
            when {
                DocumentsContract.isDocumentUri(context, uri) -> {
                    if (isExternalStorageDocument(uri)) {
                        val docId = DocumentsContract.getDocumentId(uri)
                        val split = docId.split(":").toTypedArray()
                        val type = split[0]
                        if ("primary".equals(type, ignoreCase = true)) {
                            Environment.getExternalStorageDirectory().toString() + "/" + split[1]
                        } else {
                            // Не primary storage
                            null
                        }
                    } else null
                }
                "content".equals(uri.scheme, ignoreCase = true) -> {
                    // Возвращаем путь из MediaStore
                    getDataColumn(context, uri, null, null)
                }
                "file".equals(uri.scheme, ignoreCase = true) -> {
                    uri.path
                }
                else -> null
            }
        }
    } catch (e: Exception) {
        null
    }
}

private fun getDataColumn(context: Context, uri: Uri, selection: String?, selectionArgs: Array<String>?): String? {
    val column = "_data"
    val projection = arrayOf(column)

    return try {
        context.contentResolver.query(uri, projection, selection, selectionArgs, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                val columnIndex = cursor.getColumnIndexOrThrow(column)
                cursor.getString(columnIndex)
            } else {
                null
            }
        }
    } catch (e: Exception) {
        null
    }
}

private fun isExternalStorageDocument(uri: Uri): Boolean {
    return "com.android.externalstorage.documents" == uri.authority
}
