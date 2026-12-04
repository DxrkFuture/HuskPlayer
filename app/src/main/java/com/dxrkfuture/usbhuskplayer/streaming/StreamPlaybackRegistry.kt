package com.dxrkfuture.usbhuskplayer.streaming

import java.util.concurrent.ConcurrentHashMap

object StreamPlaybackRegistry {
    data class FtpConfig(
        val host: String,
        val port: Int,
        val username: String,
        val password: String,
        val remotePath: String,
        val knownSize: Long = -1L
    )

    private val httpHeaders = ConcurrentHashMap<String, Map<String, String>>()
    private val ftpConfigs = ConcurrentHashMap<String, FtpConfig>()

    @Volatile
    var onLiveMetadata: ((streamUrl: String?, title: String, artist: String) -> Unit)? = null

    fun registerHttp(url: String, headers: Map<String, String>) {
        if (headers.isEmpty()) {
            httpHeaders.remove(url)
        } else {
            httpHeaders[url] = headers
        }
    }

    fun getHttpHeaders(url: String): Map<String, String> = httpHeaders[url] ?: emptyMap()

    fun registerFtp(url: String, config: FtpConfig) {
        ftpConfigs[url] = config
    }

    fun getFtpConfig(url: String): FtpConfig? = ftpConfigs[url]
}
