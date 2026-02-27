package com.dxrkfuture.usbhuskplayer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.content.pm.ServiceInfo
import android.support.v4.media.MediaMetadataCompat
import android.support.v4.media.session.MediaSessionCompat
import android.support.v4.media.session.PlaybackStateCompat
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.dxrkfuture.usbhuskplayer.Utils.AudioFile
import com.dxrkfuture.usbhuskplayer.Utils.GlobalUtils
import com.dxrkfuture.usbhuskplayer.Utils.NativeAudioPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * AudioPlaybackService — Foreground Service для воспроизведения аудио.
 *
 * Зачем нужен:
 * ─────────────
 * 1. Android убивает фоновые процессы при нехватке памяти или после
 *    сворачивания через несколько минут. Foreground Service защищён от этого.
 * 2. Уведомление держит CPU-wake-lock — поток декодирования не вытесняется
 *    планировщиком при уведомлениях, звонках и блокировке экрана.
 * 3. MediaSession даёт управление с экрана блокировки и через Bluetooth.
 *
 * Как подключить:
 * ────────────────
 * В AndroidManifest.xml добавить:
 *
 *   <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
 *   <uses-permission android:name="android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK" />
 *   <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
 *
 *   <service
 *       android:name=".AudioPlaybackService"
 *       android:foregroundServiceType="mediaPlayback"
 *       android:exported="false" />
 *
 * Запуск из Activity:
 *
 *   // Запустить
 *   AudioPlaybackService.startService(context, audioFile, deviceId)
 *
 *   // Остановить
 *   AudioPlaybackService.stopService(context)
 */
class AudioPlaybackService : Service() {

    companion object {
        private const val TAG = "AudioPlaybackService"

        private const val NOTIFICATION_CHANNEL_ID = "audio_playback_channel"
        private const val NOTIFICATION_ID = 1001

        // Intent Actions
        const val ACTION_PLAY   = "com.dxrkfuture.usbhuskplayer.ACTION_PLAY"
        const val ACTION_PAUSE  = "com.dxrkfuture.usbhuskplayer.ACTION_PAUSE"
        const val ACTION_STOP   = "com.dxrkfuture.usbhuskplayer.ACTION_STOP"
        const val ACTION_VOL_UP = "com.dxrkfuture.usbhuskplayer.ACTION_VOL_UP"
        const val ACTION_VOL_DN = "com.dxrkfuture.usbhuskplayer.ACTION_VOL_DOWN"

        // Intent Extras
        const val EXTRA_AUDIO_FILE_PATH = "audio_file_path"
        const val EXTRA_AUDIO_FILE_NAME = "audio_file_name"
        const val EXTRA_DEVICE_ID       = "device_id"
        const val EXTRA_START_POS       = "start_position_ms"

        /** Запустить сервис и начать воспроизведение */
        fun startService(
            context: Context,
            audioFile: AudioFile,
            deviceId: String,
            startPositionMs: Long = 0
        ) {
            val intent = Intent(context, AudioPlaybackService::class.java).apply {
                action = ACTION_PLAY
                putExtra(EXTRA_AUDIO_FILE_PATH, audioFile.path)
                putExtra(EXTRA_AUDIO_FILE_NAME, audioFile.name)
                putExtra(EXTRA_DEVICE_ID, deviceId)
                putExtra(EXTRA_START_POS, startPositionMs)
            }
            ContextCompat.startForegroundService(context, intent)
        }

        /** Остановить сервис */
        fun stopService(context: Context) {
            context.startService(Intent(context, AudioPlaybackService::class.java).apply {
                action = ACTION_STOP
            })
        }
    }

    // ── Binder для привязки Activity к сервису ────────────────────────────────
    inner class LocalBinder : Binder() {
        fun getService() = this@AudioPlaybackService
    }

    private val binder = LocalBinder()

    // ── Coroutine scope сервиса ───────────────────────────────────────────────
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // ── MediaSession ──────────────────────────────────────────────────────────
    private lateinit var mediaSession: MediaSessionCompat

    // ── AudioFocus ────────────────────────────────────────────────────────────
    private lateinit var audioManager: AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null
    private var volumeBeforeDuck: Int = 100

    // ── Текущий трек ──────────────────────────────────────────────────────────
    private var currentTrackName: String = "Воспроизведение"
    private var currentTrackDurationMs: Long = 0L
    private var playbackStartedAtElapsed: Long = 0L   // SystemClock.elapsedRealtime() в момент старта
    private var playbackStartPositionMs: Long = 0L    // стартовая позиция (для seek)
    private var isServiceStarted = false
    private var positionUpdateJob: Job? = null

    // ─────────────────────────────────────────────────────────────────────────
    // Lifecycle
    // ─────────────────────────────────────────────────────────────────────────

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "onCreate")

        audioManager = getSystemService(AUDIO_SERVICE) as AudioManager

        createNotificationChannel()
        initMediaSession()

        // Подписываемся на изменения состояния воспроизведения для обновления уведомления
        serviceScope.launch {
            GlobalUtils.isPlaying.collectLatest { playing ->
                updateNotification(isPlaying = playing)
                updateMediaSessionState(playing)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "onStartCommand: action=${intent?.action}")

        when (intent?.action) {
            ACTION_PLAY -> {
                val filePath = intent.getStringExtra(EXTRA_AUDIO_FILE_PATH) ?: return START_NOT_STICKY
                val fileName = intent.getStringExtra(EXTRA_AUDIO_FILE_NAME) ?: "Неизвестный трек"
                val deviceId = intent.getStringExtra(EXTRA_DEVICE_ID) ?: return START_NOT_STICKY
                val startPos = intent.getLongExtra(EXTRA_START_POS, 0L)

                currentTrackName = fileName
                startForegroundWithNotification()
                startPlayback(filePath, fileName, deviceId, startPos)
            }
            ACTION_PAUSE -> {
                handlePause()
            }
            ACTION_STOP -> {
                handleStop()
            }
            ACTION_VOL_UP -> {
                GlobalUtils.volumeUp(step = 10)
                updateNotification(isPlaying = GlobalUtils.isPlaying.value)
            }
            ACTION_VOL_DN -> {
                GlobalUtils.volumeDown(step = 10)
                updateNotification(isPlaying = GlobalUtils.isPlaying.value)
            }
            else -> {
                // Сервис перезапущен системой после убийства — восстанавливаем
                startForegroundWithNotification()
            }
        }

        // START_STICKY: если система убьёт сервис, она перезапустит его
        // (без Intent — будем показывать "приостановлено" в уведомлении)
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onDestroy() {
        super.onDestroy()
        Log.d(TAG, "onDestroy")

        serviceScope.launch {
            GlobalUtils.stopPlayback()
        }

        releaseAudioFocus()
        mediaSession.release()
        serviceScope.cancel()
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Управление воспроизведением
    // ─────────────────────────────────────────────────────────────────────────

    private fun startPlayback(
        filePath: String,
        fileName: String,
        deviceId: String,
        startPositionMs: Long
    ) {
        if (!requestAudioFocus()) {
            Log.w(TAG, "Could not obtain audio focus")
            // Продолжаем — AudioFocus не обязателен
        }

        // Обновляем метаданные сессии ДО начала воспроизведения.
        // Это критично: Android выдаёт повышенный приоритет потокам процесса
        // только если MediaSession имеет состояние PLAYING + заполненные метаданные.
        // Без setMetadata() планировщик игнорирует сессию, event_thread остаётся
        // на обычном приоритете → underrun'ы под нагрузкой.
        playbackStartPositionMs = startPositionMs
        playbackStartedAtElapsed = SystemClock.elapsedRealtime()
        updateMediaSessionMetadata(fileName, durationMs = 0L)
        startPositionUpdateLoop()

        serviceScope.launch {
            val audioFile = AudioFile(
                name = fileName,
                path = filePath,
                extension = filePath.substringAfterLast('.', "")
            )

            val success = GlobalUtils.playAudioFile(
                audioFile = audioFile,
                deviceId = deviceId,
                startPositionMs = startPositionMs,
                context = applicationContext
            )

            if (success) {
                // Обновляем длительность из метаданных если доступна
                val durationMs = GlobalUtils.getCurrentTrackDurationMs()
                if (durationMs > 0) {
                    currentTrackDurationMs = durationMs
                    updateMediaSessionMetadata(fileName, durationMs)
                }
            } else {
                Log.e(TAG, "playAudioFile failed")
                stopSelf()
            }
        }
    }

    private fun handlePause() {
        serviceScope.launch {
            // TODO: реализовать паузу в GlobalUtils (сейчас только стоп)
            // Пока что: снижаем громкость до нуля — буфер продолжает работать
            NativeAudioPlayer.nativeSetFilterVolume(0)
            updateNotification(isPlaying = false)
        }
    }

    private fun handleStop() {
        positionUpdateJob?.cancel()
        positionUpdateJob = null
        serviceScope.launch {
            GlobalUtils.stopPlayback()
            releaseAudioFocus()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // AudioFocus
    // ─────────────────────────────────────────────────────────────────────────

    private fun requestAudioFocus(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAcceptsDelayedFocusGain(true)
                .setOnAudioFocusChangeListener(::onAudioFocusChanged)
                .build()
            audioFocusRequest = request
            audioManager.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                ::onAudioFocusChanged,
                AudioManager.STREAM_MUSIC,
                AudioManager.AUDIOFOCUS_GAIN
            ) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        }
    }

    private fun releaseAudioFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            audioFocusRequest = null
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(::onAudioFocusChanged)
        }
    }

    private fun onAudioFocusChanged(focusChange: Int) {
        val currentVolume = GlobalUtils.getFilterVolume()
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                // Долгосрочная потеря — звонок и т.д. Останавливаем.
                Log.d(TAG, "AudioFocus LOSS — stopping")
                handleStop()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                // Кратковременная — навигация, уведомление со звуком.
                // Глушим через фильтр: поток не прерывается, ЦАП не перезапускается.
                Log.d(TAG, "AudioFocus LOSS_TRANSIENT — muting")
                volumeBeforeDuck = currentVolume
                NativeAudioPlayer.nativeSetFilterVolume(0)
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                // Приглушить (навигационные подсказки и т.д.)
                Log.d(TAG, "AudioFocus DUCK — ducking to 25%")
                volumeBeforeDuck = currentVolume
                NativeAudioPlayer.nativeSetFilterVolume(25)
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                // Фокус возвращён — восстанавливаем громкость
                Log.d(TAG, "AudioFocus GAIN — restoring volume to $volumeBeforeDuck%")
                NativeAudioPlayer.nativeSetFilterVolume(volumeBeforeDuck)
            }
        }
    }

    // ─────────────────────────────────────────────────────────────────────────
    // Уведомление
    // ─────────────────────────────────────────────────────────────────────────

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                "Воспроизведение аудио",
                NotificationManager.IMPORTANCE_LOW  // LOW = без звука уведомления
            ).apply {
                description = "USB DAC Audio Player"
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(isPlaying: Boolean): Notification {
        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Action: Stop
        val stopIntent = PendingIntent.getService(
            this, 1,
            Intent(this, AudioPlaybackService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Action: Vol-
        val volDownIntent = PendingIntent.getService(
            this, 2,
            Intent(this, AudioPlaybackService::class.java).apply { action = ACTION_VOL_DN },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        // Action: Vol+
        val volUpIntent = PendingIntent.getService(
            this, 3,
            Intent(this, AudioPlaybackService::class.java).apply { action = ACTION_VOL_UP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val volumeText = "${GlobalUtils.getFilterVolume()}%"

        return NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setContentTitle(currentTrackName)
            .setContentText(if (isPlaying) "Воспроизведение • 🔊 $volumeText" else "Пауза • 🔊 $volumeText")
            .setSmallIcon(android.R.drawable.ic_media_play)
            // Кнопки управления
            .addAction(
                android.R.drawable.ic_media_previous,
                "Vol–",
                volDownIntent
            )
            .addAction(
                android.R.drawable.ic_delete,
                "Стоп",
                stopIntent
            )
            .addAction(
                android.R.drawable.ic_media_next,
                "Vol+",
                volUpIntent
            )
            // Стиль медиа-уведомления
            .setStyle(
                androidx.media.app.NotificationCompat.MediaStyle()
                    .setMediaSession(mediaSession.sessionToken)
                    .setShowActionsInCompactView(0, 1, 2)  // vol-, stop, vol+
            )
            .setContentIntent(openAppIntent)
            .setOngoing(isPlaying)       // нельзя смахнуть при воспроизведении
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .build()
    }

    private fun startForegroundWithNotification() {
        if (!isServiceStarted) {
            val notification = buildNotification(isPlaying = false)
            // На API 29+ нужно явно указывать тип сервиса.
            // Без FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK Android не засчитывает
            // сервис как медиа-воспроизведение → не выдаёт повышенный планировщик
            // приоритет audio-потокам процесса → underrun'ы.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            isServiceStarted = true
        }
    }

    private fun updateNotification(isPlaying: Boolean) {
        if (!isServiceStarted) return
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(NOTIFICATION_ID, buildNotification(isPlaying))
    }

    // ─────────────────────────────────────────────────────────────────────────
    // MediaSession
    // ─────────────────────────────────────────────────────────────────────────

    private fun initMediaSession() {
        mediaSession = MediaSessionCompat(this, "AudioPlaybackService").apply {
            setCallback(object : MediaSessionCompat.Callback() {
                override fun onPlay() {
                    Log.d(TAG, "MediaSession: onPlay")
                    // Возобновляем с текущей позиции
                    val resumeFile = GlobalUtils.getCurrentAudioFile()
                    val deviceId = GlobalUtils.getCurrentDeviceId()
                    if (resumeFile != null && deviceId != null) {
                        val posMs = currentPositionMs()
                        AudioPlaybackService.startService(
                            applicationContext, resumeFile, deviceId, posMs
                        )
                    }
                }
                override fun onPause() {
                    handlePause()
                }
                override fun onStop() {
                    handleStop()
                }
                override fun onSkipToNext() {
                    // TODO: следующий трек
                }
                override fun onSkipToPrevious() {
                    // TODO: предыдущий трек
                }
            })
            isActive = true
        }
    }

    /**
     * Устанавливает метаданные трека в MediaSession.
     *
     * Это ОБЯЗАТЕЛЬНО для получения повышенного приоритета от Android:
     * планировщик ART/бядро выдаёт SCHED_FIFO или повышенный nice-level
     * аудио-потокам только если сессия помечена как активная медиа-сессия
     * с заполненными метаданными + состоянием PLAYING.
     */
    private fun updateMediaSessionMetadata(title: String, durationMs: Long) {
        val metadata = MediaMetadataCompat.Builder()
            .putString(MediaMetadataCompat.METADATA_KEY_TITLE, title)
            .putString(MediaMetadataCompat.METADATA_KEY_ARTIST, "USB DAC")
            .putLong(MediaMetadataCompat.METADATA_KEY_DURATION,
                if (durationMs > 0) durationMs else -1L)
            .build()
        mediaSession.setMetadata(metadata)
    }

    /** Вычисляет текущую позицию воспроизведения в мс */
    private fun currentPositionMs(): Long {
        if (!GlobalUtils.isPlaying.value) return playbackStartPositionMs
        val elapsed = SystemClock.elapsedRealtime() - playbackStartedAtElapsed
        return playbackStartPositionMs + elapsed
    }

    /**
     * Запускает корутину которая каждую секунду обновляет позицию в PlaybackState.
     *
     * Зачем: Android Media Router и системные службы читают позицию из PlaybackState
     * чтобы убедиться что воспроизведение идёт. Статичная позиция
     * (PLAYBACK_POSITION_UNKNOWN) может привести к тому что система посчитает
     * сессию «застрявшей» и снизит её приоритет.
     */
    private fun startPositionUpdateLoop() {
        positionUpdateJob?.cancel()
        positionUpdateJob = serviceScope.launch {
            while (isActive) {
                updateMediaSessionState(GlobalUtils.isPlaying.value)
                delay(1000L)
            }
        }
    }

    private fun updateMediaSessionState(isPlaying: Boolean) {
        val state = if (isPlaying) PlaybackStateCompat.STATE_PLAYING
        else           PlaybackStateCompat.STATE_PAUSED

        val actions = PlaybackStateCompat.ACTION_PLAY or
                PlaybackStateCompat.ACTION_PAUSE or
                PlaybackStateCompat.ACTION_STOP or
                PlaybackStateCompat.ACTION_PLAY_PAUSE

        mediaSession.setPlaybackState(
            PlaybackStateCompat.Builder()
                .setState(
                    state,
                    // Реальная позиция: Android использует её для проверки что
                    // воспроизведение действительно идёт. POSITION_UNKNOWN = никакого приоритета.
                    currentPositionMs(),
                    1.0f,
                    SystemClock.elapsedRealtime()
                )
                .setActions(actions)
                .build()
        )
    }
}