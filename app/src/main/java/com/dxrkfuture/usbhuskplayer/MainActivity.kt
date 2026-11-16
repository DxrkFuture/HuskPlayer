package com.dxrkfuture.usbhuskplayer

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Context.RECEIVER_EXPORTED
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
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
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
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
import com.dxrkfuture.usbhuskplayer.Utils.logDebug
import com.dxrkfuture.usbhuskplayer.Utils.logError
import com.dxrkfuture.usbhuskplayer.ui.theme.AlsaPlayerTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {}

    private val requestManageStorageLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { checkPermissions() }

    private var announcedDeviceId: String? = null

    private val requestNotificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { isGranted ->
        if (!isGranted) {
            logDebug("Notification permission denied")
        }
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                UsbManager.ACTION_USB_DEVICE_ATTACHED -> {
                    val dev: UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    }
                    dev?.let { handleUsbDeviceAttached(it) }
                }

                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    logDebug("USB detached — cleaning up native layer")
                    announcedDeviceId = null
                    lifecycleScope.launch(Dispatchers.IO) {
                        val wasPlaying = PlayerController.isPlaying.value
                        GlobalUtils.handleDeviceDisconnected()
                        if (wasPlaying) {
                            withContext(Dispatchers.Main) {
                                Toast.makeText(
                                    applicationContext,
                                    "USB ЦАП отключён — пауза",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                    }
                }

                UsbAudioManager.ACTION_USB_PERMISSION -> {
                    val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                    val device: UsbDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(UsbManager.EXTRA_DEVICE)
                    }
                    logDebug("USB permission: granted=$granted, device=${device?.deviceName}")

                    if (granted && device != null) {
                        val deviceId = "usb_${device.vendorId.toString(16)}_${device.productId.toString(16)}"
                        openUsbAndPrepareNative(device, showToast = true)

                        val currentTrack = PlayerController.currentTrack.value
                        if (currentTrack != null && !PlayerController.isPlaying.value) {
                            lifecycleScope.launch {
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

    private fun handleUsbDeviceAttached(device: UsbDevice, fromResume: Boolean = false) {
        val isAudio = device.deviceClass == 1 ||
                (0 until device.interfaceCount).any { device.getInterface(it).interfaceClass == 1 }

        if (!isAudio) {
            logDebug("USB attached (non-audio, skipping): ${device.deviceName}")
            return
        }

        val usbManager = getSystemService(USB_SERVICE) as UsbManager

        if (!usbManager.hasPermission(device)) {
            if (!fromResume) {
                logDebug("USB audio attached, no permission yet — requesting: ${device.deviceName}")
                UsbAudioManager.requestPermission(device, this)
            }
            return
        }

        openUsbAndPrepareNative(device, showToast = !fromResume || announcedDeviceId == null)
    }

    private fun openUsbAndPrepareNative(device: UsbDevice, showToast: Boolean = true) {
        val deviceId = "usb_${device.vendorId.toString(16)}_${device.productId.toString(16)}"
        val deviceName = "${device.manufacturerName ?: "Unknown"} ${device.productName ?: "USB Device"}".trim()

        val previousDeviceId = GlobalUtils.getCurrentDeviceId()
        val alreadyAnnounced = (announcedDeviceId == deviceId)
        if (alreadyAnnounced && GlobalUtils.selectedDeviceId.value == deviceId) {
            return
        }
        announcedDeviceId = deviceId

        GlobalUtils.updateActiveDeviceId(deviceId)
        logDebug("USB audio attached & applied: $deviceName → $deviceId")

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val db = AppDatabase.getDatabase(applicationContext)
                val current = db.appSettingsDao().getSettings()

                if (current?.deviceId != deviceId) {
                    val updated = current?.copy(deviceId = deviceId)
                        ?: AppSettings(deviceId = deviceId)
                    db.appSettingsDao().saveSettings(updated)
                    logDebug("Auto-saved USB device: $deviceName → $deviceId")
                }

                // Если сейчас играет в обычном режиме — сразу переключаемся на USB Husk Audio Core
                if (PlayerController.isPlaying.value && previousDeviceId == GlobalUtils.SYSTEM_AUDIO_DEVICE_ID) {
                    PlayerController.switchOutputDevice(deviceId, applicationContext)
                }

                if (showToast && !alreadyAnnounced) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            applicationContext,
                            "USB Husk Audio Core: $deviceName",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            } catch (e: Exception) {
                logError("openUsbAndPrepareNative: DB error", e)
            }
        }
    }

    private fun checkConnectedUsbDevices() {
        val usbManager = getSystemService(USB_SERVICE) as UsbManager
        val audioDevice = usbManager.deviceList.values.find { dev ->
            dev.deviceClass == 1 || (0 until dev.interfaceCount).any { dev.getInterface(it).interfaceClass == 1 }
        }

        if (audioDevice != null) {
            handleUsbDeviceAttached(audioDevice, fromResume = true)
        } else {
            announcedDeviceId = null
        }
    }

    override fun onResume() {
        super.onResume()
        checkConnectedUsbDevices()
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        DebugModule.getInstance().initialize(applicationContext)
        GlobalUtils.initDatabase(applicationContext)
        GlobalUtils.onPlaybackCompleted = {
            lifecycleScope.launch {
                val devId = GlobalUtils.getCurrentDeviceId() ?: ""
                PlayerController.handleTrackCompleted(devId, applicationContext)
            }
        }
        lifecycleScope.launch {
            GlobalUtils.loadSavedSettings()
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

private data class NavItem(val tab: NavTab, val icon: ImageVector, val label: String)

private val navItems = listOf(
    NavItem(NavTab.LIBRARY, Icons.Default.LibraryMusic, "Библиотека"),
    NavItem(NavTab.SEARCH, Icons.Default.Search, "Поиск"),
    NavItem(NavTab.PROCESSING, Icons.Default.GraphicEq, "Обработка"),
    NavItem(NavTab.SETTINGS, Icons.Default.Settings, "Настройки")
)

// ─── Root composable ──────────────────────────────────────────────────────────

@Composable
fun HuskPlayerApp() {
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }
    val navController = rememberNavController()
    val activeDeviceId by GlobalUtils.selectedDeviceId.collectAsState()

    var startDestination by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        startDestination = try {
            val settings = withContext(Dispatchers.IO) { db.appSettingsDao().getSettings() }
            val hasTracks = withContext(Dispatchers.IO) {
                db.audioMetadataDao().getAllAudioFilesByName().isNotEmpty()
            }
            if (settings == null || !hasTracks) {
                Routes.SETUP
            } else {
                PlayerController.restoreFromDb(context)
                Routes.MAIN
            }
        } catch (e: Exception) {
            logError("Init check error", e)
            Routes.SETUP
        }
    }

    if (startDestination == null) {
        Box(Modifier.fillMaxSize(), Alignment.Center) {
            CircularProgressIndicator()
        }
    } else {
        MainScaffold(
            navController = navController,
            startDestination = startDestination!!,
            deviceId = activeDeviceId
        )
    }
}

// ─── Main scaffold ────────────────────────────────────────────────────────────

@Composable
private fun MainScaffold(
    navController: NavHostController,
    startDestination: String,
    deviceId: String
) {
    val context = LocalContext.current
    val db = remember { AppDatabase.getDatabase(context) }
    val scope = rememberCoroutineScope()

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val activeTab = NavTab.fromRoute(currentRoute)

    val showChrome = currentRoute != null &&
            currentRoute != Routes.SETUP &&
            currentRoute != Routes.PLAYER

    val currentTrack by PlayerController.currentTrack.collectAsState()
    val isLandscape = LocalConfiguration.current.let { it.screenWidthDp > it.screenHeightDp }
    val isImeVisible = WindowInsets.ime.getBottom(LocalDensity.current) > 0

    // In landscape Search with open keyboard, hide MiniPlayer to maximize result space
    val showMiniPlayer = showChrome &&
            currentTrack != null &&
            !(isLandscape && isImeVisible && currentRoute == Routes.SEARCH)

    val bottomPadding = if (showMiniPlayer) 88.dp else 16.dp

    fun navigateToTab(tab: NavTab) {
        if (activeTab == tab) {
            // Reselecting active tab returns to its root screen (e.g. settings/player -> settings)
            if (currentRoute != tab.rootRoute) {
                navController.popBackStack(tab.rootRoute, inclusive = false)
            }
            return
        }
        navController.navigate(tab.route) {
            popUpTo(Routes.LIBRARY) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    suspend fun resolveDeviceId(): String = if (deviceId.isNotBlank()) deviceId
    else withContext(Dispatchers.IO) { db.appSettingsDao().getSettings()?.deviceId ?: "" }

    fun onPlayFromQueue(track: AudioFile, queue: List<AudioFile>) {
        scope.launch {
            try {
                val id = resolveDeviceId()
                PlayerController.playFromList(track, queue, id, context)
            } catch (e: Exception) {
                logError("Track selection error", e)
            }
        }
    }

    fun onSetupComplete() {
        scope.launch {
            PlayerController.restoreFromDb(context)
            navController.navigate(Routes.MAIN) {
                popUpTo(Routes.SETUP) { inclusive = true }
            }
        }
    }

    CompositionLocalProvider(LocalBottomContentPadding provides bottomPadding) {
        if (!showChrome) {
            // Fullscreen routes: SETUP or PLAYER
            AppNavHost(
                navController = navController,
                startDestination = startDestination,
                deviceId = deviceId,
                onSetupComplete = ::onSetupComplete,
                onPlayFromQueue = ::onPlayFromQueue,
                modifier = Modifier.fillMaxSize()
            )
        } else if (isLandscape) {
            Row(Modifier.fillMaxSize()) {
                NavigationRail(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow
                ) {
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
                MainContentOverlay(
                    deviceId = deviceId,
                    showMiniPlayer = showMiniPlayer,
                    onExpandPlayer = {
                        navController.navigate(Routes.PLAYER) { launchSingleTop = true }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .windowInsetsPadding(
                            WindowInsets.systemBars.only(
                                WindowInsetsSides.Top + WindowInsetsSides.End + WindowInsetsSides.Bottom
                            )
                        )
                        .imePadding()
                ) {
                    AppNavHost(
                        navController = navController,
                        startDestination = startDestination,
                        deviceId = deviceId,
                        onSetupComplete = ::onSetupComplete,
                        onPlayFromQueue = ::onPlayFromQueue,
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                MainContentOverlay(
                    deviceId = deviceId,
                    showMiniPlayer = showMiniPlayer,
                    onExpandPlayer = {
                        navController.navigate(Routes.PLAYER) { launchSingleTop = true }
                    },
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .windowInsetsPadding(
                            WindowInsets.systemBars.only(
                                WindowInsetsSides.Top + WindowInsetsSides.Horizontal
                            )
                        )
                ) {
                    AppNavHost(
                        navController = navController,
                        startDestination = startDestination,
                        deviceId = deviceId,
                        onSetupComplete = ::onSetupComplete,
                        onPlayFromQueue = ::onPlayFromQueue,
                        modifier = Modifier.fillMaxSize()
                    )
                }
                NavigationBar(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
                    tonalElevation = 0.dp
                ) {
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
    }
}

@Composable
private fun MainContentOverlay(
    deviceId: String,
    showMiniPlayer: Boolean,
    onExpandPlayer: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    Box(modifier.clipToBounds()) {
        content()
        AnimatedVisibility(
            visible = showMiniPlayer,
            enter = slideInVertically { it } + fadeIn(),
            exit = slideOutVertically { it } + fadeOut(),
            modifier = Modifier.align(Alignment.BottomCenter)
        ) {
            MiniPlayer(
                deviceId = deviceId,
                onExpand = onExpandPlayer,
                modifier = Modifier.padding(bottom = 4.dp)
            )
        }
    }
}

@Composable
fun AlsaPlayerApp(modifier: Modifier = Modifier) = HuskPlayerApp()