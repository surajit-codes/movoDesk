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
        const val NOTIFICATION_ID = 4765
        const val ACTION_DISCONNECT = "com.movodesk.app.ACTION_DISCONNECT"
        const val ACTION_LEFT_CLICK = "com.movodesk.app.ACTION_LEFT_CLICK"
        const val ACTION_RIGHT_CLICK = "com.movodesk.app.ACTION_RIGHT_CLICK"
        const val ACTION_RECENTER = "com.movodesk.app.ACTION_RECENTER"
        const val ACTION_TOGGLE_PAUSE = "com.movodesk.app.ACTION_TOGGLE_PAUSE"

        @Volatile
        var pendingClipboardTextSender: ((String) -> Unit)? = null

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

    fun sendPhoneClipboardToTarget(): String {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            ?: return "Clipboard unavailable"
        val clip = cm.primaryClip ?: return "Clipboard is empty"
        if (clip.itemCount == 0) return "Clipboard is empty"
        val item = clip.getItemAt(0)

        // Check for image URI first (companion app only)
        val uri = item.uri
        if (uri != null) {
            if (btHidController.isConnected) {
                return "Image clipboard sync requires the MovoDesk Windows app."
            }
            val mime = contentResolver.getType(uri) ?: ""
            if (mime.startsWith("image/")) {
                return try {
                    val bytes = contentResolver.openInputStream(uri)?.use { it.readBytes() }
                    if (bytes != null && com.movodesk.domain.ClipboardValidation.isValidPng(bytes)) {
                        sessionClient.sendClipboardImagePng(bytes)
                        "Sent PNG image to PC clipboard"
                    } else if (bytes != null) {
                        val bmp = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                        if (bmp != null) {
                            val out = java.io.ByteArrayOutputStream()
                            bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                            sessionClient.sendClipboardImagePng(out.toByteArray())
                            "Sent image (PNG) to PC clipboard"
                        } else "Unsupported image format"
                    } else "Could not read image"
                } catch (ex: Exception) {
                    "Image read error: ${ex.message}"
                }
            }
        }

        val text = item.coerceToText(this)?.toString()
        if (text.isNullOrEmpty()) return "Clipboard is empty"
        return if (btHidController.isConnected) {
            Thread { btHidController.typeText(text) }.start()
            "Typing clipboard text to TV / HID..."
        } else {
            sessionClient.sendClipboardText(text)
            "Sent text to PC clipboard"
        }
    }

    private fun writeTextToAndroidClipboard(text: String) {
        serviceScope.launch {
            ClipboardHistoryStore.recordDeskCopy(text)
            val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager ?: return@launch
            cm.setPrimaryClip(android.content.ClipData.newPlainText("MovoDesk", text))
        }
    }

    private fun writePngToAndroidClipboard(pngBytes: ByteArray) {
        serviceScope.launch(Dispatchers.IO) {
            try {
                val dir = java.io.File(cacheDir, "clipboard").apply { mkdirs() }
                val file = java.io.File(dir, "pc-clip.png")
                file.writeBytes(pngBytes)
                val uri = androidx.core.content.FileProvider.getUriForFile(
                    this@MovoDeskService,
                    "${packageName}.fileprovider",
                    file
                )
                serviceScope.launch(Dispatchers.Main.immediate) {
                    val cm = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager ?: return@launch
                    cm.setPrimaryClip(android.content.ClipData.newUri(contentResolver, "MovoDesk Image", uri))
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
            } else if (dwellToClickEnabled) {
                val now = System.currentTimeMillis()
                val step = if (lastSampleTimeMs == 0L) 16L else (now - lastSampleTimeMs).coerceIn(1L, 100L)
                lastSampleTimeMs = now
                dwellAccumulatedMs += step
                if (!dwellFiredForHold && dwellAccumulatedMs >= 950L) {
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
            if (mediaSession == null) {
                val session = MediaSession(this, "MovoDeskAirMouse")
                session.setPlaybackState(
                    PlaybackState.Builder()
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
            val channel = NotificationChannel(
                CHANNEL_ID,
                "MovoDesk Connection",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Keeps your active MovoDesk PC connection and background Air Mouse clicks alive."
            }
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.createNotificationChannel(channel)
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
