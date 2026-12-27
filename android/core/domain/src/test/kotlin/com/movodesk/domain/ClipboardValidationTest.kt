package com.movodesk.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardValidationTest {
    @Test
    fun isValidText_checksEmptyAndMaxBytes() {
        assertTrue(ClipboardValidation.isValidText("hello"))
        assertFalse(ClipboardValidation.isValidText(""))
        assertFalse(ClipboardValidation.isValidText("x".repeat(ClipboardValidation.MAX_TEXT_UTF8_BYTES + 1)))
    }

    @Test
    fun isValidPng_checksMagicBytes() {
        assertTrue(ClipboardValidation.isValidPng(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, 1)))
        assertFalse(ClipboardValidation.isValidPng(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0, 0, 0, 0, 0)))
    }

    @Test
    fun asciiToHidKey_mapsLowerUpperDigitsAndPunctuation() {
        assertEquals(0 to 0x04, ClipboardValidation.asciiToHidKey('a'))
        assertEquals(2 to 0x04, ClipboardValidation.asciiToHidKey('A'))
        assertEquals(0 to 0x1E, ClipboardValidation.asciiToHidKey('1'))
        assertEquals(0 to 0x27, ClipboardValidation.asciiToHidKey('0'))
        assertEquals(0 to 0x2C, ClipboardValidation.asciiToHidKey(' '))
        assertNull(ClipboardValidation.asciiToHidKey('✓'))
    }

    @Test
    fun formatResultMessage_includesOkAndErrorReason() {
        val okMsg = ClipboardValidation.formatResultMessage(ClipboardResult(true, "text", 24L))
        assertTrue(okMsg.contains("24 B"))
        assertTrue(okMsg.contains("Ctrl+V"))

        val errMsg = ClipboardValidation.formatResultMessage(
            ClipboardResult(false, "text", 24L, "Clipboard Sync is OFF on Windows")
        )
        assertTrue(errMsg.contains("Clipboard Sync is OFF on Windows"))
    }
}
