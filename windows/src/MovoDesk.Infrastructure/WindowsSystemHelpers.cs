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
        $"netsh advfirewall firewall add rule name=\"MovoDesk WSS\" dir=in action=allow protocol=TCP localport={port} profile=private";

    public static string GetNetworkProfileHint() =>
        "If your Android phone cannot reach this PC, ensure Wi-Fi is set to 'Private' (not Public) and allow port 47650 in Windows Firewall.";
}
