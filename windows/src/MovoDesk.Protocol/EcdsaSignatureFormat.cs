namespace MovoDesk.Protocol;

/// <summary>
/// Converts ECDSA P-256 signatures between raw 64-byte IEEE P1363 (r || s) and ASN.1 DER.
/// </summary>
public static class EcdsaSignatureFormat
{
    public static byte[] P1363ToDer(ReadOnlySpan<byte> p1363)
    {
        if (p1363.Length != ProtocolConstants.EcdsaP1363SignatureLength)
        {
            throw new FormatException($"IEEE P1363 P-256 signature must be 64 bytes, got {p1363.Length}.");
        }

        byte[] r = EncodeDerInteger(p1363.Slice(0, ProtocolConstants.EcdsaP256ScalarLength));
        byte[] s = EncodeDerInteger(p1363.Slice(ProtocolConstants.EcdsaP256ScalarLength, ProtocolConstants.EcdsaP256ScalarLength));

        int totalLen = r.Length + s.Length;
        byte[] der = new byte[2 + totalLen];
        der[0] = 0x30;
        der[1] = (byte)totalLen;
        Buffer.BlockCopy(r, 0, der, 2, r.Length);
        Buffer.BlockCopy(s, 0, der, 2 + r.Length, s.Length);
        return der;
    }

    public static byte[] DerToP1363(ReadOnlySpan<byte> der)
    {
        if (der.Length < 8 || der[0] != 0x30)
        {
            throw new FormatException("Invalid ASN.1 DER ECDSA signature header.");
        }

        int seqLen = der[1];
        if (seqLen + 2 != der.Length)
        {
            throw new FormatException("DER SEQUENCE length does not match buffer length.");
        }

        int offset = 2;
        byte[] r = ReadDerIntegerToScalar(der, ref offset);
        byte[] s = ReadDerIntegerToScalar(der, ref offset);

        if (offset != der.Length)
        {
            throw new FormatException("Unexpected trailing bytes in DER ECDSA signature.");
        }

        byte[] p1363 = new byte[ProtocolConstants.EcdsaP1363SignatureLength];
        Buffer.BlockCopy(r, 0, p1363, 0, ProtocolConstants.EcdsaP256ScalarLength);
        Buffer.BlockCopy(s, 0, p1363, ProtocolConstants.EcdsaP256ScalarLength, ProtocolConstants.EcdsaP256ScalarLength);
        return p1363;
    }

    private static byte[] EncodeDerInteger(ReadOnlySpan<byte> scalar)
    {
        int start = 0;
        while (start < scalar.Length - 1 && scalar[start] == 0x00)
        {
            start++;
        }

        bool needsZeroPad = (scalar[start] & 0x80) != 0;
        int valueLen = scalar.Length - start;
        int encodedLen = valueLen + (needsZeroPad ? 1 : 0);

        byte[] result = new byte[2 + encodedLen];
        result[0] = 0x02;
        result[1] = (byte)encodedLen;
        int dest = 2;
        if (needsZeroPad)
        {
            result[dest++] = 0x00;
        }
        scalar.Slice(start).CopyTo(result.AsSpan(dest));
        return result;
    }

    private static byte[] ReadDerIntegerToScalar(ReadOnlySpan<byte> der, ref int offset)
    {
        if (offset + 2 > der.Length || der[offset] != 0x02)
        {
            throw new FormatException("Expected ASN.1 INTEGER tag (0x02).");
        }

        int len = der[offset + 1];
        offset += 2;
        if (len <= 0 || offset + len > der.Length)
        {
            throw new FormatException("Invalid ASN.1 INTEGER length.");
        }

        ReadOnlySpan<byte> value = der.Slice(offset, len);
        offset += len;

        // Strip single leading zero padding byte if present for positive high-bit integers.
        if (value.Length > 1 && value[0] == 0x00)
        {
            value = value.Slice(1);
        }

        if (value.Length > ProtocolConstants.EcdsaP256ScalarLength)
        {
            throw new FormatException($"ECDSA P-256 scalar exceeds 32 bytes, got {value.Length}.");
        }

        byte[] scalar = new byte[ProtocolConstants.EcdsaP256ScalarLength];
        value.CopyTo(scalar.AsSpan(ProtocolConstants.EcdsaP256ScalarLength - value.Length));
        return scalar;
    }
}
