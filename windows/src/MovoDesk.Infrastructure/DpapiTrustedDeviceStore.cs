using System.Security.Cryptography;
using System.Text;
using System.Text.Json;
using MovoDesk.Core;

namespace MovoDesk.Infrastructure;

/// <summary>
/// Persists paired client ECDSA P-256 public keys encrypted with Windows DPAPI (CurrentUser).
/// </summary>
public sealed class DpapiTrustedDeviceStore : ITrustedDeviceStore
{
    private readonly object _lock = new();
    private readonly string _storePath;
    private List<PairedDevice> _devices;

    public DpapiTrustedDeviceStore(string? storageDirectory = null)
    {
        string dir = storageDirectory ?? Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "MovoDesk");
        Directory.CreateDirectory(dir);
        _storePath = Path.Combine(dir, "trusted-devices.dpapi");
        _devices = Load();
    }

    public IReadOnlyList<PairedDevice> ListDevices()
    {
        lock (_lock)
        {
            return _devices.ToList();
        }
    }

    public PairedDevice? FindDevice(string deviceId)
    {
        lock (_lock)
        {
            return _devices.FirstOrDefault(d => string.Equals(d.DeviceId, deviceId, StringComparison.Ordinal));
        }
    }

    public void SaveDevice(PairedDevice device)
    {
        lock (_lock)
        {
            _devices.RemoveAll(d => string.Equals(d.DeviceId, device.DeviceId, StringComparison.Ordinal));
            _devices.Add(device);
            Persist_Locked();
        }
    }

    public bool RemoveDevice(string deviceId)
    {
        lock (_lock)
        {
            int removed = _devices.RemoveAll(d => string.Equals(d.DeviceId, deviceId, StringComparison.Ordinal));
            if (removed > 0)
            {
                Persist_Locked();
            }
            return removed > 0;
        }
    }

    private List<PairedDevice> Load()
    {
        if (!File.Exists(_storePath))
        {
            return [];
        }
        try
        {
            byte[] encrypted = File.ReadAllBytes(_storePath);
            byte[] plain = ProtectedData.Unprotect(encrypted, null, DataProtectionScope.CurrentUser);
            return JsonSerializer.Deserialize<List<PairedDevice>>(Encoding.UTF8.GetString(plain)) ?? [];
        }
        catch
        {
            return [];
        }
    }

    private void Persist_Locked()
    {
        byte[] plain = Encoding.UTF8.GetBytes(JsonSerializer.Serialize(_devices));
        byte[] encrypted = ProtectedData.Protect(plain, null, DataProtectionScope.CurrentUser);
        File.WriteAllBytes(_storePath, encrypted);
    }
}
