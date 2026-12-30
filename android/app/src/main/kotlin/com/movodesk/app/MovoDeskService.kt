package com.movodesk.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.VolumeProvider
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.movodesk.data.transport.BleGattClient
import com.movodesk.data.transport.MovoDeskSessionClient
import com.movodesk.domain.AirMouseConfig
import com.movodesk.domain.AirMouseProcessor
import com.movodesk.domain.PairedHost
import com.movodesk.platform.android.AirMouseSensorReader
import com.movodesk.platform.android.AndroidKeystoreIdentity
import com.movodesk.platform.android.BtHidController
import com.movodesk.platform.android.PairedHostStore
import com.movodesk.protocol.MouseButtonAction
import com.movodesk.protocol.MouseButtonCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * Keeps the authenticated WebSocket/BLE/BT-HID session and Air Mouse sensor loop alive in background.
 * Provides 3 real background clicking options:
 * - Option A: Hardware Volume Up/Down click intercept via MediaSession (toggleable)
 * - Option B: Persistent notification Left / Right / Pause / Disconnect actions
 * - Option C: Optional floating click bubble overlay (SYSTEM_ALERT_WINDOW)
 */
class MovoDeskService : Service() {
    companion object {
        const val CHANNEL_ID = "movodesk_connection"
        const val LINK_CHANNEL_ID = "movodesk_alerts_v2"
        const val NOTIFICATION_ID = 4765
        private val URL_REGEX = Regex("""https?://[^\s<>"{}|\\^`\[\]]+""", RegexOption.IGNORE_CASE)
        const val ACTION_DISCONNECT = "com.movodesk.app.ACTION_DISCONNECT"
        const val ACTION_LEFT_CLICK = "com.movodesk.app.ACTION_LEFT_CLICK"
        const val ACTION_RIGHT_CLICK = "com.movodesk.app.ACTION_RIGHT_CLICK"
        const val ACTION_RECENTER = "com.movodesk.app.ACTION_RECENTER"
        const val ACTION_TOGGLE_PAUSE = "com.movodesk.app.ACTION_TOGGLE_PAUSE"

        @Volatile
        var pendingClipboardTextSender: ((String) -> Unit)? = null

        @Volatile
        var pendingDwellThresholdUpdater: ((Long) -> Unit)? = null

        fun start(context: Context) {
            val intent = Intent(context, MovoDeskService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }

    inner class LocalBinder : Binder() {
        fun getService(): MovoDeskService = this@MovoDeskService
    }

    private val binder = LocalBinder()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    lateinit var identity: AndroidKeystoreIdentity
        private set
    lateinit var hostStore: PairedHostStore
        private set
    lateinit var sessionClient: MovoDeskSessionClient
        private set
    lateinit var bleClient: BleGattClient
        private set
    lateinit var btHidController: BtHidController
        private set
    val airProcessor = AirMouseProcessor()

    private var airSensorReader: AirMouseSensorReader? = null
    private var mediaSession: MediaSession? = null
    private var silentAudioTrack: android.media.AudioTrack? = null
    private var floatingBubble: FloatingClickBubble? = null
    private var partialWakeLock: android.os.PowerManager.WakeLock? = null
    private var wifiLock: android.net.wifi.WifiManager.WifiLock? = null

    @Volatile
    private var airActive: Boolean = false

    @Volatile
    private var airPausedFromNotification: Boolean = false

    @Volatile
    private var airConfig: AirMouseConfig = AirMouseConfig()

    @Volatile
    private var dwellToClickEnabled: Boolean = false
    @Volatile
    private var dwellThresholdMs: Long = 800L
    private var dwellAccumulatedMs: Long = 0L
    private var dwellFiredForHold: Boolean = false
    private var lastSampleTimeMs: Long = 0L

    private var volumeClickEnabled: Boolean = false

    var onHostPairedCallback: ((PairedHost) -> Unit)? = null
    var onAirMouseStoppedByOverlay: (() -> Unit)? = null

    val isAirSensorAvailable: Boolean
        get() = airSensorReader?.isAvailable == true

    val airSensorName: String
        get() = airSensorReader?.sensorName ?: "Unavailable"

    val isAirMouseActive: Boolean
        get() = airActive && !airPausedFromNotification

    fun triggerClick(button: MouseButtonCode) = performBackgroundClick(button)

    private fun extractClipboardPngBytes(clip: android.content.ClipData): ByteArray? {
        if (clip.itemCount <= 0) return null
        val item = clip.getItemAt(0)
        val uri = item.uri ?: return null
        val resolverMime = try { contentResolver.getType(uri) ?: "" } catch (_: Exception) { "" }
        val descHasImage = clip.description?.hasMimeType("image/*") == true ||
            (0 until (clip.description?.mimeTypeCount ?: 0)).any {
                clip.description?.getMimeType(it)?.startsWith("image/", ignoreCase = true) == true
            }
        if (!resolverMime.startsWith("image/", ignoreCase = true) && !descHasImage) return null
        return try {
            val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
            if (com.movodesk.domain.ClipboardValidation.isValidPng(bytes)) {
                bytes
            } else {
                val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
                val out = java.io.ByteArrayOutputStream()
                bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                bmp.recycle()
                out.toByteArray()
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun saveClipboardImageToCache(prefix: String, pngBytes: ByteArray): java.io.File? {
        return try {
            val dir = java.io.File(cacheDir, "clipboard").apply { mkdirs() }
            val file = java.io.File(dir, "$prefix-${System.currentTimeMillis()}.png")
            file.writeBytes(pngBytes)
            file
        } catch (_: Exception) {
            null
        }
    }

    fun autoSyncPhoneClipboard(): Boolean {
        val prefs = getSharedPreferences("movodesk_ui_prefs", Context.MODE_PRIVATE)
        if (!prefs.getBoolean("pc_perm_clip", true) || !prefs.getBoolean("auto_sync_clipboard", true)) return false
        if (sessionClient.snapshot.value.state != com.movodesk.domain.SessionState.AUTHENTICATED) return false
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager ?: return false
        val clip = cm.primaryClip ?: return false
        if (clip.itemCount <= 0) return false
        if (ClipboardHistoryStore.isSensitiveClip(clip.description)) return false
        val clipTs = try { clip.description?.timestamp ?: 0L } catch (_: Exception) { 0L }
        val lastSavedTs = prefs.getLong("last_synced_clip_ts", 0L)
        if (clipTs > 0L && clipTs == lastSavedTs) return false
        val lastSavedHash = prefs.getString("last_synced_clip_hash", "") ?: ""
        if (ClipboardHistoryStore.lastSyncedHash.isEmpty() && lastSavedHash.isNotEmpty()) {
            ClipboardHistoryStore.lastSyncedHash = lastSavedHash
        }
        val pngBytes = extractClipboardPngBytes(clip)
        if (pngBytes != null) {
            val hash = ClipboardHistoryStore.sha256Bytes(pngBytes)
            if ("I:$hash" == ClipboardHistoryStore.lastSyncedHash || "I:$hash" == lastSavedHash) {
                if (clipTs > 0L) prefs.edit().putLong("last_synced_clip_ts", clipTs).apply()
                return false
            }
            val file = saveClipboardImageToCache("phone-clip", pngBytes) ?: return false
            if (ClipboardHistoryStore.recordPhoneImage(file.absolutePath, hash)) {
                prefs.edit()
                    .putString("last_synced_clip_hash", ClipboardHistoryStore.lastSyncedHash)
                    .putLong("last_synced_clip_ts", clipTs)
                    .apply()
                sessionClient.sendClipboardImagePng(pngBytes)
                return true
            }
            return false
        }
        val text = clip.getItemAt(0).coerceToText(this)?.toString() ?: return false
        if (ClipboardHistoryStore.recordPhoneCopy(text)) {
            prefs.edit()
                .putString("last_synced_clip_hash", ClipboardHistoryStore.lastSyncedHash)
                .putLong("last_synced_clip_ts", clipTs)
                .apply()
            sessionClient.sendClipboardText(text)
            return true
        } else if (clipTs > 0L) {
            prefs.edit().putLong("last_synced_clip_ts", clipTs).apply()
        }
        return false
    }

    fun sendPhoneClipboardToTarget(): String {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            ?: return "Clipboard unavailable"
        val clip = cm.primaryClip ?: return "Clipboard is empty"
        if (clip.itemCount == 0) return "Clipboard is empty"
        val item = clip.getItemAt(0)
        val clipTs = try { clip.description?.timestamp ?: 0L } catch (_: Exception) { 0L }

        // Check for image URI first (companion app only)
        val pngBytes = extractClipboardPngBytes(clip)
        if (pngBytes != null) {
            if (btHidController.isConnected) {
                return "Image clipboard sync requires the MovoDesk Windows app."
            }
            val hash = ClipboardHistoryStore.sha256Bytes(pngBytes)
            val file = saveClipboardImageToCache("phone-clip", pngBytes)
            if (file != null) {
                ClipboardHistoryStore.recordPhoneImageForce(file.absolutePath, hash)
                getSharedPreferences("movodesk_ui_prefs", Context.MODE_PRIVATE)
                    .edit()
                    .putString("last_synced_clip_hash", ClipboardHistoryStore.lastSyncedHash)
                    .putLong("last_synced_clip_ts", clipTs)
                    .apply()
            }
            sessionClient.sendClipboardImagePng(pngBytes)
            return "Sent image to PC clipboard"
        }

        val text = item.coerceToText(this)?.toString()
        if (text.isNullOrEmpty()) return "Clipboard is empty"
        return if (btHidController.isConnected) {
            Thread { btHidController.typeText(text) }.start()
            "Typing clipboard text to TV / HID..."
        } else {
            ClipboardHistoryStore.recordPhoneCopyForce(text)
            getSharedPreferences("movodesk_ui_prefs", Context.MODE_PRIVATE)
                .edit()
                .putString("last_synced_clip_hash", ClipboardHistoryStore.lastSyncedHash)
                .putLong("last_synced_clip_ts", clipTs)
                .apply()
            sessionClient.sendClipboardText(text)
            "Sent text to PC clipboard"
        }
    }

    private fun writeTextToAndroidClipboard(text: String) {
        if (text.startsWith("clip_delete_hash:", ignoreCase = true)) {
            val hash = text.substring("clip_delete_hash:".length).trim()
            serviceScope.launch { ClipboardHistoryStore.deleteByContentHash(hash) }
            return
        }
        if (text.startsWith("clip_delete:", ignoreCase = true)) {
            val target = text.substring("clip_delete:".length).trim()
            serviceScope.launch { ClipboardHistoryStore.deleteByText(target) }
            return
        }
        serviceScope.launch {
            ClipboardHistoryStore.recordDeskCopy(text)
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("MovoDesk", text))
            val newTs = try { cm?.primaryClipDescription?.timestamp ?: 0L } catch (_: Exception) { 0L }
            getSharedPreferences("movodesk_ui_prefs", Context.MODE_PRIVATE)
                .edit()
                .putString("last_synced_clip_hash", ClipboardHistoryStore.lastSyncedHash)
                .putLong("last_synced_clip_ts", newTs)
                .apply()
            showReceivedLinksNotification(text)
        }
    }

    private fun writePngToAndroidClipboard(pngBytes: ByteArray) {
        serviceScope.launch(Dispatchers.IO) {
            try {
                val hash = ClipboardHistoryStore.sha256Bytes(pngBytes)
                val file = saveClipboardImageToCache("pc-clip", pngBytes) ?: return@launch
                val uri = androidx.core.content.FileProvider.getUriForFile(
                    this@MovoDeskService,
                    "${packageName}.fileprovider",
                    file
                )
                serviceScope.launch(Dispatchers.Main.immediate) {
                    ClipboardHistoryStore.recordDeskImage(file.absolutePath, hash)
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                    cm?.setPrimaryClip(android.content.ClipData.newUri(contentResolver, "MovoDesk Image", uri))
                    val newTs = try { cm?.primaryClipDescription?.timestamp ?: 0L } catch (_: Exception) { 0L }
                    getSharedPreferences("movodesk_ui_prefs", Context.MODE_PRIVATE)
                        .edit()
                        .putString("last_synced_clip_hash", ClipboardHistoryStore.lastSyncedHash)
                        .putLong("last_synced_clip_ts", newTs)
                        .apply()
                }
            } catch (_: Exception) { }
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()

        identity = AndroidKeystoreIdentity(this)
        hostStore = PairedHostStore(this)
        bleClient = BleGattClient(
            context = this,
            deviceId = identity.deviceId,
            signTranscriptP1363 = { transcript -> identity.signTranscriptP1363(transcript) }
        )
        btHidController = BtHidController(this)
        sessionClient = MovoDeskSessionClient(
            deviceId = identity.deviceId,
            deviceName = identity.deviceName,
            publicKeySpkiBase64Url = identity.publicKeySpkiBase64Url(),
            publicKeySpkiBytes = identity.publicKeySpkiBytes(),
            signTranscriptP1363 = { transcript -> identity.signTranscriptP1363(transcript) },
            onHostPaired = { host ->
                hostStore.saveHost(host)
                onHostPairedCallback?.invoke(host)
            }
        ).apply {
            onRemoteClipboardText = { text -> writeTextToAndroidClipboard(text) }
            onRemoteClipboardImagePng = { png -> writePngToAndroidClipboard(png) }
        }

        floatingBubble = FloatingClickBubble(
            context = this,
            onLeftClick = { performBackgroundClick(MouseButtonCode.LEFT) },
            onRightClick = { performBackgroundClick(MouseButtonCode.RIGHT) },
            onDragToggle = { locked -> performBackgroundDrag(locked) },
            onPauseAirMouse = { toggleAirPause() },
            onClose = {
                // Closing the overlay immediately stops Air Mouse sensor loop & syncs UI toggle
                airActive = false
                airPausedFromNotification = true
                airSensorReader?.stop()
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIFICATION_ID, buildNotification("Air Mouse Stopped"))
                onAirMouseStoppedByOverlay?.invoke()
            }
        )

        airSensorReader = AirMouseSensorReader(this) { wx, wy, wz, dt ->
            if (!airActive || airPausedFromNotification) return@AirMouseSensorReader
            val delta = airProcessor.processGyroSample(wx, wy, wz, dt, airConfig)
            if (delta != null) {
                dwellAccumulatedMs = 0L
                dwellFiredForHold = false
                if (btHidController.isConnected) {
                    btHidController.sendMouseReport(0, delta.dx.toInt(), delta.dy.toInt())
                } else {
                    sessionClient.sendPointerDelta(
                        dx = delta.dx,
                        dy = delta.dy,
                        isAirMouse = true,
                        coalesced = delta.coalesced
                    )
                }
            } else if (dwellToClickEnabled && airActive) {
                val now = System.currentTimeMillis()
                val step = if (lastSampleTimeMs == 0L) 16L else (now - lastSampleTimeMs).coerceIn(1L, 100L)
                lastSampleTimeMs = now
                dwellAccumulatedMs += step
                if (!dwellFiredForHold && dwellAccumulatedMs >= dwellThresholdMs) {
                    dwellFiredForHold = true
                    performBackgroundClick(MouseButtonCode.LEFT)
                }
            }
        }

        val initialNotification = buildNotification("Ready to connect")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                initialNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            )
        } else {
            startForeground(NOTIFICATION_ID, initialNotification)
        }

        serviceScope.launch {
            sessionClient.snapshot.collectLatest { snap ->
                val hostLabel = snap.activeHostName ?: "PC"
                val text = when {
                    snap.isRecording -> "Recording active on $hostLabel"
                    snap.isPreviewActive -> "Viewing $hostLabel"
                    snap.state.name == "AUTHENTICATED" -> {
                        val rtt = snap.lastRttMs?.let { " • ${it}ms" } ?: ""
                        "Connected to $hostLabel$rtt"
                    }
                    btHidController.isConnected -> "BT HID: ${btHidController.connectedDeviceName.value ?: "Device"}"
                    else -> snap.statusMessage
                }
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIFICATION_ID, buildNotification(text))
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCONNECT -> {
                shutdownAllAndStop()
                return START_NOT_STICKY
            }
            ACTION_LEFT_CLICK -> performBackgroundClick(MouseButtonCode.LEFT)
            ACTION_RIGHT_CLICK -> performBackgroundClick(MouseButtonCode.RIGHT)
            ACTION_RECENTER -> airProcessor.recenter()
            ACTION_TOGGLE_PAUSE -> toggleAirPause()
        }
        return START_STICKY
    }

    fun updateAirMouseState(active: Boolean, config: AirMouseConfig, resetCalibration: Boolean = false) {
        airConfig = config
        airActive = active
        if (active) {
            airPausedFromNotification = false
        }
        if (resetCalibration && isAirSensorAvailable) {
            airProcessor.resetCalibration()
        }
        if (active && isAirSensorAvailable) {
            airSensorReader?.start()
        } else {
            airSensorReader?.stop()
        }
    }

    fun setDwellToClickEnabled(enabled: Boolean) {
        dwellToClickEnabled = enabled
        dwellAccumulatedMs = 0L
        dwellFiredForHold = false
        lastSampleTimeMs = 0L
    }

    fun setDwellThresholdMs(ms: Long) {
        dwellThresholdMs = ms.coerceIn(100L, 2000L)
        dwellAccumulatedMs = 0L
        dwellFiredForHold = false
        lastSampleTimeMs = 0L
    }

    private fun ensureLocksAcquired() {
        if (partialWakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            partialWakeLock = pm?.newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "MovoDesk::AirMouseWakeLock")
                ?.apply { setReferenceCounted(false) }
        }
        if (partialWakeLock?.isHeld == false) {
            try { partialWakeLock?.acquire(4 * 60 * 60 * 1000L) } catch (_: Exception) { }
        }
        if (wifiLock == null) {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as? android.net.wifi.WifiManager
            @Suppress("DEPRECATION")
            val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                android.net.wifi.WifiManager.WIFI_MODE_FULL_LOW_LATENCY
            } else {
                android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF
            }
            wifiLock = wm?.createWifiLock(mode, "MovoDesk::WifiLock")?.apply { setReferenceCounted(false) }
        }
        if (wifiLock?.isHeld == false) {
            try { wifiLock?.acquire() } catch (_: Exception) { }
        }
    }

    private fun releaseLocks() {
        try { if (partialWakeLock?.isHeld == true) partialWakeLock?.release() } catch (_: Exception) { }
        try { if (wifiLock?.isHeld == true) wifiLock?.release() } catch (_: Exception) { }
    }

    fun setVolumeClickEnabled(enabled: Boolean) {
        volumeClickEnabled = enabled
        if (enabled) {
            ensureLocksAcquired()
            // Start a silent zero-CPU AudioTrack so Android keeps routing hardware volume presses
            // into our MediaSession VolumeProvider even when the screen is turned OFF.
            if (silentAudioTrack == null) {
                try {
                    val sampleRate = 8000
                    val minBuf = android.media.AudioTrack.getMinBufferSize(
                        sampleRate,
                        android.media.AudioFormat.CHANNEL_OUT_MONO,
                        android.media.AudioFormat.ENCODING_PCM_16BIT
                    ).coerceAtLeast(1024)
                    val silence = ByteArray(minBuf)
                    val track = android.media.AudioTrack.Builder()
                        .setAudioAttributes(
                            android.media.AudioAttributes.Builder()
                                .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build()
                        )
                        .setAudioFormat(
                            android.media.AudioFormat.Builder()
                                .setEncoding(android.media.AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(sampleRate)
                                .setChannelMask(android.media.AudioFormat.CHANNEL_OUT_MONO)
                                .build()
                        )
                        .setBufferSizeInBytes(minBuf)
                        .setTransferMode(android.media.AudioTrack.MODE_STATIC)
                        .build()
                    track.write(silence, 0, silence.size)
                    track.setLoopPoints(0, silence.size / 2, -1)
                    track.setVolume(0f)
                    track.play()
                    silentAudioTrack = track
                } catch (_: Exception) { }
            }
            if (mediaSession == null) {
                val session = MediaSession(this, "MovoDeskAirMouse")
                @Suppress("DEPRECATION")
                session.setFlags(
                    MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS
                )
                session.setPlaybackState(
                    PlaybackState.Builder()
                        .setActions(PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE)
                        .setState(PlaybackState.STATE_PLAYING, 0L, 1f)
                        .build()
                )
                session.setPlaybackToRemote(object : VolumeProvider(VOLUME_CONTROL_RELATIVE, 100, 50) {
                    override fun onAdjustVolume(direction: Int) {
                        if (direction > 0) {
                            performBackgroundClick(MouseButtonCode.LEFT)
                        } else if (direction < 0) {
                            performBackgroundClick(MouseButtonCode.RIGHT)
                        }
                        // Keep centered away from 0/max so volume presses never hit a ceiling.
                        currentVolume = 50
                    }
                })
                session.isActive = true
                mediaSession = session
            }
        } else {
            try { silentAudioTrack?.stop() } catch (_: Exception) { }
            try { silentAudioTrack?.release() } catch (_: Exception) { }
            silentAudioTrack = null
            mediaSession?.isActive = false
            mediaSession?.release()
            mediaSession = null
        }
    }

    fun setFloatingBubbleEnabled(enabled: Boolean): Boolean {
        val bubble = floatingBubble ?: return false
        return if (enabled) {
            if (bubble.canDrawOverlays()) {
                bubble.show()
                true
            } else {
                false
            }
        } else {
            bubble.hide()
            true
        }
    }

    private fun performBackgroundClick(button: MouseButtonCode) {
        if (btHidController.isConnected) {
            val mask = if (button == MouseButtonCode.RIGHT) 2 else 1
            btHidController.sendMouseReport(mask, 0, 0)
            btHidController.sendMouseReport(0, 0, 0)
        } else {
            sessionClient.sendMouseButton(button, MouseButtonAction.CLICK)
        }
    }

    private fun performBackgroundDrag(locked: Boolean) {
        if (btHidController.isConnected) {
            btHidController.sendMouseReport(if (locked) 1 else 0, 0, 0)
        } else {
            sessionClient.sendMouseButton(
                MouseButtonCode.LEFT,
                if (locked) MouseButtonAction.DOWN else MouseButtonAction.UP
            )
        }
    }

    private fun toggleAirPause() {
        airPausedFromNotification = !airPausedFromNotification
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val stateLabel = if (airPausedFromNotification) "Air Mouse Paused" else "Air Mouse Active"
        nm.notify(NOTIFICATION_ID, buildNotification(stateLabel))
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Keep active session, wake locks, and PC->Phone clipboard receiver alive in background
        // until the user explicitly taps Disconnect.
        val connected = sessionClient.snapshot.value.state == com.movodesk.domain.SessionState.AUTHENTICATED
                || bleClient.authenticated.value
                || btHidController.isConnected
        if (!connected && !airActive) {
            shutdownAllAndStop()
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        cleanupResources()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun shutdownAllAndStop() {
        cleanupResources()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun cleanupResources() {
        airActive = false
        airSensorReader?.stop()
        floatingBubble?.hide()
        setVolumeClickEnabled(false)
        releaseLocks()
        btHidController.stop()
        bleClient.disconnect()
        sessionClient.disconnect()
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "MovoDesk Connection",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps your active MovoDesk PC connection and background Air Mouse clicks alive."
            }
            nm.createNotificationChannel(channel)

            val soundUri = android.net.Uri.parse("android.resource://$packageName/${R.raw.movodesk_notify}")
            val soundAttrs = android.media.AudioAttributes.Builder()
                .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val linkChannel = NotificationChannel(
                LINK_CHANNEL_ID,
                "Received Text, Links & Files",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "Plays your MovoDesk alert sound for incoming clipboard text, websites, and files."
                setSound(soundUri, soundAttrs)
                enableVibration(true)
            }
            nm.createNotificationChannel(linkChannel)
        }
    }

    fun showFileReceivedNotification(fileName: String, sizeBytes: Long) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val nid = (System.currentTimeMillis() and 0xFFFF).toInt() + 2000
        val openDownloads = Intent(android.app.DownloadManager.ACTION_VIEW_DOWNLOADS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pi = PendingIntent.getActivity(
            this,
            nid,
            openDownloads,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val sizeText = if (sizeBytes > 1024 * 1024) {
            String.format("%.1f MB", sizeBytes / (1024.0 * 1024.0))
        } else if (sizeBytes > 0) {
            String.format("%.1f KB", sizeBytes / 1024.0)
        } else "Saved"
        val soundUri = android.net.Uri.parse("android.resource://$packageName/${R.raw.movodesk_notify}")
        val notif = NotificationCompat.Builder(this, LINK_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("File received from PC")
            .setContentText("$fileName ($sizeText) → Downloads/MovoDesk")
            .setSound(soundUri)
            .setAutoCancel(true)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pi)
            .addAction(0, "Open Downloads", pi)
            .build()
        nm.notify(nid, notif)
    }

    fun showReceivedLinksNotification(text: String) {
        val urls = URL_REGEX.findAll(text)
            .map { it.value.trimEnd('.', ',', ')', ';') }
            .distinct()
            .take(5)
            .toList()
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val baseId = (System.currentTimeMillis() and 0xFFFF).toInt() + 1000
        val soundUri = android.net.Uri.parse("android.resource://$packageName/${R.raw.movodesk_notify}")

        if (urls.isEmpty()) {
            val clean = text.trim()
            if (clean.isEmpty()) return
            val openApp = PendingIntent.getActivity(
                this,
                baseId,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val notif = NotificationCompat.Builder(this, LINK_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_edit)
                .setContentTitle("Clipboard text received from PC")
                .setContentText(clean)
                .setStyle(NotificationCompat.BigTextStyle().bigText(clean.take(400)))
                .setSound(soundUri)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(openApp)
                .build()
            nm.notify(baseId, notif)
            return
        }

        if (urls.size == 1) {
            val url = urls.first()
            val viewIntent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            // Auto-open immediately only if user enabled "Auto-Open Copied Links" (OFF by default)
            val autoOpen = getSharedPreferences("movodesk_ui_prefs", Context.MODE_PRIVATE)
                .getBoolean("auto_open_links", false)
            if (autoOpen) {
                runCatching { startActivity(viewIntent) }
            }
            val openPi = PendingIntent.getActivity(
                this,
                baseId,
                viewIntent,
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val isYt = url.contains("youtube.com", true) || url.contains("youtu.be", true)
            val notif = NotificationCompat.Builder(this, LINK_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_share)
                .setContentTitle(if (isYt) "YouTube link received — open?" else "Website received — open?")
                .setContentText(url)
                .setStyle(NotificationCompat.BigTextStyle().bigText(url))
                .setSound(soundUri)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setContentIntent(openPi)
                .addAction(0, if (isYt) "Open Video" else "Open", openPi)
                .build()
            nm.notify(baseId, notif)
        } else {
            urls.forEachIndexed { idx, url ->
                val nid = baseId + idx
                val viewIntent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val openPi = PendingIntent.getActivity(
                    this,
                    nid,
                    viewIntent,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
                )
                val host = runCatching { android.net.Uri.parse(url).host }.getOrNull() ?: url
                val notif = NotificationCompat.Builder(this, LINK_CHANNEL_ID)
                    .setSmallIcon(android.R.drawable.ic_menu_share)
                    .setContentTitle("Tab ${idx + 1} of ${urls.size}: $host")
                    .setContentText(url)
                    .setAutoCancel(true)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .setGroup("movodesk_sent_tabs")
                    .setContentIntent(openPi)
                    .addAction(0, "Open", openPi)
                    .build()
                nm.notify(nid, notif)
            }
        }
    }

    private fun serviceActionIntent(requestCode: Int, action: String): PendingIntent =
        PendingIntent.getService(
            this,
            requestCode,
            Intent(this, MovoDeskService::class.java).apply { this.action = action },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

    private fun buildNotification(statusText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val syncClipIntent = PendingIntent.getActivity(
            this,
            10,
            Intent(this, ClipboardTrampolineActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("MovoDesk")
            .setContentText(statusText)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, "Sync Clip", syncClipIntent)
            .addAction(0, "Pause Air", serviceActionIntent(13, ACTION_TOGGLE_PAUSE))
            .addAction(0, "Disconnect", serviceActionIntent(14, ACTION_DISCONNECT))
            .build()
    }
}
