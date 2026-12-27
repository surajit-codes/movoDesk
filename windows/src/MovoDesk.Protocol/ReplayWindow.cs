namespace MovoDesk.Protocol;

public enum ReplayCheckResult
{
    Accept,
    Duplicate,
    TooOld
}

/// <summary>
/// 64-frame sliding replay window for wrapping 16-bit binary sequence numbers (RFC 1982 semantics).
/// Shared across binary opcodes 0x01, 0x02, and 0x03 per authenticated session per channel.
/// </summary>
public sealed class ReplayWindow
{
    private const int WindowSize = 64;

    private bool _initialized;
    private ushort _highestSeq;
    private ulong _bitmap;

    public ReplayCheckResult CheckAndRecord(ushort incoming)
    {
        if (!_initialized)
        {
            _initialized = true;
            _highestSeq = incoming;
            _bitmap = 1UL;
            return ReplayCheckResult.Accept;
        }

        short diff = unchecked((short)(incoming - _highestSeq));
        if (diff > 0)
        {
            _bitmap = diff >= WindowSize ? 1UL : (_bitmap << diff) | 1UL;
            _highestSeq = incoming;
            return ReplayCheckResult.Accept;
        }

        if (diff < -(WindowSize - 1))
        {
            return ReplayCheckResult.TooOld;
        }

        int offset = -diff;
        ulong mask = 1UL << offset;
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
