package com.movodesk.domain

data class ClipboardResult(
    val ok: Boolean,
    val kind: String,
    val bytes: Long,
    val reason: String? = null
)

/**
 * Shared validation helpers for clipboard sync (text + PNG) and ASCII HID typing.
 */
object ClipboardValidation {
    const val MAX_TEXT_UTF8_BYTES = 48_000
    const val MAX_IMAGE_BYTES = 10L * 1024L * 1024L
    const val CLIPBOARD_IMAGE_OPCODE: Byte = 0x11

    private val PNG_SIG = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    fun formatResultMessage(result: ClipboardResult): String =
        if (result.ok) {
            "Copied to PC (${result.kind}, ${result.bytes} B) — ready to Ctrl+V"
        } else {
            val detail = result.reason?.takeIf { it.isNotBlank() } ?: "Unknown clipboard error on Windows"
            "Clipboard failed: $detail"
        }

    fun isValidText(text: String?): Boolean =
        !text.isNullOrEmpty() && text.encodeToByteArray().size <= MAX_TEXT_UTF8_BYTES

    fun isValidPng(bytes: ByteArray): Boolean {
        if (bytes.size < PNG_SIG.size || bytes.size.toLong() > MAX_IMAGE_BYTES) return false
        for (i in PNG_SIG.indices) {
            if (bytes[i] != PNG_SIG[i]) return false
        }
        return true
    }

    /**
     * Maps a printable ASCII character to (shiftModMask, hidUsageCode) for serverless BT HID typing.
     */
    fun asciiToHidKey(ch: Char): Pair<Int, Int>? = when (ch) {
        in 'a'..'z' -> 0 to (0x04 + (ch - 'a'))
        in 'A'..'Z' -> 2 to (0x04 + (ch - 'A'))
        in '1'..'9' -> 0 to (0x1E + (ch - '1'))
        '0' -> 0 to 0x27
        ' ' -> 0 to 0x2C
        '\n' -> 0 to 0x28
        '.' -> 0 to 0x37
        ',' -> 0 to 0x36
        '-' -> 0 to 0x2D
        '_' -> 2 to 0x2D
        '/' -> 0 to 0x38
        ':' -> 2 to 0x33
        '?' -> 2 to 0x38
        '!' -> 2 to 0x1E
        '@' -> 2 to 0x1F
        else -> null
    }
}
