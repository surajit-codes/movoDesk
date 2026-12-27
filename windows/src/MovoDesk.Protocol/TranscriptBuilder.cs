using System.Buffers.Binary;
using System.Text;

namespace MovoDesk.Protocol;

/// <summary>
/// Builds canonical length-prefixed transcripts (uint16_be len || raw_bytes) for signing and SAS hashing.
/// Pass raw output bytes directly into SHA256withECDSA / ECDsa.SignData(..., SHA256) (no pre-hashing).
/// </summary>
public sealed class TranscriptBuilder
{
    private readonly List<byte[]> _segments = [];

    public TranscriptBuilder AppendUtf8(string value)
    {
        ArgumentNullException.ThrowIfNull(value);
        return AppendBytes(Encoding.UTF8.GetBytes(value));
    }

    public TranscriptBuilder AppendBytes(ReadOnlySpan<byte> rawBytes)
    {
        if (rawBytes.Length > ushort.MaxValue)
        {
            throw new ArgumentOutOfRangeException(nameof(rawBytes), "Transcript field exceeds uint16 max length.");
        }

        byte[] segment = new byte[2 + rawBytes.Length];
        BinaryPrimitives.WriteUInt16BigEndian(segment.AsSpan(0, 2), (ushort)rawBytes.Length);
        rawBytes.CopyTo(segment.AsSpan(2));
        _segments.Add(segment);
        return this;
    }

    public byte[] Build()
    {
        int totalLength = _segments.Sum(s => s.Length);
        byte[] result = new byte[totalLength];
        int offset = 0;
        foreach (byte[] segment in _segments)
        {
            Buffer.BlockCopy(segment, 0, result, offset, segment.Length);
            offset += segment.Length;
        }
        return result;
    }
}
