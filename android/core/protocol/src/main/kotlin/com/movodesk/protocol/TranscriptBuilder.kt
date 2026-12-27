package com.movodesk.protocol

/**
 * Builds canonical length-prefixed transcripts (uint16_be len || raw_bytes) for signing and SAS hashing.
 * Pass raw output bytes directly into SHA256withECDSA / ECDsa.SignData(..., SHA256) (no pre-hashing).
 */
class TranscriptBuilder {
    private val segments = mutableListOf<ByteArray>()

    fun appendUtf8(value: String): TranscriptBuilder = appendBytes(value.encodeToByteArray())

    fun appendBytes(rawBytes: ByteArray): TranscriptBuilder {
        require(rawBytes.size <= 0xFFFF) { "Transcript field exceeds uint16 max length." }
        val segment = ByteArray(2 + rawBytes.size)
        segment[0] = ((rawBytes.size ushr 8) and 0xFF).toByte()
        segment[1] = (rawBytes.size and 0xFF).toByte()
        rawBytes.copyInto(segment, destinationOffset = 2)
        segments.add(segment)
        return this
    }

    fun build(): ByteArray {
        val total = segments.sumOf { it.size }
        val result = ByteArray(total)
        var offset = 0
        for (segment in segments) {
            segment.copyInto(result, destinationOffset = offset)
            offset += segment.size
        }
        return result
    }
}
