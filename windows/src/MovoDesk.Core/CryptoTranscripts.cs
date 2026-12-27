using System.Buffers.Binary;
using System.Security.Cryptography;
using MovoDesk.Protocol;

namespace MovoDesk.Core;

/// <summary>
/// Canonical length-prefixed transcript builders and Base64url helpers (PROTOCOL.md v0.2.1).
/// Pass raw transcript bytes directly into SHA256withECDSA / ECDsa.SignData(..., SHA256) (no pre-hashing).
/// </summary>
public static class CryptoTranscripts
{
    public static byte[] BuildAuthTranscript(ReadOnlySpan<byte> nonce, string hostId, string deviceId) =>
        new TranscriptBuilder()
            .AppendUtf8("MovoDesk-Auth-v1")
            .AppendBytes(nonce)
            .AppendUtf8(hostId)
            .AppendUtf8(deviceId)
            .Build();

    public static byte[] BuildSasTranscript(
        ReadOnlySpan<byte> hostTlsCertSha256,
        string hostId,
        string deviceId,
        ReadOnlySpan<byte> clientPubKeySpki,
        ReadOnlySpan<byte> clientNonce,
        ReadOnlySpan<byte> hostNonce) =>
        new TranscriptBuilder()
            .AppendUtf8("MovoDesk-SAS-v1")
            .AppendBytes(hostTlsCertSha256)
            .AppendUtf8(hostId)
            .AppendUtf8(deviceId)
            .AppendBytes(clientPubKeySpki)
            .AppendBytes(clientNonce)
            .AppendBytes(hostNonce)
            .Build();

    public static string ComputeSasCode(
        ReadOnlySpan<byte> hostTlsCertSha256,
        string hostId,
        string deviceId,
        ReadOnlySpan<byte> clientPubKeySpki,
        ReadOnlySpan<byte> clientNonce,
        ReadOnlySpan<byte> hostNonce)
    {
        byte[] transcript = BuildSasTranscript(
            hostTlsCertSha256, hostId, deviceId, clientPubKeySpki, clientNonce, hostNonce);
        byte[] hash = SHA256.HashData(transcript);
        uint code = BinaryPrimitives.ReadUInt32BigEndian(hash.AsSpan(0, 4)) % 1_000_000u;
        return code.ToString("D6");
    }

    public static string ToBase64Url(ReadOnlySpan<byte> bytes) =>
        Convert.ToBase64String(bytes).TrimEnd('=').Replace('+', '-').Replace('/', '_');

    public static byte[] FromBase64Url(string value)
    {
        if (string.IsNullOrWhiteSpace(value))
        {
            throw new FormatException("Base64url value cannot be empty.");
        }
        string padded = value.Replace('-', '+').Replace('_', '/');
        int mod = padded.Length % 4;
        if (mod == 2) padded += "==";
        else if (mod == 3) padded += "=";
        else if (mod == 1) throw new FormatException("Invalid Base64url length.");
        return Convert.FromBase64String(padded);
    }

    public static string BuildQrPairingUri(string hostId, string endpoint, string certSha256Base64Url, string pairTokenBase64Url) =>
        $"movodesk://pair?v=1&host={Uri.EscapeDataString(hostId)}&ep={Uri.EscapeDataString(endpoint)}&fp={Uri.EscapeDataString(certSha256Base64Url)}&tok={Uri.EscapeDataString(pairTokenBase64Url)}";
}
