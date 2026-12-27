package com.movodesk.protocol

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.security.SecureRandom
import javax.crypto.AEADBadTagException

class BleSecurityTest {
    @Test
    fun ecdhHkdfAesGcm_roundTrips_andRejectsTamperedTagAndReplay() {
        val clientKp = BleSessionCrypto.generateEphemeralEcdhKeyPair()
        val hostKp = BleSessionCrypto.generateEphemeralEcdhKeyPair()

        val clientSecret = BleSessionCrypto.computeEcdhSharedSecret(clientKp.private, hostKp.public)
        val hostSecret = BleSessionCrypto.computeEcdhSharedSecret(hostKp.private, clientKp.public)
        assertArrayEquals(clientSecret, hostSecret)

        val rng = SecureRandom()
        val cNonce = ByteArray(32).also { rng.nextBytes(it) }
        val hNonce = ByteArray(32).also { rng.nextBytes(it) }

        BleSessionCrypto.derive(clientSecret, cNonce, hNonce, isHost = false).use { clientCrypto ->
            BleSessionCrypto.derive(hostSecret, cNonce, hNonce, isHost = true).use { hostCrypto ->
                val fastPayload = BinaryFrameCodec.encode(BinaryFrame.PointerDelta(1u, 12, -8, true, false))
                val encrypted = clientCrypto.encrypt(BleConstants.HEADER_FAST_INPUT, fastPayload)
                assertEquals(30, encrypted.size) // 9B pointer frame + 21B AEAD overhead

                val decrypted = hostCrypto.decryptAndCheckReplay(encrypted)
                assertNotNull(decrypted)
                assertEquals(BleConstants.HEADER_FAST_INPUT, decrypted!!.first)
                assertArrayEquals(fastPayload, decrypted.second)

                // Duplicate replay dropped
                assertNull(hostCrypto.decryptAndCheckReplay(encrypted))

                // Tampered tag rejected
                val tampered = encrypted.copyOf()
                tampered[tampered.lastIndex] = (tampered[tampered.lastIndex].toInt() xor 0xFF).toByte()
                try {
                    hostCrypto.decryptAndCheckReplay(tampered)
                    fail("Expected AEADBadTagException")
                } catch (_: AEADBadTagException) {
                    // Expected
                }
            }
        }
    }

    @Test
    fun replayWindow32_rejectsDuplicatesAndTooOld() {
        val window = ReplayWindow32()
        assertEquals(ReplayCheckResult.Accept, window.checkAndRecord(1u))
        assertEquals(ReplayCheckResult.Duplicate, window.checkAndRecord(1u))
        assertEquals(ReplayCheckResult.Accept, window.checkAndRecord(100u))
        assertEquals(ReplayCheckResult.Accept, window.checkAndRecord(50u))
        assertEquals(ReplayCheckResult.Duplicate, window.checkAndRecord(50u))
        assertEquals(ReplayCheckResult.TooOld, window.checkAndRecord(10u))
    }

    @Test
    fun chunkCodec_splitsAndReassembles_atMinimumAttMtu23() {
        val handshakeJson = "A".repeat(380).encodeToByteArray()
        val chunks = BleChunkCodec.split(handshakeJson, attMtu = BleConstants.MINIMUM_ATT_MTU)
        assertTrue(chunks.size > 15)
        assertTrue(chunks.all { it.size in 1..20 })

        val reassembler = BleChunkCodec.Reassembler()
        var complete: ByteArray? = null
        for (chunk in chunks) {
            complete = reassembler.feed(chunk)
        }
        assertArrayEquals(handshakeJson, complete)

        val encFrame = ByteArray(30) { it.toByte() }
        val smallChunks = BleChunkCodec.split(encFrame, attMtu = 23)
        assertEquals(2, smallChunks.size)
        assertNull(reassembler.feed(smallChunks[0]))
        assertArrayEquals(encFrame, reassembler.feed(smallChunks[1]))
    }
}
