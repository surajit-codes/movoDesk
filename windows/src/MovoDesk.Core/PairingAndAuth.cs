using System.Security.Cryptography;

namespace MovoDesk.Core;

public interface IClock
{
    DateTimeOffset UtcNow { get; }
}

public sealed class SystemClock : IClock
{
    public static readonly SystemClock Instance = new();
    public DateTimeOffset UtcNow => DateTimeOffset.UtcNow;
}

public sealed record PairedDevice(
    string DeviceId,
    string DeviceName,
    string PublicKeySpkiBase64Url,
    DateTimeOffset PairedAtUtc
);

public interface ITrustedDeviceStore
{
    IReadOnlyList<PairedDevice> ListDevices();
    PairedDevice? FindDevice(string deviceId);
    void SaveDevice(PairedDevice device);
    bool RemoveDevice(string deviceId);
}

public interface IHostIdentityProvider
{
    string HostId { get; }
    byte[] CertificateSha256 { get; }
    string CertificateSha256Base64Url { get; }
}

public interface IEcdsaVerifier
{
    bool VerifyP1363(ReadOnlySpan<byte> spkiPublicKey, ReadOnlySpan<byte> rawTranscript, ReadOnlySpan<byte> ieeeP1363Signature);
}

public sealed class EcdsaP256Verifier : IEcdsaVerifier
{
    public static readonly EcdsaP256Verifier Instance = new();

    public bool VerifyP1363(ReadOnlySpan<byte> spkiPublicKey, ReadOnlySpan<byte> rawTranscript, ReadOnlySpan<byte> ieeeP1363Signature)
    {
        if (ieeeP1363Signature.Length != 64)
        {
            return false;
        }
        try
        {
            using var ecdsa = ECDsa.Create();
            ecdsa.ImportSubjectPublicKeyInfo(spkiPublicKey, out int bytesRead);
            if (bytesRead != spkiPublicKey.Length)
            {
                return false;
            }
            return ecdsa.VerifyData(
                rawTranscript,
                ieeeP1363Signature,
                HashAlgorithmName.SHA256,
                DSASignatureFormat.IeeeP1363FixedFieldConcatenation);
        }
        catch (CryptographicException)
        {
            return false;
        }
    }
}

public sealed record PairingApprovalRequest(
    string SessionId,
    string DeviceId,
    string DeviceName,
    string Mode,
    string? SasCode,
    string RemoteIp
);

public sealed record ActivePairingWindow(
    byte[] TokenBytes,
    string TokenBase64Url,
    DateTimeOffset ExpiresAtUtc,
    bool TokenConsumed,
    int FailuresInWindow
);

public sealed class PairingRateLimiter
{
    public const int MaxFailuresPerIpPerWindow = 3;
    public const int MaxFailuresPerPairingWindow = 5;
    private static readonly TimeSpan IpWindow = TimeSpan.FromSeconds(60);

    private readonly IClock _clock;
    private readonly Dictionary<string, List<DateTimeOffset>> _failuresByIp = [];

    public PairingRateLimiter(IClock clock)
    {
        _clock = clock;
    }

    public bool IsIpBlocked(string remoteIp)
    {
        PruneIp(remoteIp);
        return _failuresByIp.TryGetValue(remoteIp, out var list) && list.Count >= MaxFailuresPerIpPerWindow;
    }

    public int GetRemainingCooldownSeconds(string remoteIp)
    {
        PruneIp(remoteIp);
        if (!_failuresByIp.TryGetValue(remoteIp, out var list) || list.Count < MaxFailuresPerIpPerWindow)
        {
            return 0;
        }
        DateTimeOffset oldest = list.Min();
        TimeSpan remaining = (oldest + IpWindow) - _clock.UtcNow;
        return Math.Max(1, (int)Math.Ceiling(remaining.TotalSeconds));
    }

    public void RecordFailure(string remoteIp)
    {
        PruneIp(remoteIp);
        if (!_failuresByIp.TryGetValue(remoteIp, out var list))
        {
            list = [];
            _failuresByIp[remoteIp] = list;
        }
        list.Add(_clock.UtcNow);
    }

    private void PruneIp(string remoteIp)
    {
        if (!_failuresByIp.TryGetValue(remoteIp, out var list))
        {
            return;
        }
        DateTimeOffset cutoff = _clock.UtcNow - IpWindow;
        list.RemoveAll(t => t <= cutoff);
        if (list.Count == 0)
        {
            _failuresByIp.Remove(remoteIp);
        }
    }
}

public interface IConnectionSender
{
    Task SendTextAsync(string json, CancellationToken cancellationToken);
    Task SendBinaryAsync(ReadOnlyMemory<byte> frame, CancellationToken cancellationToken) => Task.CompletedTask;
    Task CloseAsync(string reason, CancellationToken cancellationToken);
}

public sealed record SessionSnapshot(
    string? ActiveSessionId,
    string? ActiveDeviceId,
    string? ActiveDeviceName,
    SessionState State,
    long? LastRttMs,
    bool PairingActive,
    DateTimeOffset? PairingExpiresAtUtc,
    string? PairingTokenBase64Url,
    bool IsRecording = false,
    string? ActiveRecordingPath = null,
    bool IsPreviewActive = false
);
