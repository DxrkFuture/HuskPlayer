package com.dxrkfuture.usbhuskplayer.streaming

import android.content.Context
import com.dxrkfuture.usbhuskplayer.R
import com.dxrkfuture.usbhuskplayer.Utils.AppLanguageManager
import com.dxrkfuture.usbhuskplayer.Utils.AudioFile
import com.dxrkfuture.usbhuskplayer.Utils.StreamSourceEntity
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom

object OpenSubsonicClient {
    private const val API_VERSION = "1.16.1"
    private const val CLIENT_NAME = "HuskPlayer"
    private val random = SecureRandom()

    private fun normalizeBaseUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        return if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) trimmed else "http://$trimmed"
    }

    private fun generateSalt(length: Int = 8): String {
        val chars = "abcdefghijklmnopqrstuvwxyz0123456789"
        return buildString(length) {
            repeat(length) { append(chars[random.nextInt(chars.length)]) }
        }
    }

    private fun md5Hex(input: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(input.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    private fun buildEndpointUrl(
        source: StreamSourceEntity,
        endpoint: String,
        extraParams: Map<String, String> = emptyMap()
    ): String {
        val base = normalizeBaseUrl(source.url)
        val parsed = "$base/rest/$endpoint".toHttpUrlOrNull()
            ?: throw IOException("Invalid server URL")

        val salt = generateSalt()
        val token = md5Hex(source.password + salt)

        val builder = parsed.newBuilder()
            .addQueryParameter("u", source.username)
            .addQueryParameter("t", token)
            .addQueryParameter("s", salt)
            .addQueryParameter("v", API_VERSION)
            .addQueryParameter("c", CLIENT_NAME)
            .addQueryParameter("f", "json")

        extraParams.forEach { (k, v) ->
            builder.addQueryParameter(k, v)
        }
        return builder.build().toString()
    }

    fun buildStreamUrl(source: StreamSourceEntity, songId: String): String {
        return buildEndpointUrl(
            source = source,
            endpoint = "stream",
            extraParams = mapOf(
                "id" to songId,
                "format" to "raw"
            )
        )
    }

    fun buildCoverArtUrl(source: StreamSourceEntity, coverArtId: String?): String? {
        if (coverArtId.isNullOrBlank()) return null
        return try {
            buildEndpointUrl(
                source = source,
                endpoint = "getCoverArt",
                extraParams = mapOf(
                    "id" to coverArtId,
                    "size" to "500"
                )
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun executeRequest(
        context: Context,
        source: StreamSourceEntity,
        endpoint: String,
        extraParams: Map<String, String> = emptyMap()
    ): JsonObject {
        val url = buildEndpointUrl(source, endpoint, extraParams)
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "HuskPlayer/1.0")
            .get()
            .build()

        StreamHttpClients.apiClient.newCall(req).execute().use { resp ->
            if (resp.code == 401 || resp.code == 403) {
                throw StreamAuthException(
                    AppLanguageManager.getString(context, R.string.network_error_auth_code, resp.code)
                )
            }
            if (!resp.isSuccessful) {
                throw IOException("HTTP ${resp.code}")
            }
            val body = resp.body?.string().orEmpty()
            if (body.isBlank()) {
                throw IOException(AppLanguageManager.getString(context, R.string.network_error_empty_response))
            }
            val root = JsonParser.parseString(body).asJsonObject
            val subsonicResp = root.getAsJsonObject("subsonic-response")
                ?: throw IOException(AppLanguageManager.getString(context, R.string.network_error_subsonic_invalid))
            val status = subsonicResp.get("status")?.asString.orEmpty()
            if (!status.equals("ok", ignoreCase = true)) {
                val errObj = subsonicResp.getAsJsonObject("error")
                val code = errObj?.get("code")?.asInt ?: -1
                val errMsg = errObj?.get("message")?.asString
                    ?: AppLanguageManager.getString(context, R.string.network_error_server_error)
                if (code == 40 || code == 41 || code == 50) {
                    throw StreamAuthException(errMsg)
                }
                throw IOException(errMsg)
            }
            return subsonicResp
        }
    }

    suspend fun ping(context: Context, source: StreamSourceEntity): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            executeRequest(context, source, "ping")
            Unit
        }
    }

    suspend fun getMusicFolders(
        context: Context,
        source: StreamSourceEntity
    ): Result<List<RemoteBrowseItem.Folder>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val resp = executeRequest(context, source, "getMusicFolders")
                val foldersObj = resp.getAsJsonObject("musicFolders") ?: return@runCatching emptyList()
                val arr = foldersObj.getAsJsonArray("musicFolder") ?: return@runCatching emptyList()
                arr.mapNotNull { el ->
                    val obj = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                    val id = obj.get("id")?.asString ?: return@mapNotNull null
                    val fallback = AppLanguageManager.getString(context, R.string.remote_folder_number, id)
                    val name = obj.get("name")?.asString?.ifBlank { fallback } ?: fallback
                    RemoteBrowseItem.Folder(
                        name = name,
                        path = "folder:$id",
                        subtitle = AppLanguageManager.getString(context, R.string.remote_media_folder)
                    )
                }
            }
        }

    suspend fun getIndexes(
        context: Context,
        source: StreamSourceEntity,
        musicFolderId: String? = null
    ): Result<List<RemoteBrowseItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val params = if (!musicFolderId.isNullOrBlank()) mapOf("musicFolderId" to musicFolderId) else emptyMap()
            val resp = executeRequest(context, source, "getIndexes", params)
            val indexes = resp.getAsJsonObject("indexes") ?: return@runCatching emptyList()
            val out = mutableListOf<RemoteBrowseItem>()

            indexes.getAsJsonArray("index")?.forEach { idxEl ->
                val idxObj = idxEl.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                idxObj.getAsJsonArray("artist")?.forEach { artEl ->
                    val art = artEl.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                    val id = art.get("id")?.asString ?: return@forEach
                    val name = art.get("name")?.asString
                        ?: AppLanguageManager.getString(context, R.string.radio_station_untitled)
                    out.add(
                        RemoteBrowseItem.Folder(
                            name = name,
                            path = "dir:$id",
                            subtitle = AppLanguageManager.getString(context, R.string.remote_folder_single)
                        )
                    )
                }
            }
            indexes.getAsJsonArray("child")?.forEach { chEl ->
                val ch = chEl.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                parseDirectoryChild(context, source, ch)?.let(out::add)
            }
            out
        }
    }

    suspend fun getMusicDirectory(
        context: Context,
        source: StreamSourceEntity,
        dirId: String
    ): Result<List<RemoteBrowseItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val resp = executeRequest(context, source, "getMusicDirectory", mapOf("id" to dirId))
            val dir = resp.getAsJsonObject("directory") ?: return@runCatching emptyList()
            val children = dir.getAsJsonArray("child") ?: return@runCatching emptyList()
            val folders = mutableListOf<RemoteBrowseItem>()
            val tracks = mutableListOf<RemoteBrowseItem>()
            children.forEach { el ->
                val obj = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                val item = parseDirectoryChild(context, source, obj) ?: return@forEach
                if (item is RemoteBrowseItem.Track) tracks.add(item) else folders.add(item)
            }
            folders + tracks
        }
    }

    suspend fun getArtists(
        context: Context,
        source: StreamSourceEntity
    ): Result<List<RemoteBrowseItem.Artist>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val resp = executeRequest(context, source, "getArtists")
                val artistsObj = resp.getAsJsonObject("artists") ?: return@runCatching emptyList()
                val indices = artistsObj.getAsJsonArray("index") ?: return@runCatching emptyList()
                val result = mutableListOf<RemoteBrowseItem.Artist>()
                indices.forEach { idxEl ->
                    val idxObj = idxEl.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                    idxObj.getAsJsonArray("artist")?.forEach { artEl ->
                        val art = artEl.takeIf { it.isJsonObject }?.asJsonObject ?: return@forEach
                        val id = art.get("id")?.asString ?: return@forEach
                        val name = art.get("name")?.asString
                            ?: AppLanguageManager.getString(context, R.string.common_unknown)
                        val albumCount = art.get("albumCount")?.asInt ?: 0
                        val coverArt = art.get("coverArt")?.asString
                        result.add(
                            RemoteBrowseItem.Artist(
                                id = id,
                                name = name,
                                albumCount = albumCount,
                                coverArtId = coverArt
                            )
                        )
                    }
                }
                result
            }
        }

    suspend fun getArtistAlbums(
        context: Context,
        source: StreamSourceEntity,
        artistId: String
    ): Result<List<RemoteBrowseItem.Album>> = withContext(Dispatchers.IO) {
        runCatching {
            val resp = executeRequest(context, source, "getArtist", mapOf("id" to artistId))
            val artistObj = resp.getAsJsonObject("artist") ?: return@runCatching emptyList()
            val albums = artistObj.getAsJsonArray("album") ?: return@runCatching emptyList()
            albums.mapNotNull { parseAlbum(context, source, it) }
        }
    }

    suspend fun getAlbumList2(
        context: Context,
        source: StreamSourceEntity,
        type: String = "alphabeticalByName",
        size: Int = 100,
        offset: Int = 0
    ): Result<List<RemoteBrowseItem.Album>> = withContext(Dispatchers.IO) {
        runCatching {
            val resp = executeRequest(
                context,
                source,
                "getAlbumList2",
                mapOf(
                    "type" to type,
                    "size" to size.toString(),
                    "offset" to offset.toString()
                )
            )
            val listObj = resp.getAsJsonObject("albumList2") ?: return@runCatching emptyList()
            val albums = listObj.getAsJsonArray("album") ?: return@runCatching emptyList()
            albums.mapNotNull { parseAlbum(context, source, it) }
        }
    }

    suspend fun getAlbumTracks(
        context: Context,
        source: StreamSourceEntity,
        albumId: String
    ): Result<List<RemoteBrowseItem.Track>> = withContext(Dispatchers.IO) {
        runCatching {
            val resp = executeRequest(context, source, "getAlbum", mapOf("id" to albumId))
            val albumObj = resp.getAsJsonObject("album") ?: return@runCatching emptyList()
            val songs = albumObj.getAsJsonArray("song") ?: return@runCatching emptyList()
            songs.mapNotNull { el ->
                val songObj = el.takeIf { it.isJsonObject }?.asJsonObject ?: return@mapNotNull null
                RemoteBrowseItem.Track(parseSongToAudioFile(context, source, songObj))
            }
        }
    }

    private fun parseAlbum(
        context: Context,
        source: StreamSourceEntity,
        element: JsonElement
    ): RemoteBrowseItem.Album? {
        val obj = element.takeIf { it.isJsonObject }?.asJsonObject ?: return null
        val id = obj.get("id")?.asString ?: return null
        val name = obj.get("name")?.asString
            ?: obj.get("title")?.asString
            ?: AppLanguageManager.getString(context, R.string.radio_station_untitled)
        val artist = obj.get("artist")?.asString.orEmpty()
        val songCount = obj.get("songCount")?.asInt ?: 0
        val year = obj.get("year")?.asInt ?: 0
        val coverArtId = obj.get("coverArt")?.asString
        return RemoteBrowseItem.Album(
            id = id,
            name = name,
            artist = artist,
            songCount = songCount,
            year = year,
            coverArtUrl = buildCoverArtUrl(source, coverArtId)
        )
    }

    private fun parseDirectoryChild(
        context: Context,
        source: StreamSourceEntity,
        obj: JsonObject
    ): RemoteBrowseItem? {
        val isDir = obj.get("isDir")?.asBoolean ?: false
        val id = obj.get("id")?.asString ?: return null
        return if (isDir) {
            val folderLabel = AppLanguageManager.getString(context, R.string.remote_folder_single)
            val title = obj.get("title")?.asString
                ?: obj.get("name")?.asString
                ?: folderLabel
            RemoteBrowseItem.Folder(name = title, path = "dir:$id", subtitle = folderLabel)
        } else {
            RemoteBrowseItem.Track(parseSongToAudioFile(context, source, obj))
        }
    }

    private fun parseSongToAudioFile(
        context: Context,
        source: StreamSourceEntity,
        song: JsonObject
    ): AudioFile {
        val id = song.get("id")?.asString.orEmpty()
        val title = song.get("title")?.asString?.ifBlank { null }
            ?: song.get("path")?.asString?.substringAfterLast('/')?.substringBeforeLast('.')
            ?: AppLanguageManager.getString(context, R.string.remote_track_number, id)
        val artist = song.get("artist")?.asString.orEmpty()
        val album = song.get("album")?.asString.orEmpty()
        val durationSec = song.get("duration")?.asLong ?: 0L
        val durationMs = durationSec * 1000L
        val suffix = song.get("suffix")?.asString?.lowercase()?.ifBlank { null } ?: "flac"
        val bitRateKbps = song.get("bitRate")?.asLong ?: 0L
        val sampleRate = song.get("samplingRate")?.asInt ?: 0
        val bitDepth = song.get("bitDepth")?.asInt ?: 0
        val channels = song.get("channelCount")?.asInt ?: 2
        val coverId = song.get("coverArt")?.asString
        val coverUrl = buildCoverArtUrl(source, coverId)
        val streamUrl = buildStreamUrl(source, id)

        return AudioFile(
            name = title,
            path = streamUrl,
            extension = suffix,
            lastModified = 0L,
            metadata = buildMap {
                put("title", title)
                if (artist.isNotBlank()) put("artist", artist)
                if (album.isNotBlank()) put("album", album)
                if (durationMs > 0) put("duration", durationMs.toString())
                if (sampleRate > 0) put("sampleRate", sampleRate.toString())
                if (bitDepth > 0) put("bitsPerSample", bitDepth.toString())
                if (channels > 0) put("channels", channels.toString())
                if (bitRateKbps > 0) put("bitRate", (bitRateKbps * 1000L).toString())
                put("codec", suffix.uppercase())
                if (!coverUrl.isNullOrBlank()) put("coverPath", coverUrl)
            }
        )
    }
}
