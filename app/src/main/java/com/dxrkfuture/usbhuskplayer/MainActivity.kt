package com.dxrkfuture.usbhuskplayer

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.dxrkfuture.usbhuskplayer.Utils.AppDatabase
import com.dxrkfuture.usbhuskplayer.Utils.AppSettings
import com.dxrkfuture.usbhuskplayer.Utils.AudioFile
import com.dxrkfuture.usbhuskplayer.Utils.DebugModule
import com.dxrkfuture.usbhuskplayer.Utils.GlobalUtils
import com.dxrkfuture.usbhuskplayer.Utils.PermissionUtils
import com.dxrkfuture.usbhuskplayer.Utils.PlayerController
import com.dxrkfuture.usbhuskplayer.Utils.VolumeOverlay
import com.dxrkfuture.usbhuskplayer.Utils.VolumeOverlayController
import com.dxrkfuture.usbhuskplayer.Utils.logDebug
import com.dxrkfuture.usbhuskplayer.Utils.logError
import com.dxrkfuture.usbhuskplayer.ui.theme.AlsaPlayerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.content.Context.RECEIVER_EXPORTED
import com.dxrkfuture.usbhuskplayer.Utils.NativeAudioPlayer
import com.dxrkfuture.usbhuskplayer.Utils.UsbAudioManager

class MainActivity : ComponentActivity() {

    companion object {
        private const val VOLUME_STEP = 10
        const val VOLUME_MIN  = VolumeOverlayController.VOLUME_MIN
        const val VOLUME_MAX  = VolumeOverlayController.VOLUME_MAX
    }

    // ── Перехват аппаратных кнопок громкости ──────────────────────────────────
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> {
                val newVol = (GlobalUtils.getFilterVolume() + VOLUME_STEP).coerceAtMost(VOLUME_MAX)
                GlobalUtils.setFilterVolume(newVol)
                VolumeOverlayController.show(newVol)
                true
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                val newVol = (GlobalUtils.getFilterVolume() - VOLUME_STEP).coerceAtLeast(VOLUME_MIN)
                GlobalUtils.setFilterVolume(newVol)
                VolumeOverlayController.show(newVol)
                true
            }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    // Подавляем системный звук «клика» от кнопок громкости
    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (!GlobalUtils.isPlaying.value) return super.onKeyUp(keyCode, event)
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP,
            KeyEvent.KEYCODE_VOLUME_DOWN -> true
            else -> super.onKeyUp(keyCode, event)
        }
    }

    override fun onResume() {
        super.onResume()
        volumeControlStream = AudioManager.STREAM_MUSIC
        VolumeOverlayController.syncFromGlobal()
    }

    // ── Launchers ─────────────────────────────────────────────────────────────
    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {}

    private val requestManageStorageLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { checkPermissions() }

    // Launcher для разрешения POST_NOTIFICATIONS (Android 13+)
    private val requestNotificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (!isGranted) {
            logDebug("Notification permission denied")
        }
    }

    // ── USB BroadcastReceiver ─────────────────────────────────────────────────
    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    @Suppress("DEPRECATION")
                    val dev: UsbDevice? = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    dev?.let { handleUsbDeviceAttached(it) }
                }

                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    logDebug("USB detached — cleaning up native layer")
                    lifecycleScope.launch(Dispatchers.IO) {
                        NativeAudioPlayer.nativeStop()
                        NativeAudioPlayer.nativeCleanup()
                        GlobalUtils.closeActiveUsbConnection()
                        logDebug("USB detach cleanup done")
                    }
                }

                "com.dxrkfuture.usbhuskplayer.USB_PERMISSION" -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    @Suppress("DEPRECATION")
                    val device: UsbDevice? = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    logDebug("USB permission: granted=$granted, device=${device?.deviceName}")

                    if (granted && device != null) {
                        // Открываем устройство и передаём fd в нативный слой
                        openUsbAndPrepareNative(device)

                        // Если трек уже был выбран до выдачи разрешения — возобновляем воспроизведение
                        val currentTrack = PlayerController.currentTrack.value
                        val deviceId = "usb_${device.vendorId.toString(16)}_${device.productId.toString(16)}"
                        if (currentTrack != null) {
                            lifecycleScope.launch {
                                logDebug("Retrying playback after USB permission granted")
                                PlayerController.play(currentTrack, deviceId, applicationContext)
                            }
                        }
                    } else {
                        logDebug("USB permission denied")
                    }
                }
            }
        }
    }

    /**
     * Вызывается при подключении USB-устройства.
     * Проверяет разрешение → если нет, запрашивает (результат придёт в USB_PERMISSION).
     * Если разрешение есть → открывает fd, передаёт в нативный слой, сохраняет deviceId.
     */
    private fun handleUsbDeviceAttached(device: UsbDevice) {
        val isAudio = device.deviceClass == 1 ||
                (0 until device.interfaceCount).any { device.getInterface(it).interfaceClass == 1 }

        if (!isAudio) {
            logDebug("USB attached (non-audio, skipping): ${device.deviceName}")
            return
        }

        val usbManager = getSystemService(Context.USB_SERVICE) as UsbManager

        if (!usbManager.hasPermission(device)) {
            logDebug("USB audio attached, no permission yet — requesting")
            UsbAudioManager.requestPermission(device, this)
            return
        }

        openUsbAndPrepareNative(device)
    }

    /**
     * Сохраняет deviceId в БД при подключении USB-устройства.
     * fd открывать здесь не нужно — GlobalUtils.playAudioFile() сделает это сам
     * при нажатии play и вызовет nativeSetPendingUsbFd(). Двойное открытие одного
     * USB-устройства вызывает конфликты на некоторых DAC.
     */
    private fun openUsbAndPrepareNative(device: UsbDevice) {
        val deviceId = "usb_${device.vendorId.toString(16)}_${device.productId.toString(16)}"
        val deviceName = "${device.manufacturerName ?: "Unknown"} ${device.productName ?: "USB Device"}".trim()

        logDebug("USB audio attached: $deviceName → $deviceId")

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val db = AppDatabase.getDatabase(applicationContext)
                val current = db.appSettingsDao().getSettings()

                if (current?.deviceId != deviceId) {
                    val updated = current?.copy(deviceId = deviceId)
                        ?: AppSettings(deviceId = deviceId)
                    db.appSettingsDao().saveSettings(updated)
                    logDebug("Auto-saved USB device: $deviceName → $deviceId")
                } else {
                    logDebug("USB device already saved: $deviceId")
                }

                withContext(Dispatchers.Main) {
                    android.widget.Toast.makeText(
                        applicationContext,
                        "Подключено: $deviceName",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            } catch (e: Exception) {
                logError("openUsbAndPrepareNative: DB error", e)
            }
        }
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DebugModule.getInstance().initialize(applicationContext)
        GlobalUtils.initDatabase(applicationContext)
        lifecycleScope.launch {
            GlobalUtils.loadSavedSettings()
            VolumeOverlayController.syncFromGlobal()
        }
        checkPermissions()

        // Запрос разрешения на уведомления для Android 13+
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
                requestNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction("com.dxrkfuture.usbhuskplayer.USB_PERMISSION")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) { // API 31+
            registerReceiver(usbReceiver, filter, RECEIVER_EXPORTED)
        } else {
            registerReceiver(usbReceiver, filter)
        }

        enableEdgeToEdge()
        setContent {
            AlsaPlayerTheme {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    HuskPlayerApp()
                }
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        unregisterReceiver(usbReceiver)
    }

    private fun checkPermissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            if (!Environment.isExternalStorageManager()) {
                val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION)
                    .apply { data = Uri.parse("package:$packageName") }
                requestManageStorageLauncher.launch(intent)
            }
        } else {
            requestPermissionLauncher.launch(PermissionUtils.getRequiredPermissions())
        }
    }
}

// ─── Enums ────────────────────────────────────────────────────────────────────

private enum class AppInitState { CHECKING, SETUP, READY }
private enum class NavTab { LIBRARY, SEARCH, SETTINGS }
private data class NavItem(val tab: NavTab, val icon: ImageVector, val label: String)

private val navItems = listOf(
    NavItem(NavTab.LIBRARY, Icons.Default.LibraryMusic, "Библиотека"),
    NavItem(NavTab.SEARCH, Icons.Default.Search, "Поиск"),
    NavItem(NavTab.SETTINGS, Icons.Default.Settings, "Настройки")
)

// ─── Root composable ──────────────────────────────────────────────────────────

@Composable
fun HuskPlayerApp() {
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }
    val scope = rememberCoroutineScope()

    var initState by remember { mutableStateOf(AppInitState.CHECKING) }
    var deviceId by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        try {
            val settings = withContext(Dispatchers.IO) { db.appSettingsDao().getSettings() }
            val hasTracks = withContext(Dispatchers.IO) {
                db.audioMetadataDao().getAllAudioFilesByName().isNotEmpty()
            }
            if (settings == null || settings.deviceId.isBlank() || !hasTracks) {
                initState = AppInitState.SETUP
            } else {
                deviceId = settings.deviceId
                PlayerController.restoreFromDb(context)
                initState = AppInitState.READY
            }
        } catch (e: Exception) {
            logError("Init check error", e)
            initState = AppInitState.SETUP
        }
    }

    when (initState) {
        AppInitState.CHECKING -> Box(Modifier.fillMaxSize(), Alignment.Center) {
            CircularProgressIndicator()
        }
        AppInitState.SETUP -> SetupScreen(onComplete = {
            scope.launch {
                val s = withContext(Dispatchers.IO) { db.appSettingsDao().getSettings() }
                deviceId = s?.deviceId ?: ""
                PlayerController.restoreFromDb(context)
                initState = AppInitState.READY
            }
        })
        AppInitState.READY -> MainScaffold(deviceId = deviceId)
    }
}

// ─── Main scaffold ────────────────────────────────────────────────────────────

@Composable
private fun MainScaffold(deviceId: String) {
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }
    val scope = rememberCoroutineScope()

    var activeTab by rememberSaveable { mutableStateOf(NavTab.LIBRARY) }
    var isPlayerExpanded by remember { mutableStateOf(false) }

    val currentTrack by PlayerController.currentTrack.collectAsState()

    suspend fun resolveDeviceId(): String = if (deviceId.isNotBlank()) deviceId
    else withContext(Dispatchers.IO) { db.appSettingsDao().getSettings()?.deviceId ?: "" }

    fun onTrackSelected(track: AudioFile) {
        scope.launch {
            try {
                val id = resolveDeviceId()
                PlayerController.play(track, id, context)
            } catch (e: Exception) {
                logError("Track selection error", e)
            }
        }
    }

    // ── Весь экран в Box чтобы VolumeOverlay плавал поверх всего ─────────────
    Box(modifier = Modifier.fillMaxSize()) {

        // ── Основной Scaffold ─────────────────────────────────────────────────
        Scaffold(
            bottomBar = {
                Column {
                    AnimatedVisibility(
                        visible = currentTrack != null,
                        enter = slideInVertically { it },
                        exit = slideOutVertically { it }
                    ) {
                        MiniPlayer(
                            deviceId = deviceId,
                            onExpand = { isPlayerExpanded = true }
                        )
                    }
                    NavigationBar(tonalElevation = 4.dp) {
                        navItems.forEach { item ->
                            NavigationBarItem(
                                selected = activeTab == item.tab,
                                onClick = { activeTab = item.tab },
                                icon = { Icon(item.icon, item.label) },
                                label = { Text(item.label) }
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Box(Modifier.fillMaxSize().padding(innerPadding)) {
                when (activeTab) {
                    NavTab.LIBRARY  -> LibraryScreen(onTrackSelected = ::onTrackSelected)
                    NavTab.SEARCH   -> SearchScreen(onTrackSelected = ::onTrackSelected)
                    NavTab.SETTINGS -> SettingsScreen()
                }
            }
        }

        // ── VolumeOverlay — поверх всего, прижат к верху с отступом статус-бара
        VolumeOverlay(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(top = 4.dp)
        )
    }

    // ── Expanded player ───────────────────────────────────────────────────────
    if (isPlayerExpanded) {
        ExpandedPlayer(deviceId = deviceId, onDismiss = { isPlayerExpanded = false })
    }
}

@Composable
fun AlsaPlayerApp(modifier: Modifier = Modifier) = HuskPlayerApp()