namespace MovoDesk.Core;

public sealed record ClipboardWriteResult(bool Ok, string Kind, long Bytes, string? Reason = null);

/// <summary>
/// Validation helpers for local LAN clipboard sync (text + PNG images).
/// </summary>
public static class ClipboardValidator
{
    public const int MaxClipboardTextUtf8Bytes = 48_000; // Fits safely inside 65,536-byte JSON control envelope
    public const long MaxClipboardImageBytes = 10L * 1024 * 1024; // 10 MB PNG cap
    public const byte ClipboardImageOpcode = 0x11;

    private static readonly byte[] PngSignature = [0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A];

    public static bool IsValidTextPayload(string? text, int maxUtf8Bytes = MaxClipboardTextUtf8Bytes)
    {
        if (string.IsNullOrEmpty(text))
        {
            return false;
        }
        return System.Text.Encoding.UTF8.GetByteCount(text) <= maxUtf8Bytes;
    }

    public static bool IsValidPng(ReadOnlySpan<byte> bytes, long maxBytes = MaxClipboardImageBytes)
    {
        if (bytes.Length < PngSignature.Length || bytes.Length > maxBytes)
        {
            return false;
        }
        return bytes[..PngSignature.Length].SequenceEqual(PngSignature);
    }
}
