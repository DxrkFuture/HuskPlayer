package com.dxrkfuture.usbhuskplayer.streaming

import android.content.Context
import androidx.annotation.StringRes
import com.dxrkfuture.usbhuskplayer.R
import com.dxrkfuture.usbhuskplayer.Utils.AppLanguageManager
import com.dxrkfuture.usbhuskplayer.Utils.AudioFile
import com.dxrkfuture.usbhuskplayer.Utils.StreamSourceEntity
import java.net.URI

enum class StreamSourceType(val dbKey: String, @StringRes val labelRes: Int) {
    RADIO("RADIO", R.string.streaming_type_radio),
    OPENSUBSONIC("OPENSUBSONIC", R.string.streaming_type_opensubsonic),
    WEBDAV("WEBDAV", R.string.streaming_type_webdav),
    FTP("FTP", R.string.streaming_type_ftp);

    companion object {
        fun fromDb(raw: String): StreamSourceType =
            entries.firstOrNull { it.dbKey.equals(raw, ignoreCase = true) } ?: RADIO
    }
}

data class RadioStationDto(
    val stationUuid: String,
    val name: String,
    val url: String,
    val urlResolved: String,
    val favicon: String,
    val codec: String,
    val bitrate: Int,
    val country: String,
    val tags: String,
    val clickCount: Int
) {
    val streamUrl: String
        get() = urlResolved.ifBlank { url }
}

sealed class RemoteBrowseItem {
    data class Section(
        val id: String,
        val name: String,
        val subtitle: String = ""
    ) : RemoteBrowseItem()

    data class Folder(
        val name: String,
        val path: String,
        val subtitle: String = ""
    ) : RemoteBrowseItem()

    data class Artist(
        val id: String,
        val name: String,
        val albumCount: Int = 0,
        val coverArtId: String? = null
    ) : RemoteBrowseItem()

    data class Album(
        val id: String,
        val name: String,
        val artist: String = "",
        val songCount: Int = 0,
        val year: Int = 0,
        val coverArtUrl: String? = null
    ) : RemoteBrowseItem()

    data class Track(
        val audioFile: AudioFile
    ) : RemoteBrowseItem()
}

val SUPPORTED_STREAM_AUDIO_EXTENSIONS = setOf(
    "mp3", "flac", "wav", "ogg", "opus", "aac", "m4a", "alac", "ape", "wv", "dsf", "dff", "tta", "mpc"
)

fun isNetworkStreamUrl(path: String?): Boolean {
    if (path.isNullOrBlank()) return false
    val lower = path.trim().lowercase()
    return lower.startsWith("http://") || lower.startsWith("https://") || lower.startsWith("ftp://")
}

fun extractSafeHost(rawUrl: String): String {
    if (rawUrl.isBlank()) return ""
    return try {
        val normalized = if (rawUrl.contains("://")) rawUrl else "http://$rawUrl"
        val uri = URI(normalized)
        val host = uri.host ?: rawUrl
        if (uri.port > 0) "$host:${uri.port}" else host
    } catch (_: Exception) {
        rawUrl.substringAfter("://").substringBefore('/').substringBefore('?').substringAfter('@')
    }
}

fun StreamSourceEntity.toSubtitle(fallbackRadioLabel: String = "Internet Radio"): String {
    return when (StreamSourceType.fromDb(type)) {
        StreamSourceType.RADIO -> {
            val parts = buildList {
                if (codec.isNotBlank()) add(codec.uppercase())
                if (bitrate > 0) add("$bitrate kbps")
                if (country.isNotBlank()) add(country)
            }
            if (parts.isNotEmpty()) parts.joinToString(" · ")
            else extractSafeHost(url).ifBlank { fallbackRadioLabel }
        }
        StreamSourceType.OPENSUBSONIC -> "OpenSubsonic · ${extractSafeHost(url)}"
        StreamSourceType.WEBDAV -> "WebDAV · ${extractSafeHost(url)}"
        StreamSourceType.FTP -> {
            val hostPart = if (port != 21 && port > 0) "$url:$port" else url
            "FTP · $hostPart"
        }
    }
}

fun StreamSourceEntity.toSubtitle(context: Context): String =
    toSubtitle(AppLanguageManager.getString(context, R.string.streaming_internet_radio))

fun RadioStationDto.toAudioFile(context: Context): AudioFile {
    val stream = streamUrl
    val ext = codec.trim().lowercase().ifBlank { "mp3" }
    val radioFallback = AppLanguageManager.getString(context, R.string.streaming_type_radio)
    val sub = buildList {
        if (codec.isNotBlank()) add(codec.uppercase())
        if (bitrate > 0) add("$bitrate kbps")
        if (country.isNotBlank()) add(country)
    }.joinToString(" · ").ifBlank { radioFallback }

    val resolvedName = name.ifBlank { radioFallback }
    return AudioFile(
        name = resolvedName,
        path = stream,
        extension = ext,
        lastModified = 0L,
        metadata = buildMap {
            put("title", resolvedName)
            put("artist", sub)
            put("stationName", resolvedName)
            put("isLiveStream", "true")
            put("duration", "0")
            if (codec.isNotBlank()) put("codec", codec.uppercase())
            if (bitrate > 0) put("bitRate", (bitrate * 1000L).toString())
            if (favicon.isNotBlank()) put("coverPath", favicon)
        }
    )
}

fun StreamSourceEntity.toRadioAudioFile(context: Context): AudioFile {
    val ext = codec.trim().lowercase().ifBlank { "mp3" }
    val radioFallback = AppLanguageManager.getString(context, R.string.streaming_type_radio)
    val stationSubtitle = toSubtitle(context)
    val resolvedName = name.ifBlank { radioFallback }
    return AudioFile(
        name = resolvedName,
        path = url,
        extension = ext,
        lastModified = createdAt,
        metadata = buildMap {
            put("title", resolvedName)
            put("artist", stationSubtitle)
            put("stationName", resolvedName)
            put("isLiveStream", "true")
            put("duration", "0")
            if (codec.isNotBlank()) put("codec", codec.uppercase())
            if (bitrate > 0) put("bitRate", (bitrate * 1000L).toString())
            if (!faviconUrl.isNullOrBlank()) put("coverPath", faviconUrl)
        }
    )
}
