package com.dxrkfuture.usbhuskplayer.streaming

import androidx.annotation.StringRes
import com.dxrkfuture.usbhuskplayer.R
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException

data class RadioFacetItem(
    val key: String,
    val label: String,
    val stationCount: Int = 0
)

enum class RadioSortOrder(
    @StringRes val labelRes: Int,
    val apiOrder: String,
    val reverse: Boolean
) {
    POPULAR(R.string.radio_sort_popular, "clickcount", true),
    VOTES(R.string.radio_sort_votes, "votes", true),
    BITRATE(R.string.radio_sort_bitrate, "bitrate", true),
    NAME(R.string.radio_sort_name, "name", false),
    RECENT(R.string.radio_sort_recent, "clicktimestamp", true)
}

object RadioBrowserApi {
    private const val USER_AGENT = "HuskPlayer/1.0"
    private val MIRRORS = listOf(
        "https://de1.api.radio-browser.info/json",
        "https://nl1.api.radio-browser.info/json",
        "https://at1.api.radio-browser.info/json"
    )

    suspend fun getTopStations(limit: Int = 30): Result<List<RadioStationDto>> = withContext(Dispatchers.IO) {
        executeWithFallback { baseUrl ->
            val url = "$baseUrl/stations/topclick/$limit"
            fetchStations(url)
        }
    }

    suspend fun searchStations(
        name: String = "",
        tag: String = "",
        codec: String = "",
        countryCode: String = "",
        bitrateMin: Int = 0,
        sortOrder: RadioSortOrder = RadioSortOrder.POPULAR,
        limit: Int = 40
    ): Result<List<RadioStationDto>> = withContext(Dispatchers.IO) {
        executeWithFallback { baseUrl ->
            val builder = "$baseUrl/stations/search".toHttpUrl().newBuilder()
                .addQueryParameter("limit", limit.toString())
                .addQueryParameter("order", sortOrder.apiOrder)
                .addQueryParameter("reverse", sortOrder.reverse.toString())
                .addQueryParameter("hidebroken", "true")

            if (name.isNotBlank()) builder.addQueryParameter("name", name.trim())
            if (tag.isNotBlank()) builder.addQueryParameter("tag", tag.trim())
            if (codec.isNotBlank()) builder.addQueryParameter("codec", codec.trim())
            if (countryCode.isNotBlank()) builder.addQueryParameter("countrycode", countryCode.trim())
            if (bitrateMin > 0) builder.addQueryParameter("bitrateMin", bitrateMin.toString())

            fetchStations(builder.build().toString())
        }
    }

    suspend fun getCodecs(limit: Int = 20): Result<List<RadioFacetItem>> = withContext(Dispatchers.IO) {
        executeWithFallback { baseUrl ->
            val url = "$baseUrl/codecs".toHttpUrl().newBuilder()
                .addQueryParameter("order", "stationcount")
                .addQueryParameter("reverse", "true")
                .addQueryParameter("hidebroken", "true")
                .addQueryParameter("limit", limit.toString())
                .build()
                .toString()
            parseFacetItems(fetchJson(url), keyField = "name", labelField = "name")
                .filter { it.key.isNotBlank() && it.key != "UNKNOWN" }
        }
    }

    suspend fun getCountries(limit: Int = 80): Result<List<RadioFacetItem>> = withContext(Dispatchers.IO) {
        executeWithFallback { baseUrl ->
            val url = "$baseUrl/countries".toHttpUrl().newBuilder()
                .addQueryParameter("order", "stationcount")
                .addQueryParameter("reverse", "true")
                .addQueryParameter("hidebroken", "true")
                .addQueryParameter("limit", limit.toString())
                .build()
                .toString()
            parseFacetItems(fetchJson(url), keyField = "iso_3166_1", labelField = "name")
                .filter { it.key.isNotBlank() && it.label.isNotBlank() }
        }
    }

    suspend fun getTags(limit: Int = 50): Result<List<RadioFacetItem>> = withContext(Dispatchers.IO) {
        executeWithFallback { baseUrl ->
            val url = "$baseUrl/tags".toHttpUrl().newBuilder()
                .addQueryParameter("order", "stationcount")
                .addQueryParameter("reverse", "true")
                .addQueryParameter("hidebroken", "true")
                .addQueryParameter("limit", limit.toString())
                .build()
                .toString()
            parseFacetItems(fetchJson(url), keyField = "name", labelField = "name")
                .filter { it.key.isNotBlank() }
        }
    }

    private fun <T> executeWithFallback(
        block: (baseUrl: String) -> T
    ): Result<T> {
        var lastError: Throwable? = null
        for (mirror in MIRRORS) {
            try {
                return Result.success(block(mirror))
            } catch (t: Throwable) {
                lastError = t
            }
        }
        return Result.failure(lastError ?: IOException("Radio Browser unavailable"))
    }

    private fun fetchJson(url: String): String {
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header("Accept", "application/json")
            .get()
            .build()

        StreamHttpClients.apiClient.newCall(request).execute().use { response ->
            if (!response.isSuccessful) {
                throw IOException("HTTP ${response.code}")
            }
            return response.body?.string().orEmpty()
        }
    }

    private fun fetchStations(url: String): List<RadioStationDto> {
        val body = fetchJson(url)
        if (body.isBlank()) return emptyList()
        return parseStationsJson(body)
    }

    internal fun parseFacetItems(
        json: String,
        keyField: String,
        labelField: String
    ): List<RadioFacetItem> {
        if (json.isBlank()) return emptyList()
        val root = JsonParser.parseString(json)
        if (!root.isJsonArray) return emptyList()
        val array = root.asJsonArray
        val out = ArrayList<RadioFacetItem>(array.size())
        for (el in array) {
            if (!el.isJsonObject) continue
            val obj = el.asJsonObject
            val key = obj.get(keyField)?.takeIf { !it.isJsonNull }?.asString.orEmpty().trim()
            val label = obj.get(labelField)?.takeIf { !it.isJsonNull }?.asString.orEmpty().trim()
            val count = obj.get("stationcount")?.takeIf { !it.isJsonNull }?.asInt ?: 0
            if (key.isNotBlank() && count > 0) {
                out.add(RadioFacetItem(key = key, label = label.ifBlank { key }, stationCount = count))
            }
        }
        return out
    }

    internal fun parseStationsJson(json: String): List<RadioStationDto> {
        val root = JsonParser.parseString(json)
        if (!root.isJsonArray) return emptyList()
        val array = root.asJsonArray
        val out = ArrayList<RadioStationDto>(array.size())
        for (el in array) {
            if (!el.isJsonObject) continue
            val obj = el.asJsonObject
            val urlResolved = obj.get("url_resolved")?.takeIf { !it.isJsonNull }?.asString.orEmpty().trim()
            val urlRaw = obj.get("url")?.takeIf { !it.isJsonNull }?.asString.orEmpty().trim()
            val effectiveUrl = urlResolved.ifBlank { urlRaw }
            if (effectiveUrl.isBlank()) continue

            val broken = obj.get("lastcheckok")?.takeIf { !it.isJsonNull }?.asInt ?: 1
            if (broken == 0) continue

            out.add(
                RadioStationDto(
                    stationUuid = obj.get("stationuuid")?.takeIf { !it.isJsonNull }?.asString.orEmpty(),
                    name = obj.get("name")?.takeIf { !it.isJsonNull }?.asString.orEmpty().trim(),
                    url = urlRaw,
                    urlResolved = urlResolved,
                    favicon = obj.get("favicon")?.takeIf { !it.isJsonNull }?.asString.orEmpty().trim(),
                    codec = obj.get("codec")?.takeIf { !it.isJsonNull }?.asString.orEmpty().trim(),
                    bitrate = obj.get("bitrate")?.takeIf { !it.isJsonNull }?.asInt ?: 0,
                    country = obj.get("country")?.takeIf { !it.isJsonNull }?.asString.orEmpty().trim(),
                    tags = obj.get("tags")?.takeIf { !it.isJsonNull }?.asString.orEmpty().trim(),
                    clickCount = obj.get("clickcount")?.takeIf { !it.isJsonNull }?.asInt ?: 0
                )
            )
        }
        return out
    }
}
