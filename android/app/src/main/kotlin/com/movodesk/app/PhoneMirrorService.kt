package com.movodesk.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import androidx.core.app.NotificationCompat
import java.io.ByteArrayOutputStream

/**
 * Android 14/15 compliant MediaProjection foreground service that streams
 * resized JPEG frames of the phone screen strictly over the authenticated local LAN
 * session to MovoDesk's standalone PhoneMirrorWindow on Windows.
 */
class PhoneMirrorService : Service() {
    companion object {
        const val CHANNEL_ID = "movodesk_phone_mirror"
        const val NOTIFICATION_ID = 4766
        const val ACTION_START = "com.movodesk.app.MIRROR_START"
        const val ACTION_STOP = "com.movodesk.app.MIRROR_STOP"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_RESULT_DATA = "result_data"

        @Volatile
        var frameSender: ((ByteArray) -> Unit)? = null
        @Volatile
        var isRunning: Boolean = false
            private set

        fun stop(context: Context) {
            context.startService(Intent(context, PhoneMirrorService::class.java).setAction(ACTION_STOP))
        }
    }

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var handlerThread: HandlerThread? = null
    private var bgHandler: Handler? = null
    private var lastFrameSentMs = 0L
    private val jpegOut = ByteArrayOutputStream(65536)

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CHANNEL_ID, "Phone Screen Mirror", NotificationManager.IMPORTANCE_LOW)
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(ch)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopProjectionAndSelf()
            return START_NOT_STICKY
        }

        val notif = buildNotification()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(NOTIFICATION_ID, notif)
        }

        val code = intent?.getIntExtra(EXTRA_RESULT_CODE, 0) ?: 0
        @Suppress("DEPRECATION")
        val data: Intent? = intent?.getParcelableExtra(EXTRA_RESULT_DATA)
        if (code == 0 || data == null) {
            stopProjectionAndSelf()
            return START_NOT_STICKY
        }

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        val mp = mpm.getMediaProjection(code, data) ?: run {
            stopProjectionAndSelf()
            return START_NOT_STICKY
        }
        projection = mp
        isRunning = true

        handlerThread = HandlerThread("MovoDeskMirror").apply { start() }
        bgHandler = Handler(handlerThread!!.looper)

        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopProjectionAndSelf()
            }
        }, bgHandler)

        val dm = resources.displayMetrics
        val w = (dm.widthPixels / 2).coerceIn(360, 720)
        val h = (dm.heightPixels / 2).coerceIn(640, 1280)
        val reader = ImageReader.newInstance(w, h, PixelFormat.RGBA_8888, 2)
        imageReader = reader

        reader.setOnImageAvailableListener({ ir ->
            val img = ir.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                val now = System.currentTimeMillis()
                if (now - lastFrameSentMs < 40L) return@setOnImageAvailableListener // ~25 FPS target
                lastFrameSentMs = now

                val plane = img.planes[0]
                val buf = plane.buffer
                val pixelStride = plane.pixelStride
                val rowStride = plane.rowStride
                val rowPadding = rowStride - pixelStride * w
                val bmp = Bitmap.createBitmap(w + rowPadding / pixelStride, h, Bitmap.Config.ARGB_8888)
                bmp.copyPixelsFromBuffer(buf)
                val cropped = if (rowPadding == 0) bmp else Bitmap.createBitmap(bmp, 0, 0, w, h).also { bmp.recycle() }

                jpegOut.reset()
                cropped.compress(Bitmap.CompressFormat.JPEG, 52, jpegOut)
                cropped.recycle()

                frameSender?.invoke(jpegOut.toByteArray())
            } catch (_: Exception) {
            } finally {
                img.close()
            }
        }, bgHandler)

        virtualDisplay = mp.createVirtualDisplay(
            "MovoDeskPhoneMirror",
            w, h, dm.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface, null, bgHandler
        )
        return START_NOT_STICKY
    }

    private fun stopProjectionAndSelf() {
        isRunning = false
        try { virtualDisplay?.release() } catch (_: Exception) { }
        try { imageReader?.close() } catch (_: Exception) { }
        try { projection?.stop() } catch (_: Exception) { }
        virtualDisplay = null
        imageReader = null
        projection = null
        handlerThread?.quitSafely()
        handlerThread = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun buildNotification(): Notification {
        val stopIntent = PendingIntent.getService(
            this, 21,
            Intent(this, PhoneMirrorService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .setContentTitle("MovoDesk Screen Mirror")
            .setContentText("Mirroring phone screen to Windows PC over LAN")
            .setOngoing(true)
            .addAction(0, "Stop Mirror", stopIntent)
            .build()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        stopProjectionAndSelf()
        super.onDestroy()
    }
}
