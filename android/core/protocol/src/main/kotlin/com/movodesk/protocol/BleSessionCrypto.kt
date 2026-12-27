package com.movodesk.protocol

import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Mandatory BLE application-level AEAD session crypto (ADR-002):
 * Ephemeral in-RAM ECDH P-256 (standard JCA — works cleanly on minSdk 26 without Keystore PURPOSE_AGREE_KEY)
 * -> HKDF-SHA256 -> AES-256-GCM.
 *
 * Endianness note:
 * - AEAD 12-byte nonce (IV_dir || epoch || seq) and 5-byte AAD (headerByte || seq) are BIG-ENDIAN.
 * - Decrypted Fast Path binary payloads inside ciphertext remain LITTLE-ENDIAN.
 */
class BleSessionCrypto private constructor(
    private val sendKey: ByteArray,
    private val sendIvPrefix: ByteArray,
    private val recvKey: ByteArray,
    private val recvIvPrefix: ByteArray,
    private val epoch: UInt
) : AutoCloseable {

    private val controlReplay = ReplayWindow32()
    private val fastInputReplay = ReplayWindow32()
    private var sendControlSeq: UInt = 0u
    private var sendFastInputSeq: UInt = 0u
    private var disposed = false

    fun encrypt(headerByte: Byte, plaintext: ByteArray): ByteArray {
        check(!disposed) { "BleSessionCrypto is closed." }
        val seq = if (headerByte == BleConstants.HEADER_FAST_INPUT) ++sendFastInputSeq else ++sendControlSeq
        val nonce = buildNonce(sendIvPrefix, epoch, seq)
        val aad = buildAad(headerByte, seq)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(sendKey, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad)
        val cipherPlusTag = cipher.doFinal(plaintext)

        val output = ByteArray(BleConstants.AEAD_HEADER_BYTES + cipherPlusTag.size)
        output[0] = headerByte
        writeUInt32BE(output, 1, seq)
        cipherPlusTag.copyInto(output, destinationOffset = BleConstants.AEAD_HEADER_BYTES)
        return output
    }

    fun decryptAndCheckReplay(envelope: ByteArray): Pair<Byte, ByteArray>? {
        check(!disposed) { "BleSessionCrypto is closed." }
        if (envelope.size < BleConstants.AEAD_TOTAL_OVERHEAD_BYTES) {
            throw IllegalArgumentException("BLE AEAD envelope is truncated.")
        }

        val headerByte = envelope[0]
        val seq = readUInt32BE(envelope, 1)
        val nonce = buildNonce(recvIvPrefix, epoch, seq)
        val aad = buildAad(headerByte, seq)

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(recvKey, "AES"), GCMParameterSpec(128, nonce))
        cipher.updateAAD(aad)
        val plaintext = try {
            cipher.doFinal(envelope, BleConstants.AEAD_HEADER_BYTES, envelope.size - BleConstants.AEAD_HEADER_BYTES)
        } catch (ex: AEADBadTagException) {
            throw ex
        }

        // Only advance replay window AFTER AEAD tag verification succeeds.
        val window = if (headerByte == BleConstants.HEADER_FAST_INPUT) fastInputReplay else controlReplay
        if (window.checkAndRecord(seq) != ReplayCheckResult.Accept) {
            return null
        }

        return headerByte to plaintext
    }

    override fun close() {
        if (disposed) return
        disposed = true
        sendKey.fill(0)
        sendIvPrefix.fill(0)
        recvKey.fill(0)
        recvIvPrefix.fill(0)
        controlReplay.reset()
        fastInputReplay.reset()
    }

    companion object {
        fun generateEphemeralEcdhKeyPair() =
            KeyPairGenerator.getInstance("EC").apply {
                initialize(ECGenParameterSpec("secp256r1"), SecureRandom())
            }.generateKeyPair()

        fun derive(
            sharedSecret: ByteArray,
            clientNonce: ByteArray,
            hostNonce: ByteArray,
            isHost: Boolean,
            epoch: UInt = 1u
        ): BleSessionCrypto {
            val salt = clientNonce + hostNonce
            val prk = hkdfExtract(salt, sharedSecret)
            val c2h = hkdfExpand(prk, "movodesk-ble-v1-c2h".encodeToByteArray(), 36)
            val h2c = hkdfExpand(prk, "movodesk-ble-v1-h2c".encodeToByteArray(), 36)
            prk.fill(0)

            val c2hKey = c2h.copyOfRange(0, 32)
            val c2hIv = c2h.copyOfRange(32, 36)
            val h2cKey = h2c.copyOfRange(0, 32)
            val h2cIv = h2c.copyOfRange(32, 36)

            return if (isHost) {
                BleSessionCrypto(h2cKey, h2cIv, c2hKey, c2hIv, epoch)
            } else {
                BleSessionCrypto(c2hKey, c2hIv, h2cKey, h2cIv, epoch)
            }
        }

        fun buildBleTranscript(
            hostId: String,
            deviceId: String,
            clientEphPubSpki: ByteArray,
            hostEphPubSpki: ByteArray,
            clientNonce: ByteArray,
            hostNonce: ByteArray
        ): ByteArray = TranscriptBuilder()
            .appendUtf8("MovoDesk-BLE-v1")
            .appendUtf8(hostId)
            .appendUtf8(deviceId)
            .appendBytes(clientEphPubSpki)
            .appendBytes(hostEphPubSpki)
            .appendBytes(clientNonce)
            .appendBytes(hostNonce)
            .build()

        fun computeEcdhSharedSecret(privateKey: java.security.PrivateKey, peerPublicKey: java.security.PublicKey): ByteArray {
            val ka = KeyAgreement.getInstance("ECDH")
            ka.init(privateKey)
            ka.doPhase(peerPublicKey, true)
            return ka.generateSecret()
        }

        private fun buildNonce(ivPrefix: ByteArray, epoch: UInt, seq: UInt): ByteArray {
            val nonce = ByteArray(BleConstants.AEAD_NONCE_BYTES)
            ivPrefix.copyInto(nonce, 0, 0, BleConstants.IV_PREFIX_BYTES)
            writeUInt32BE(nonce, 4, epoch)
            writeUInt32BE(nonce, 8, seq)
            return nonce
        }

        private fun buildAad(headerByte: Byte, seq: UInt): ByteArray {
            val aad = ByteArray(BleConstants.AEAD_HEADER_BYTES)
            aad[0] = headerByte
            writeUInt32BE(aad, 1, seq)
            return aad
        }

        private fun hkdfExtract(salt: ByteArray, ikm: ByteArray): ByteArray =
            hmacSha256(salt, ikm)

        private fun hkdfExpand(prk: ByteArray, info: ByteArray, length: Int): ByteArray {
            val okm = ByteArray(length)
            var prev = ByteArray(0)
            var offset = 0
            var counter: Byte = 1
            while (offset < length) {
                val input = ByteArray(prev.size + info.size + 1)
                prev.copyInto(input, 0)
                info.copyInto(input, prev.size)
                input[input.lastIndex] = counter++
                prev = hmacSha256(prk, input)
                val copy = minOf(prev.size, length - offset)
                prev.copyInto(okm, offset, 0, copy)
                offset += copy
            }
            return okm
        }

        private fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(key, "HmacSHA256"))
            return mac.doFinal(data)
        }

        private fun writeUInt32BE(buf: ByteArray, offset: Int, value: UInt) {
            val v = value.toInt()
            buf[offset] = ((v ushr 24) and 0xFF).toByte()
            buf[offset + 1] = ((v ushr 16) and 0xFF).toByte()
            buf[offset + 2] = ((v ushr 8) and 0xFF).toByte()
            buf[offset + 3] = (v and 0xFF).toByte()
        }

        private fun readUInt32BE(buf: ByteArray, offset: Int): UInt {
            return (((buf[offset].toInt() and 0xFF) shl 24) or
                ((buf[offset + 1].toInt() and 0xFF) shl 16) or
                ((buf[offset + 2].toInt() and 0xFF) shl 8) or
                (buf[offset + 3].toInt() and 0xFF)).toUInt()
        }
    }
}
