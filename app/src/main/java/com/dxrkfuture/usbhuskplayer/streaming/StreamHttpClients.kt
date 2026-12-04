package com.dxrkfuture.usbhuskplayer.streaming

import android.content.Context
import com.dxrkfuture.usbhuskplayer.R
import com.dxrkfuture.usbhuskplayer.Utils.AppLanguageManager
import okhttp3.OkHttpClient
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

object StreamHttpClients {
    val apiClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .callTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    val streamClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(25, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(true)
            .build()
    }

    fun formatNetworkError(context: Context, error: Throwable): String {
        val msg = error.message.orEmpty()
        return when (error) {
            is SocketTimeoutException -> AppLanguageManager.getString(context, R.string.network_error_timeout)
            is UnknownHostException -> AppLanguageManager.getString(context, R.string.network_error_unknown_host)
            is ConnectException -> AppLanguageManager.getString(context, R.string.network_error_connect)
            is SSLException -> AppLanguageManager.getString(context, R.string.network_error_tls)
            is StreamAuthException -> AppLanguageManager.getString(context, R.string.network_error_auth)
            is IOException -> if (msg.isNotBlank()) {
                AppLanguageManager.getString(context, R.string.network_error_io, msg)
            } else {
                AppLanguageManager.getString(context, R.string.network_error_generic_io)
            }
            else -> msg.ifBlank { AppLanguageManager.getString(context, R.string.network_error_unknown) }
        }
    }
}

class StreamAuthException(message: String) : IOException(message)
