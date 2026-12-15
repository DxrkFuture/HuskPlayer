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
    private const val MAX_REMOTE_COVER_BYTES = 10L * 1024L * 1024L

    private val remoteCoverCache = LruCache<String, Bitmap>(64)

    private fun decodeSampledBitmap(bytes: ByteArray, targetSize: Int): Bitmap? {
        if (bytes.isEmpty() || targetSize <= 0) return null
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sampleSize = 1
        val halfH = bounds.outHeight / 2
        val halfW = bounds.outWidth / 2
        while (halfH / sampleSize >= targetSize && halfW / sampleSize >= targetSize) {
            sampleSize *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts) ?: return null
        val scaled = scaleBitmapToSize(decoded, targetSize)
        if (scaled !== decoded && !decoded.isRecycled) {
            decoded.recycle()
        }
        return scaled
    }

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
                    decodeSampledBitmap(coverBytes, targetSize)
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
                val body = resp.body ?: return null
                val declaredLen = body.contentLength()
                if (declaredLen > MAX_REMOTE_COVER_BYTES) return null

                val bytes = body.byteStream().use { input ->
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_REMOTE_COVER_BYTES) return null
                        out.write(buf, 0, n)
                    }
                    out.toByteArray()
                }
                val scaled = decodeSampledBitmap(bytes, targetSize) ?: return null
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