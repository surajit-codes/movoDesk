package com.movodesk.app

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.provider.OpenableColumns
import android.widget.Toast
import com.movodesk.data.transport.MovoDeskSessionClient.UploadQueueItem
import com.movodesk.domain.SessionState
import java.io.File

/**
 * Lightweight translucent share target so users can tap
 * Share -> "Send to PC" from Gallery, Chrome, or any app.
 */
class ShareToPcActivity : Activity() {
    private var isBound = false
    private var handled = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val svc = (service as? MovoDeskService.LocalBinder)?.getService()
            if (svc != null && !handled) {
                handled = true
                handleShareIntent(svc)
            }
            cleanupAndFinish()
        }

        override fun onServiceDisconnected(name: ComponentName?) {}
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        MovoDeskService.start(this)
        isBound = bindService(Intent(this, MovoDeskService::class.java), connection, Context.BIND_AUTO_CREATE)
        if (!isBound) {
            Toast.makeText(this, "Could not start MovoDesk service", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun handleShareIntent(svc: MovoDeskService) {
        if (svc.sessionClient.snapshot.value.state != SessionState.AUTHENTICATED) {
            Toast.makeText(this, "Connect to Windows PC first", Toast.LENGTH_SHORT).show()
            return
        }

        val action = intent?.action ?: return
        val uris = mutableListOf<Uri>()
        when (action) {
            Intent.ACTION_SEND -> {
                val streamUri = getParcelableUri(intent, Intent.EXTRA_STREAM)
                if (streamUri != null) {
                    uris.add(streamUri)
                } else {
                    val sharedText = intent.getStringExtra(Intent.EXTRA_TEXT)?.trim()
                    if (!sharedText.isNullOrEmpty()) {
                        ClipboardHistoryStore.recordPhoneCopyForce(sharedText)
                        getSharedPreferences("movodesk_ui_prefs", Context.MODE_PRIVATE)
                            .edit().putString("last_synced_clip_hash", ClipboardHistoryStore.lastSyncedHash).apply()
                        svc.sessionClient.sendClipboardText(sharedText)
                        Toast.makeText(this, "Sent to PC clipboard", Toast.LENGTH_SHORT).show()
                        return
                    }
                }
            }
            Intent.ACTION_SEND_MULTIPLE -> {
                val list = getParcelableUriList(intent, Intent.EXTRA_STREAM)
                if (list != null) uris.addAll(list)
            }
        }

        if (uris.isEmpty()) {
            Toast.makeText(this, "Nothing to send", Toast.LENGTH_SHORT).show()
            return
        }

        val uploads = uris.mapNotNull { uri -> buildUploadItem(uri) }
        if (uploads.isEmpty()) {
            Toast.makeText(this, "Could not read shared item", Toast.LENGTH_SHORT).show()
            return
        }

        svc.sessionClient.queueMultipleFileUploads(uploads)
        val label = if (uploads.size == 1) uploads[0].fileName else "${uploads.size} items"
        Toast.makeText(this, "Sending $label to PC...", Toast.LENGTH_SHORT).show()
    }

    private fun buildUploadItem(uri: Uri): UploadQueueItem? {
        val mime = contentResolver.getType(uri) ?: "application/octet-stream"
        var name = "shared-${System.currentTimeMillis()}"
        var size = -1L
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
            if (c.moveToFirst()) {
                val n = c.getString(0)
                if (!n.isNullOrBlank()) name = n
                if (!c.isNull(1)) size = c.getLong(1)
            }
        }
        if (!name.contains('.') && mime.startsWith("image/")) {
            val ext = mime.substringAfter('/').substringBefore(';').ifBlank { "png" }
            name = "$name.$ext"
        }
        return if (size > 0L) {
            UploadQueueItem(name, mime, size) { contentResolver.openInputStream(uri) }
        } else {
            // Copy to temp cache file when provider omits exact byte size
            try {
                val dir = File(cacheDir, "shared_out").apply { mkdirs() }
                val tmp = File(dir, "${System.currentTimeMillis()}_$name")
                contentResolver.openInputStream(uri)?.use { input ->
                    tmp.outputStream().use { output -> input.copyTo(output) }
                } ?: return null
                if (tmp.length() <= 0L) return null
                UploadQueueItem(name, mime, tmp.length()) { tmp.inputStream() }
            } catch (_: Exception) {
                null
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun getParcelableUri(intent: Intent, key: String): Uri? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(key, Uri::class.java)
        } else {
            intent.getParcelableExtra(key)
        }

    @Suppress("DEPRECATION")
    private fun getParcelableUriList(intent: Intent, key: String): ArrayList<Uri>? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableArrayListExtra(key, Uri::class.java)
        } else {
            intent.getParcelableArrayListExtra(key)
        }

    private fun cleanupAndFinish() {
        if (isBound) {
            try { unbindService(connection) } catch (_: Exception) {}
            isBound = false
        }
        finish()
    }
}
