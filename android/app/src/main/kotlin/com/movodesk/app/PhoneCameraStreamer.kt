package com.movodesk.app

import android.graphics.Bitmap
import android.graphics.Matrix
import android.content.Context
import android.util.Size
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Real CameraX JPEG frame streamer using OUTPUT_IMAGE_FORMAT_RGBA_8888 and native
 * ImageProxy.toBitmap() (avoids NV21 plane stride/channel swap bugs), with proper
 * rotation + front-camera mirroring and immediate cleanup on stop/disconnect.
 */
class PhoneCameraStreamer(
    private val context: Context,
    private val onFrame: (ByteArray) -> Unit,
    private val onStatusChanged: (active: Boolean, lens: String, torchOn: Boolean, micMuted: Boolean, error: String?) -> Unit
) {
    private val executor = Executors.newSingleThreadExecutor()
    private val lastSentMs = AtomicLong(0L)
    private val active = AtomicBoolean(false)
    private var provider: ProcessCameraProvider? = null
    private var camera: Camera? = null

    @Volatile var lens: String = "back"
        private set
    @Volatile var torchOn: Boolean = false
        private set
    @Volatile var micMuted: Boolean = false
        private set
    @Volatile var targetFps: Int = 15
        private set
    @Volatile var resolution: String = "720p"
        private set

    val isActive: Boolean get() = active.get()

    fun start(
        owner: LifecycleOwner,
        requestedLens: String = lens,
        requestedRes: String = resolution,
        requestedFps: Int = targetFps
    ) {
        lens = if (requestedLens == "front") "front" else "back"
        resolution = if (requestedRes == "1080p") "1080p" else "720p"
        targetFps = requestedFps.coerceIn(5, 60)

        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            try {
                val p = future.get()
                provider = p
                p.unbindAll()

                val targetSize = if (resolution == "1080p") Size(1920, 1080) else Size(1280, 720)
                val analysis = ImageAnalysis.Builder()
                    .setTargetResolution(targetSize)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()

                val minIntervalMs = (1000L / targetFps).coerceAtLeast(16L)
                analysis.setAnalyzer(executor) { proxy ->
                    try {
                        val now = System.currentTimeMillis()
                        if (active.get() && now - lastSentMs.get() >= minIntervalMs) {
                            lastSentMs.set(now)
                            val jpeg = imageProxyToOrientedJpeg(proxy, isFront = lens == "front", quality = 80)
                            if (jpeg != null) {
                                onFrame(jpeg)
                            }
                        }
                    } finally {
                        proxy.close()
                    }
                }

                val selector = if (lens == "front") {
                    CameraSelector.DEFAULT_FRONT_CAMERA
                } else {
                    CameraSelector.DEFAULT_BACK_CAMERA
                }
                camera = p.bindToLifecycle(owner, selector, analysis)
                active.set(true)
                torchOn = false
                onStatusChanged(true, lens, torchOn, micMuted, null)
            } catch (ex: Exception) {
                active.set(false)
                onStatusChanged(false, lens, false, micMuted, ex.message ?: "Camera start failed")
            }
        }, ContextCompat.getMainExecutor(context))
    }

    fun switchLens(owner: LifecycleOwner) {
        lens = if (lens == "back") "front" else "back"
        if (active.get()) {
            start(owner, lens, resolution, targetFps)
        } else {
            onStatusChanged(false, lens, false, micMuted, null)
        }
    }

    fun toggleTorch() {
        val cam = camera ?: return
        if (!cam.cameraInfo.hasFlashUnit()) {
            onStatusChanged(active.get(), lens, false, micMuted, "Flash/torch unavailable on this lens")
            return
        }
        torchOn = !torchOn
        cam.cameraControl.enableTorch(torchOn)
        onStatusChanged(active.get(), lens, torchOn, micMuted, null)
    }

    fun toggleMicMute() {
        micMuted = !micMuted
        onStatusChanged(active.get(), lens, torchOn, micMuted, null)
    }

    fun stop() {
        active.set(false)
        torchOn = false
        ContextCompat.getMainExecutor(context).execute {
            try {
                camera?.cameraControl?.enableTorch(false)
                provider?.unbindAll()
            } catch (_: Exception) { }
            camera = null
            onStatusChanged(false, lens, false, micMuted, null)
        }
    }

    private fun imageProxyToOrientedJpeg(image: ImageProxy, isFront: Boolean, quality: Int): ByteArray? {
        var rawBmp: Bitmap? = null
        var orientedBmp: Bitmap? = null
        return try {
            rawBmp = image.toBitmap()
            val rot = image.imageInfo.rotationDegrees.toFloat()
            val matrix = Matrix()
            if (rot != 0f) {
                matrix.postRotate(rot)
            }
            if (isFront) {
                matrix.postScale(-1f, 1f)
            }
            orientedBmp = if (matrix.isIdentity) {
                rawBmp
            } else {
                Bitmap.createBitmap(rawBmp, 0, 0, rawBmp.width, rawBmp.height, matrix, true)
            }
            val out = ByteArrayOutputStream()
            orientedBmp.compress(Bitmap.CompressFormat.JPEG, quality, out)
            out.toByteArray()
        } catch (_: Exception) {
            null
        } finally {
            if (orientedBmp != null && orientedBmp !== rawBmp) {
                orientedBmp.recycle()
            }
            rawBmp?.recycle()
        }
    }
}
