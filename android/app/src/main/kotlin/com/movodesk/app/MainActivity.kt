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
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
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
    private var boundService by mutableStateOf<MovoDeskService?>(null)
    private var isBound = false
    private var foregroundVolumeClickActive = false
    private var hasOverlayPermission by mutableStateOf(false)
    private var phoneStorageServer: PhoneStorageServer? = null
    private var phoneCameraStreamer: PhoneCameraStreamer? = null
    private var phoneMicStreamer: PhoneMicStreamer? = null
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
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            boundService = null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hasOverlayPermission = Settings.canDrawOverlays(this)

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
            var themeName by remember { mutableStateOf(prefs.getString("theme_name", "Glass Teal") ?: "Glass Teal") }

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
                        svc.sessionClient.onRemoteClipboardText = { text ->
                            ClipboardHistoryStore.recordDeskCopy(text)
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
                            onClose = { showClipboardHistory = false }
                        )
                    }

                    if (showConnectionManager) {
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
                                AlertDialog(
                                    onDismissRequest = { showConnectionManager = false },
                                    title = { Text("Connected") },
                                    text = { Text("${wifiSnap.activeHostName?.ifBlank { "Device" } ?: "Device"} • $transport") },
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
                                        }) { Text("Switch Device") }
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
                                        }) { Text("Pair Another PC") }
                                    }
                                )
                            }

                            else -> {
                                val firstSaved = pairedHosts.firstOrNull()
                                AlertDialog(
                                    onDismissRequest = { showConnectionManager = false },
                                    title = { Text("Pair PC") },
                                    text = {
                                        Text(
                                            if (firstSaved != null) "Not connected. Reconnect to ${firstSaved.hostName} or scan a new QR code."
                                            else "Not connected. Scan the QR code shown on MovoDesk Desktop."
                                        )
                                    },
                                    confirmButton = {
                                        Button(onClick = {
                                            showConnectionManager = false
                                            cameraPermLauncher.launch(Manifest.permission.CAMERA)
                                        }) { Text("Pair New PC / Scan QR") }
                                    },
                                    dismissButton = {
                                        if (firstSaved != null) {
                                            TextButton(onClick = {
                                                showConnectionManager = false
                                                ClipboardHistoryStore.resetSyncHash()
                                                svc.sessionClient.connectPairedHost(firstSaved)
                                            }) { Text("Connect to ${firstSaved.hostName}") }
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
        if (svc.sessionClient.snapshot.value.state != SessionState.AUTHENTICATED) return
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager ?: return
        val clip = cm.primaryClip ?: return
        if (clip.itemCount <= 0) return
        if (ClipboardHistoryStore.isSensitiveClip(clip.description)) {
            return
        }
        val text = clip.getItemAt(0).coerceToText(this)?.toString() ?: return
        if (ClipboardHistoryStore.recordPhoneCopy(text)) {
            svc.sessionClient.sendClipboardText(text)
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
    onRemoveHost: (String) -> Unit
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
    var selectedTab by remember { mutableIntStateOf(if (pairedHosts.isEmpty()) 5 else 0) }
    BackHandler(enabled = !guestSlidesOnly && selectedTab != 0) {
        selectedTab = 0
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
        sessionClient.onClipboardResult = { result ->
            val msg = com.movodesk.domain.ClipboardValidation.formatResultMessage(result)
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        sessionClient.onClipboardAck = { msg ->
            android.os.Handler(android.os.Looper.getMainLooper()).post {
                android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    // Sync selected cursor overlay style whenever a session finishes authenticating.
    LaunchedEffect(isConnected, cursorStyle) {
        if (isConnected && cursorStyle != "system") {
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
                            selectedTab = 2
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
                    onRemoveHost = onRemoveHost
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
                            .clickable { selectedTab = 5 },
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
                                    .clickable { selectedTab = idx },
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
                                        .clickable { selectedTab = idx }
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
    onRemoveHost: (String) -> Unit
) {
    val snapshot by sessionClient.snapshot.collectAsState()
    val discovered by mdns.hosts.collectAsState()
    var showAdvanced by remember { mutableStateOf(false) }
    var qrUriInput by remember { mutableStateOf("") }
    var manualEndpoint by remember { mutableStateOf("192.168.1.100:47650") }
    var localError by remember { mutableStateOf<String?>(null) }
    var pairTargetEndpoint by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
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

        // Hero QR Scan + Reconnect Now
        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                modifier = Modifier.weight(1.4f).height(52.dp),
                shape = RoundedCornerShape(14.dp),
                onClick = onScanQrClick
            ) { Text("Scan Pairing QR", fontWeight = FontWeight.SemiBold) }
            OutlinedButton(
                modifier = Modifier.weight(1f).height(52.dp),
                shape = RoundedCornerShape(14.dp),
                enabled = pairedHosts.isNotEmpty(),
                onClick = { pairedHosts.firstOrNull()?.let { sessionClient.connectPairedHost(it) } }
            ) { Text("Reconnect") }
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

        // Send Photos / Videos / Files (LAN only — multi-select sequential streaming)
        SettingsCard("FILES, MIRROR & MIC") {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onSendFilesClick, modifier = Modifier.weight(1f)) {
                    Text("Send Media", fontSize = 12.sp)
                }
                OutlinedButton(onClick = onSendAnyFilesClick, modifier = Modifier.weight(1f)) {
                    Text("Send Files", fontSize = 12.sp)
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onOpenFullFiles,
                    modifier = Modifier.weight(1f)
                ) { Text("Browse PC", fontSize = 12.sp) }
                OutlinedButton(
                    onClick = onOpenFullMirror,
                    modifier = Modifier.weight(1f)
                ) { Text("PC Mirror", fontSize = 12.sp) }
            }
            OutlinedButton(
                onClick = onMirrorPhoneToPc,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    if (PhoneMirrorService.isRunning) "Stop Mirroring Phone to PC" else "Mirror Phone Screen to PC",
                    fontSize = 12.sp
                )
            }
            Text("Mic Source", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("Phone", "PC", "TV").forEach { src ->
                    FilterChip(
                        selected = micSource == src,
                        onClick = { onSelectMicSource(src) },
                        label = { Text(src, fontSize = 11.sp) }
                    )
                }
            }
            Text(
                when (micSource) {
                    "Phone" -> "Uses Android speech-to-text to dictate into your active PC/TV field."
                    "TV" -> "Sends AC Search / Voice trigger over BT HID or Wi-Fi (raw TV mic audio cannot stream back over BT HID)."
                    else -> "Toggles Windows PC microphone mute via Core Audio."
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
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

        // Nearby PCs (mDNS)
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

        // Paired PCs
        SettingsCard("PAIRED DEVICES") {
            if (pairedHosts.isEmpty()) {
                Text("No paired PCs yet.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            } else {
                pairedHosts.forEach { host ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(host.hostName, fontWeight = FontWeight.SemiBold)
                            Text(host.endpoint, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Button(onClick = { sessionClient.connectPairedHost(host) }) { Text("Connect") }
                            OutlinedButton(onClick = { onRemoveHost(host.hostId) }) { Text("Forget") }
                        }
                    }
                }
            }
        }

        // DPI & Smoothing Presets
        SettingsCard("DPI & SMOOTHING PRESETS") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = profileName == "Presentation", onClick = { onSelectProfile("Presentation", 1.0f, 680f, 0.25f) }, label = { Text("Presentation", fontSize = 11.sp) })
                FilterChip(selected = profileName == "Couch/TV", onClick = { onSelectProfile("Couch/TV", 1.8f, 1050f, 0.35f) }, label = { Text("Couch/TV", fontSize = 11.sp) })
                FilterChip(selected = profileName == "Desktop", onClick = { onSelectProfile("Desktop", 2.6f, 1450f, 0.48f) }, label = { Text("Desktop", fontSize = 11.sp) })
            }
            ToggleRow("Air Mouse (pauses on Trackpad)", airMouseEnabled, onToggleAirMouse)
            ToggleRow("Clutch / Hold-to-Move", clutchModeEnabled, onToggleClutchMode)
            ToggleRow("Guest / Slides-Only Lock", guestSlidesOnly, onToggleGuestSlidesOnly)
            ToggleRow("Pointer acceleration", pointerAccel, onToggleAccel)
            ToggleRow("Auto-reconnect", autoReconnect, onToggleAutoReconnect)
            ToggleRow("Keep screen awake during control", keepAwake, onToggleKeepAwake)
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

        // Windows Cursor Overlay
        SettingsCard("CURSOR OVERLAY (WINDOWS PNG)") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("system" to "System", "aero" to "Aero", "crosshair" to "Crosshair", "dot" to "Dot").forEach { (id, label) ->
                    FilterChip(selected = cursorStyle == id, onClick = { onSelectCursorStyle(id) }, label = { Text(label) })
                }
            }
            Text(
                "Renders a click-through PNG overlay on Windows. Custom PNG images can be loaded in Windows Settings.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Background Air Mouse Clicking
        SettingsCard("BACKGROUND AIR MOUSE CLICKING") {
            ToggleRow("Volume Keys = Left / Right Click", volumeClickEnabled, onToggleVolumeClick)
            val overlayCtx = LocalContext.current
            val overlayAllowedNow = android.provider.Settings.canDrawOverlays(overlayCtx)
            ToggleRow("Floating Glass Click Bubble (Overlay)", floatingBubbleEnabled, onToggleFloatingBubble)
            if (!overlayAllowedNow) {
                Button(
                    onClick = { openOverlaySettings(overlayCtx) },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text("Turn On Overlay (OFF — tap to enable)")
                }
            }
            ToggleRow("Dwell-to-Click (~0.95s hold)", dwellToClickEnabled, onToggleDwellToClick)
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

        // Transport & Modes (Server vs Serverless BT HID)
        SettingsCard("TRANSPORT & MODES") {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !useBleTransport && !btHidEnabled, onClick = onSelectWifi, label = { Text("Wi-Fi") })
                FilterChip(selected = useBleTransport, onClick = onSelectBle, label = { Text("BLE GATT") })
                FilterChip(selected = btHidEnabled, onClick = { onToggleBtHid(!btHidEnabled) }, label = { Text("BT HID") })
            }
            Text(
                text = if (btHidEnabled) btHidStatus else "Wi-Fi / BLE (Windows App): Full MovoDesk feature set (screenshots, recording, file transfer, live preview).\nBluetooth HID (No App Needed): Smart TVs (Android TV / Google TV / Samsung / LG), PC, Mac & Linux for Mouse, Keyboard & TV Remote.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Honest Gamepad / XInput compatibility note
        SettingsCard("GAMEPAD & XINPUT") {
            Text(
                "Works out-of-the-box for PC games via Keyboard+Mouse emulation (WASD, Mouse Look, LMB/RMB, Space, Shift, Ctrl, R, E, G, 1–4). Analog Xbox XInput emulation requires an optional virtual driver (ViGEmBus) not bundled with MovoDesk.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Themes Selector
        SettingsCard("THEMES") {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AvailableThemes.take(2).forEach { t ->
                    FilterChip(selected = themeName == t, onClick = { onSelectTheme(t) }, label = { Text(t, fontSize = 11.sp) })
                }
            }
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                AvailableThemes.drop(2).forEach { t ->
                    FilterChip(selected = themeName == t, onClick = { onSelectTheme(t) }, label = { Text(t, fontSize = 11.sp) })
                }
            }
        }

        // Honest Labs / Future Roadmap card (no fake implementations)
        SettingsCard("LABS / FUTURE (NOT YET ACTIVE)") {
            Text(
                "Planned research items — not active or simulated in this build:\n" +
                    "• Multi-PC KVM cursor handoff\n" +
                    "• Per-app Stream Deck pad profiles\n" +
                    "• UWB / EMG / OCR / DJ / Co-op input modes\n" +
                    "• Native macOS, iOS & Smart TV receivers",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Privacy & Diagnostics
        SettingsCard("PRIVACY & DIAGNOSTICS") {
            Text("Local-only • Zero cloud backend • No account required", style = MaterialTheme.typography.bodySmall, color = MovoSecondary)
            Text("Status: ${when { btHidEnabled -> btHidStatus; useBleTransport -> bleStatus; else -> snapshot.statusMessage }}", style = MaterialTheme.typography.bodySmall)
            Text("RTT: ${snapshot.lastRttMs?.let { "$it ms" } ?: "—"} • Device: $deviceName ($deviceId)", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Permissions: Camera (QR only), Bluetooth (BLE/HID), Overlay (optional bubble), Notifications (background service).", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(
                "Android blocks background apps from reading copies silently; use the Sync Clip button on the overlay/notification or switch back to MovoDesk to push Phone -> PC clips.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text("Build Dec28-v3", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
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
private fun SettingsCard(title: String, content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(22.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(title, fontSize = 10.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.secondary)
            content()
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
