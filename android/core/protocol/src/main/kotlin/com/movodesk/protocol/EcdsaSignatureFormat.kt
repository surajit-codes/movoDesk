package com.movodesk.protocol

/**
 * Converts ECDSA P-256 signatures between raw 64-byte IEEE P1363 (r || s) and ASN.1 DER.
 */
object EcdsaSignatureFormat {
    fun p1363ToDer(p1363: ByteArray): ByteArray {
        if (p1363.size != ProtocolConstants.ECDSA_P1363_SIGNATURE_LENGTH) {
            throw IllegalArgumentException(
                "IEEE P1363 P-256 signature must be 64 bytes, got ${p1363.size}."
            )
        }
        val r = encodeDerInteger(p1363.copyOfRange(0, ProtocolConstants.ECDSA_P256_SCALAR_LENGTH))
        val s = encodeDerInteger(
            p1363.copyOfRange(
                ProtocolConstants.ECDSA_P256_SCALAR_LENGTH,
                ProtocolConstants.ECDSA_P1363_SIGNATURE_LENGTH
            )
        )
        val totalLen = r.size + s.size
        val der = ByteArray(2 + totalLen)
        der[0] = 0x30
        der[1] = totalLen.toByte()
        r.copyInto(der, destinationOffset = 2)
        s.copyInto(der, destinationOffset = 2 + r.size)
        return der
    }

    fun derToP1363(der: ByteArray): ByteArray {
        if (der.size < 8 || der[0] != 0x30.toByte()) {
            throw IllegalArgumentException("Invalid ASN.1 DER ECDSA signature header.")
        }
        val seqLen = der[1].toInt() and 0xFF
        if (seqLen + 2 != der.size) {
            throw IllegalArgumentException("DER SEQUENCE length does not match buffer length.")
        }
        val (r, afterR) = readDerIntegerToScalar(der, 2)
        val (s, afterS) = readDerIntegerToScalar(der, afterR)
        if (afterS != der.size) {
            throw IllegalArgumentException("Unexpected trailing bytes in DER ECDSA signature.")
        }
        val p1363 = ByteArray(ProtocolConstants.ECDSA_P1363_SIGNATURE_LENGTH)
        r.copyInto(p1363, destinationOffset = 0)
        s.copyInto(p1363, destinationOffset = ProtocolConstants.ECDSA_P256_SCALAR_LENGTH)
        return p1363
    }

    private fun encodeDerInteger(scalar: ByteArray): ByteArray {
        var start = 0
        while (start < scalar.size - 1 && scalar[start] == 0.toByte()) {
            start++
        }
        val needsZeroPad = (scalar[start].toInt() and 0x80) != 0
        val valueLen = scalar.size - start
        val encodedLen = valueLen + if (needsZeroPad) 1 else 0
        val result = ByteArray(2 + encodedLen)
        result[0] = 0x02
        result[1] = encodedLen.toByte()
        var dest = 2
        if (needsZeroPad) {
            result[dest++] = 0x00
        }
        scalar.copyInto(result, destinationOffset = dest, startIndex = start)
        return result
    }

    private fun readDerIntegerToScalar(der: ByteArray, offset: Int): Pair<ByteArray, Int> {
        if (offset + 2 > der.size || der[offset] != 0x02.toByte()) {
            throw IllegalArgumentException("Expected ASN.1 INTEGER tag (0x02).")
        }
        val len = der[offset + 1].toInt() and 0xFF
        val start = offset + 2
        if (len <= 0 || start + len > der.size) {
            throw IllegalArgumentException("Invalid ASN.1 INTEGER length.")
        }
        var value = der.copyOfRange(start, start + len)
        if (value.size > 1 && value[0] == 0.toByte()) {
            value = value.copyOfRange(1, value.size)
        }
        if (value.size > ProtocolConstants.ECDSA_P256_SCALAR_LENGTH) {
            throw IllegalArgumentException("ECDSA P-256 scalar exceeds 32 bytes, got ${value.size}.")
        }
        val scalar = ByteArray(ProtocolConstants.ECDSA_P256_SCALAR_LENGTH)
        value.copyInto(scalar, destinationOffset = ProtocolConstants.ECDSA_P256_SCALAR_LENGTH - value.size)
        return scalar to (start + len)
    }
}
