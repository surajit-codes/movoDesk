package com.movodesk.app

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast

/**
 * Transparent focus trampoline Activity so Quick Settings Tile, Notification actions,
 * and ACTION_PROCESS_TEXT ("Send to MovoDesk PC") can read primaryClip cleanly on Android 10+.
 */
class ClipboardTrampolineActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val processText = intent?.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
        if (!processText.isNullOrBlank()) {
            sendText(processText)
            finish()
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        val text = ClipboardHistoryStore.tryReadPrimaryText(this, skipSensitive = false)
        if (!text.isNullOrBlank()) {
            sendText(text)
        } else {
            Toast.makeText(this, "Clipboard is empty", Toast.LENGTH_SHORT).show()
        }
        finish()
    }

    private fun sendText(text: String) {
        ClipboardHistoryStore.recordPhoneCopyForce(text)
        val sender = MovoDeskService.pendingClipboardTextSender
        if (sender != null) {
            sender(text)
            Toast.makeText(this, "Sent to PC clipboard", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "Not connected to PC", Toast.LENGTH_SHORT).show()
        }
    }
}

/**
 * One-tap Quick Settings tile to push phone clipboard to the connected Windows PC.
 */
class ClipboardTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            label = "Sync Clip"
            state = Tile.STATE_INACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val intent = Intent(this, ClipboardTrampolineActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }
        startActivityAndCollapse(intent)
    }
}
