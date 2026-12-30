package com.movodesk.app

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import java.security.MessageDigest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class ClipboardHistoryItem(
    val id: Long,
    val text: String,
    val timestampMs: Long,
    val isFromDesk: Boolean,
    val imagePath: String? = null,
    val contentHash: String = ""
)

/**
 * Bounded local-only clipboard history (latest 50 items per tab: Phone & Desk),
 * with SHA-256 loop prevention so synced clips never echo back and forth.
 */
object ClipboardHistoryStore {
    private const val MAX_ITEMS = 50
    private var nextId = 1L

    private val _phoneItems = MutableStateFlow<List<ClipboardHistoryItem>>(emptyList())
    val phoneItems: StateFlow<List<ClipboardHistoryItem>> = _phoneItems.asStateFlow()

    private val _deskItems = MutableStateFlow<List<ClipboardHistoryItem>>(emptyList())
    val deskItems: StateFlow<List<ClipboardHistoryItem>> = _deskItems.asStateFlow()

    @Volatile
    var lastSyncedHash: String = ""

    fun sha256(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun sha256Bytes(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun isSensitiveClip(desc: ClipDescription?): Boolean {
        if (desc == null) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            desc.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
        } else {
            false
        }
    }

    fun recordPhoneCopy(text: String): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return false
        val h = sha256("T:$clean")
        if (h == lastSyncedHash) return false
        lastSyncedHash = h
        val current = _phoneItems.value.filterNot { it.text == clean && it.imagePath == null }
        _phoneItems.value = (listOf(ClipboardHistoryItem(nextId++, clean, System.currentTimeMillis(), false, contentHash = h)) + current).take(MAX_ITEMS)
        return true
    }

    /** Manual send always records & bypasses lastSyncedHash so re-sending identical text works. */
    fun recordPhoneCopyForce(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val h = sha256("T:$clean")
        lastSyncedHash = h
        val current = _phoneItems.value.filterNot { it.text == clean && it.imagePath == null }
        _phoneItems.value = (listOf(ClipboardHistoryItem(nextId++, clean, System.currentTimeMillis(), false, contentHash = h)) + current).take(MAX_ITEMS)
    }

    fun recordPhoneImage(imagePath: String, imageHash: String): Boolean {
        val syncKey = "I:$imageHash"
        if (syncKey == lastSyncedHash) return false
        lastSyncedHash = syncKey
        val current = _phoneItems.value.filterNot { it.contentHash.equals(imageHash, ignoreCase = true) }
        _phoneItems.value = (listOf(ClipboardHistoryItem(nextId++, "", System.currentTimeMillis(), false, imagePath = imagePath, contentHash = imageHash)) + current).take(MAX_ITEMS)
        return true
    }

    fun recordPhoneImageForce(imagePath: String, imageHash: String) {
        lastSyncedHash = "I:$imageHash"
        val current = _phoneItems.value.filterNot { it.contentHash.equals(imageHash, ignoreCase = true) }
        _phoneItems.value = (listOf(ClipboardHistoryItem(nextId++, "", System.currentTimeMillis(), false, imagePath = imagePath, contentHash = imageHash)) + current).take(MAX_ITEMS)
    }

    fun resetSyncHash() {
        lastSyncedHash = ""
    }

    fun recordDeskCopy(text: String): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return false
        val h = sha256("T:$clean")
        lastSyncedHash = h
        val current = _deskItems.value.filterNot { it.text == clean && it.imagePath == null }
        _deskItems.value = (listOf(ClipboardHistoryItem(nextId++, clean, System.currentTimeMillis(), true, contentHash = h)) + current).take(MAX_ITEMS)
        return true
    }

    fun recordDeskImage(imagePath: String, imageHash: String = "") {
        if (imageHash.isNotBlank()) {
            lastSyncedHash = "I:$imageHash"
        }
        val current = _deskItems.value.filterNot {
            (imageHash.isNotBlank() && it.contentHash.equals(imageHash, ignoreCase = true)) || it.imagePath == imagePath
        }
        _deskItems.value = (listOf(ClipboardHistoryItem(nextId++, "", System.currentTimeMillis(), true, imagePath = imagePath, contentHash = imageHash)) + current).take(MAX_ITEMS)
    }

    fun deleteItem(isDesk: Boolean, id: Long) {
        if (isDesk) {
            _deskItems.value = _deskItems.value.filterNot { it.id == id }
        } else {
            _phoneItems.value = _phoneItems.value.filterNot { it.id == id }
        }
    }

    fun deleteByContentHash(hash: String) {
        val clean = hash.trim()
        if (clean.isEmpty()) return
        _deskItems.value = _deskItems.value.filterNot { it.contentHash.equals(clean, ignoreCase = true) }
        _phoneItems.value = _phoneItems.value.filterNot { it.contentHash.equals(clean, ignoreCase = true) }
    }

    fun deleteByText(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        _deskItems.value = _deskItems.value.filterNot { it.imagePath == null && it.text.trim() == clean }
        _phoneItems.value = _phoneItems.value.filterNot { it.imagePath == null && it.text.trim() == clean }
    }

    fun clearTab(isDesk: Boolean) {
        if (isDesk) _deskItems.value = emptyList() else _phoneItems.value = emptyList()
    }

    fun tryReadPrimaryText(context: Context, skipSensitive: Boolean): String? {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        val clip = cm.primaryClip ?: return null
        if (clip.itemCount <= 0) return null
        if (skipSensitive && isSensitiveClip(clip.description)) return null
        val text = clip.getItemAt(0).coerceToText(context)?.toString() ?: return null
        return text.ifBlank { null }
    }
}
