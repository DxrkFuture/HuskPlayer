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
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LibraryMusic
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.PlayCircle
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
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.compose.composable
import androidx.navigation.compose.NavHost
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
        const val VOLUME_MIN = VolumeOverlayController.VOLUME_MIN
        const val VOLUME_MAX = VolumeOverlayController.VOLUME_MAX
    }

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

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (!GlobalUtils.isPlaying.value) return super.onKeyUp(keyCode, event)
        return when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP, KeyEvent.KEYCODE_VOLUME_DOWN -> true
            else -> super.onKeyUp(keyCode, event)
        }
    }

    override fun onResume() {
        super.onResume()
        volumeControlStream = AudioManager.STREAM_MUSIC
        VolumeOverlayController.syncFromGlobal()
    }

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {}

    private val requestManageStorageLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { checkPermissions() }

    private val requestNotificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (!isGranted) logDebug("Notification permission denied")
    }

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
                        openUsbAndPrepareNative(device)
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

    private fun openUsbAndPrepareNative(device: UsbDevice) {
        val deviceId = "usb_${device.vendorId.toString(16)}_${device.productId.toString(16)}"
        val deviceName = "${device.manufacturerName ?: "Unknown"} ${device.productName ?: "USB Device"}".trim()
        logDebug("USB audio attached: $deviceName → $deviceId")
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val db = AppDatabase.getDatabase(applicationContext)
                val current = db.appSettingsDao().getSettings()
                if (current?.deviceId != deviceId) {
                    val updated = current?.copy(deviceId = deviceId) ?: AppSettings(deviceId = deviceId)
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

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED
            ) {
                requestNotificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

        val filter = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
            addAction("com.dxrkfuture.usbhuskplayer.USB_PERMISSION")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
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

// ─── Navigation items ─────────────────────────────────────────────────────────

private data class NavItem(val route: String, val icon: ImageVector, val label: String)

private val bottomNavItems = listOf(
    NavItem(Routes.LIBRARY, Icons.Default.LibraryMusic, "Библиотека"),
    NavItem(Routes.SEARCH, Icons.Default.Search, "Поиск"),
    NavItem(Routes.PLAYER, Icons.Default.PlayCircle, "Плеер"),
    NavItem(Routes.SETTINGS, Icons.Default.Settings, "Настройки")
)

// ─── Root ─────────────────────────────────────────────────────────────────────

private enum class AppInitState { CHECKING, SETUP, READY }

@Composable
fun HuskPlayerApp() {
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }
    val scope = rememberCoroutineScope()
    val navController = rememberNavController()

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
        AppInitState.CHECKING -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        AppInitState.SETUP -> {
            SetupScreen(onComplete = {
                scope.launch {
                    val s = withContext(Dispatchers.IO) { db.appSettingsDao().getSettings() }
                    deviceId = s?.deviceId ?: ""
                    PlayerController.restoreFromDb(context)
                    initState = AppInitState.READY
                }
            })
        }
        AppInitState.READY -> MainScaffold(
            deviceId = deviceId,
            navController = navController
        )
    }
}

@Composable
private fun MainScaffold(
    deviceId: String,
    navController: androidx.navigation.NavHostController
) {
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }
    val scope = rememberCoroutineScope()

    var isPlayerExpanded by rememberSaveable { mutableStateOf(false) }
    val currentTrack by PlayerController.currentTrack.collectAsState()
    val navBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = navBackStackEntry?.destination?.route

    val config = androidx.compose.ui.platform.LocalConfiguration.current
    val isLandscape = config.screenWidthDp > config.screenHeightDp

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

    fun navigateTo(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    @Composable
    fun TabNavHost(modifier: Modifier = Modifier) {
        androidx.navigation.compose.NavHost(
            navController = navController,
            startDestination = Routes.LIBRARY,
            modifier = modifier
        ) {
            composable(Routes.LIBRARY) {
                LibraryScreen(onTrackSelected = ::onTrackSelected)
            }
            composable(Routes.SEARCH) {
                SearchScreen(onTrackSelected = ::onTrackSelected)
            }
            composable(Routes.PLAYER) {
                NowPlayingScreen(deviceId = deviceId)
            }
            composable(Routes.SETTINGS) {
                SettingsScreen(
                    onNavigatePlayer = { navController.navigate(Routes.SETTINGS_PLAYER) },
                    onNavigateContent = { navController.navigate(Routes.SETTINGS_CONTENT) },
                    onNavigateAbout = { navController.navigate(Routes.SETTINGS_ABOUT) },
                    onNavigateDebug = { navController.navigate(Routes.SETTINGS_DEBUG) }
                )
            }
            composable(Routes.SETTINGS_PLAYER) {
                PlayerAudioSettings(onBack = { navController.popBackStack() })
            }
            composable(Routes.SETTINGS_CONTENT) {
                ContentSettings(onBack = { navController.popBackStack() })
            }
            composable(Routes.SETTINGS_ABOUT) {
                AboutPage(onBack = { navController.popBackStack() })
            }
            composable(Routes.SETTINGS_DEBUG) {
                DebugSettings(onBack = { navController.popBackStack() })
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        if (isLandscape) {
            // Landscape: NavigationRail left, content + mini-player right
            Row(Modifier.fillMaxSize()) {
                NavigationRail(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ) {
                    Spacer(Modifier.height(8.dp))
                    bottomNavItems.forEach { item ->
                        val selected = currentRoute == item.route ||
                                (item.route == Routes.SETTINGS && currentRoute?.startsWith("settings") == true)
                        NavigationRailItem(
                            selected = selected,
                            onClick = { navigateTo(item.route) },
                            icon = { Icon(item.icon, contentDescription = item.label) },
                            label = { Text(item.label) },
                            colors = NavigationRailItemDefaults.colors(
                                selectedIconColor = MaterialTheme.colorScheme.primary,
                                selectedTextColor = MaterialTheme.colorScheme.primary,
                                indicatorColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                                unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        )
                    }
                }
                Box(Modifier.weight(1f).fillMaxHeight()) {
                    TabNavHost(Modifier.fillMaxSize())
                    Box(Modifier.align(Alignment.BottomCenter)) {
                        androidx.compose.animation.AnimatedVisibility(
                            visible = currentTrack != null && !isPlayerExpanded && currentRoute != Routes.PLAYER,
                            enter = slideInVertically { it } + fadeIn(),
                            exit = slideOutVertically { it } + fadeOut()
                        ) {
                            MiniPlayer(
                                deviceId = deviceId,
                                onExpand = { navigateTo(Routes.PLAYER) }
                            )
                        }
                    }
                }
            }
        } else {
            // Portrait: nav bar only in Scaffold; mini-player floats over content
            Scaffold(
                bottomBar = {
                    NavigationBar(
                        tonalElevation = 0.dp,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                    ) {
                        bottomNavItems.forEach { item ->
                            val selected = currentRoute == item.route ||
                                    (item.route == Routes.SETTINGS && currentRoute?.startsWith("settings") == true)
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTo(item.route) },
                                icon = { Icon(item.icon, contentDescription = item.label) },
                                label = { Text(item.label) },
                                alwaysShowLabel = true,
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.primary,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            )
                        }
                    }
                },
                containerColor = MaterialTheme.colorScheme.background
            ) { innerPadding ->
                Box(
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding)
                ) {
                    TabNavHost(Modifier.fillMaxSize())
                    Box(Modifier.align(Alignment.BottomCenter)) {
                        androidx.compose.animation.AnimatedVisibility(
                            visible = currentTrack != null && !isPlayerExpanded && currentRoute != Routes.PLAYER,
                            enter = slideInVertically { it } + fadeIn(),
                            exit = slideOutVertically { it } + fadeOut()
                        ) {
                            MiniPlayer(
                                deviceId = deviceId,
                                onExpand = { navigateTo(Routes.PLAYER) }
                            )
                        }
                    }
                }
            }
        }

        VolumeOverlay(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(top = 4.dp)
        )
    }

    if (isPlayerExpanded) {
        ExpandedPlayer(
            deviceId = deviceId,
            onDismiss = { isPlayerExpanded = false }
        )
    }
}

@Composable
fun AlsaPlayerApp(modifier: Modifier = Modifier) = HuskPlayerApp()