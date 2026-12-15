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

fun redactUrlForLog(raw: String): String {
    val schemeIdx = raw.indexOf("://")
    if (schemeIdx < 0) return raw
    val authStart = schemeIdx + 3
    val pathStart = raw.indexOfAny(charArrayOf('/', '?', '#'), startIndex = authStart)
    val authorityEnd = if (pathStart >= 0) pathStart else raw.length
    val atIdx = raw.indexOf('@', startIndex = authStart)
    val maskedUserInfo = if (atIdx in authStart until authorityEnd) {
        raw.substring(0, authStart) + "***@" + raw.substring(atIdx + 1)
    } else {
        raw
    }
    val qIdx = maskedUserInfo.indexOf('?', startIndex = authStart)
    return if (qIdx >= 0) {
        maskedUserInfo.substring(0, qIdx) + "?<redacted>"
    } else {
        maskedUserInfo
    }
}

fun buildFtpStreamUrl(host: String, port: Int, remotePath: String): String {
    val cleanHost = host.trim().removeSurrounding("[", "]")
    val normalizedPath = if (remotePath.startsWith("/")) remotePath else "/$remotePath"
    return try {
        URI("ftp", null, cleanHost, port, normalizedPath, null, null).toASCIIString()
    } catch (_: Exception) {
        "ftp://$cleanHost:$port$normalizedPath"
    }
}

fun normalizeFtpHostAndPort(rawInput: String): Pair<String, Int?> {
    val trimmed = rawInput.trim()
    if (trimmed.isEmpty()) return "" to null
    val withoutScheme = if (trimmed.startsWith("ftp://", ignoreCase = true)) {
        trimmed.substring(6)
    } else {
        trimmed.substringAfter("://")
    }
    val authority = withoutScheme.substringBefore('/').substringAfter('@').trim()
    if (authority.startsWith('[')) {
        val closeIdx = authority.indexOf(']')
        if (closeIdx > 0) {
            val host = authority.substring(1, closeIdx)
            val rest = authority.substring(closeIdx + 1)
            val port = if (rest.startsWith(':')) {
                rest.substring(1).toIntOrNull()?.takeIf { it in 1..65535 }
            } else null
            return host to port
        }
    }
    val colonIdx = authority.indexOf(':')
    if (colonIdx > 0 && authority.indexOf(':', colonIdx + 1) < 0) {
        val host = authority.substring(0, colonIdx)
        val port = authority.substring(colonIdx + 1).toIntOrNull()?.takeIf { it in 1..65535 }
        return host to port
    }
    return authority to null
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
