package com.dxrkfuture.alsaplayer

import android.content.Context
import android.os.Environment
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Logger {
    private const val LOG_FILE_NAME = "alsaplayer.log"
    private val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault())

    fun log(context: Context, tag: String, message: String) {
        val timestamp = dateFormat.format(Date())
        val logMessage = "[$timestamp] [$tag] $message\n"

        // Пишем в системный лог
        android.util.Log.d(tag, message)

        try {
            // Пишем в файл в папке приложения
            val privateFile = File(context.getExternalFilesDir(null), LOG_FILE_NAME)
            writeToFile(privateFile, logMessage)

            // Пишем в публичную папку
            val publicFile = File(Environment.getExternalStorageDirectory(), LOG_FILE_NAME)
            writeToFile(publicFile, logMessage)
        } catch (e: Exception) {
            android.util.Log.e("Logger", "Failed to write log: ${e.message}")
        }
    }

    private fun writeToFile(file: File, message: String) {
        try {
            FileOutputStream(file, true).use { fos ->
                fos.write(message.toByteArray())
            }
        } catch (e: Exception) {
            android.util.Log.e("Logger", "Error writing to ${file.absolutePath}: ${e.message}")
        }
    }

    fun clearLogs(context: Context) {
        try {
            // Очищаем файл в папке приложения
            val privateFile = File(context.getExternalFilesDir(null), LOG_FILE_NAME)
            if (privateFile.exists()) privateFile.delete()

            // Очищаем публичный файл
            val publicFile = File(Environment.getExternalStorageDirectory(), LOG_FILE_NAME)
            if (publicFile.exists()) publicFile.delete()
        } catch (e: Exception) {
            android.util.Log.e("Logger", "Failed to clear logs: ${e.message}")
        }
    }
}