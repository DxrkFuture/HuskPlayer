package com.dxrkfuture.usbhuskplayer

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CopyAll
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.dxrkfuture.usbhuskplayer.Utils.GlobalUtils
import com.dxrkfuture.usbhuskplayer.Utils.AudioFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
fun TestAudioScreen(
    audioFile: AudioFile?,
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current

    var testLog by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }

    // Функция для запуска теста
    fun runDecodingTest() {
        if (audioFile == null || isLoading) return

        isLoading = true
        testLog = "Starting decoding test...\n"
        errorMessage = null

        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    // Используем функцию testAudioDecoding из AlsaUtils
                    GlobalUtils.testAudioDecoding(context, audioFile!!)
                }

                // Читаем логи из файла дампа (если есть)
                val dumpFile = File(context.cacheDir, "dump_${audioFile!!.name}.raw")
                if (dumpFile.exists()) {
                    val fileSize = dumpFile.length()
                    testLog += "\n\n=== DUMP FILE INFO ===\n"
                    testLog += "Dump file created: ${dumpFile.absolutePath}\n"
                    testLog += "File size: $fileSize bytes\n"

                    // Читаем первые 1024 байта для анализа
                    dumpFile.inputStream().use { stream ->
                        val buffer = ByteArray(minOf(1024, fileSize.toInt()))
                        val bytesRead = stream.read(buffer)
                        testLog += "\nFirst $bytesRead bytes (hex):\n"

                        for (i in 0 until bytesRead step 16) {
                            val hexLine = buffer.sliceArray(i until minOf(i + 16, bytesRead))
                                .joinToString(" ") { "%02x".format(it) }
                            val asciiLine = String(buffer, i, minOf(16, bytesRead - i))
                                .map { char ->
                                    if (char.code in 32..126) char else '.'
                                }.joinToString("")

                            testLog += String.format("%04x: %-48s | %s\n", i, hexLine, asciiLine)
                        }
                    }
                }

                testLog += "\n=== TEST COMPLETE ==="
            } catch (e: Exception) {
                errorMessage = "Test failed: ${e.message}"
                testLog += "\nERROR: ${e.message}"
            } finally {
                isLoading = false
            }
        }
    }

    // Функция для копирования логов
    fun copyLogsToClipboard() {
        clipboardManager.setText(AnnotatedString(testLog))
        // Показать Toast
        Toast.makeText(context, "Logs copied to clipboard", Toast.LENGTH_SHORT).show()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        // Статус и информация о файле
        Card(
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (audioFile != null) {
                    Text(
                        text = "File: ${audioFile!!.name}",
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text("Path: ${audioFile!!.path}")
                    Text("Extension: ${audioFile!!.extension}")
                    Text("Size: ${File(audioFile!!.path).length()} bytes")
                } else {
                    Text("No audio file selected")
                }

                if (errorMessage != null) {
                    Text(
                        text = "Error: $errorMessage",
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }

        // Кнопки управления
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Button(
                onClick = { runDecodingTest() },
                modifier = Modifier.weight(1f),
                enabled = audioFile != null && !isLoading
            ) {
                Text(if (isLoading) "Testing..." else "Run Decoding Test")
            }

            Button(
                onClick = { testLog = "" },
                modifier = Modifier.weight(1f),
                enabled = testLog.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.secondaryContainer
                )
            ) {
                Text("Clear Logs")
            }

            Button(
                onClick = { copyLogsToClipboard() },
                modifier = Modifier.weight(1f),
                enabled = testLog.isNotBlank(),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.tertiaryContainer
                )
            ) {
                Icon(
                    imageVector = Icons.Default.CopyAll,
                    contentDescription = "Copy",
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Copy")
            }
        }

        // Логи тестирования
        Card(
            modifier = Modifier
                .fillMaxSize()
                .weight(1f)
        ) {
            if (testLog.isNotBlank()) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    item {
                        Text(
                            text = testLog,
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 14.sp
                        )
                    }
                }
            } else {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                            modifier = Modifier.size(48.dp)
                        )
                        Text("No test results yet")
                        Text(
                            text = "Click 'Run Decoding Test' to start",
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                }
            }
        }

        // Прогресс индикатор
        if (isLoading) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}