package com.movodesk.app

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.OpenableColumns
import android.provider.Settings
import android.view.KeyEvent
import android.view.Surface as AndroidSurface
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import kotlinx.coroutines.launch
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.displayCutoutPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.movodesk.data.transport.BleGattClient
import com.movodesk.data.transport.MdnsDiscoveryClient
import com.movodesk.data.transport.MovoDeskSessionClient
import com.movodesk.domain.AirMouseConfig
import com.movodesk.domain.PairedHost
import com.movodesk.domain.PairingUriParser
import com.movodesk.domain.SessionState

class MainActivity : ComponentActivity() {
    companion object {
        // Lives across full-screen overlays (Browse PC, PC Mirror, Clipboard) and config changes
        // so pressing Back always returns to the exact previous tab instead of resetting to Remote.
        val persistentNavBackStack = androidx.compose.runtime.mutableStateListOf<Int>()
    }
    private var boundService by mutableStateOf<MovoDeskService?>(null)
    private var isBound = false
    private var foregroundVolumeClickActive = false
    private var hasOverlayPermission by mutableStateOf(false)
    private var phoneStorageServer: PhoneStorageServer? = null
    internal var phoneCameraStreamer: PhoneCameraStreamer? = null
    internal var phoneMicStreamer: PhoneMicStreamer? = null
    private var pendingCameraStartArgs: Triple<String, String, Int>? = null

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val svc = boundService
        if (foregroundVolumeClickActive && svc != null && svc.isAirMouseActive) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_VOLUME_UP -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                        svc.triggerClick(com.movodesk.protocol.MouseButtonCode.LEFT)
                    }
                    return true
                }
                KeyEvent.KEYCODE_VOLUME_DOWN -> {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
                        svc.triggerClick(com.movodesk.protocol.MouseButtonCode.RIGHT)
                    }
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val binder = service as? MovoDeskService.LocalBinder ?: return
            boundService = binder.getService()
            window.decorView.postDelayed({ autoSyncClipboardIfChanged() }, 350L)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            boundService = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hasOverlayPermission = Settings.canDrawOverlays(this)

        // Enable highest adaptive refresh rate (e.g., 120Hz LTPO dynamic scaling)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                val bestMode = display?.supportedModes?.maxByOrNull { it.refreshRate }
                if (bestMode != null && bestMode.refreshRate > 60f) {
                    val lp = window.attributes
                    lp.preferredDisplayModeId = bestMode.modeId
                    window.attributes = lp
                }
            } catch (_: Exception) { }
        }

        MovoDeskService.start(this)
        bindService(Intent(this, MovoDeskService::class.java), connection, Context.BIND_AUTO_CREATE)
        isBound = true

        val mdns = MdnsDiscoveryClient(this)
        val prefs = getSharedPreferences("movodesk_ui_prefs", MODE_PRIVATE)
        val storageServer = PhoneStorageServer(this).also {
            it.start()
            phoneStorageServer = it
        }

        setContent {
            val svc = boundService
            var themeName by remember { mutableStateOf(prefs.getString("theme_name", "Volt Dark") ?: "Volt Dark") }

            val notifPermLauncher = rememberLauncherForActivityResult(
                contract = ActivityResultContracts.RequestPermission()
            ) { }
            LaunchedEffect(Unit) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            }

            MovoDeskTheme(themeName = themeName) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    if (svc == null) {
                        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text("Starting MovoDesk...", color = MovoMuted)
                        }
                        return@Surface
                    }

                    var pairedHosts by remember(svc) { mutableStateOf(svc.hostStore.listHosts()) }
                    var showOnboarding by remember { mutableStateOf(!prefs.getBoolean("onboarding_done", false)) }
                    var keepAwake by remember { mutableStateOf(prefs.getBoolean("keep_awake", true)) }
                    var autoReconnect by remember { mutableStateOf(prefs.getBoolean("auto_reconnect", true)) }
                    var pointerAccel by remember { mutableStateOf(prefs.getBoolean("pointer_accel", true)) }
                    var hapticsLevel by remember { mutableStateOf(prefs.getString("haptics_level", "Light") ?: "Light") }
                    var profileName by remember { mutableStateOf(prefs.getString("profile_name", "Balanced") ?: "Balanced") }
                    var trackpadSens by remember { mutableFloatStateOf(prefs.getFloat("trackpad_sens", 1.6f)) }
                    var scrollSpeed by remember { mutableFloatStateOf(prefs.getFloat("scroll_speed", 3.0f)) }
                    var airSens by remember { mutableFloatStateOf(prefs.getFloat("air_sens", 950f)) }
                    var airSmooth by remember { mutableFloatStateOf(prefs.getFloat("air_smooth", 0.35f)) }
                    var cursorStyle by remember { mutableStateOf(prefs.getString("cursor_style", "system") ?: "system") }
                    var volumeClickEnabled by remember { mutableStateOf(prefs.getBoolean("vol_click", false)) }
                    var floatingBubbleEnabled by remember { mutableStateOf(false) }
                    var dwellToClickEnabled by remember { mutableStateOf(prefs.getBoolean("dwell_click", false)) }
                    var clutchModeEnabled by remember { mutableStateOf(prefs.getBoolean("clutch_mode", false)) }
                    var guestSlidesOnly by remember { mutableStateOf(false) }
                    var btHidEnabled by remember { mutableStateOf(false) }

                    var useBleTransport by remember { mutableStateOf(false) }
                    var showQrScanner by remember { mutableStateOf(false) }
                    var qrError by remember { mutableStateOf<String?>(null) }

                    LaunchedEffect(volumeClickEnabled) {
                        foregroundVolumeClickActive = volumeClickEnabled
                    }

                    var airMouseEnabled by rememberSaveable { mutableStateOf(false) }
                    var showOverlayPrompt by rememberSaveable { mutableStateOf(false) }
                    var showFullFilesPage by rememberSaveable { mutableStateOf(false) }
                    var showFullMirrorPage by rememberSaveable { mutableStateOf(false) }
                    var showClipboardHistory by rememberSaveable { mutableStateOf(false) }
                    var showConnectionManager by rememberSaveable { mutableStateOf(false) }
                    var micSource by rememberSaveable { mutableStateOf(prefs.getString("mic_source", "PC") ?: "PC") }

                    val mirrorConsentLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.StartActivityForResult()
                    ) { res ->
                        val data = res.data
                        if (res.resultCode == RESULT_OK && data != null) {
                            // Ensure we have a valid browse/mirror token before streaming frames
                            svc.sessionClient.browsePc("Downloads", "")
                            PhoneMirrorService.frameSender = { bytes ->
                                svc.sessionClient.uploadMirrorFrame(bytes)
                            }
                            val intent = Intent(this@MainActivity, PhoneMirrorService::class.java).apply {
                                action = PhoneMirrorService.ACTION_START
                                putExtra(PhoneMirrorService.EXTRA_RESULT_CODE, res.resultCode)
                                putExtra(PhoneMirrorService.EXTRA_RESULT_DATA, data)
                            }
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                startForegroundService(intent)
                            } else {
                                startService(intent)
                            }
                            android.widget.Toast.makeText(this@MainActivity, "Mirroring phone screen to PC window", android.widget.Toast.LENGTH_SHORT).show()
                        } else {
                            android.widget.Toast.makeText(this@MainActivity, "Screen capture permission denied", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }

                    val speechLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.StartActivityForResult()
                    ) { res ->
                        val spoken = res.data
                            ?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)
                            ?.firstOrNull()
                        if (!spoken.isNullOrBlank()) {
                            if (svc.btHidController.isConnected) {
                                Thread { svc.btHidController.typeText(spoken) }.start()
                            } else {
                                svc.sessionClient.sendText(spoken)
                            }
                            android.widget.Toast.makeText(this@MainActivity, "Typed: $spoken", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }

                    val cameraStreamPermLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.RequestMultiplePermissions()
                    ) { perms ->
                        val camOk = perms[Manifest.permission.CAMERA] == true
                        val args = pendingCameraStartArgs
                        pendingCameraStartArgs = null
                        if (camOk && args != null) {
                            svc.sessionClient.browsePc("Downloads", "")
                            phoneCameraStreamer?.start(this@MainActivity, args.first, args.second, args.third)
                            if (perms[Manifest.permission.RECORD_AUDIO] == true) {
                                phoneMicStreamer?.start()
                            }
                        } else if (!camOk) {
                            svc.sessionClient.sendCameraStatus(false, "back", false, false, "CAMERA permission denied on phone")
                        }
                    }

                    LaunchedEffect(svc) {
                        val streamer = phoneCameraStreamer ?: PhoneCameraStreamer(
                            context = this@MainActivity,
                            onFrame = { bytes -> svc.sessionClient.uploadCameraFrame(bytes) },
                            onStatusChanged = { active, lens, torchOn, micMuted, error ->
                                svc.sessionClient.sendCameraStatus(active, lens, torchOn, micMuted, error)
                            }
                        ).also { phoneCameraStreamer = it }
                        val micStreamer = phoneMicStreamer ?: PhoneMicStreamer(
                            onPcmChunk = { pcm -> svc.sessionClient.uploadCameraAudioChunk(pcm) }
                        ).also { phoneMicStreamer = it }

                        svc.onHostPairedCallback = {
                            pairedHosts = svc.hostStore.listHosts()
                        }
                        MovoDeskService.pendingClipboardTextSender = { text ->
                            svc.sessionClient.sendClipboardText(text)
                        }
                        MovoDeskService.pendingDwellThresholdUpdater = { ms ->
                            svc.setDwellThresholdMs(ms)
                        }
                        svc.setDwellThresholdMs(prefs.getLong("dwell_ms", 800L))
                        // Keep MovoDeskService.writeTextToAndroidClipboard as the single handler so
                        // clip_delete_hash:/clip_delete: are intercepted silently and timestamps stay persisted.
                        svc.sessionClient.onHostFileReceived = { fileName, sizeBytes ->
                            svc.showFileReceivedNotification(fileName, sizeBytes)
                        }
                        svc.onAirMouseStoppedByOverlay = {
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                airMouseEnabled = false
                            }
                        }
                        svc.sessionClient.onCameraCommand = { cmd, lens, res, fps ->
                            runOnUiThread {
                                when (cmd) {
                                    "camera.start" -> {
                                        val hasCam = checkSelfPermission(Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED
                                        val hasMic = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED
                                        if (hasCam) {
                                            svc.sessionClient.browsePc("Downloads", "")
                                            streamer.start(this@MainActivity, lens, res, fps)
                                            if (hasMic) micStreamer.start()
                                        } else {
                                            pendingCameraStartArgs = Triple(lens, res, fps)
                                            cameraStreamPermLauncher.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO))
                                        }
                                    }
                                    "camera.stop" -> {
                                        streamer.stop()
                                        micStreamer.stop()
                                    }
                                    "camera.switch_lens" -> streamer.switchLens(this@MainActivity)
                                    "camera.toggle_torch" -> streamer.toggleTorch()
                                    "camera.mute_mic" -> {
                                        streamer.toggleMicMute()
                                        micStreamer.muted = streamer.micMuted
                                    }
                                }
                            }
                        }
                        svc.sessionClient.onPhoneStorageCommand = { cmd ->
                            runOnUiThread {
                                val ss = phoneStorageServer ?: return@runOnUiThread
                                if (cmd == "phone.storage.request_permission" && !ss.isPermissionGranted() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                                    try {
                                        startActivity(
                                            Intent(
                                                Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                                                Uri.parse("package:$packageName")
                                            )
                                        )
                                    } catch (_: Exception) {
                                        startActivity(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION))
                                    }
                                }
                                svc.sessionClient.sendPhoneStorageStatus(
                                    granted = ss.isPermissionGranted(),
                                    ip = ss.getLanIpv4(),
                                    port = ss.port,
                                    token = ss.token
                                )
                            }
                        }
                    }

                    DisposableEffect(keepAwake) {
                        if (keepAwake) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        } else {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                        onDispose { }
                    }

                    val filePickerLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.PickMultipleVisualMedia(maxItems = 50)
                    ) { uris: List<Uri> ->
                        if (uris.isNotEmpty()) {
                            val items = uris.mapNotNull { uri ->
                                queryFileMeta(uri)?.let { (name, size, mime) ->
                                    MovoDeskSessionClient.UploadQueueItem(
                                        fileName = name,
                                        contentType = mime,
                                        sizeBytes = size,
                                        openStream = { contentResolver.openInputStream(uri) }
                                    )
                                }
                            }
                            svc.sessionClient.queueMultipleFileUploads(items)
                        }
                    }

                    val anyFilesPickerLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.GetMultipleContents()
                    ) { uris: List<Uri> ->
                        if (uris.isNotEmpty()) {
                            val items = uris.mapNotNull { uri ->
                                queryFileMeta(uri)?.let { (name, size, mime) ->
                                    MovoDeskSessionClient.UploadQueueItem(
                                        fileName = name,
                                        contentType = mime,
                                        sizeBytes = size,
                                        openStream = { contentResolver.openInputStream(uri) }
                                    )
                                }
                            }
                            svc.sessionClient.queueMultipleFileUploads(items)
                        }
                    }

                    val btHidPermLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.RequestMultiplePermissions()
                    ) { perms ->
                        if (perms.values.all { it }) {
                            btHidEnabled = true
                            useBleTransport = false
                            svc.sessionClient.disconnect()
                            svc.bleClient.disconnect()
                            svc.btHidController.start()
                        }
                    }

                    val blePermLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.RequestMultiplePermissions()
                    ) { perms ->
                        if (perms.values.all { it }) {
                            useBleTransport = true
                            svc.sessionClient.disconnect()
                            svc.bleClient.scanAndConnect()
                        }
                    }

                    val cameraPermLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.RequestPermission()
                    ) { granted ->
                        if (granted) {
                            showQrScanner = true
                        } else {
                            qrError = "Camera permission denied. Use Advanced / Fallback below."
                        }
                    }

                    LaunchedEffect(svc.sessionClient) {
                        svc.sessionClient.onSettingsSync = { key, value ->
                            runOnUiThread {
                                when (key) {
                                    "clipboardSync" -> {
                                        prefs.edit().putBoolean("auto_sync_clipboard", value).putBoolean("pc_perm_clip", value).apply()
                                    }
                                    "autoOpenLinks" -> prefs.edit().putBoolean("auto_open_links", value).apply()
                                    "screenshot" -> prefs.edit().putBoolean("pc_perm_shot", value).apply()
                                    "recording" -> prefs.edit().putBoolean("pc_perm_rec", value).apply()
                                    "preview" -> prefs.edit().putBoolean("pc_perm_preview", value).apply()
                                    "cam_720p_30" -> if (value) prefs.edit().putString("camera_preset", "720p|30").apply()
                                    "cam_720p_60" -> if (value) prefs.edit().putString("camera_preset", "720p|60").apply()
                                    "cam_1080p_30" -> if (value) prefs.edit().putString("camera_preset", "1080p|30").apply()
                                    "fileBrowsing" -> prefs.edit().putBoolean("pc_perm_files", value).apply()
                                }
                            }
                        }
                        svc.sessionClient.onCursorStyleChanged = { style ->
                            runOnUiThread {
                                cursorStyle = style
                                prefs.edit().putString("cursor_style", style).apply()
                            }
                        }
                    }

                    // Keep mDNS running only while Activity is visible; do NOT disconnect the foreground service here!
                    DisposableEffect(Unit) {
                        mdns.start()
                        onDispose { mdns.stop() }
                    }

                    if (!showFullFilesPage && !showFullMirrorPage && !showClipboardHistory) {
                    Column(modifier = Modifier.fillMaxSize()) {
                    if (airMouseEnabled && !hasOverlayPermission) {
                        Surface(
                            color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, MaterialTheme.colorScheme.primary)
                                .clickable { openOverlaySettings(this@MainActivity) }
                                .padding(horizontal = 14.dp, vertical = 8.dp)
                        ) {
                            Text(
                                "Display Overlay is OFF — tap to enable (required to click/scroll outside MovoDesk)",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                    }
                    Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    MovoDeskShell(
                        service = svc,
                        deviceName = svc.identity.deviceName,
                        deviceId = svc.identity.deviceId,
                        sessionClient = svc.sessionClient,
                        bleClient = svc.bleClient,
                        useBleTransport = useBleTransport,
                        trackpadSens = trackpadSens,
                        scrollSpeed = scrollSpeed,
                        airSens = airSens,
                        airSmooth = airSmooth,
                        cursorStyle = cursorStyle,
                        pointerAccel = pointerAccel,
                        autoReconnect = autoReconnect,
                        keepAwake = keepAwake,
                        hapticsLevel = hapticsLevel,
                        profileName = profileName,
                        onScrollSpeedChange = { speed ->
                            scrollSpeed = speed
                            prefs.edit().putFloat("scroll_speed", speed).apply()
                        },
                        onSelectCursorStyle = { style ->
                            cursorStyle = style
                            prefs.edit().putString("cursor_style", style).apply()
                            svc.sessionClient.sendCursorStyle(style)
                        },
                        onSendFilesClick = {
                            filePickerLauncher.launch(
                                androidx.activity.result.PickVisualMediaRequest(
                                    ActivityResultContracts.PickVisualMedia.ImageAndVideo
                                )
                            )
                        },
                        onSendAnyFilesClick = {
                            anyFilesPickerLauncher.launch("*/*")
                        },
                        onOpenFullFiles = { showFullFilesPage = true },
                        onOpenFullMirror = { showFullMirrorPage = true },
                        onOpenClipboardHistory = { showClipboardHistory = true },
                        onOpenConnectionManager = { showConnectionManager = true },
                        onMirrorPhoneToPc = {
                            if (PhoneMirrorService.isRunning) {
                                PhoneMirrorService.stop(this@MainActivity)
                                android.widget.Toast.makeText(this@MainActivity, "Phone mirroring stopped", android.widget.Toast.LENGTH_SHORT).show()
                            } else {
                                val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as android.media.projection.MediaProjectionManager
                                mirrorConsentLauncher.launch(mpm.createScreenCaptureIntent())
                            }
                        },
                        micSource = micSource,
                        onSelectMicSource = { src ->
                            micSource = src
                            prefs.edit().putString("mic_source", src).apply()
                            if (src == "Phone") {
                                try {
                                    val intent = Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                        putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                        putExtra(android.speech.RecognizerIntent.EXTRA_PROMPT, "Speak to dictate into PC / TV")
                                    }
                                    speechLauncher.launch(intent)
                                } catch (_: Exception) {
                                    android.widget.Toast.makeText(this@MainActivity, "Speech recognition unavailable on this device", android.widget.Toast.LENGTH_SHORT).show()
                                }
                            } else if (src == "TV") {
                                if (svc.btHidController.isConnected) svc.btHidController.sendTvKey("voice")
                                else svc.sessionClient.sendKey("H", "press", 8)
                            } else {
                                svc.sessionClient.sendMediaAction("mic_mute")
                            }
                        },
                        externalAirMouseEnabled = airMouseEnabled,
                        onExternalAirMouseChanged = { enable ->
                            airMouseEnabled = enable
                            if (enable && !Settings.canDrawOverlays(this@MainActivity) && !prefs.getBoolean("overlay_prompt_dismissed", false)) {
                                showOverlayPrompt = true
                            }
                        },
                        onSelectProfile = { name, tp, air, smooth ->
                            profileName = name
                            trackpadSens = tp
                            airSens = air
                            airSmooth = smooth
                            prefs.edit()
                                .putString("profile_name", name)
                                .putFloat("trackpad_sens", tp)
                                .putFloat("air_sens", air)
                                .putFloat("air_smooth", smooth)
                                .apply()
                        },
                        onToggleAccel = {
                            pointerAccel = it
                            prefs.edit().putBoolean("pointer_accel", it).apply()
                        },
                        onToggleAutoReconnect = {
                            autoReconnect = it
                            prefs.edit().putBoolean("auto_reconnect", it).apply()
                        },
                        onToggleKeepAwake = {
                            keepAwake = it
                            prefs.edit().putBoolean("keep_awake", it).apply()
                        },
                        onSelectHaptics = { level ->
                            hapticsLevel = level
                            prefs.edit().putString("haptics_level", level).apply()
                        },
                        onSelectBle = {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                blePermLauncher.launch(
                                    arrayOf(
                                        Manifest.permission.BLUETOOTH_SCAN,
                                        Manifest.permission.BLUETOOTH_CONNECT
                                    )
                                )
                            } else {
                                useBleTransport = true
                                svc.sessionClient.disconnect()
                                svc.bleClient.scanAndConnect()
                            }
                        },
                        onSelectWifi = {
                            useBleTransport = false
                            btHidEnabled = false
                            svc.btHidController.stop()
                            svc.bleClient.disconnect()
                        },
                        btHidEnabled = btHidEnabled,
                        onToggleBtHid = { enable ->
                            if (enable) {
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                                    btHidPermLauncher.launch(
                                        arrayOf(
                                            Manifest.permission.BLUETOOTH_CONNECT,
                                            Manifest.permission.BLUETOOTH_ADVERTISE
                                        )
                                    )
                                } else {
                                    btHidEnabled = true
                                    useBleTransport = false
                                    svc.sessionClient.disconnect()
                                    svc.bleClient.disconnect()
                                    svc.btHidController.start()
                                }
                            } else {
                                btHidEnabled = false
                                svc.btHidController.stop()
                            }
                        },
                        volumeClickEnabled = volumeClickEnabled,
                        onToggleVolumeClick = { enable ->
                            volumeClickEnabled = enable
                            prefs.edit().putBoolean("vol_click", enable).apply()
                            svc.setVolumeClickEnabled(enable)
                        },
                        dwellToClickEnabled = dwellToClickEnabled,
                        onToggleDwellToClick = { enable ->
                            dwellToClickEnabled = enable
                            prefs.edit().putBoolean("dwell_click", enable).apply()
                            svc.setDwellToClickEnabled(enable)
                        },
                        clutchModeEnabled = clutchModeEnabled,
                        onToggleClutchMode = { enable ->
                            clutchModeEnabled = enable
                            prefs.edit().putBoolean("clutch_mode", enable).apply()
                        },
                        guestSlidesOnly = guestSlidesOnly,
                        onToggleGuestSlidesOnly = { guestSlidesOnly = it },
                        floatingBubbleEnabled = floatingBubbleEnabled,
                        onToggleFloatingBubble = { enable ->
                            if (enable && !Settings.canDrawOverlays(this@MainActivity)) {
                                startActivity(
                                    Intent(
                                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                        Uri.parse("package:$packageName")
                                    )
                                )
                                floatingBubbleEnabled = false
                            } else {
                                floatingBubbleEnabled = if (enable) svc.setFloatingBubbleEnabled(true) else {
                                    svc.setFloatingBubbleEnabled(false); false
                                }
                            }
                        },
                        onScanQrClick = {
                            qrError = null
                            cameraPermLauncher.launch(Manifest.permission.CAMERA)
                        },
                        qrError = qrError,
                        mdns = mdns,
                        pairedHosts = pairedHosts,
                        themeName = themeName,
                        onSelectTheme = { t ->
                            themeName = t
                            prefs.edit().putString("theme_name", t).apply()
                        },
                        showOnboarding = showOnboarding,
                        onDismissOnboarding = {
                            showOnboarding = false
                            prefs.edit().putBoolean("onboarding_done", true).apply()
                        },
                        onRemoveHost = { hostId ->
                            svc.hostStore.removeHost(hostId)
                            pairedHosts = svc.hostStore.listHosts()
                        },
                        onRestoreDefaults = {
                            val keepOnboarding = prefs.getBoolean("onboarding_done", true)
                            prefs.edit().clear().putBoolean("onboarding_done", keepOnboarding).apply()
                            themeName = "Volt Dark"
                            keepAwake = true
                            autoReconnect = true
                            pointerAccel = true
                            hapticsLevel = "Light"
                            profileName = "Balanced"
                            trackpadSens = 1.6f
                            scrollSpeed = 3.0f
                            airSens = 950f
                            airSmooth = 0.35f
                            cursorStyle = "system"
                            volumeClickEnabled = false
                            dwellToClickEnabled = false
                            clutchModeEnabled = false
                            guestSlidesOnly = false
                            floatingBubbleEnabled = false
                            useBleTransport = false
                            btHidEnabled = false
                            svc.btHidController.stop()
                            svc.bleClient.disconnect()
                            svc.setVolumeClickEnabled(false)
                            svc.setDwellToClickEnabled(false)
                            android.widget.Toast.makeText(this@MainActivity, "Default settings restored.", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    )
                    }
                    }
                    }

                    if (showQrScanner) {
                        BackHandler(enabled = true) { showQrScanner = false }
                        QrScannerDialog(
                            onQrScanned = { rawUri ->
                                showQrScanner = false
                                try {
                                    svc.sessionClient.connectQrPairing(PairingUriParser.parse(rawUri))
                                } catch (ex: Exception) {
                                    qrError = ex.message
                                }
                            },
                            onDismiss = { showQrScanner = false }
                        )
                    }

                    if (showFullFilesPage) {
                        BrowsePcScreen(
                            sessionClient = svc.sessionClient,
                            onSendFilesClick = {
                                filePickerLauncher.launch(
                                    androidx.activity.result.PickVisualMediaRequest(
                                        ActivityResultContracts.PickVisualMedia.ImageAndVideo
                                    )
                                )
                            },
                            onSendAnyFilesClick = { anyFilesPickerLauncher.launch("*/*") },
                            onClose = { showFullFilesPage = false }
                        )
                    }

                    if (showFullMirrorPage) {
                        PcMirrorScreen(
                            sessionClient = svc.sessionClient,
                            onClose = { showFullMirrorPage = false }
                        )
                    }

                    if (showClipboardHistory) {
                        BackHandler(enabled = true) { showClipboardHistory = false }
                        val wifiSnap by svc.sessionClient.snapshot.collectAsState()
                        val isClipConnected = wifiSnap.state == SessionState.AUTHENTICATED
                        ClipboardHistoryScreen(
                            isConnected = isClipConnected,
                            onSendTextToDesk = { txt ->
                                if (isClipConnected) {
                                    svc.sessionClient.sendClipboardText(txt)
                                    true
                                } else {
                                    false
                                }
                            },
                            onToggleAutoOpenLinks = { enabled ->
                                svc.sessionClient.sendSettingsSync("autoOpenLinks", enabled)
                            },
                            onPasteAndSend = {
                                svc.sendPhoneClipboardToTarget()
                            },
                            onClose = { showClipboardHistory = false }
                        )
                    }

                    if (showConnectionManager) {
                        BackHandler(enabled = true) { showConnectionManager = false }
                        val wifiSnap by svc.sessionClient.snapshot.collectAsState()
                        val isBleConnected by svc.bleClient.authenticated.collectAsState()
                        val isWifiConnected = wifiSnap.state == SessionState.AUTHENTICATED
                        val isHidConnected = svc.btHidController.isConnected
                        val isLiveConnected = isWifiConnected || isBleConnected || isHidConnected
                        val isConnecting = !isLiveConnected && (
                            wifiSnap.state == SessionState.CONNECTING ||
                            wifiSnap.state == SessionState.HELLO_EXCHANGED
                        )

                        when {
                            isLiveConnected -> {
                                val transport = when {
                                    isWifiConnected -> wifiSnap.lastRttMs?.let { "Wi-Fi (${it} ms)" } ?: "Wi-Fi"
                                    isBleConnected -> "BLE GATT"
                                    else -> "Bluetooth HID"
                                }
                                val shortHost = formatHostDisplayName(wifiSnap.activeHostName)
                                AlertDialog(
                                    onDismissRequest = { showConnectionManager = false },
                                    title = {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            androidx.compose.material3.Icon(
                                                ActionIcons.PcMirror,
                                                contentDescription = null,
                                                tint = androidx.compose.ui.graphics.Color(0xFF2DD4BF),
                                                modifier = Modifier.size(22.dp)
                                            )
                                            Text("Connected")
                                        }
                                    },
                                    text = {
                                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Text(shortHost, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                                            Text(
                                                "$transport • Encrypted wss://",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    },
                                    confirmButton = {
                                        Button(onClick = {
                                            showConnectionManager = false
                                            airMouseEnabled = false
                                            phoneCameraStreamer?.stop()
                                            phoneMicStreamer?.stop()
                                            ClipboardHistoryStore.resetSyncHash()
                                            svc.sessionClient.disconnect()
                                            svc.bleClient.disconnect()
                                            svc.btHidController.stop()
                                            android.widget.Toast.makeText(this@MainActivity, "Disconnected", android.widget.Toast.LENGTH_SHORT).show()
                                        }) { Text("Disconnect") }
                                    },
                                    dismissButton = {
                                        TextButton(onClick = {
                                            showConnectionManager = false
                                            airMouseEnabled = false
                                            phoneCameraStreamer?.stop()
                                            phoneMicStreamer?.stop()
                                            ClipboardHistoryStore.resetSyncHash()
                                            svc.sessionClient.disconnect()
                                            svc.bleClient.disconnect()
                                            svc.btHidController.stop()
                                            showQrScanner = true
                                        }) { Text("Switch PC") }
                                    }
                                )
                            }

                            isConnecting -> {
                                AlertDialog(
                                    onDismissRequest = { showConnectionManager = false },
                                    title = { Text("Connecting...") },
                                    text = { Text(wifiSnap.statusMessage.ifBlank { "Connecting to PC..." }) },
                                    confirmButton = {
                                        Button(onClick = {
                                            showConnectionManager = false
                                            ClipboardHistoryStore.resetSyncHash()
                                            svc.sessionClient.disconnect()
                                        }) { Text("Cancel") }
                                    },
                                    dismissButton = {
                                        TextButton(onClick = {
                                            showConnectionManager = false
                                            ClipboardHistoryStore.resetSyncHash()
                                            svc.sessionClient.disconnect()
                                            showQrScanner = true
                                        }) { Text("Scan QR") }
                                    }
                                )
                            }

                            else -> {
                                val firstSaved = pairedHosts.firstOrNull()
                                val shortSaved = firstSaved?.let { formatHostDisplayName(it.hostName) }
                                AlertDialog(
                                    onDismissRequest = { showConnectionManager = false },
                                    title = {
                                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                            androidx.compose.material3.Icon(
                                                ActionIcons.QrScan,
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.primary,
                                                modifier = Modifier.size(22.dp)
                                            )
                                            Text("Pair Windows PC")
                                        }
                                    },
                                    text = {
                                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                            Text(
                                                if (shortSaved != null) "Not connected. Reconnect to your saved PC or scan a new QR code."
                                                else "Scan the QR code displayed on MovoDesk Desktop to pair securely.",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                            if (shortSaved != null) {
                                                Surface(
                                                    shape = RoundedCornerShape(12.dp),
                                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                                                    modifier = Modifier.fillMaxWidth()
                                                ) {
                                                    Row(
                                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                                                        verticalAlignment = Alignment.CenterVertically,
                                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                                    ) {
                                                        androidx.compose.material3.Icon(
                                                            ActionIcons.PcMirror,
                                                            contentDescription = null,
                                                            tint = MaterialTheme.colorScheme.primary,
                                                            modifier = Modifier.size(18.dp)
                                                        )
                                                        Text(shortSaved, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                                                    }
                                                }
                                            }
                                        }
                                    },
                                    confirmButton = {
                                        Button(onClick = {
                                            showConnectionManager = false
                                            cameraPermLauncher.launch(Manifest.permission.CAMERA)
                                        }) { Text("Scan QR") }
                                    },
                                    dismissButton = {
                                        if (firstSaved != null) {
                                            TextButton(onClick = {
                                                showConnectionManager = false
                                                ClipboardHistoryStore.resetSyncHash()
                                                svc.sessionClient.connectPairedHost(firstSaved)
                                            }) { Text("Reconnect") }
                                        }
                                    }
                                )
                            }
                        }
                    }

                    if (showOverlayPrompt) {
                        AlertDialog(
                            onDismissRequest = {
                                showOverlayPrompt = false
                            },
                            title = { Text("Display Overlay is OFF") },
                            text = { Text("Display Over Other Apps is OFF. Without it, you won't be able to click or scroll after exiting MovoDesk—only the cursor will move.") },
                            confirmButton = {
                                Button(onClick = {
                                    showOverlayPrompt = false
                                    openOverlaySettings(this@MainActivity)
                                }) { Text("Turn On Overlay") }
                            },
                            dismissButton = {
                                TextButton(onClick = {
                                    showOverlayPrompt = false
                                    prefs.edit().putBoolean("overlay_prompt_dismissed", true).apply()
                                    android.widget.Toast.makeText(
                                        this@MainActivity,
                                        "Only cursor movement will work after exiting—click and scroll need Display Overlay.",
                                        android.widget.Toast.LENGTH_LONG
                                    ).show()
                                }) { Text("Continue Without Overlay") }
                            }
                        )
                    }
                }
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            // Post onto decorView so Android 12+ finishes granting window focus before reading primaryClip
            window.decorView.post { autoSyncClipboardIfChanged() }
        }
    }

    override fun onResume() {
        super.onResume()
        hasOverlayPermission = Settings.canDrawOverlays(this)
        window.decorView.post { autoSyncClipboardIfChanged() }
        val ss = phoneStorageServer
        val svc = boundService
        if (ss != null && svc != null) {
            svc.sessionClient.sendPhoneStorageStatus(
                granted = ss.isPermissionGranted(),
                ip = ss.getLanIpv4(),
                port = ss.port,
                token = ss.token
            )
        }
    }

    private fun autoSyncClipboardIfChanged() {
        val svc = boundService ?: return
        if (svc.autoSyncPhoneClipboard()) {
            android.widget.Toast.makeText(this, "Sent to PC clipboard", android.widget.Toast.LENGTH_SHORT).show()
        }
    }

    override fun onDestroy() {
        phoneCameraStreamer?.stop()
        phoneMicStreamer?.stop()
        phoneStorageServer?.stop()
        // Only unbind UI; MovoDeskService keeps running in background until notification Disconnect or swipe-away.
        if (isBound) {
            unbindService(connection)
            isBound = false
        }
        super.onDestroy()
    }

    private fun queryFileMeta(uri: Uri): Triple<String, Long, String>? {
        val mime = contentResolver.getType(uri) ?: "application/octet-stream"
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val name = c.getString(0) ?: "upload.bin"
                val size = if (!c.isNull(1)) c.getLong(1) else 0L
                return Triple(name, size, mime)
            }
        }
        return null
    }
}

@Composable
private fun MovoDeskShell(
    service: MovoDeskService,
    deviceName: String,
    deviceId: String,
    sessionClient: MovoDeskSessionClient,
    bleClient: BleGattClient,
    useBleTransport: Boolean,
    trackpadSens: Float,
    scrollSpeed: Float,
    airSens: Float,
    airSmooth: Float,
    cursorStyle: String,
    pointerAccel: Boolean,
    autoReconnect: Boolean,
    keepAwake: Boolean,
    hapticsLevel: String,
    profileName: String,
    onScrollSpeedChange: (Float) -> Unit,
    onSelectCursorStyle: (String) -> Unit,
    onSendFilesClick: () -> Unit,
    onSendAnyFilesClick: () -> Unit = {},
    onOpenFullFiles: () -> Unit = {},
    onOpenFullMirror: () -> Unit = {},
    onOpenClipboardHistory: () -> Unit = {},
    onOpenConnectionManager: () -> Unit = {},
    onMirrorPhoneToPc: () -> Unit = {},
    micSource: String = "PC",
    onSelectMicSource: (String) -> Unit = {},
    externalAirMouseEnabled: Boolean = false,
    onExternalAirMouseChanged: (Boolean) -> Unit = {},
    onSelectProfile: (String, Float, Float, Float) -> Unit,
    onToggleAccel: (Boolean) -> Unit,
    onToggleAutoReconnect: (Boolean) -> Unit,
    onToggleKeepAwake: (Boolean) -> Unit,
    onSelectHaptics: (String) -> Unit,
    onSelectBle: () -> Unit,
    onSelectWifi: () -> Unit,
    btHidEnabled: Boolean,
    onToggleBtHid: (Boolean) -> Unit,
    volumeClickEnabled: Boolean,
    onToggleVolumeClick: (Boolean) -> Unit,
    dwellToClickEnabled: Boolean,
    onToggleDwellToClick: (Boolean) -> Unit,
    clutchModeEnabled: Boolean,
    onToggleClutchMode: (Boolean) -> Unit,
    guestSlidesOnly: Boolean,
    onToggleGuestSlidesOnly: (Boolean) -> Unit,
    floatingBubbleEnabled: Boolean,
    onToggleFloatingBubble: (Boolean) -> Unit,
    onScanQrClick: () -> Unit,
    qrError: String?,
    mdns: MdnsDiscoveryClient,
    pairedHosts: List<PairedHost>,
    themeName: String,
    onSelectTheme: (String) -> Unit,
    showOnboarding: Boolean,
    onDismissOnboarding: () -> Unit,
    onRemoveHost: (String) -> Unit,
    onRestoreDefaults: () -> Unit = {}
) {
    val snapshot by sessionClient.snapshot.collectAsState()
    val bleStatus by bleClient.status.collectAsState()
    val btHidStatus by service.btHidController.status.collectAsState()
    val context = LocalContext.current
    val navItems = listOf(
        "Remote" to NavIcons.Remote,
        "Pad" to NavIcons.Trackpad,
        "Air" to NavIcons.AirMouse,
        "Keys" to NavIcons.Keyboard,
        "Game" to NavIcons.Gamepad,
        "Set" to NavIcons.Settings
    )
    val initialTab = if (pairedHosts.isEmpty()) 5 else 0
    val navBackStack = remember { MainActivity.persistentNavBackStack.also { if (it.isEmpty()) it.add(initialTab) } }
    val selectedTab = navBackStack.lastOrNull() ?: initialTab
    val navigateToTab: (Int) -> Unit = { target ->
        if (target != selectedTab) {
            navBackStack.add(target)
            if (navBackStack.size > 32) navBackStack.removeAt(0)
        }
    }
    BackHandler(enabled = !guestSlidesOnly && navBackStack.size > 1) {
        navBackStack.removeAt(navBackStack.lastIndex)
    }
    var airMouseEnabled by remember { mutableStateOf(externalAirMouseEnabled) }
    LaunchedEffect(externalAirMouseEnabled) {
        airMouseEnabled = externalAirMouseEnabled
    }

    val isConnected = snapshot.state == SessionState.AUTHENTICATED
    val btHidConnected by service.btHidController.isConnectedFlow.collectAsState()
    val isAnyConnected = isConnected || btHidConnected
    val currentOrientation = androidx.compose.ui.platform.LocalConfiguration.current.orientation

    LaunchedEffect(sessionClient) {
        var lastToastMsg = ""
        var lastToastAt = 0L
        sessionClient.onClipboardResult = { result ->
            val msg = com.movodesk.domain.ClipboardValidation.formatResultMessage(result)
            val now = android.os.SystemClock.elapsedRealtime()
            // Deduplicate identical failure/status messages within 3.5s so failed sends never spam
            if (msg != lastToastMsg || now - lastToastAt > 3500L) {
                lastToastMsg = msg
                lastToastAt = now
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
                }
            }
        }
        // Removed duplicate onClipboardAck toast (it fired right after onClipboardResult with the exact same text)
        sessionClient.onClipboardAck = null
    }

    // Push current cursor style only once when a session connects (never echo remote changes)
    LaunchedEffect(isConnected) {
        if (isConnected) {
            sessionClient.sendCursorStyle(cursorStyle)
        }
    }

    val rotationDegrees = remember(context, currentOrientation) {
        @Suppress("DEPRECATION")
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        when (wm.defaultDisplay.rotation) {
            AndroidSurface.ROTATION_90 -> 90
            AndroidSurface.ROTATION_180 -> 180
            AndroidSurface.ROTATION_270 -> 270
            else -> 0
        }
    }

    // Drive Air Mouse inside MovoDeskService across Wi-Fi OR BT HID on every tab except Trackpad.
    LaunchedEffect(isAnyConnected, airMouseEnabled, selectedTab, airSens, airSmooth, pointerAccel, rotationDegrees) {
        val active = isAnyConnected && airMouseEnabled && selectedTab != 1
        service.updateAirMouseState(
            active = active,
            config = AirMouseConfig(
                sensitivity = airSens,
                baseSmoothingAlpha = airSmooth,
                curveExponent = if (pointerAccel) 1.38f else 1.0f,
                rotationDegrees = rotationDegrees
            ),
            resetCalibration = false
        )
    }

    val isLandscape = currentOrientation == Configuration.ORIENTATION_LANDSCAPE
    var railCollapsed by remember { mutableStateOf(false) }

    // True Full-Screen Immersive Sticky Mode in Landscape (hides status bar & navigation bar)
    LaunchedEffect(isLandscape) {
        val act = context as? ComponentActivity ?: return@LaunchedEffect
        val controller = androidx.core.view.WindowCompat.getInsetsController(act.window, act.window.decorView)
        if (isLandscape) {
            controller.systemBarsBehavior =
                androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        }
    }

    val statusDotColor = when {
        snapshot.isRecording -> MovoDanger
        snapshot.isPreviewActive -> MovoPrimary
        isConnected -> MovoPrimary
        useBleTransport -> MovoSecondary
        else -> MovoMuted
    }

    val activeTabContent: @Composable (Modifier) -> Unit = { mod ->
        Box(modifier = mod) {
            when (if (guestSlidesOnly) 0 else selectedTab) {
                0 -> RemoteScreen(
                    sessionClient = sessionClient,
                    onSendFilesClick = onSendFilesClick,
                    btHidConnected = btHidConnected,
                    onSendBtHidTvKey = { keyName -> service.btHidController.sendTvKey(keyName) }
                )
                1 -> TrackpadScreen(
                    sessionClient = sessionClient,
                    sensitivity = trackpadSens,
                    scrollSpeed = scrollSpeed,
                    airMouseEnabled = airMouseEnabled,
                    onToggleAirMouse = {
                        val next = !airMouseEnabled
                        airMouseEnabled = next
                        onExternalAirMouseChanged(next)
                        if (next) {
                            service.airProcessor.resetCalibration()
                            navigateToTab(2)
                        }
                    }
                )
                2 -> AirMouseScreen(
                    sessionClient = sessionClient,
                    airMouseEnabled = airMouseEnabled,
                    isConnected = isAnyConnected,
                    sensorAvailable = service.isAirSensorAvailable,
                    sensorName = service.airSensorName,
                    scrollSpeed = scrollSpeed,
                    onToggleAirMouse = {
                        val next = !airMouseEnabled
                        airMouseEnabled = next
                        onExternalAirMouseChanged(next)
                        if (airMouseEnabled) service.airProcessor.resetCalibration()
                    },
                    onRecenter = { service.airProcessor.recenter() },
                    onCalibrateBias = { service.airProcessor.resetCalibration() },
                    floatingBubbleEnabled = floatingBubbleEnabled,
                    onToggleFloatingBubble = onToggleFloatingBubble
                )
                3 -> KeyboardPanel(sessionClient)
                4 -> GamepadScreen(
                    sessionClient = sessionClient,
                    btHidConnected = btHidConnected,
                    btHidController = service.btHidController,
                    gyroAimEnabled = airMouseEnabled,
                    onToggleGyroAim = { enable ->
                        airMouseEnabled = enable
                        if (enable) service.airProcessor.resetCalibration()
                    }
                )
                5 -> SettingsConnectScreen(
                    deviceName = deviceName,
                    deviceId = deviceId,
                    sessionClient = sessionClient,
                    bleStatus = bleStatus,
                    useBleTransport = useBleTransport,
                    profileName = profileName,
                    scrollSpeed = scrollSpeed,
                    cursorStyle = cursorStyle,
                    airMouseEnabled = airMouseEnabled,
                    onToggleAirMouse = {
                        airMouseEnabled = it
                        if (it) service.airProcessor.resetCalibration()
                    },
                    onScrollSpeedChange = onScrollSpeedChange,
                    onSelectCursorStyle = onSelectCursorStyle,
                    onSendFilesClick = onSendFilesClick,
                    onSendAnyFilesClick = onSendAnyFilesClick,
                    onOpenFullFiles = onOpenFullFiles,
                    onOpenFullMirror = onOpenFullMirror,
                    onMirrorPhoneToPc = onMirrorPhoneToPc,
                    micSource = micSource,
                    onSelectMicSource = onSelectMicSource,
                    pointerAccel = pointerAccel,
                    autoReconnect = autoReconnect,
                    keepAwake = keepAwake,
                    hapticsLevel = hapticsLevel,
                    onSelectProfile = onSelectProfile,
                    onToggleAccel = onToggleAccel,
                    onToggleAutoReconnect = onToggleAutoReconnect,
                    onToggleKeepAwake = onToggleKeepAwake,
                    onSelectHaptics = onSelectHaptics,
                    onSelectBle = onSelectBle,
                    onSelectWifi = onSelectWifi,
                    btHidEnabled = btHidEnabled,
                    btHidStatus = btHidStatus,
                    onToggleBtHid = onToggleBtHid,
                    volumeClickEnabled = volumeClickEnabled,
                    onToggleVolumeClick = onToggleVolumeClick,
                    dwellToClickEnabled = dwellToClickEnabled,
                    onToggleDwellToClick = onToggleDwellToClick,
                    clutchModeEnabled = clutchModeEnabled,
                    onToggleClutchMode = onToggleClutchMode,
                    guestSlidesOnly = guestSlidesOnly,
                    onToggleGuestSlidesOnly = onToggleGuestSlidesOnly,
                    floatingBubbleEnabled = floatingBubbleEnabled,
                    onToggleFloatingBubble = onToggleFloatingBubble,
                    onScanQrClick = onScanQrClick,
                    qrError = qrError,
                    mdns = mdns,
                    pairedHosts = pairedHosts,
                    themeName = themeName,
                    onSelectTheme = onSelectTheme,
                    showOnboarding = showOnboarding,
                    onDismissOnboarding = onDismissOnboarding,
                    onRemoveHost = onRemoveHost,
                    onRestoreDefaults = onRestoreDefaults
                )
            }
        }
    }

    if (isLandscape) {
        // Landscape: Hide tall top/bottom bars -> slim collapsible left-edge icon Navigation Rail
        // gives ~90%+ of screen height directly to the active control surface.
        Row(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .statusBarsPadding()
                .navigationBarsPadding()
                .displayCutoutPadding()
        ) {
            if (railCollapsed) {
                Box(
                    modifier = Modifier
                        .fillMaxHeight()
                        .width(26.dp)
                        .background(MovoSurface)
                        .clickable { railCollapsed = false },
                    contentAlignment = Alignment.Center
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Box(modifier = Modifier.size(7.dp).clip(CircleShape).background(statusDotColor))
                        Icon(RemoteIcons.ChevronRight, contentDescription = "Expand nav", tint = MovoSecondary, modifier = Modifier.size(16.dp))
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .width(48.dp)
                        .background(MovoSurface)
                        .padding(vertical = 6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.SpaceBetween
                ) {
                    // Top status dot + RTT tap shortcut to Settings
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .clickable { navigateToTab(5) },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(modifier = Modifier.size(9.dp).clip(CircleShape).background(statusDotColor))
                    }

                    // Icon-only tab rail
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        navItems.forEachIndexed { idx, (label, icon) ->
                            val selected = selectedTab == idx
                            Box(
                                modifier = Modifier
                                    .size(38.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(
                                        if (selected) MovoGlassActive.copy(alpha = 0.24f)
                                        else androidx.compose.ui.graphics.Color.Transparent
                                    )
                                    .clickable { navigateToTab(idx) },
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = label,
                                    tint = if (selected) MovoPrimary else MovoMuted,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }

                    // Collapse rail button
                    Box(
                        modifier = Modifier
                            .size(30.dp)
                            .clip(CircleShape)
                            .clickable { railCollapsed = true },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(RemoteIcons.ChevronLeft, contentDescription = "Collapse nav", tint = MovoMuted, modifier = Modifier.size(16.dp))
                    }
                }
            }

            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                activeTabContent(Modifier.fillMaxSize())
                snapshot.warningCode?.let { code ->
                    Surface(
                        color = MaterialTheme.colorScheme.errorContainer,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 6.dp)
                            .clickable { sessionClient.clearWarning() }
                    ) {
                        Text(
                            text = if (code == "UIPI_BLOCKED") "UIPI blocked (elevated window) • tap to dismiss" else "${snapshot.statusMessage} • tap",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                        )
                    }
                }
            }
        }
    } else {
        Scaffold(
        topBar = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.background)
                    .statusBarsPadding()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("MovoDesk", fontWeight = FontWeight.Bold, fontSize = 18.sp, color = MaterialTheme.colorScheme.onBackground)

                    val dotColor = statusDotColor
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        var showDisconnectInfoDialog by remember { mutableStateOf(false) }
                        if (isAnyConnected) {
                            val pulseTransition = androidx.compose.animation.core.rememberInfiniteTransition(label = "disconnectPulse")
                            val glowAlpha by pulseTransition.animateFloat(
                                initialValue = 0.22f,
                                targetValue = 0.85f,
                                animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                                    animation = androidx.compose.animation.core.tween(durationMillis = 1050),
                                    repeatMode = androidx.compose.animation.core.RepeatMode.Reverse
                                ),
                                label = "glowAlpha"
                            )
                            val haloScale by pulseTransition.animateFloat(
                                initialValue = 0.92f,
                                targetValue = 1.18f,
                                animationSpec = androidx.compose.animation.core.infiniteRepeatable(
                                    animation = androidx.compose.animation.core.tween(durationMillis = 1050),
                                    repeatMode = androidx.compose.animation.core.RepeatMode.Reverse
                                ),
                                label = "haloScale"
                            )
                            Box(
                                modifier = Modifier
                                    .size(34.dp)
                                    .clickable { showDisconnectInfoDialog = true },
                                contentAlignment = Alignment.Center
                            ) {
                                // Subtle pulsing amber glow halo
                                androidx.compose.foundation.Canvas(modifier = Modifier.size(34.dp)) {
                                    drawCircle(
                                        color = androidx.compose.ui.graphics.Color(0xFFF59E0B).copy(alpha = glowAlpha * 0.35f),
                                        radius = (size.minDimension / 2f) * haloScale
                                    )
                                    drawCircle(
                                        color = androidx.compose.ui.graphics.Color(0xFF2B1B05),
                                        radius = size.minDimension * 0.44f
                                    )
                                    drawCircle(
                                        color = androidx.compose.ui.graphics.Color(0xFFFBBF24).copy(alpha = 0.55f + glowAlpha * 0.45f),
                                        radius = size.minDimension * 0.44f,
                                        style = androidx.compose.ui.graphics.drawscope.Stroke(width = 1.6.dp.toPx())
                                    )
                                    // Crisp modern vector info dot + stem
                                    val cx = size.width / 2f
                                    val cy = size.height / 2f
                                    drawCircle(
                                        color = androidx.compose.ui.graphics.Color(0xFFFCD34D),
                                        radius = 1.7.dp.toPx(),
                                        center = androidx.compose.ui.geometry.Offset(cx, cy - 4.8.dp.toPx())
                                    )
                                    drawLine(
                                        color = androidx.compose.ui.graphics.Color(0xFFFCD34D),
                                        start = androidx.compose.ui.geometry.Offset(cx, cy - 0.8.dp.toPx()),
                                        end = androidx.compose.ui.geometry.Offset(cx, cy + 5.8.dp.toPx()),
                                        strokeWidth = 2.6.dp.toPx(),
                                        cap = androidx.compose.ui.graphics.StrokeCap.Round
                                    )
                                }
                            }
                        }
                        if (showDisconnectInfoDialog) {
                            AlertDialog(
                                onDismissRequest = { showDisconnectInfoDialog = false },
                                title = { Text("Session Active", fontWeight = FontWeight.Bold) },
                                text = {
                                    Text("Don't forget to disconnect when you're done — otherwise your PC remains accessible.")
                                },
                                confirmButton = {
                                    Button(onClick = {
                                        showDisconnectInfoDialog = false
                                        airMouseEnabled = false
                                        ClipboardHistoryStore.resetSyncHash()
                                        sessionClient.disconnect()
                                        bleClient.disconnect()
                                        service.btHidController.stop()
                                        android.widget.Toast.makeText(context, "Disconnected", android.widget.Toast.LENGTH_SHORT).show()
                                    }) {
                                        Text("Disconnect")
                                    }
                                },
                                dismissButton = {
                                    TextButton(onClick = { showDisconnectInfoDialog = false }) {
                                        Text("OK")
                                    }
                                }
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.surfaceVariant)
                                .clickable { onOpenClipboardHistory() },
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = RemoteIcons.Clipboard,
                                contentDescription = "Clipboard History",
                                tint = MovoSecondary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        if (isAnyConnected) {
                            Surface(
                                color = androidx.compose.ui.graphics.Color(0x2AEF4444),
                                shape = CircleShape,
                                modifier = Modifier
                                    .size(34.dp)
                                    .clickable {
                                        airMouseEnabled = false
                                        ClipboardHistoryStore.resetSyncHash()
                                        sessionClient.disconnect()
                                        bleClient.disconnect()
                                        service.btHidController.stop()
                                        android.widget.Toast.makeText(context, "Disconnected", android.widget.Toast.LENGTH_SHORT).show()
                                    }
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        ActionIcons.Disconnect,
                                        contentDescription = "Disconnect",
                                        tint = androidx.compose.ui.graphics.Color(0xFFF87171),
                                        modifier = Modifier.size(17.dp)
                                    )
                                }
                            }
                        }
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            shape = RoundedCornerShape(20.dp),
                            modifier = Modifier.clickable { onOpenConnectionManager() }
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Box(modifier = Modifier.size(8.dp).clip(CircleShape).background(dotColor))
                                Text(
                                    text = when {
                                        snapshot.isRecording -> "REC"
                                        snapshot.isPreviewActive -> "LIVE"
                                        useBleTransport -> "BLE"
                                        isConnected -> snapshot.lastRttMs?.let { "Wi-Fi • ${it}ms" } ?: "Connected"
                                        else -> "Pair PC"
                                    },
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }

                val localView = androidx.compose.ui.platform.LocalView.current
                fun triggerPulse(pattern: LongArray? = null, durationMs: Long = 55L) {
                    try {
                        val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? android.os.VibratorManager)?.defaultVibrator
                        } else {
                            @Suppress("DEPRECATION")
                            context.getSystemService(Context.VIBRATOR_SERVICE) as? android.os.Vibrator
                        }
                        if (vib != null && vib.hasVibrator()) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                val attrs = android.os.VibrationAttributes.Builder()
                                    .setUsage(android.os.VibrationAttributes.USAGE_NOTIFICATION)
                                    .build()
                                val effect = if (pattern != null) {
                                    android.os.VibrationEffect.createWaveform(pattern, -1)
                                } else {
                                    android.os.VibrationEffect.createOneShot(durationMs, 255)
                                }
                                vib.vibrate(effect, attrs)
                            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                val effect = if (pattern != null) {
                                    android.os.VibrationEffect.createWaveform(pattern, -1)
                                } else {
                                    android.os.VibrationEffect.createOneShot(durationMs, 255)
                                }
                                vib.vibrate(effect)
                            } else {
                                @Suppress("DEPRECATION")
                                vib.vibrate(durationMs)
                            }
                        } else {
                            localView.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                        }
                    } catch (_: Exception) {
                        localView.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    }
                }

                // Haptic feedback on connect/disconnect and Air Mouse state changes
                val prevConnected = remember { mutableStateOf(isAnyConnected) }
                LaunchedEffect(isAnyConnected) {
                    if (prevConnected.value != isAnyConnected) {
                        prevConnected.value = isAnyConnected
                        if (isAnyConnected) triggerPulse(durationMs = 60L)
                        else triggerPulse(pattern = longArrayOf(0, 50, 70, 70))
                    }
                }
                val prevAir = remember { mutableStateOf(airMouseEnabled) }
                LaunchedEffect(airMouseEnabled) {
                    if (prevAir.value != airMouseEnabled) {
                        prevAir.value = airMouseEnabled
                        triggerPulse(durationMs = 45L)
                    }
                }

                // Clear pairing approval hint after QR scan / SAS handshake
                if (snapshot.state == SessionState.PAIRING_PENDING || snapshot.statusMessage.contains("approval", ignoreCase = true)) {
                    Surface(
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(0.5.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.6f))
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            androidx.compose.material3.CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Accept on your PC to continue pairing",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }

                // Nearby Share-style live upload progress card (auto-hides on completion + pops success dialog)
                var uploadSuccessMessage by remember { mutableStateOf<String?>(null) }
                val wasUploading = remember { mutableStateOf(false) }
                LaunchedEffect(snapshot.uploadProgress, snapshot.fileTransferStatus) {
                    val active = snapshot.uploadProgress != null
                    if (wasUploading.value && !active) {
                        val msg = snapshot.fileTransferStatus.orEmpty()
                        if (msg.contains("Saved", ignoreCase = true) || msg.contains("Sent", ignoreCase = true) || msg.contains("complete", ignoreCase = true)) {
                            uploadSuccessMessage = msg
                            triggerPulse(durationMs = 65L)
                        }
                    }
                    wasUploading.value = active
                }

                snapshot.uploadProgress?.let { frac ->
                    val pct = (frac.coerceIn(0f, 1f) * 100).toInt()
                    val label = snapshot.fileTransferStatus ?: "Sending file..."
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp)
                            .border(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f), RoundedCornerShape(18.dp))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            // Nearby Share circular progress ring with live %
                            Box(contentAlignment = Alignment.Center, modifier = Modifier.size(44.dp)) {
                                androidx.compose.material3.CircularProgressIndicator(
                                    progress = { frac.coerceIn(0f, 1f) },
                                    modifier = Modifier.size(44.dp),
                                    strokeWidth = 3.5.dp,
                                    color = MaterialTheme.colorScheme.primary,
                                    trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                )
                                Text(
                                    text = "$pct%",
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                                Text(
                                    text = label,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1
                                )
                                androidx.compose.material3.LinearProgressIndicator(
                                    progress = { frac.coerceIn(0f, 1f) },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(4.dp)
                                        .clip(RoundedCornerShape(2.dp)),
                                    color = MaterialTheme.colorScheme.primary,
                                    trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                )
                            }
                        }
                    }
                }

                uploadSuccessMessage?.let { doneMsg ->
                    AlertDialog(
                        onDismissRequest = { uploadSuccessMessage = null },
                        title = { Text("Sent Successfully", fontWeight = FontWeight.Bold) },
                        text = { Text(doneMsg) },
                        confirmButton = {
                            Button(onClick = { uploadSuccessMessage = null }) {
                                Text("OK")
                            }
                        }
                    )
                }

                snapshot.warningCode?.let { code ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.errorContainer)
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (code == "UIPI_BLOCKED")
                                "Active Windows app is elevated (UIPI blocked)"
                            else
                                snapshot.statusMessage,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { sessionClient.clearWarning() }) { Text("OK") }
                    }
                }
            }
        },
        bottomBar = {
            if (guestSlidesOnly) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        color = MovoSurface,
                        shape = RoundedCornerShape(28.dp),
                        modifier = Modifier.border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(28.dp))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text("Slides-Only Guest Mode", fontSize = 12.sp, color = MovoMuted)
                            Button(onClick = { onToggleGuestSlidesOnly(false) }) { Text("Unlock", fontSize = 12.sp) }
                        }
                    }
                }
            } else {
                // Floating glass pill bottom navigation bar (zero clipping, single-line labels)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Surface(
                        color = MovoSurface,
                        shape = RoundedCornerShape(28.dp),
                        tonalElevation = 6.dp,
                        shadowElevation = 10.dp,
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(28.dp))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 6.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceEvenly,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            navItems.forEachIndexed { idx, (label, icon) ->
                                val selected = selectedTab == idx
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(22.dp))
                                        .background(
                                            if (selected) MovoGlassActive.copy(alpha = 0.22f)
                                            else androidx.compose.ui.graphics.Color.Transparent
                                        )
                                        .clickable { navigateToTab(idx) }
                                        .padding(vertical = 8.dp, horizontal = 2.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(2.dp)
                                    ) {
                                        Icon(
                                            imageVector = icon,
                                            contentDescription = label,
                                            tint = if (selected) MovoPrimary else MovoMuted,
                                            modifier = Modifier.size(20.dp)
                                        )
                                        Text(
                                            text = label,
                                            fontSize = 10.sp,
                                            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                            color = if (selected) MovoPrimary else MovoMuted,
                                            maxLines = 1,
                                            softWrap = false
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        activeTabContent(Modifier.padding(innerPadding).fillMaxSize())
    }
    }
}

@Composable
private fun SettingsConnectScreen(
    deviceName: String,
    deviceId: String,
    sessionClient: MovoDeskSessionClient,
    bleStatus: String,
    useBleTransport: Boolean,
    profileName: String,
    scrollSpeed: Float,
    cursorStyle: String,
    airMouseEnabled: Boolean,
    onToggleAirMouse: (Boolean) -> Unit,
    onScrollSpeedChange: (Float) -> Unit,
    onSelectCursorStyle: (String) -> Unit,
    onSendFilesClick: () -> Unit,
    onSendAnyFilesClick: () -> Unit = {},
    onOpenFullFiles: () -> Unit = {},
    onOpenFullMirror: () -> Unit = {},
    onOpenClipboardHistory: () -> Unit = {},
    onOpenConnectionManager: () -> Unit = {},
    onMirrorPhoneToPc: () -> Unit = {},
    micSource: String = "PC",
    onSelectMicSource: (String) -> Unit = {},
    externalAirMouseEnabled: Boolean = false,
    onExternalAirMouseChanged: (Boolean) -> Unit = {},
    pointerAccel: Boolean,
    autoReconnect: Boolean,
    keepAwake: Boolean,
    hapticsLevel: String,
    onSelectProfile: (String, Float, Float, Float) -> Unit,
    onToggleAccel: (Boolean) -> Unit,
    onToggleAutoReconnect: (Boolean) -> Unit,
    onToggleKeepAwake: (Boolean) -> Unit,
    onSelectHaptics: (String) -> Unit,
    onSelectBle: () -> Unit,
    onSelectWifi: () -> Unit,
    btHidEnabled: Boolean,
    btHidStatus: String,
    onToggleBtHid: (Boolean) -> Unit,
    volumeClickEnabled: Boolean,
    onToggleVolumeClick: (Boolean) -> Unit,
    dwellToClickEnabled: Boolean,
    onToggleDwellToClick: (Boolean) -> Unit,
    clutchModeEnabled: Boolean,
    onToggleClutchMode: (Boolean) -> Unit,
    guestSlidesOnly: Boolean,
    onToggleGuestSlidesOnly: (Boolean) -> Unit,
    floatingBubbleEnabled: Boolean,
    onToggleFloatingBubble: (Boolean) -> Unit,
    onScanQrClick: () -> Unit,
    qrError: String?,
    mdns: MdnsDiscoveryClient,
    pairedHosts: List<PairedHost>,
    themeName: String,
    onSelectTheme: (String) -> Unit,
    showOnboarding: Boolean,
    onDismissOnboarding: () -> Unit,
    onRemoveHost: (String) -> Unit,
    onRestoreDefaults: () -> Unit = {}
) {
    val snapshot by sessionClient.snapshot.collectAsState()
    val discovered by mdns.hosts.collectAsState()
    var showAdvanced by remember { mutableStateOf(false) }
    var showRestoreConfirm by remember { mutableStateOf(false) }
    var qrUriInput by remember { mutableStateOf("") }
    var manualEndpoint by remember { mutableStateOf("") }
    var localError by remember { mutableStateOf<String?>(null) }
    var pairTargetEndpoint by remember { mutableStateOf<String?>(null) }

    val settingsScrollState = rememberScrollState()
    var savedMainScroll by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    var openSection by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(openSection) {
        if (openSection != null) {
            settingsScrollState.scrollTo(0)
        } else {
            settingsScrollState.scrollTo(savedMainScroll)
        }
    }
    LaunchedEffect(airMouseEnabled) {
        if (!airMouseEnabled && dwellToClickEnabled) {
            onToggleDwellToClick(false)
        } else if (airMouseEnabled && !dwellToClickEnabled) {
            onToggleDwellToClick(true)
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(settingsScrollState)
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (showOnboarding) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Local & Private", fontWeight = FontWeight.SemiBold)
                    Text("Same Wi-Fi network required for pairing. No cloud account or remote server.", style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = onDismissOnboarding) { Text("Got it") }
                }
            }
        }

        // Hero QR Scan + Open Disconnect / Reconnect
        val isSettingsConnected = snapshot.state == SessionState.AUTHENTICATED
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                modifier = Modifier.weight(1.35f).height(54.dp),
                shape = RoundedCornerShape(16.dp),
                onClick = onScanQrClick
            ) {
                androidx.compose.material3.Icon(
                    ActionIcons.QrScan,
                    contentDescription = null,
                    modifier = Modifier.size(19.dp)
                )
                androidx.compose.foundation.layout.Spacer(Modifier.size(8.dp))
                Text("Scan QR", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
            }
            if (isSettingsConnected) {
                OutlinedButton(
                    modifier = Modifier.weight(1.1f).height(54.dp),
                    shape = RoundedCornerShape(16.dp),
                    border = androidx.compose.foundation.BorderStroke(1.dp, androidx.compose.ui.graphics.Color(0x88EF4444)),
                    onClick = {
                        ClipboardHistoryStore.resetSyncHash()
                        sessionClient.disconnect()
                    }
                ) {
                    androidx.compose.material3.Icon(
                        ActionIcons.Disconnect,
                        contentDescription = null,
                        tint = androidx.compose.ui.graphics.Color(0xFFF87171),
                        modifier = Modifier.size(17.dp)
                    )
                    androidx.compose.foundation.layout.Spacer(Modifier.size(6.dp))
                    Text("Disconnect", fontSize = 13.sp, color = androidx.compose.ui.graphics.Color(0xFFF87171))
                }
            } else {
                OutlinedButton(
                    modifier = Modifier.weight(1.1f).height(54.dp),
                    shape = RoundedCornerShape(16.dp),
                    enabled = pairedHosts.isNotEmpty(),
                    onClick = { pairedHosts.firstOrNull()?.let { sessionClient.connectPairedHost(it) } }
                ) {
                    androidx.compose.material3.Icon(
                        ActionIcons.Reconnect,
                        contentDescription = null,
                        modifier = Modifier.size(17.dp)
                    )
                    androidx.compose.foundation.layout.Spacer(Modifier.size(6.dp))
                    Text("Reconnect", fontSize = 13.sp)
                }
            }
        }
        (qrError ?: localError)?.let {
            Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
        }

        snapshot.pendingSasCode?.let { sas ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Verify 6-Digit SAS Code", fontWeight = FontWeight.SemiBold)
                    Text(sas, fontSize = 28.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { sessionClient.confirmSasMatch() }) { Text("Codes Match") }
                        OutlinedButton(onClick = { sessionClient.disconnect() }) { Text("Cancel") }
                    }
                }
            }
        }

        androidx.activity.compose.BackHandler(enabled = openSection != null) {
            openSection = null
        }

        val pageTitle = when (openSection) {
            "appearance" -> "Appearance & Themes"
            "access" -> "PC Remote Access"
            "air" -> "Air Mouse & Bubble"
            "pointer" -> "Pointer, DPI & Cursor"
            "connection" -> "Devices & Transport"
            "game" -> "Game Features & Labs"
            "privacy" -> "Privacy & Security"
            "about" -> "About, Updates & Reset"
            else -> null
        }

        if (pageTitle != null) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(
                    onClick = { openSection = null },
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    modifier = Modifier.size(38.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(RemoteIcons.Back, contentDescription = "Back", modifier = Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurface)
                    }
                }
                Text(
                    pageTitle,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
            }
        }

        // Send Photos / Videos / Files, Mirror & Mic (Modern Icon Cards — shown on main Settings screen only)
        val settingsCtx = androidx.compose.ui.platform.LocalContext.current
        if (openSection == null) {
        SettingsCard("FILES, MIRROR & MIC") {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(
                    onClick = onSendFilesClick,
                    shape = RoundedCornerShape(14.dp),
                    color = androidx.compose.ui.graphics.Color(0x2238BDF8),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(
                        modifier = Modifier.padding(vertical = 14.dp, horizontal = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        androidx.compose.material3.Icon(ActionIcons.Media, contentDescription = null, tint = androidx.compose.ui.graphics.Color(0xFF38BDF8), modifier = Modifier.size(22.dp))
                        Text("Send Media", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Surface(
                    onClick = onSendAnyFilesClick,
                    shape = RoundedCornerShape(14.dp),
                    color = androidx.compose.ui.graphics.Color(0x2222C55E),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(
                        modifier = Modifier.padding(vertical = 14.dp, horizontal = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        androidx.compose.material3.Icon(ActionIcons.Folder, contentDescription = null, tint = androidx.compose.ui.graphics.Color(0xFF4ADE80), modifier = Modifier.size(22.dp))
                        Text("Send Files", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Surface(
                    onClick = onOpenFullFiles,
                    shape = RoundedCornerShape(14.dp),
                    color = androidx.compose.ui.graphics.Color(0x22A855F7),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(
                        modifier = Modifier.padding(vertical = 14.dp, horizontal = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        androidx.compose.material3.Icon(ActionIcons.Folder, contentDescription = null, tint = androidx.compose.ui.graphics.Color(0xFFC084FC), modifier = Modifier.size(22.dp))
                        Text("Browse PC", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Surface(
                    onClick = onOpenFullMirror,
                    shape = RoundedCornerShape(14.dp),
                    color = androidx.compose.ui.graphics.Color(0x22F59E0B),
                    modifier = Modifier.weight(1f)
                ) {
                    Column(
                        modifier = Modifier.padding(vertical = 14.dp, horizontal = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        androidx.compose.material3.Icon(ActionIcons.PcMirror, contentDescription = null, tint = androidx.compose.ui.graphics.Color(0xFFFBBF24), modifier = Modifier.size(22.dp))
                        Text("PC Mirror", fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
            Surface(
                onClick = onMirrorPhoneToPc,
                shape = RoundedCornerShape(14.dp),
                color = if (PhoneMirrorService.isRunning) androidx.compose.ui.graphics.Color(0x33EF4444) else androidx.compose.ui.graphics.Color(0x22EC4899),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    androidx.compose.material3.Icon(
                        ActionIcons.PhoneMirror,
                        contentDescription = null,
                        tint = if (PhoneMirrorService.isRunning) androidx.compose.ui.graphics.Color(0xFFF87171) else androidx.compose.ui.graphics.Color(0xFFF472B6),
                        modifier = Modifier.size(20.dp)
                    )
                    androidx.compose.foundation.layout.Spacer(Modifier.size(8.dp))
                    Text(
                        if (PhoneMirrorService.isRunning) "Stop Mirroring Phone to PC" else "Mirror Phone Screen to PC",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                }
            }
            // Received Files from PC (opens Downloads/MovoDesk)
            Surface(
                onClick = {
                    try {
                        val intent = android.content.Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS)
                        intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                        settingsCtx.startActivity(intent)
                    } catch (_: Exception) {
                        android.widget.Toast.makeText(settingsCtx, "Saved in Downloads/MovoDesk", android.widget.Toast.LENGTH_SHORT).show()
                    }
                },
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f),
                border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(vertical = 12.dp, horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center
                ) {
                    androidx.compose.material3.Icon(
                        ActionIcons.Folder,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(19.dp)
                    )
                    androidx.compose.foundation.layout.Spacer(Modifier.size(8.dp))
                    Text(
                        "Received Files (Downloads/MovoDesk)",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }

            // Phone Camera Quick Controls (Flip, Torch, Stop & FPS — synced with Windows)
            val mainAct = settingsCtx as? MainActivity
            if (mainAct != null) {
                val camPrefs = settingsCtx.getSharedPreferences("movodesk_ui_prefs", Context.MODE_PRIVATE)
                var camPreset by remember { mutableStateOf(camPrefs.getString("camera_preset", "720p|30") ?: "720p|30") }
                DisposableEffect(camPrefs) {
                    val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
                        if (key == "camera_preset") {
                            camPreset = sp.getString("camera_preset", "720p|30") ?: "720p|30"
                        }
                    }
                    camPrefs.registerOnSharedPreferenceChangeListener(listener)
                    onDispose { camPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
                }
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.Icon(ActionIcons.Camera, contentDescription = null, tint = androidx.compose.ui.graphics.Color(0xFFF472B6), modifier = Modifier.size(18.dp))
                    Text("Camera Controls", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        onClick = {
                            val s = mainAct.phoneCameraStreamer
                            if (s != null && s.isActive) {
                                s.switchLens(mainAct)
                            } else {
                                android.widget.Toast.makeText(settingsCtx, "Start camera from PC first", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                    ) { Text("Flip", fontSize = 11.5.sp) }
                    OutlinedButton(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        onClick = {
                            val s = mainAct.phoneCameraStreamer
                            if (s != null && s.isActive) {
                                s.toggleTorch()
                            } else {
                                android.widget.Toast.makeText(settingsCtx, "Start camera from PC first", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                    ) { Text("Torch", fontSize = 11.5.sp) }
                    Button(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(12.dp),
                        onClick = {
                            mainAct.phoneCameraStreamer?.stop()
                            mainAct.phoneMicStreamer?.stop()
                            android.widget.Toast.makeText(settingsCtx, "Camera stopped", android.widget.Toast.LENGTH_SHORT).show()
                        }
                    ) { Text("Stop", fontSize = 11.5.sp) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("720p|30" to "720p 30", "720p|60" to "720p 60", "1080p|30" to "1080p 30").forEach { (key, lbl) ->
                        FilterChip(
                            selected = camPreset == key,
                            onClick = {
                                camPreset = key
                                camPrefs.edit().putString("camera_preset", key).apply()
                                val parts = key.split("|")
                                sessionClient.sendSettingsSync("cam_${parts[0]}_${parts[1]}", true)
                                val s = mainAct.phoneCameraStreamer
                                if (s != null && s.isActive) {
                                    s.start(mainAct, s.lens, parts[0], parts[1].toInt())
                                }
                            },
                            label = { Text(lbl, fontSize = 11.sp) }
                        )
                    }
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                androidx.compose.material3.Icon(ActionIcons.Mic, contentDescription = null, tint = androidx.compose.ui.graphics.Color(0xFF4ADE80), modifier = Modifier.size(16.dp))
                Text("Mic Source", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Phone", "PC", "TV").forEach { src ->
                    FilterChip(
                        selected = micSource == src,
                        onClick = { onSelectMicSource(src) },
                        label = { Text(src, fontSize = 11.5.sp) }
                    )
                }
            }
            Text(
                when (micSource) {
                    "Phone" -> "Uses Android speech-to-text to dictate into your active PC/TV field."
                    "TV" -> "Sends AC Search / Voice trigger over BT HID or Wi-Fi."
                    else -> "Toggles Windows PC microphone mute via Core Audio."
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            // Opt-in auto-sync clipboard switch (default OFF to stop connect toast spam)
            val uiPrefs = remember { settingsCtx.getSharedPreferences("movodesk_ui_prefs", Context.MODE_PRIVATE) }
            var autoSyncClip by remember { mutableStateOf(uiPrefs.getBoolean("auto_sync_clipboard", false)) }
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.weight(1f)) {
                    androidx.compose.material3.Icon(ActionIcons.Clipboard, contentDescription = null, tint = androidx.compose.ui.graphics.Color(0xFF60A5FA), modifier = Modifier.size(18.dp))
                    Column {
                        Text("Auto-sync clipboard", fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
                        Text("Push phone copy to PC on app focus", fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Switch(
                    checked = autoSyncClip,
                    onCheckedChange = {
                        autoSyncClip = it
                        uiPrefs.edit().putBoolean("auto_sync_clipboard", it).apply()
                        sessionClient.sendSettingsSync("clipboardSync", it)
                    }
                )
            }
            var quickPcShot by remember { mutableStateOf(uiPrefs.getBoolean("pc_perm_shot", false)) }
            var quickPcRec by remember { mutableStateOf(uiPrefs.getBoolean("pc_perm_rec", false)) }
            var quickPcMirror by remember { mutableStateOf(uiPrefs.getBoolean("pc_perm_preview", false)) }
            ToggleRow("Screenshot Capture (PC)", quickPcShot, {
                quickPcShot = it
                uiPrefs.edit().putBoolean("pc_perm_shot", it).apply()
                sessionClient.sendSettingsSync("screenshot", it)
            }, ActionIcons.Media, androidx.compose.ui.graphics.Color(0xFFC084FC))
            ToggleRow("Screen Recording (PC)", quickPcRec, {
                quickPcRec = it
                uiPrefs.edit().putBoolean("pc_perm_rec", it).apply()
                sessionClient.sendSettingsSync("recording", it)
            }, ActionIcons.PhoneMirror, androidx.compose.ui.graphics.Color(0xFFF87171))
            ToggleRow("Live Screen Mirror (PC)", quickPcMirror, {
                quickPcMirror = it
                uiPrefs.edit().putBoolean("pc_perm_preview", it).apply()
                sessionClient.sendSettingsSync("preview", it)
            }, ActionIcons.PcMirror, androidx.compose.ui.graphics.Color(0xFFFBBF24))
            snapshot.uploadProgress?.let { frac ->
                androidx.compose.material3.LinearProgressIndicator(
                    progress = { frac.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(
                    onClick = { sessionClient.cancelUploadQueue() },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("Cancel Queue") }
            }
            snapshot.fileTransferStatus?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = MovoSecondary)
            }
        }

        }

        if (openSection == null) {
            SettingsMenuGroup("PREFERENCES") {
                SettingsMenuRow(
                    title = "Appearance & Themes",
                    subtitle = themeName,
                    icon = ActionIcons.CursorSystem,
                    badgeColor = androidx.compose.ui.graphics.Color(0xFF3B82F6),
                    onClick = { savedMainScroll = settingsScrollState.value; openSection = "appearance" }
                )
                SettingsMenuDivider()
                SettingsMenuRow(
                    title = "PC Remote Access",
                    subtitle = "Clipboard, screenshots, mirror & file browse",
                    icon = ActionIcons.Desktop,
                    badgeColor = androidx.compose.ui.graphics.Color(0xFF8B5CF6),
                    onClick = { savedMainScroll = settingsScrollState.value; openSection = "access" }
                )
                SettingsMenuDivider()
                SettingsMenuRow(
                    title = "Air Mouse & Floating Bubble",
                    subtitle = (if (airMouseEnabled) "Air Mouse ON • " else "Air Mouse OFF • ") + "Bubble, volume & dwell",
                    icon = ActionIcons.CursorAero,
                    badgeColor = androidx.compose.ui.graphics.Color(0xFF14B8A6),
                    onClick = { savedMainScroll = settingsScrollState.value; openSection = "air" }
                )
                SettingsMenuDivider()
                SettingsMenuRow(
                    title = "Pointer, DPI & Cursor",
                    subtitle = "Sensitivity presets & cursor overlay style",
                    icon = ActionIcons.CursorDot,
                    badgeColor = androidx.compose.ui.graphics.Color(0xFFF59E0B),
                    onClick = { savedMainScroll = settingsScrollState.value; openSection = "pointer" }
                )
            }
            SettingsMenuGroup("CONNECTION") {
                SettingsMenuRow(
                    title = "Devices & Transport",
                    subtitle = "Nearby PCs, paired hosts, Wi-Fi / BLE / BT HID",
                    icon = ActionIcons.Reconnect,
                    badgeColor = androidx.compose.ui.graphics.Color(0xFF10B981),
                    onClick = { savedMainScroll = settingsScrollState.value; openSection = "connection" }
                )
            }
            SettingsMenuGroup("GENERAL") {
                SettingsMenuRow(
                    title = "Game Features & Labs",
                    subtitle = "Gamepad options & upcoming features",
                    icon = ActionIcons.Media,
                    badgeColor = androidx.compose.ui.graphics.Color(0xFFEC4899),
                    onClick = { savedMainScroll = settingsScrollState.value; openSection = "game" }
                )
                SettingsMenuDivider()
                SettingsMenuRow(
                    title = "Privacy & Security",
                    subtitle = "Local-only TLS encryption & permissions",
                    icon = ActionIcons.Shield,
                    badgeColor = androidx.compose.ui.graphics.Color(0xFF6366F1),
                    onClick = { savedMainScroll = settingsScrollState.value; openSection = "privacy" }
                )
                SettingsMenuDivider()
                SettingsMenuRow(
                    title = "About, Updates & Reset",
                    subtitle = "Check for updates, website & restore defaults",
                    icon = ActionIcons.ArrowUp,
                    badgeColor = androidx.compose.ui.graphics.Color(0xFF64748B),
                    onClick = { savedMainScroll = settingsScrollState.value; openSection = "about" }
                )
            }
        }

        if (openSection == "appearance") {
        // Visual Themes Selector (Directly below Files, Mirror & Mic)
        SettingsCard("APPEARANCE & THEMES") {
            val themeSwatches = listOf(
                Triple("Volt Dark", androidx.compose.ui.graphics.Color(0xFF050505), androidx.compose.ui.graphics.Color(0xFFBFFF00)),
                Triple("Paper Volt", androidx.compose.ui.graphics.Color(0xFFF6F7F4), androidx.compose.ui.graphics.Color(0xFF4D7C0F)),
                Triple("Coral Slate", androidx.compose.ui.graphics.Color(0xFF1D1B22), androidx.compose.ui.graphics.Color(0xFFFFA69E)),
                Triple("Glass Teal", androidx.compose.ui.graphics.Color(0xFF071314), androidx.compose.ui.graphics.Color(0xFF07BEB8)),
                Triple("Glass Light", androidx.compose.ui.graphics.Color(0xFFF1F5F9), androidx.compose.ui.graphics.Color(0xFF059690)),
                Triple("Obsidian", androidx.compose.ui.graphics.Color(0xFF050507), androidx.compose.ui.graphics.Color(0xFF38BDF8))
            )
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                themeSwatches.chunked(2).forEach { rowItems ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        rowItems.forEach { (name, bgCol, accCol) ->
                            val selected = themeName == name
                            Surface(
                                onClick = { onSelectTheme(name) },
                                shape = RoundedCornerShape(14.dp),
                                color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f),
                                border = androidx.compose.foundation.BorderStroke(
                                    width = if (selected) 1.5.dp else 1.dp,
                                    color = if (selected) accCol else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                                ),
                                modifier = Modifier.weight(1f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(28.dp)
                                            .clip(androidx.compose.foundation.shape.CircleShape)
                                            .background(bgCol)
                                            .border(1.dp, androidx.compose.ui.graphics.Color(0x44FFFFFF), androidx.compose.foundation.shape.CircleShape),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(12.dp)
                                                .clip(androidx.compose.foundation.shape.CircleShape)
                                                .background(accCol)
                                        )
                                    }
                                    Text(
                                        name,
                                        fontSize = 12.5.sp,
                                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        }
        if (openSection == "access") {
        // PC Remote Access Controls — unified prefs file so Windows <-> Android sync updates live
        val pcPermPrefs = androidx.compose.ui.platform.LocalContext.current.getSharedPreferences("movodesk_ui_prefs", android.content.Context.MODE_PRIVATE)
        var pcClipSync by remember { mutableStateOf(pcPermPrefs.getBoolean("pc_perm_clip", true)) }
        var pcAutoOpenLinks by remember { mutableStateOf(pcPermPrefs.getBoolean("auto_open_links", false)) }
        var pcShot by remember { mutableStateOf(pcPermPrefs.getBoolean("pc_perm_shot", false)) }
        var pcRec by remember { mutableStateOf(pcPermPrefs.getBoolean("pc_perm_rec", false)) }
        var pcPreview by remember { mutableStateOf(pcPermPrefs.getBoolean("pc_perm_preview", false)) }
        var pcFiles by remember { mutableStateOf(pcPermPrefs.getBoolean("pc_perm_files", true)) }
        DisposableEffect(pcPermPrefs) {
            val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { sp, key ->
                when (key) {
                    "pc_perm_clip" -> pcClipSync = sp.getBoolean("pc_perm_clip", true)
                    "auto_open_links" -> pcAutoOpenLinks = sp.getBoolean("auto_open_links", false)
                    "pc_perm_shot" -> pcShot = sp.getBoolean("pc_perm_shot", false)
                    "pc_perm_rec" -> pcRec = sp.getBoolean("pc_perm_rec", false)
                    "pc_perm_preview" -> pcPreview = sp.getBoolean("pc_perm_preview", false)
                    "pc_perm_files" -> pcFiles = sp.getBoolean("pc_perm_files", true)
                }
            }
            pcPermPrefs.registerOnSharedPreferenceChangeListener(listener)
            onDispose { pcPermPrefs.unregisterOnSharedPreferenceChangeListener(listener) }
        }
        SettingsCard("PC REMOTE ACCESS CONTROLS") {
            ToggleRow("Clipboard Sync (Text & PNG)", pcClipSync, {
                pcClipSync = it
                pcPermPrefs.edit().putBoolean("pc_perm_clip", it).apply()
                sessionClient.sendSettingsSync("clipboardSync", it)
            }, ActionIcons.Clipboard, androidx.compose.ui.graphics.Color(0xFF60A5FA))
            ToggleRow("Auto-Open Copied Links", pcAutoOpenLinks, {
                pcAutoOpenLinks = it
                pcPermPrefs.edit().putBoolean("auto_open_links", it).apply()
                sessionClient.sendSettingsSync("autoOpenLinks", it)
            }, ActionIcons.Reconnect, androidx.compose.ui.graphics.Color(0xFF22C55E))
            ToggleRow("Screenshot Capture", pcShot, {
                pcShot = it
                pcPermPrefs.edit().putBoolean("pc_perm_shot", it).apply()
                sessionClient.sendSettingsSync("screenshot", it)
            }, ActionIcons.Media, androidx.compose.ui.graphics.Color(0xFFC084FC))
            ToggleRow("Screen Recording", pcRec, {
                pcRec = it
                pcPermPrefs.edit().putBoolean("pc_perm_rec", it).apply()
                sessionClient.sendSettingsSync("recording", it)
            }, ActionIcons.PhoneMirror, androidx.compose.ui.graphics.Color(0xFFF87171))
            ToggleRow("Live Screen Preview (Mirror PC)", pcPreview, {
                pcPreview = it
                pcPermPrefs.edit().putBoolean("pc_perm_preview", it).apply()
                sessionClient.sendSettingsSync("preview", it)
            }, ActionIcons.PcMirror, androidx.compose.ui.graphics.Color(0xFFFBBF24))
            ToggleRow("PC File Browser & Streaming", pcFiles, {
                pcFiles = it
                pcPermPrefs.edit().putBoolean("pc_perm_files", it).apply()
                sessionClient.sendSettingsSync("fileBrowsing", it)
            }, ActionIcons.Folder, androidx.compose.ui.graphics.Color(0xFF2DD4BF))
        }

        if (snapshot.state == SessionState.AUTHENTICATED) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = androidx.compose.ui.graphics.Color(0x22F59E0B),
                border = androidx.compose.foundation.BorderStroke(1.dp, androidx.compose.ui.graphics.Color(0x66F59E0B)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    "Connected — don't forget to disconnect when done, otherwise your PC remains accessible.",
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        // Nearby PCs (mDNS)
        }
        if (openSection == "connection") {
        SettingsCard("NEARBY PCS (mDNS)") {
            if (discovered.isEmpty()) {
                Text("Scanning local Wi-Fi for MovoDesk hosts...", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                discovered.forEach { host ->
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().clickable {
                            manualEndpoint = "${host.hostAddress}:${host.port}"
                            pairTargetEndpoint = manualEndpoint
                        }
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column {
                                Text(host.serviceName, fontWeight = FontWeight.SemiBold)
                                Text("${host.hostAddress}:${host.port} • Wi-Fi", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Text("Pair →", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.SemiBold)
                        }
                    }
                }
            }
        }

        // Paired PCs (Graphical Desktop Cards — no ugly raw UUID strings)
        SettingsCard("PAIRED DEVICES") {
            if (pairedHosts.isEmpty()) {
                Text("No paired PCs yet. Tap Scan QR above to add one.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                pairedHosts.forEach { host ->
                    val displayName = formatHostDisplayName(host.hostName)
                    val isThisActive = snapshot.state == SessionState.AUTHENTICATED &&
                        (snapshot.activeHostName == host.hostName || pairedHosts.size == 1)
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        shape = RoundedCornerShape(16.dp),
                        border = androidx.compose.foundation.BorderStroke(
                            1.dp,
                            if (isThisActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f)
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (isThisActive) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.2f)),
                                    contentAlignment = Alignment.Center
                                ) {
                                    androidx.compose.material3.Icon(
                                        ActionIcons.PcMirror,
                                        contentDescription = "Windows PC",
                                        tint = if (isThisActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(displayName, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1)
                                    Text(
                                        if (isThisActive) "Connected • Local Wi-Fi" else host.endpoint.substringBefore("/"),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (isThisActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1
                                    )
                                }
                            }
                            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (isThisActive) {
                                    Button(
                                        onClick = {
                                            ClipboardHistoryStore.resetSyncHash()
                                            sessionClient.disconnect()
                                        },
                                        shape = RoundedCornerShape(10.dp),
                                        colors = androidx.compose.material3.ButtonDefaults.buttonColors(
                                            containerColor = androidx.compose.ui.graphics.Color(0x33EF4444),
                                            contentColor = androidx.compose.ui.graphics.Color(0xFFF87171)
                                        ),
                                        modifier = Modifier.weight(1f)
                                    ) { Text("Disconnect", fontSize = 12.sp, fontWeight = FontWeight.SemiBold) }
                                } else {
                                    Button(
                                        onClick = { sessionClient.connectPairedHost(host) },
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier.weight(1f)
                                    ) { Text("Connect", fontSize = 12.sp) }
                                }
                                OutlinedButton(
                                    onClick = { onRemoveHost(host.hostId) },
                                    shape = RoundedCornerShape(10.dp)
                                ) { Text("Forget", fontSize = 12.sp) }
                            }
                        }
                    }
                }
            }
        }

        // Transport & Modes (directly below Paired Devices)
        SettingsCard("TRANSPORT & MODES") {
            val btCtx = LocalContext.current
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !useBleTransport && !btHidEnabled, onClick = onSelectWifi, label = { Text("Wi-Fi") })
                FilterChip(selected = useBleTransport, onClick = onSelectBle, label = { Text("BLE GATT") })
                FilterChip(selected = btHidEnabled, onClick = { onToggleBtHid(!btHidEnabled) }, label = { Text("BT HID") })
            }
            if (useBleTransport) {
                Surface(
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.12f),
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "BLE: $bleStatus",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                    )
                }
            }
            Text(
                text = if (btHidEnabled) btHidStatus
                else "Wi-Fi / BLE (Windows App): Pair once via Wi-Fi QR first, then switch to BLE (click Start BLE on PC).\nBluetooth HID (No App Needed): Smart TVs, PC, Mac & Linux for Mouse, Keyboard & TV Remote.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(
                onClick = {
                    try {
                        btCtx.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                    } catch (_: Exception) {}
                },
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Open Bluetooth Settings (Pair PC / TV)", fontSize = 12.sp)
            }
        }

        // DPI & Smoothing Presets
        }
        if (openSection == "pointer") {
        SettingsCard("DPI & SMOOTHING PRESETS") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = profileName == "Presentation", onClick = { onSelectProfile("Presentation", 1.0f, 680f, 0.25f) }, label = { Text("Presentation", fontSize = 11.sp) })
                FilterChip(selected = profileName == "Couch/TV", onClick = { onSelectProfile("Couch/TV", 1.8f, 1050f, 0.35f) }, label = { Text("Couch/TV", fontSize = 11.sp) })
                FilterChip(selected = profileName == "Desktop", onClick = { onSelectProfile("Desktop", 2.6f, 1450f, 0.48f) }, label = { Text("Desktop", fontSize = 11.sp) })
            }
            ToggleRow("Air Mouse (pauses on Trackpad)", airMouseEnabled, onToggleAirMouse, NavIcons.AirMouse, androidx.compose.ui.graphics.Color(0xFF2DD4BF))
            ToggleRow("Clutch / Hold-to-Move", clutchModeEnabled, onToggleClutchMode, ActionIcons.CursorSystem, androidx.compose.ui.graphics.Color(0xFF60A5FA))
            ToggleRow("Guest / Slides-Only Lock", guestSlidesOnly, onToggleGuestSlidesOnly, ActionIcons.Shield, androidx.compose.ui.graphics.Color(0xFFC084FC))
            ToggleRow("Pointer acceleration", pointerAccel, onToggleAccel, ActionIcons.CursorCrosshair, androidx.compose.ui.graphics.Color(0xFFFBBF24))
            ToggleRow("Auto-reconnect", autoReconnect, onToggleAutoReconnect, ActionIcons.Reconnect, androidx.compose.ui.graphics.Color(0xFF34D399))
            ToggleRow("Keep screen awake during control", keepAwake, onToggleKeepAwake, ActionIcons.Phone, androidx.compose.ui.graphics.Color(0xFFF472B6))
            Text("Scroll Speed: ${"%.1f".format(scrollSpeed)}x", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Slider(
                value = scrollSpeed,
                onValueChange = onScrollSpeedChange,
                valueRange = 1.0f..6.0f
            )
            Text("Haptics Strength", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Off", "Light", "Strong").forEach { level ->
                    FilterChip(selected = hapticsLevel == level, onClick = { onSelectHaptics(level) }, label = { Text(level) })
                }
            }
        }

        // Windows Cursor Overlay (Graphical Icon Cards)
        SettingsCard("CURSOR OVERLAY") {
            val cursorOptions = listOf(
                Triple("system", "System", ActionIcons.CursorSystem),
                Triple("aero", "Aero", ActionIcons.CursorAero),
                Triple("crosshair", "Cross", ActionIcons.CursorCrosshair),
                Triple("dot", "Dot", ActionIcons.CursorDot)
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                cursorOptions.forEach { (id, label, icon) ->
                    val active = cursorStyle == id
                    Surface(
                        onClick = { onSelectCursorStyle(id) },
                        shape = RoundedCornerShape(14.dp),
                        color = if (active) MaterialTheme.colorScheme.primary.copy(alpha = 0.16f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        border = androidx.compose.foundation.BorderStroke(
                            width = if (active) 1.5.dp else 1.dp,
                            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f)
                        ),
                        modifier = Modifier.weight(1f)
                    ) {
                        Column(
                            modifier = Modifier.padding(vertical = 12.dp, horizontal = 4.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            androidx.compose.material3.Icon(
                                icon,
                                contentDescription = label,
                                tint = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp)
                            )
                            Text(
                                label,
                                fontSize = 11.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        }
        if (openSection == "air") {
        SettingsCard("AIR MOUSE POWER") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        if (airMouseEnabled) "Air Mouse is ON" else "Air Mouse is OFF",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (airMouseEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        if (airMouseEnabled) "Moving your phone steers the cursor" else "Turn ON to use mid-air cursor control",
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(checked = airMouseEnabled, onCheckedChange = onToggleAirMouse)
            }
        }
        // Background Air Mouse Clicking
        SettingsCard("BACKGROUND AIR MOUSE CLICKING") {
            ToggleRow("Volume Keys = Left / Right Click", volumeClickEnabled, onToggleVolumeClick, ActionIcons.Mic, androidx.compose.ui.graphics.Color(0xFF60A5FA))
            val overlayCtx = LocalContext.current
            val overlayAllowedNow = android.provider.Settings.canDrawOverlays(overlayCtx)
            ToggleRow("Floating Glass Click Bubble (Overlay)", floatingBubbleEnabled, onToggleFloatingBubble, ActionIcons.CursorAero, androidx.compose.ui.graphics.Color(0xFF2DD4BF))
            Text(
                "Bubble gestures: Single Tap = Left Click • Double Tap = Right Click • Long Press = Drag Hold • Drag = Move • Two-Finger Pinch = Resize (38–160dp). Syncs live with app theme.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 6.dp)
            )
            if (!overlayAllowedNow) {
                Button(
                    onClick = { openOverlaySettings(overlayCtx) },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Turn On Overlay (OFF — tap to enable)")
                }
            }
            val dwellCtx = LocalContext.current
            val dwellPrefs = remember { dwellCtx.getSharedPreferences("movodesk_ui_prefs", Context.MODE_PRIVATE) }
            var dwellSec by remember { mutableStateOf((dwellPrefs.getLong("dwell_ms", 800L) / 1000f).coerceIn(0.30f, 2.0f)) }
            ToggleRow(
                label = "Dwell-to-Click (${String.format("%.2f", dwellSec)}s hold)",
                checked = airMouseEnabled && dwellToClickEnabled,
                onCheckedChange = { enable ->
                    if (airMouseEnabled) {
                        onToggleDwellToClick(enable)
                    } else {
                        android.widget.Toast.makeText(dwellCtx, "Turn Air Mouse ON first", android.widget.Toast.LENGTH_SHORT).show()
                    }
                },
                icon = ActionIcons.CursorDot,
                tint = androidx.compose.ui.graphics.Color(0xFFC084FC)
            )
            if (!airMouseEnabled) {
                Text(
                    "Caution: Turn Air Mouse ON above to use Dwell-to-Click (auto-disabled when Air Mouse is OFF).",
                    style = MaterialTheme.typography.labelSmall,
                    color = androidx.compose.ui.graphics.Color(0xFFFBBF24)
                )
            }
            Slider(
                value = dwellSec,
                onValueChange = { v ->
                    dwellSec = (Math.round(v * 20f) / 20f).coerceIn(0.30f, 2.0f)
                },
                onValueChangeFinished = {
                    val ms = (dwellSec * 1000f).toLong().coerceIn(300L, 2000L)
                    dwellPrefs.edit().putLong("dwell_ms", ms).apply()
                    MovoDeskService.pendingDwellThresholdUpdater?.invoke(ms)
                },
                valueRange = 0.30f..2.0f,
                enabled = airMouseEnabled
            )
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(0.5f, 0.8f, 1.2f, 1.5f).forEach { preset ->
                    val selected = kotlin.math.abs(dwellSec - preset) < 0.05f
                    Surface(
                        onClick = {
                            if (airMouseEnabled) {
                                dwellSec = preset
                                val ms = (preset * 1000f).toLong()
                                dwellPrefs.edit().putLong("dwell_ms", ms).apply()
                                MovoDeskService.pendingDwellThresholdUpdater?.invoke(ms)
                            }
                        },
                        shape = RoundedCornerShape(10.dp),
                        color = if (selected && airMouseEnabled) MaterialTheme.colorScheme.primary.copy(alpha = 0.2f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        modifier = Modifier.weight(1f)
                    ) {
                        Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(vertical = 7.dp)) {
                            Text(
                                "${preset}s",
                                fontSize = 11.5.sp,
                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                color = if (selected && airMouseEnabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
            val ctx = LocalContext.current
            OutlinedButton(
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                        try {
                            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                data = Uri.parse("package:${ctx.packageName}")
                            }
                            ctx.startActivity(intent)
                        } catch (_: Exception) {
                            ctx.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                        }
                    }
                }
            ) { Text("Allow Unrestricted Battery (Screen-Off Click)", fontSize = 12.sp) }
            Text(
                "Holds a partial WakeLock + WifiLock while Volume Click is enabled. Some Android OEM ROMs still restrict background/screen-off volume presses unless battery is set to Unrestricted. Use the Floating Click Bubble or Notification actions as fallback.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Game Features (separate section)
        }
        if (openSection == "game") {
        SettingsCard("GAME FEATURES") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(androidx.compose.ui.graphics.Color(0x22A855F7)),
                    contentAlignment = Alignment.Center
                ) {
                    androidx.compose.material3.Icon(NavIcons.Gamepad, contentDescription = null, tint = androidx.compose.ui.graphics.Color(0xFFC084FC), modifier = Modifier.size(20.dp))
                }
                Column {
                    Text("Keyboard + Mouse FPS Emulation", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text("WASD, Mouse Look, Space, Shift, Ctrl, 1–4 active", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            Text(
                "Analog Xbox XInput requires an optional ViGEmBus driver on Windows.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Coming Soon (separate concise pill chips)
        SettingsCard("COMING SOON") {
            val roadmap = listOf("Multi-PC KVM", "Stream Deck Profiles", "UWB / DJ Modes", "macOS & iOS")
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                roadmap.chunked(2).forEach { pair ->
                    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        pair.forEach { item ->
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                modifier = Modifier.weight(1f)
                            ) {
                                Text(
                                    item,
                                    fontSize = 11.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)
                                )
                            }
                        }
                    }
                }
            }
        }

        // Privacy & Security (clean concise icon rows)
        }
        if (openSection == "privacy") {
        SettingsCard("PRIVACY & SECURITY") {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Box(
                    modifier = Modifier.size(36.dp).clip(RoundedCornerShape(10.dp)).background(androidx.compose.ui.graphics.Color(0x2222C55E)),
                    contentAlignment = Alignment.Center
                ) {
                    androidx.compose.material3.Icon(ActionIcons.Shield, contentDescription = null, tint = androidx.compose.ui.graphics.Color(0xFF4ADE80), modifier = Modifier.size(19.dp))
                }
                Column {
                    Text("100% Local LAN • Zero Cloud", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text(
                        "RTT: ${snapshot.lastRttMs?.let { "$it ms" } ?: "—"} • ${snapshot.statusMessage}",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            if (snapshot.state == SessionState.AUTHENTICATED) {
                OutlinedButton(
                    onClick = { sessionClient.disconnect() },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    androidx.compose.material3.Icon(ActionIcons.Disconnect, contentDescription = null, tint = androidx.compose.ui.graphics.Color(0xFFF87171), modifier = Modifier.size(17.dp))
                    androidx.compose.foundation.layout.Spacer(Modifier.size(8.dp))
                    Text("Disconnect Active Session", color = androidx.compose.ui.graphics.Color(0xFFF87171), fontSize = 12.5.sp)
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(deviceName, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("v${BuildConfig.VERSION_NAME}", fontSize = 11.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
            }
        }

        }
        if (openSection == "about") {
        // About & Updates (GitHub Releases + Obtainium)
        val updateCtx = androidx.compose.ui.platform.LocalContext.current
        val updateScope = androidx.compose.runtime.rememberCoroutineScope()
        var checkingUpdate by remember { mutableStateOf(false) }
        var updateStatus by remember { mutableStateOf<String?>(null) }
        var updateApkUrl by remember { mutableStateOf<String?>(null) }
        SettingsCard("ABOUT & UPDATES") {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("MovoDesk for Android", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text("v${BuildConfig.VERSION_NAME}", fontSize = 11.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
            }
            updateStatus?.let { msg ->
                Text(msg, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    enabled = !checkingUpdate,
                    onClick = {
                        checkingUpdate = true
                        updateStatus = "Checking GitHub Releases..."
                        updateApkUrl = null
                        updateScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                            try {
                                val url = java.net.URL("https://api.github.com/repos/surajit-codes/movoDesk/releases/latest")
                                val conn = (url.openConnection() as java.net.HttpURLConnection).apply {
                                    connectTimeout = 8000
                                    readTimeout = 8000
                                    setRequestProperty("Accept", "application/vnd.github+json")
                                    setRequestProperty("User-Agent", "MovoDesk-Android/${BuildConfig.VERSION_NAME}")
                                }
                                val code = conn.responseCode
                                if (code == 404) {
                                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                        updateStatus = "No published release found yet."
                                        checkingUpdate = false
                                    }
                                    return@launch
                                }
                                if (code != 200) {
                                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                        updateStatus = "Update check failed (HTTP $code)."
                                        checkingUpdate = false
                                    }
                                    return@launch
                                }
                                val body = conn.inputStream.bufferedReader().use { it.readText() }
                                val json = org.json.JSONObject(body)
                                val tag = json.optString("tag_name", "").removePrefix("v").trim()
                                val current = BuildConfig.VERSION_NAME.removePrefix("v").trim()
                                var apkUrl: String? = null
                                val assets = json.optJSONArray("assets")
                                if (assets != null) {
                                    for (i in 0 until assets.length()) {
                                        val a = assets.getJSONObject(i)
                                        val name = a.optString("name", "")
                                        if (name.endsWith(".apk", ignoreCase = true)) {
                                            apkUrl = a.optString("browser_download_url", "").takeIf { it.isNotBlank() }
                                            break
                                        }
                                    }
                                }
                                val isNewer = tag.isNotBlank() && compareSemVer(tag, current) > 0
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                    if (isNewer) {
                                        updateStatus = "New version available: v$tag"
                                        updateApkUrl = apkUrl ?: "https://github.com/surajit-codes/movoDesk/releases/latest"
                                    } else {
                                        updateStatus = "You are on the latest version (v$current)."
                                    }
                                    checkingUpdate = false
                                }
                            } catch (_: Exception) {
                                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                    updateStatus = "Offline or unable to reach GitHub Releases."
                                    checkingUpdate = false
                                }
                            }
                        }
                    },
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(if (checkingUpdate) "Checking..." else "Check for Updates", fontSize = 12.sp)
                }
                updateApkUrl?.let { dlUrl ->
                    OutlinedButton(
                        onClick = {
                            try {
                                updateCtx.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(dlUrl)))
                            } catch (_: Exception) {}
                        },
                        shape = RoundedCornerShape(10.dp)
                    ) {
                        Text("Download APK", fontSize = 12.sp)
                    }
                }
            }
            Text(
                "Tip: Track APK updates automatically with Obtainium using https://github.com/surajit-codes/movoDesk",
                fontSize = 10.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedButton(
                onClick = {
                    try {
                        updateCtx.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://movodesk.pages.dev")))
                    } catch (_: Exception) {}
                },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp)
            ) {
                Text("Visit Website", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            }
            OutlinedButton(
                onClick = { showRestoreConfirm = true },
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, androidx.compose.ui.graphics.Color(0x66EF4444))
            ) {
                Text("Restore Default Settings", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = androidx.compose.ui.graphics.Color(0xFFF87171))
            }
        }

        }

        if (showRestoreConfirm) {
            AlertDialog(
                onDismissRequest = { showRestoreConfirm = false },
                title = { Text("Restore Default Settings?") },
                text = { Text("Resets theme (Volt Dark), sensitivity, scroll speed, haptics, cursor style, transport mode, and background toggles to defaults. Your paired PCs will stay saved.") },
                confirmButton = {
                    Button(onClick = {
                        showRestoreConfirm = false
                        onRestoreDefaults()
                    }) { Text("Restore") }
                },
                dismissButton = {
                    TextButton(onClick = { showRestoreConfirm = false }) { Text("Cancel") }
                }
            )
        }

        TextButton(onClick = { showAdvanced = !showAdvanced }) {
            Text(if (showAdvanced) "Hide Advanced / Fallback" else "Advanced / Fallback (Manual URI & IP)")
        }
        AnimatedVisibility(visible = showAdvanced) {
            SettingsCard("MANUAL PAIRING FALLBACK") {
                OutlinedTextField(
                    value = qrUriInput,
                    onValueChange = { qrUriInput = it; localError = null },
                    label = { Text("movodesk://pair?v=1&...") },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(onClick = {
                    try {
                        sessionClient.connectQrPairing(PairingUriParser.parse(qrUriInput))
                    } catch (ex: Exception) {
                        localError = ex.message
                    }
                }) { Text("Pair from URI") }
                OutlinedTextField(
                    value = manualEndpoint,
                    onValueChange = { manualEndpoint = it },
                    label = { Text("Host IP:Port") },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedButton(onClick = { sessionClient.connectManualSasPairing(manualEndpoint.trim()) }) {
                    Text("Start SAS Pairing")
                }
            }
        }
        Spacer(modifier = Modifier.height(10.dp))
    }

    pairTargetEndpoint?.let { ep ->
        AlertDialog(
            onDismissRequest = { pairTargetEndpoint = null },
            title = { Text("Pair with $ep") },
            text = { Text("Click 'Start Pairing Mode' on MovoDesk for Windows first, then choose QR scan (recommended) or 6-digit SAS comparison.") },
            confirmButton = {
                Button(onClick = { pairTargetEndpoint = null; onScanQrClick() }) { Text("Scan QR") }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TextButton(onClick = { pairTargetEndpoint = null; sessionClient.connectManualSasPairing(ep) }) { Text("Use SAS") }
                    TextButton(onClick = { pairTargetEndpoint = null }) { Text("Cancel") }
                }
            }
        )
    }
}

@Composable
private fun SettingsMenuGroup(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
        Text(
            title,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.8.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
            modifier = Modifier.padding(start = 14.dp, top = 6.dp)
        )
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                content()
            }
        }
    }
}

@Composable
private fun SettingsMenuRow(
    title: String,
    subtitle: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    badgeColor: androidx.compose.ui.graphics.Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(badgeColor.copy(alpha = 0.16f))
                .border(1.dp, badgeColor.copy(alpha = 0.30f), RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(icon, contentDescription = null, tint = badgeColor, modifier = Modifier.size(18.dp))
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
            Text(subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.82f), maxLines = 1)
        }
        Text("›", fontSize = 20.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f))
    }
}

@Composable
private fun SettingsMenuDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 57.dp, end = 14.dp)
            .height(0.5.dp)
            .background(MaterialTheme.colorScheme.outline.copy(alpha = 0.16f))
    )
}

@Composable
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(7.dp), modifier = Modifier.fillMaxWidth()) {
        Text(
            title,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.8.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
            modifier = Modifier.padding(start = 14.dp, top = 6.dp)
        )
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 1.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                content()
            }
        }
    }
}

private fun compareSemVer(a: String, b: String): Int {
    val pa = a.split(".").map { it.takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 0 }
    val pb = b.split(".").map { it.takeWhile { c -> c.isDigit() }.toIntOrNull() ?: 0 }
    val max = maxOf(pa.size, pb.size)
    for (i in 0 until max) {
        val va = pa.getOrElse(i) { 0 }
        val vb = pb.getOrElse(i) { 0 }
        if (va != vb) return va.compareTo(vb)
    }
    return 0
}

private fun formatHostDisplayName(raw: String?): String {
    val clean = raw?.trim().orEmpty()
    if (clean.isBlank()) return "Windows PC"
    return if (clean.startsWith("win-", ignoreCase = true) && clean.length > 16) {
        val hex = clean.removePrefix("win-").removePrefix("WIN-")
        "Windows PC • ${hex.take(4)}…${hex.takeLast(4)}"
    } else if (clean.length > 26) {
        "${clean.take(12)}…${clean.takeLast(6)}"
    } else {
        clean
    }
}

@Composable
private fun ToggleRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    tint: androidx.compose.ui.graphics.Color = MaterialTheme.colorScheme.primary
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            modifier = Modifier.weight(1f).padding(end = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (icon != null) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(tint.copy(alpha = 0.16f))
                        .border(1.dp, tint.copy(alpha = 0.30f), RoundedCornerShape(12.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    androidx.compose.material3.Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = tint,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            Text(label, fontSize = 14.5.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
