package com.movodesk.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class DomainSecurityTest {
    @Test
    fun sasCode_isSixDigitsAndSensitiveToCertFingerprint() {
        val certA = ByteArray(32) { 0xAA.toByte() }
        val certB = ByteArray(32) { 0xBB.toByte() }
        val pub = ByteArray(91) { 0x11.toByte() }
        val cNonce = ByteArray(32) { 0x22.toByte() }
        val hNonce = ByteArray(32) { 0x33.toByte() }

        val codeA = CryptoTranscripts.computeSasCode(certA, "win-1", "and-1", pub, cNonce, hNonce)
        val codeB = CryptoTranscripts.computeSasCode(certB, "win-1", "and-1", pub, cNonce, hNonce)

        assertEquals(6, codeA.length)
        assertEquals(true, codeA.all { it.isDigit() })
        assertNotEquals(codeA, codeB)
    }

    @Test
    fun pairingUriParser_parsesValidQrUri() {
        val parsed = PairingUriParser.parse(
            "movodesk://pair?v=1&host=win-1&ep=192.168.1.10%3A47650&fp=abcDEF12&tok=tokenXYZ"
        )
        assertEquals("win-1", parsed.hostId)
        assertEquals("192.168.1.10:47650", parsed.endpoint)
        assertEquals("abcDEF12", parsed.certSha256Base64Url)
        assertEquals("tokenXYZ", parsed.pairTokenBase64Url)
    }

    @Test
    fun reconnectBackoff_growsAndCapsAt15Seconds() {
        assertEquals(500L, ReconnectBackoff.delayMs(0))
        assertEquals(1000L, ReconnectBackoff.delayMs(1))
        assertEquals(15_000L, ReconnectBackoff.delayMs(5))
        assertEquals(15_000L, ReconnectBackoff.delayMs(10))
    }
}
