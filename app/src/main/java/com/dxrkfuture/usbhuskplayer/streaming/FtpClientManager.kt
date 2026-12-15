package com.dxrkfuture.usbhuskplayer.streaming

import android.content.Context
import com.dxrkfuture.usbhuskplayer.R
import com.dxrkfuture.usbhuskplayer.Utils.AppLanguageManager
import com.dxrkfuture.usbhuskplayer.Utils.AudioFile
import com.dxrkfuture.usbhuskplayer.Utils.StreamSourceEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.apache.commons.net.ftp.FTP
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPReply
import java.io.IOException

object FtpClientManager {
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val DATA_TIMEOUT_MS = 15_000

    fun createAndConnect(source: StreamSourceEntity, context: Context? = null): FTPClient {
        val client = FTPClient().apply {
            controlEncoding = "UTF-8"
            connectTimeout = CONNECT_TIMEOUT_MS
            defaultTimeout = DATA_TIMEOUT_MS
        }
        val port = if (source.port > 0) source.port else 21
        client.connect(source.url.trim(), port)
        val reply = client.replyCode
        if (!FTPReply.isPositiveCompletion(reply)) {
            client.disconnect()
            val msg = if (context != null) {
                AppLanguageManager.getString(context, R.string.network_error_ftp_rejected, reply)
            } else {
                "FTP server rejected connection (code $reply)"
            }
            throw IOException(msg)
        }

        val user = source.username.ifBlank { "anonymous" }
        val pass = source.password.ifBlank { if (source.username.isBlank()) "anonymous@" else "" }
        if (!client.login(user, pass)) {
            client.disconnect()
            val msg = if (context != null) {
                AppLanguageManager.getString(context, R.string.network_error_ftp_auth)
            } else {
                "Invalid FTP username or password"
            }
            throw StreamAuthException(msg)
        }

        client.enterLocalPassiveMode()
        client.setFileType(FTP.BINARY_FILE_TYPE)
        return client
    }

    suspend fun testConnection(context: Context, source: StreamSourceEntity): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val client = createAndConnect(source, context)
            try {
                val rootPath = source.path.ifBlank { "/" }
                if (!client.changeWorkingDirectory(rootPath)) {
                    throw IOException(AppLanguageManager.getString(context, R.string.network_error_ftp_path, rootPath))
                }
            } finally {
                safeDisconnect(client)
            }
            Unit
        }
    }

    suspend fun listDirectory(
        context: Context,
        source: StreamSourceEntity,
        remotePath: String
    ): Result<List<RemoteBrowseItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val cleanPath = remotePath.ifBlank { "/" }.let {
                if (it.startsWith("/")) it else "/$it"
            }
            val client = createAndConnect(source, context)
            try {
                val files = client.listFiles(cleanPath) ?: emptyArray()
                val folders = mutableListOf<RemoteBrowseItem.Folder>()
                val tracks = mutableListOf<RemoteBrowseItem.Track>()

                val host = source.url.trim()
                val port = if (source.port > 0) source.port else 21

                for (file in files) {
                    val name = file.name ?: continue
                    if (name == "." || name == "..") continue

                    val childPath = if (cleanPath == "/") "/$name" else "${cleanPath.trimEnd('/')}/$name"
                    if (file.isDirectory) {
                        folders.add(
                            RemoteBrowseItem.Folder(
                                name = name,
                                path = childPath,
                                subtitle = AppLanguageManager.getString(context, R.string.remote_ftp_folder)
                            )
                        )
                    } else if (file.isFile) {
                        val ext = name.substringAfterLast('.', "").lowercase()
                        if (ext in SUPPORTED_STREAM_AUDIO_EXTENSIONS) {
                            val ftpUrl = buildFtpStreamUrl(host, port, childPath)
                            StreamPlaybackRegistry.registerFtp(
                                url = ftpUrl,
                                config = StreamPlaybackRegistry.FtpConfig(
                                    host = host,
                                    port = port,
                                    username = source.username,
                                    password = source.password,
                                    remotePath = childPath,
                                    knownSize = file.size
                                )
                            )
                            val title = name.substringBeforeLast('.')
                            val sizeLabel = formatBytes(context, file.size)
                            tracks.add(
                                RemoteBrowseItem.Track(
                                    AudioFile(
                                        name = title,
                                        path = ftpUrl,
                                        extension = ext,
                                        lastModified = file.timestamp?.timeInMillis ?: 0L,
                                        metadata = buildMap {
                                            put("title", title)
                                            put("artist", if (sizeLabel.isNotEmpty()) "FTP · $sizeLabel" else "FTP")
                                            put("codec", ext.uppercase())
                                            if (file.size > 0) {
                                                put("fileSize", file.size.toString())
                                            }
                                        }
                                    )
                                )
                            )
                        }
                    }
                }
                folders.sortedBy { it.name.lowercase() } + tracks.sortedBy { it.audioFile.name.lowercase() }
            } finally {
                safeDisconnect(client)
            }
        }
    }

    fun safeDisconnect(client: FTPClient?) {
        if (client == null) return
        try {
            if (client.isConnected) {
                client.logout()
            }
        } catch (_: Exception) {
        } finally {
            try {
                if (client.isConnected) client.disconnect()
            } catch (_: Exception) {
            }
        }
    }

    private fun formatBytes(context: Context, bytes: Long): String = when {
        bytes <= 0L -> ""
        bytes < 1024L * 1024L -> AppLanguageManager.getString(context, R.string.common_size_kb_int, bytes / 1024L)
        else -> AppLanguageManager.getString(
            context,
            R.string.common_size_mb_decimal1,
            bytes / (1024.0 * 1024.0)
        )
    }
}
