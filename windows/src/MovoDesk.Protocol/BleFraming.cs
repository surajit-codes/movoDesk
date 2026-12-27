namespace MovoDesk.Protocol;

/// <summary>
/// Final registered 128-bit GATT UUIDs and framing constants for MovoDesk BLE v1 (ADR-002).
/// </summary>
public static class BleConstants
{
    public static readonly Guid ServiceUuid = Guid.Parse("7d2e8a10-4b3c-4f9e-9a1b-2c3d4e5f0001");
    public static readonly Guid ControlRxUuid = Guid.Parse("7d2e8a10-4b3c-4f9e-9a1b-2c3d4e5f0002");
    public static readonly Guid ControlTxUuid = Guid.Parse("7d2e8a10-4b3c-4f9e-9a1b-2c3d4e5f0003");
    public static readonly Guid FastInputRxUuid = Guid.Parse("7d2e8a10-4b3c-4f9e-9a1b-2c3d4e5f0004");
    public static readonly Guid DeviceInfoUuid = Guid.Parse("7d2e8a10-4b3c-4f9e-9a1b-2c3d4e5f0005");

    public const int TargetAttMtu = 247;
    public const int MinimumAttMtu = 23;
    public const int AttHeaderBytes = 3;
    public const int AeadTagBytes = 16;
    public const int AeadNonceBytes = 12;
    public const int AeadHeaderBytes = 5; // 1B headerByte + 4B seq BE
    public const int AeadTotalOverheadBytes = AeadHeaderBytes + AeadTagBytes; // 21 bytes
    public const int KeyBytes = 32;
    public const int IvPrefixBytes = 4;

    public const byte HeaderControl = 0x10;
    public const byte HeaderFastInput = 0x20;
    public const string ConfirmMessageType = "ble.confirm";
}

/// <summary>
/// 64-frame sliding replay window for uint32 BLE sequence numbers.
/// Maintain separate instances for Control RX and Fast Input RX.
/// </summary>
public sealed class ReplayWindow32
{
    private const int WindowSize = 64;
    private bool _initialized;
    private uint _highestSeq;
    private ulong _bitmap;

    public ReplayCheckResult CheckAndRecord(uint incoming)
    {
        if (!_initialized)
        {
            _initialized = true;
            _highestSeq = incoming;
            _bitmap = 1UL;
            return ReplayCheckResult.Accept;
        }

        if (incoming > _highestSeq)
        {
            ulong diff = incoming - _highestSeq;
            _bitmap = diff >= WindowSize ? 1UL : (_bitmap << (int)diff) | 1UL;
            _highestSeq = incoming;
            return ReplayCheckResult.Accept;
        }

        ulong age = _highestSeq - incoming;
        if (age >= WindowSize)
        {
            return ReplayCheckResult.TooOld;
        }

        ulong mask = 1UL << (int)age;
        if ((_bitmap & mask) != 0)
        {
            return ReplayCheckResult.Duplicate;
        }

        _bitmap |= mask;
        return ReplayCheckResult.Accept;
    }

    public void Reset()
    {
        _initialized = false;
        _highestSeq = 0;
        _bitmap = 0;
    }
}

/// <summary>
/// 1-byte chunking header codec used for BOTH handshake JSON messages (ble.hello / ble.hello_ack)
/// and post-handshake encrypted AEAD frames whenever payload exceeds negotiated ATT MTU - 3.
/// Bit 7 (0x80): IS_FINAL | Bit 6 (0x40): IS_FIRST | Bits 5..0: chunkIndex (0..63).
/// </summary>
public static class BleChunkCodec
{
    private const byte FlagFinal = 0x80;
    private const byte FlagFirst = 0x40;
    private const byte IndexMask = 0x3F;

    public static List<byte[]> Split(ReadOnlySpan<byte> payload, int attMtu)
    {
        int maxAttPayload = Math.Max(2, attMtu - BleConstants.AttHeaderBytes);
        int maxChunkData = maxAttPayload - 1; // 1 byte chunk header

        if (payload.Length == 0)
        {
            return [[FlagFirst | FlagFinal]];
        }

        var chunks = new List<byte[]>((payload.Length + maxChunkData - 1) / maxChunkData);
        int offset = 0;
        int index = 0;
        while (offset < payload.Length)
        {
            int take = Math.Min(maxChunkData, payload.Length - offset);
            bool isFirst = offset == 0;
            bool isFinal = (offset + take) >= payload.Length;

            byte header = (byte)(index & IndexMask);
            if (isFirst) header |= FlagFirst;
            if (isFinal) header |= FlagFinal;

            byte[] chunk = new byte[1 + take];
            chunk[0] = header;
            payload.Slice(offset, take).CopyTo(chunk.AsSpan(1));
            chunks.Add(chunk);

            offset += take;
            index++;
        }
        return chunks;
    }

    public sealed class Reassembler
    {
        private readonly MemoryStream _buffer = new();
        private bool _inProgress;
        private int _expectedIndex;

        public byte[]? Feed(ReadOnlySpan<byte> chunk)
        {
            if (chunk.Length < 1)
            {
                throw new FormatException("BLE chunk is empty.");
            }

            byte header = chunk[0];
            bool isFirst = (header & FlagFirst) != 0;
            bool isFinal = (header & FlagFinal) != 0;
            int idx = header & IndexMask;

            if (isFirst)
            {
                _buffer.SetLength(0);
                _inProgress = true;
                _expectedIndex = 0;
            }
            else if (!_inProgress || idx != (_expectedIndex & IndexMask))
            {
                Reset();
                throw new FormatException($"Out-of-order BLE chunk (expected {_expectedIndex & IndexMask}, got {idx}).");
            }

            if (chunk.Length > 1)
            {
                _buffer.Write(chunk.Slice(1));
            }
            _expectedIndex++;

            if (isFinal)
            {
                byte[] complete = _buffer.ToArray();
                Reset();
                return complete;
            }

            return null;
        }

        public void Reset()
        {
            _buffer.SetLength(0);
            _inProgress = false;
            _expectedIndex = 0;
        }
    }
}
