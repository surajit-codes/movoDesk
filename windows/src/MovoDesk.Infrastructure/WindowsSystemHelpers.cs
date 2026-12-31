using Microsoft.Win32;

namespace MovoDesk.Infrastructure;

/// <summary>
/// Manages per-user Windows autostart via HKCU\...\Run (requires no Administrator privileges).
/// </summary>
public static class StartupManager
{
    private const string RunKeyPath = @"Software\Microsoft\Windows\CurrentVersion\Run";
    private const string AppValueName = "MovoDesk";

    public static bool IsEnabled()
    {
        using var key = Registry.CurrentUser.OpenSubKey(RunKeyPath, writable: false);
        return key?.GetValue(AppValueName) is string val && !string.IsNullOrWhiteSpace(val);
    }

    public static void SetEnabled(bool enabled, string executablePath)
    {
        using var key = Registry.CurrentUser.OpenSubKey(RunKeyPath, writable: true)
            ?? throw new InvalidOperationException("Unable to open HKCU Run registry key.");
        if (enabled)
        {
            key.SetValue(AppValueName, $"\"{executablePath}\"");
        }
        else
        {
            key.DeleteValue(AppValueName, throwOnMissingValue: false);
        }
    }
}

/// <summary>
/// Read-only firewall troubleshooting helper for MovoDesk's local WebSocket port.
/// Never modifies Windows Firewall rules silently without explicit user/admin action.
/// </summary>
public static class FirewallStatusHelper
{
    public static string GetFirewallCommandHint(int port) =>
        $"netsh advfirewall firewall add rule name=\"MovoDesk WSS\" dir=in action=allow protocol=TCP localport={port} profile=private,public";

    public static string GetNetworkProfileHint() =>
        "If your phone cannot reach this PC, allow MovoDesk through Windows Firewall (port 47650) or ensure both devices are on the same Wi-Fi (not Guest / AP-isolated).";
}
