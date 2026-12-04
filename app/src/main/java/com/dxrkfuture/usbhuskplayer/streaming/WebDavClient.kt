package com.dxrkfuture.usbhuskplayer.streaming

import android.content.Context
import com.dxrkfuture.usbhuskplayer.R
import com.dxrkfuture.usbhuskplayer.Utils.AppLanguageManager
import com.dxrkfuture.usbhuskplayer.Utils.AudioFile
import com.dxrkfuture.usbhuskplayer.Utils.StreamSourceEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser
import org.xmlpull.v1.XmlPullParserFactory
import java.io.IOException
import java.io.StringReader
import java.net.URI
import java.net.URLDecoder

object WebDavClient {
    private val PROPFIND_BODY = """
        <?xml version="1.0" encoding="utf-8"?>
        <D:propfind xmlns:D="DAV:">
          <D:prop>
            <D:displayname/>
            <D:resourcetype/>
            <D:getcontentlength/>
            <D:getcontenttype/>
          </D:prop>
        </D:propfind>
    """.trimIndent()

    private fun normalizeUrl(raw: String): String {
        val trimmed = raw.trim()
        return if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) trimmed else "http://$trimmed"
    }

    private fun authHeader(source: StreamSourceEntity): String? {
        if (source.username.isBlank() && source.password.isBlank()) return null
        return Credentials.basic(source.username, source.password)
    }

    private fun buildTargetUrl(baseUrl: String, currentPath: String): String {
        val normalizedBase = normalizeUrl(baseUrl).trimEnd('/')
        if (currentPath.isBlank() || currentPath == "/") return "$normalizedBase/"
        if (currentPath.startsWith("http://", ignoreCase = true) ||
            currentPath.startsWith("https://", ignoreCase = true)
        ) {
            return currentPath
        }
        val cleanRel = currentPath.trimStart('/')
        return "$normalizedBase/$cleanRel"
    }

    suspend fun testConnection(context: Context, source: StreamSourceEntity): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val targetUrl = buildTargetUrl(source.url, source.path)
            val builder = Request.Builder()
                .url(targetUrl)
                .header("Depth", "0")
                .header("User-Agent", "HuskPlayer/1.0")
                .method("PROPFIND", PROPFIND_BODY.toRequestBody("application/xml; charset=utf-8".toMediaType()))

            authHeader(source)?.let { builder.header("Authorization", it) }

            StreamHttpClients.apiClient.newCall(builder.build()).execute().use { resp ->
                if (resp.code == 401 || resp.code == 403) {
                    throw StreamAuthException(
                        AppLanguageManager.getString(context, R.string.network_error_auth_code, resp.code)
                    )
                }
                if (resp.code !in listOf(200, 207)) {
                    throw IOException("HTTP ${resp.code}")
                }
            }
            Unit
        }
    }

    suspend fun listDirectory(
        context: Context,
        source: StreamSourceEntity,
        directoryUrlOrPath: String = "/"
    ): Result<List<RemoteBrowseItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val targetUrl = buildTargetUrl(source.url, directoryUrlOrPath)
            val auth = authHeader(source)

            val builder = Request.Builder()
                .url(targetUrl)
                .header("Depth", "1")
                .header("User-Agent", "HuskPlayer/1.0")
                .method("PROPFIND", PROPFIND_BODY.toRequestBody("application/xml; charset=utf-8".toMediaType()))

            auth?.let { builder.header("Authorization", it) }

            val xml = StreamHttpClients.apiClient.newCall(builder.build()).execute().use { resp ->
                if (resp.code == 401 || resp.code == 403) {
                    throw StreamAuthException(
                        AppLanguageManager.getString(context, R.string.network_error_auth_code, resp.code)
                    )
                }
                if (resp.code !in listOf(200, 207)) {
                    throw IOException("WebDAV HTTP ${resp.code}")
                }
                resp.body?.string().orEmpty()
            }

            if (xml.isBlank()) return@runCatching emptyList()

            val targetUri = URI(targetUrl)
            val targetPathNorm = decodeSafe(targetUri.rawPath).trimEnd('/')

            val parsedResponses = parsePropfindXml(xml)
            val folders = mutableListOf<RemoteBrowseItem.Folder>()
            val tracks = mutableListOf<RemoteBrowseItem.Track>()

            for (entry in parsedResponses) {
                val resolvedUri = try {
                    targetUri.resolve(entry.href)
                } catch (_: Exception) {
                    continue
                }
                val entryPathNorm = decodeSafe(resolvedUri.rawPath).trimEnd('/')
                if (entryPathNorm == targetPathNorm) continue

                val fallbackName = entryPathNorm.substringAfterLast('/')
                    .ifBlank { AppLanguageManager.getString(context, R.string.remote_folder_single) }
                val displayName = entry.displayName.ifBlank { fallbackName }
                val fullUrl = resolvedUri.toString()

                if (entry.isCollection) {
                    folders.add(
                        RemoteBrowseItem.Folder(
                            name = displayName,
                            path = if (fullUrl.endsWith("/")) fullUrl else "$fullUrl/",
                            subtitle = AppLanguageManager.getString(context, R.string.remote_webdav_folder)
                        )
                    )
                } else {
                    val ext = displayName.substringAfterLast('.', "").lowercase()
                    if (ext in SUPPORTED_STREAM_AUDIO_EXTENSIONS) {
                        val headers = if (auth != null) mapOf("Authorization" to auth) else emptyMap()
                        StreamPlaybackRegistry.registerHttp(fullUrl, headers)

                        val sizeLabel = formatBytes(context, entry.contentLength)
                        val title = displayName.substringBeforeLast('.')
                        tracks.add(
                            RemoteBrowseItem.Track(
                                AudioFile(
                                    name = title,
                                    path = fullUrl,
                                    extension = ext,
                                    lastModified = 0L,
                                    metadata = buildMap {
                                        put("title", title)
                                        put("artist", if (sizeLabel.isNotEmpty()) "WebDAV · $sizeLabel" else "WebDAV")
                                        put("codec", ext.uppercase())
                                        if (entry.contentLength > 0) {
                                            put("fileSize", entry.contentLength.toString())
                                        }
                                    }
                                )
                            )
                        )
                    }
                }
            }

            folders.sortedBy { it.name.lowercase() } + tracks.sortedBy { it.audioFile.name.lowercase() }
        }
    }

    internal data class DavEntry(
        val href: String = "",
        val displayName: String = "",
        val isCollection: Boolean = false,
        val contentLength: Long = 0L
    )

    internal fun parsePropfindXml(xml: String): List<DavEntry> {
        val factory = XmlPullParserFactory.newInstance().apply { isNamespaceAware = true }
        val parser = factory.newPullParser().apply { setInput(StringReader(xml)) }

        val entries = mutableListOf<DavEntry>()
        var inResponse = false
        var href = ""
        var displayName = ""
        var isCollection = false
        var contentLength = 0L
        var inResourceType = false
        var currentTag = ""

        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val local = parser.name?.lowercase().orEmpty()
                    currentTag = local
                    when (local) {
                        "response" -> {
                            inResponse = true
                            href = ""
                            displayName = ""
                            isCollection = false
                            contentLength = 0L
                        }
                        "resourcetype" -> if (inResponse) inResourceType = true
                        "collection" -> if (inResponse && inResourceType) isCollection = true
                    }
                }
                XmlPullParser.TEXT -> {
                    if (inResponse) {
                        val text = parser.text.orEmpty().trim()
                        if (text.isNotEmpty()) {
                            when (currentTag) {
                                "href" -> href += text
                                "displayname" -> displayName += text
                                "getcontentlength" -> contentLength = text.toLongOrNull() ?: contentLength
                            }
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    val local = parser.name?.lowercase().orEmpty()
                    if (local == "resourcetype") inResourceType = false
                    if (local == "response" && inResponse) {
                        inResponse = false
                        if (href.isNotBlank()) {
                            entries.add(DavEntry(href, displayName, isCollection, contentLength))
                        }
                    }
                    currentTag = ""
                }
            }
            event = parser.next()
        }
        return entries
    }

    private fun decodeSafe(value: String): String = try {
        URLDecoder.decode(value, "UTF-8")
    } catch (_: Exception) {
        value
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
