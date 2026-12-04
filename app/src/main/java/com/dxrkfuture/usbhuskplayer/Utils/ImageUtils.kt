package com.dxrkfuture.usbhuskplayer.Utils

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.dxrkfuture.usbhuskplayer.streaming.StreamHttpClients
import com.dxrkfuture.usbhuskplayer.streaming.isNetworkStreamUrl
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.io.File

object ImageUtils {

    // Размеры для разных случаев использования
    private const val THUMBNAIL_SIZE = 100  // для списков
    private const val PLAYER_SIZE = 400     // для плеера
    private const val DETAIL_SIZE = 800     // для детального просмотра

    private val remoteCoverCache = LruCache<String, Bitmap>(64)

    // Функция для получения обложки с указанием размера
    suspend fun getCoverBitmap(
        context: Context,
        audioPath: String,
        coverPath: String?,
        coverMimeType: String? = null,
        targetSize: Int = PLAYER_SIZE  // По умолчанию размер для плеера
    ): Bitmap? = withContext(Dispatchers.IO) {
        return@withContext try {
            if (!coverPath.isNullOrBlank() &&
                (coverPath.startsWith("http://", ignoreCase = true) ||
                    coverPath.startsWith("https://", ignoreCase = true))
            ) {
                return@withContext loadRemoteCoverBitmap(coverPath, targetSize)
            }

            // Пытаемся загрузить из файла с нужным размером
            coverPath?.let { path ->
                val file = File(path)
                if (file.exists() && file.length() > 0) {
                    // Используем CoverFileManager для загрузки с нужным размером
                    CoverFileManager.loadCoverBitmap(context, audioPath, targetSize, targetSize)
                } else {
                    null
                }
            } ?: run {
                if (isNetworkStreamUrl(audioPath)) {
                    return@run null
                }
                // Если нет файла, пытаемся получить из аудиофайла
                val coverBytes = NativeAudioPlayer.nativeGetCoverArt(audioPath)
                if (coverBytes != null && coverBytes.isNotEmpty()) {
                    val bitmap = BitmapFactory.decodeByteArray(
                        coverBytes,
                        0,
                        coverBytes.size
                    )
                    if (bitmap != null) {
                        scaleBitmapToSize(bitmap, targetSize)
                    } else {
                        null
                    }
                } else {
                    null
                }
            }
        } catch (e: Exception) {
            null
        }
    }

    private fun loadRemoteCoverBitmap(url: String, targetSize: Int): Bitmap? {
        val cacheKey = "$url#$targetSize"
        remoteCoverCache.get(cacheKey)?.let { return it }
        return try {
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "HuskPlayer/1.0")
                .get()
                .build()
            StreamHttpClients.apiClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val bytes = resp.body?.bytes() ?: return null
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
                val scaled = scaleBitmapToSize(bmp, targetSize)
                remoteCoverCache.put(cacheKey, scaled)
                scaled
            }
        } catch (_: Exception) {
            null
        }
    }

    // Функция для получения миниатюры (для списков)
    suspend fun getCoverThumbnail(
        context: Context,
        audioPath: String,
        coverPath: String?
    ): android.graphics.Bitmap? =
        getCoverBitmap(context, audioPath, coverPath, null, THUMBNAIL_SIZE)

    // Функция для получения обложки для плеера
    suspend fun getCoverForPlayer(
        context: Context,
        audioPath: String,
        coverPath: String?
    ): android.graphics.Bitmap? = getCoverBitmap(context, audioPath, coverPath, null, PLAYER_SIZE)

    // Функция для масштабирования Bitmap до нужного размера
    private fun scaleBitmapToSize(
        bitmap: android.graphics.Bitmap,
        targetSize: Int
    ): android.graphics.Bitmap {
        return try {
            val width = bitmap.width
            val height = bitmap.height

            // Если изображение уже меньше целевого размера, возвращаем как есть
            if (width <= targetSize && height <= targetSize) {
                return bitmap
            }

            // Вычисляем новые размеры с сохранением пропорций
            val ratio = width.toFloat() / height.toFloat()

            val newWidth: Int
            val newHeight: Int

            if (width > height) {
                // Альбомная ориентация
                newWidth = targetSize
                newHeight = (targetSize / ratio).toInt()
            } else {
                // Портретная ориентация или квадрат
                newHeight = targetSize
                newWidth = (targetSize * ratio).toInt()
            }

            // Масштабируем
            android.graphics.Bitmap.createScaledBitmap(bitmap, newWidth, newHeight, true)
        } catch (e: Exception) {
            bitmap // Возвращаем оригинал в случае ошибки
        }
    }
}