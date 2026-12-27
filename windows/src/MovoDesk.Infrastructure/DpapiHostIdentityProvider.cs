using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Text.Json;
using MovoDesk.Core;

namespace MovoDesk.Infrastructure;

/// <summary>
/// Persists the Windows host ECDSA P-256 identity and self-signed TLS certificate encrypted with DPAPI (CurrentUser).
/// </summary>
public sealed class DpapiHostIdentityProvider : IHostIdentityProvider, IDisposable
{
    private readonly string _dataDir;
    private readonly string _certPath;
    private readonly string _metaPath;

    public string HostId { get; }
    public X509Certificate2 TlsCertificate { get; }
    public byte[] CertificateSha256 { get; }
    public string CertificateSha256Base64Url { get; }

    public DpapiHostIdentityProvider(string? storageDirectory = null)
    {
        _dataDir = storageDirectory ?? Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "MovoDesk");
        Directory.CreateDirectory(_dataDir);

        _certPath = Path.Combine(_dataDir, "host-tls.dpapi");
        _metaPath = Path.Combine(_dataDir, "host-meta.json");

        HostId = LoadOrCreateHostId(_metaPath);
        TlsCertificate = LoadOrCreateCertificate(_certPath, HostId);
        CertificateSha256 = SHA256.HashData(TlsCertificate.RawData);
        CertificateSha256Base64Url = CryptoTranscripts.ToBase64Url(CertificateSha256);
    }

    private static string LoadOrCreateHostId(string path)
    {
        if (File.Exists(path))
        {
            var meta = JsonSerializer.Deserialize<HostMeta>(File.ReadAllText(path));
            if (!string.IsNullOrWhiteSpace(meta?.HostId))
            {
                return meta.HostId;
            }
        }

        string hostId = $"win-{Guid.NewGuid():N}";
        File.WriteAllText(path, JsonSerializer.Serialize(new HostMeta(hostId)));
        return hostId;
    }

    private static X509Certificate2 LoadOrCreateCertificate(string path, string hostId)
    {
        if (File.Exists(path))
        {
            try
            {
                byte[] encrypted = File.ReadAllBytes(path);
                byte[] pfxBytes = ProtectedData.Unprotect(encrypted, null, DataProtectionScope.CurrentUser);
                var cert = X509CertificateLoader.LoadPkcs12(
                    pfxBytes,
                    password: null,
                    keyStorageFlags: X509KeyStorageFlags.Exportable | X509KeyStorageFlags.UserKeySet);
                if (cert.NotAfter > DateTime.UtcNow.AddDays(7))
                {
                    return cert;
                }
                cert.Dispose();
            }
            catch
            {
                // Regenerate cleanly if corrupted or expired.
            }
        }

        using var ecdsa = ECDsa.Create(ECCurve.NamedCurves.nistP256);
        var request = new CertificateRequest(
            $"CN=MovoDesk-{hostId}",
            ecdsa,
            HashAlgorithmName.SHA256);
        request.CertificateExtensions.Add(new X509BasicConstraintsExtension(false, false, 0, false));
        request.CertificateExtensions.Add(new X509KeyUsageExtension(X509KeyUsageFlags.DigitalSignature, false));
        request.CertificateExtensions.Add(new X509EnhancedKeyUsageExtension(
            [new Oid("1.3.6.1.5.5.7.3.1")], false)); // Server Authentication

        using var ephemeral = request.CreateSelfSigned(
            DateTimeOffset.UtcNow.AddMinutes(-5),
            DateTimeOffset.UtcNow.AddYears(2));

        byte[] pfx = ephemeral.Export(X509ContentType.Pfx);
        byte[] protectedPfx = ProtectedData.Protect(pfx, null, DataProtectionScope.CurrentUser);
        File.WriteAllBytes(path, protectedPfx);

        return X509CertificateLoader.LoadPkcs12(
            pfx,
            password: null,
            keyStorageFlags: X509KeyStorageFlags.Exportable | X509KeyStorageFlags.UserKeySet);
    }

    public void Dispose() => TlsCertificate.Dispose();

    private sealed record HostMeta(string HostId);
}
