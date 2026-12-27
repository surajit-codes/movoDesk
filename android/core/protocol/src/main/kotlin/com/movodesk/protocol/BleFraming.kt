package com.movodesk.protocol

import java.io.ByteArrayOutputStream
import java.util.UUID

/**
 * Final registered 128-bit GATT UUIDs and framing constants for MovoDesk BLE v1 (ADR-002).
 */
object BleConstants {
    val SERVICE_UUID: UUID = UUID.fromString("7d2e8a10-4b3c-4f9e-9a1b-2c3d4e5f0001")
    val CONTROL_RX_UUID: UUID = UUID.fromString("7d2e8a10-4b3c-4f9e-9a1b-2c3d4e5f0002")
    val CONTROL_TX_UUID: UUID = UUID.fromString("7d2e8a10-4b3c-4f9e-9a1b-2c3d4e5f0003")
    val FAST_INPUT_RX_UUID: UUID = UUID.fromString("7d2e8a10-4b3c-4f9e-9a1b-2c3d4e5f0004")
    val DEVICE_INFO_UUID: UUID = UUID.fromString("7d2e8a10-4b3c-4f9e-9a1b-2c3d4e5f0005")

    const val TARGET_ATT_MTU = 247
    const val MINIMUM_ATT_MTU = 23
    const val ATT_HEADER_BYTES = 3
    const val AEAD_TAG_BYTES = 16
    const val AEAD_NONCE_BYTES = 12
    const val AEAD_HEADER_BYTES = 5
    const val AEAD_TOTAL_OVERHEAD_BYTES = AEAD_HEADER_BYTES + AEAD_TAG_BYTES // 21 bytes
    const val KEY_BYTES = 32
    const val IV_PREFIX_BYTES = 4

    const val HEADER_CONTROL: Byte = 0x10
    const val HEADER_FAST_INPUT: Byte = 0x20
    const val CONFIRM_MESSAGE_TYPE = "ble.confirm"
}

/**
 * 64-frame sliding replay window for uint32 BLE sequence numbers.
 * Maintain separate instances for Control RX and Fast Input RX.
 */
class ReplayWindow32 {
    private var initialized = false
    private var highestSeq: UInt = 0u
    private var bitmap: ULong = 0uL

    fun checkAndRecord(incoming: UInt): ReplayCheckResult {
        if (!initialized) {
            initialized = true
            highestSeq = incoming
            bitmap = 1uL
            return ReplayCheckResult.Accept
        }

        if (incoming > highestSeq) {
            val diff = (incoming - highestSeq).toLong()
            bitmap = if (diff >= WINDOW_SIZE) 1uL else (bitmap shl diff.toInt()) or 1uL
            highestSeq = incoming
            return ReplayCheckResult.Accept
        }

        val age = (highestSeq - incoming).toLong()
        if (age >= WINDOW_SIZE) {
            return ReplayCheckResult.TooOld
        }

        val mask = 1uL shl age.toInt()
        if ((bitmap and mask) != 0uL) {
            return ReplayCheckResult.Duplicate
        }

        bitmap = bitmap or mask
        return ReplayCheckResult.Accept
    }

    fun reset() {
        initialized = false
        highestSeq = 0u
        bitmap = 0uL
    }

    private companion object {
        const val WINDOW_SIZE = 64L
    }
}

/**
 * 1-byte chunking header codec used for BOTH handshake JSON messages (ble.hello / ble.hello_ack)
 * and post-handshake encrypted AEAD frames whenever payload exceeds negotiated ATT MTU - 3.
 * Bit 7 (0x80): IS_FINAL | Bit 6 (0x40): IS_FIRST | Bits 5..0: chunkIndex (0..63).
 */
object BleChunkCodec {
    private const val FLAG_FINAL = 0x80
    private const val FLAG_FIRST = 0x40
    private const val INDEX_MASK = 0x3F

    fun split(payload: ByteArray, attMtu: Int): List<ByteArray> {
        val maxAttPayload = maxOf(2, attMtu - BleConstants.ATT_HEADER_BYTES)
        val maxChunkData = maxAttPayload - 1

        if (payload.isEmpty()) {
            return listOf(byteArrayOf((FLAG_FIRST or FLAG_FINAL).toByte()))
        }

        val chunks = mutableListOf<ByteArray>()
        var offset = 0
        var index = 0
        while (offset < payload.size) {
            val take = minOf(maxChunkData, payload.size - offset)
            val isFirst = offset == 0
            val isFinal = offset + take >= payload.size

            var header = index and INDEX_MASK
            if (isFirst) header = header or FLAG_FIRST
            if (isFinal) header = header or FLAG_FINAL

            val chunk = ByteArray(1 + take)
            chunk[0] = header.toByte()
            payload.copyInto(chunk, destinationOffset = 1, startIndex = offset, endIndex = offset + take)
            chunks.add(chunk)

            offset += take
            index++
        }
        return chunks
    }

    class Reassembler {
        private val buffer = ByteArrayOutputStream()
        private var inProgress = false
        private var expectedIndex = 0

        fun feed(chunk: ByteArray): ByteArray? {
            if (chunk.isEmpty()) {
                throw IllegalArgumentException("BLE chunk is empty.")
            }
            val header = chunk[0].toInt() and 0xFF
            val isFirst = (header and FLAG_FIRST) != 0
            val isFinal = (header and FLAG_FINAL) != 0
            val idx = header and INDEX_MASK

            if (isFirst) {
                buffer.reset()
                inProgress = true
                expectedIndex = 0
            } else if (!inProgress || idx != (expectedIndex and INDEX_MASK)) {
                reset()
                throw IllegalArgumentException("Out-of-order BLE chunk (expected ${expectedIndex and INDEX_MASK}, got $idx).")
            }

            if (chunk.size > 1) {
                buffer.write(chunk, 1, chunk.size - 1)
            }
            expectedIndex++

            if (isFinal) {
                val complete = buffer.toByteArray()
                reset()
                return complete
            }
            return null
        }

        fun reset() {
            buffer.reset()
            inProgress = false
            expectedIndex = 0
        }
    }
}
