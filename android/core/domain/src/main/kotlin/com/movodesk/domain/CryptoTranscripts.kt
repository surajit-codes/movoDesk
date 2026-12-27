package com.movodesk.domain

import com.movodesk.protocol.TranscriptBuilder
import java.security.MessageDigest
import java.util.Base64

/**
 * Canonical length-prefixed transcript builders and Base64url helpers (PROTOCOL.md v0.2.1).
 * Exact parity with Windows MovoDesk.Core.CryptoTranscripts.
 */
object CryptoTranscripts {
    fun buildAuthTranscript(nonce: ByteArray, hostId: String, deviceId: String): ByteArray =
        TranscriptBuilder()
            .appendUtf8("MovoDesk-Auth-v1")
            .appendBytes(nonce)
            .appendUtf8(hostId)
            .appendUtf8(deviceId)
            .build()

    fun buildSasTranscript(
        hostTlsCertSha256: ByteArray,
        hostId: String,
        deviceId: String,
        clientPubKeySpki: ByteArray,
        clientNonce: ByteArray,
        hostNonce: ByteArray
    ): ByteArray =
        TranscriptBuilder()
            .appendUtf8("MovoDesk-SAS-v1")
            .appendBytes(hostTlsCertSha256)
            .appendUtf8(hostId)
            .appendUtf8(deviceId)
            .appendBytes(clientPubKeySpki)
            .appendBytes(clientNonce)
            .appendBytes(hostNonce)
            .build()

    fun computeSasCode(
        hostTlsCertSha256: ByteArray,
        hostId: String,
        deviceId: String,
        clientPubKeySpki: ByteArray,
        clientNonce: ByteArray,
        hostNonce: ByteArray
    ): String {
        val transcript = buildSasTranscript(
            hostTlsCertSha256, hostId, deviceId, clientPubKeySpki, clientNonce, hostNonce
        )
        val hash = MessageDigest.getInstance("SHA-256").digest(transcript)
        val u32 = ((hash[0].toLong() and 0xFFL) shl 24) or
            ((hash[1].toLong() and 0xFFL) shl 16) or
            ((hash[2].toLong() and 0xFFL) shl 8) or
            (hash[3].toLong() and 0xFFL)
        return (u32 % 1_000_000L).toString().padStart(6, '0')
    }

    fun toBase64Url(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    fun fromBase64Url(value: String): ByteArray {
        require(value.isNotBlank()) { "Base64url value cannot be empty." }
        return Base64.getUrlDecoder().decode(value)
    }
}
