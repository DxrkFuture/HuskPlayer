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
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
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
import android.widget.Toast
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
                        // FIX: previously called NativeAudioPlayer.nativeStop()/
                        // nativeCleanup() directly here, bypassing GlobalUtils
                        // entirely. playbackJob/nativePlayer were left stale, and
                        // isPlaying stayed stuck true until the orphaned decode
                        // coroutine's own next loop iteration self-corrected.
                        // handleDeviceDisconnected() does the same native calls
                        // but synchronously corrects GlobalUtils' state first.
                        GlobalUtils.handleDeviceDisconnected()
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

        val usbManager = getSystemService(USB_SERVICE) as UsbManager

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
                    Toast.makeText(
                        applicationContext,
                        "Подключено: $deviceName",
                        Toast.LENGTH_SHORT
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
private enum class NavTab(val route: String) {
    LIBRARY(Routes.LIBRARY),
    SEARCH(Routes.SEARCH),
    SETTINGS(Routes.SETTINGS);

    companion object {
        /** Maps the current nav route (including settings sub-pages) to its tab. */
        fun fromRoute(route: String?): NavTab = when {
            route == null -> LIBRARY
            route == SEARCH.route -> SEARCH
            route.startsWith(SETTINGS.route) -> SETTINGS
            else -> LIBRARY
        }
    }
}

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

    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val activeTab = NavTab.fromRoute(backStackEntry?.destination?.route)

    var isPlayerExpanded by rememberSaveable { mutableStateOf(false) }
    val isLandscape = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }

    fun navigateToTab(tab: NavTab) {
        isPlayerExpanded = false
        navController.navigate(tab.route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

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

        val mainArea: @Composable (Modifier) -> Unit = { areaModifier ->
            MainArea(
                deviceId = deviceId,
                navController = navController,
                isPlayerExpanded = isPlayerExpanded,
                onExpand = { isPlayerExpanded = true },
                onCollapse = { isPlayerExpanded = false },
                onTrackSelected = ::onTrackSelected,
                modifier = areaModifier
            )
        }

        if (isLandscape) {
            // Альбом: навигация слева, справа — контент + мини-плеер / развёрнутый плеер
            Row(Modifier.fillMaxSize()) {
                NavigationRail {
                    Spacer(Modifier.weight(1f))
                    navItems.forEach { item ->
                        NavigationRailItem(
                            selected = activeTab == item.tab,
                            onClick = { navigateToTab(item.tab) },
                            icon = { Icon(item.icon, item.label) },
                            label = { Text(item.label) }
                        )
                    }
                    Spacer(Modifier.weight(1f))
                }
                mainArea(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .windowInsetsPadding(
                            WindowInsets.systemBars.only(
                                WindowInsetsSides.Top + WindowInsetsSides.End + WindowInsetsSides.Bottom
                            )
                        )
                )
            }
        } else {
            // Портрет: навигация снизу, всё остальное — область контента / плеера
            Column(Modifier.fillMaxSize()) {
                mainArea(
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .windowInsetsPadding(
                            WindowInsets.systemBars.only(
                                WindowInsetsSides.Top + WindowInsetsSides.Horizontal
                            )
                        )
                )
                NavigationBar(tonalElevation = 4.dp) {
                    navItems.forEach { item ->
                        NavigationBarItem(
                            selected = activeTab == item.tab,
                            onClick = { navigateToTab(item.tab) },
                            icon = { Icon(item.icon, item.label) },
                            label = { Text(item.label) }
                        )
                    }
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
}

/**
 * Область справа от рейла (альбом) / над нижней навигацией (портрет).
 * Внутри: NavHost + мини-плеер снизу. Развёрнутый плеер выезжает поверх всей этой
 * области (мини-плеер закрывает), навигация остаётся видимой.
 */
@Composable
private fun MainArea(
    deviceId: String,
    navController: NavHostController,
    isPlayerExpanded: Boolean,
    onExpand: () -> Unit,
    onCollapse: () -> Unit,
    onTrackSelected: (AudioFile) -> Unit,
    modifier: Modifier = Modifier
) {
    val currentTrack by PlayerController.currentTrack.collectAsState()

    Box(modifier.clipToBounds()) {
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f).fillMaxWidth()) {
                AppNavHost(
                    navController = navController,
                    onTrackSelected = onTrackSelected,
                    modifier = Modifier.fillMaxSize()
                )
            }
            AnimatedVisibility(
                visible = currentTrack != null,
                enter = slideInVertically { it },
                exit = slideOutVertically { it }
            ) {
                MiniPlayer(deviceId = deviceId, onExpand = onExpand)
            }
        }

        // Объявлен после AppNavHost → системная «назад» сначала сворачивает плеер
        BackHandler(enabled = isPlayerExpanded, onBack = onCollapse)

        AnimatedVisibility(
            visible = isPlayerExpanded,
            enter = slideInVertically(tween(320)) { it },
            exit = slideOutVertically(tween(260)) { it }
        ) {
            ExpandedPlayer(deviceId = deviceId, onDismiss = onCollapse)
        }
    }
}

@Composable
fun AlsaPlayerApp(modifier: Modifier = Modifier) = HuskPlayerApp()