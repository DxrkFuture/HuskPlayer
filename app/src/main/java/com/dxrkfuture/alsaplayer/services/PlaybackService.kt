package com.dxrkfuture.alsaplayer.services

import android.app.*
import android.content.Context
import android.content.Intent
import android.os.*
import androidx.core.app.NotificationCompat
import com.dxrkfuture.alsaplayer.MainActivity
import com.dxrkfuture.alsaplayer.R
import com.dxrkfuture.alsaplayer.Utils.AlsaUtils
import com.dxrkfuture.alsaplayer.Utils.logDebug
import com.dxrkfuture.alsaplayer.Utils.logError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class PlaybackService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    companion object {
        private const val NOTIFICATION_ID = 1
        private const val CHANNEL_ID = "playback_channel"
        const val ACTION_STOP = "STOP"
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
        acquireWakeLock()
        logDebug("PlaybackService: onCreate")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        logDebug("PlaybackService: onStartCommand, action: ${intent?.action}")

        intent?.let {
            if (it.action == ACTION_STOP) {
                logDebug("Stop command received")
                stopPlaybackAndService()
                return START_NOT_STICKY
            }
        }

        // Запускаем сервис в foreground
        startForeground(NOTIFICATION_ID, createNotification())
        logDebug("PlaybackService started in foreground")

        return START_STICKY
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Alsa Player",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Background audio playback"
                setSound(null, null)
            }

            val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
            logDebug("Notification channel created")
        }
    }

    private fun createNotification(): Notification {
        val stopIntent = Intent(this, PlaybackService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPendingIntent = PendingIntent.getService(
            this, 0, stopIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openAppPendingIntent = PendingIntent.getActivity(
            this, 0, openAppIntent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Alsa Player")
            .setContentText("Воспроизведение аудио")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentIntent(openAppPendingIntent)
            .addAction(
                android.R.drawable.ic_media_pause,
                "Стоп",
                stopPendingIntent
            )
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    private fun acquireWakeLock() {
        try {
            val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = powerManager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "AlsaPlayer::PlaybackWakeLock"
            )
            wakeLock?.acquire(10 * 60 * 1000L /*10 minutes*/) // Таймаут 10 минут
            logDebug("WakeLock acquired")
        } catch (e: Exception) {
            logError("Error acquiring WakeLock", e)
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
                logDebug("WakeLock released")
            }
        } catch (e: Exception) {
            logError("Error releasing WakeLock", e)
        }
    }

    private fun stopPlaybackAndService() {
        serviceScope.launch {
            try {
                logDebug("Stopping playback from service...")
                AlsaUtils.stopPlayback()
                logDebug("Playback stopped from service")
            } catch (e: Exception) {
                logError("Error stopping playback from service", e)
            } finally {
                // Освобождаем WakeLock
                releaseWakeLock()
                // Останавливаем сервис
                stopForeground(true)
                stopSelf()
                logDebug("Service stopped")
            }
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        releaseWakeLock()
        super.onDestroy()
        logDebug("PlaybackService destroyed")
    }

    override fun onBind(intent: Intent?): IBinder? = null
}