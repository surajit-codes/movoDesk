using System.Diagnostics;
using System.IO;
using System.IO.MemoryMappedFiles;

namespace MovoDesk.Desktop;

/// <summary>
/// Cross-process Named Shared Memory frame publisher + system-wide registration helper
/// for `MovoDeskVirtualCam.dll` (placed under C:\ProgramData\MovoDesk\vcam\ so Windows
/// FrameServer Local Service can load it without Desktop ACL errors).
/// </summary>
public sealed class VirtualCamBridge : IDisposable
{
    public const string SharedMemoryName = "Local\\MovoDeskVirtualCamFrame";
    public const string InstallDir = @"C:\ProgramData\MovoDesk\vcam";
    public const string DllName = "MovoDeskVirtualCam.dll";
    private const int MaxFrameBytes = 4 * 1024 * 1024; // 4 MB JPEG buffer

    private MemoryMappedFile? _mmf;
    private MemoryMappedViewAccessor? _accessor;
    private long _seq;

    public static string InstalledDllPath => Path.Combine(InstallDir, DllName);
    public static string BundledVcamDllPath => Path.Combine(AppContext.BaseDirectory, "vcam", DllName);
    public static string? FindSourceDllPath()
    {
        if (File.Exists(BundledVcamDllPath)) return BundledVcamDllPath;
        string rootPath = Path.Combine(AppContext.BaseDirectory, DllName);
        if (File.Exists(rootPath)) return rootPath;
        if (File.Exists(InstalledDllPath)) return InstalledDllPath;
        return null;
    }

    public static bool IsNativeDllBundled => FindSourceDllPath() is not null;
    public static bool IsInstalled => File.Exists(InstalledDllPath);

    public void PublishJpegFrame(byte[] jpegBytes)
    {
        if (jpegBytes.Length == 0 || jpegBytes.Length > MaxFrameBytes - 16) return;
        try
        {
            if (_mmf is null)
            {
                _mmf = MemoryMappedFile.CreateOrOpen(SharedMemoryName, MaxFrameBytes);
                _accessor = _mmf.CreateViewAccessor(0, MaxFrameBytes);
            }
            if (_accessor is null) return;
            _seq++;
            _accessor.Write(0, _seq);
            _accessor.Write(8, jpegBytes.Length);
            _accessor.WriteArray(12, jpegBytes, 0, jpegBytes.Length);
        }
        catch { }
    }

    public static (bool Ok, string Message) InstallVirtualCamera()
    {
        string? sourceDll = FindSourceDllPath();
        if (sourceDll is null)
        {
            return (false, "Native MovoDeskVirtualCam.dll is not bundled yet (compile in CI or with Visual Studio C++ Build Tools).");
        }
        try
        {
            Directory.CreateDirectory(InstallDir);
            if (!string.Equals(Path.GetFullPath(sourceDll), Path.GetFullPath(InstalledDllPath), StringComparison.OrdinalIgnoreCase))
            {
                File.Copy(sourceDll, InstalledDllPath, overwrite: true);
            }
            var psi = new ProcessStartInfo("regsvr32.exe", $"/s \"{InstalledDllPath}\"")
            {
                Verb = "runas",
                UseShellExecute = true
            };
            using var proc = Process.Start(psi);
            proc?.WaitForExit(15_000);
            return proc?.ExitCode == 0
                ? (true, "Virtual Camera registered system-wide.")
                : (false, $"regsvr32 exited with code {proc?.ExitCode}.");
        }
        catch (Exception ex)
        {
            return (false, ex.Message);
        }
    }

    public static (bool Ok, string Message) UninstallVirtualCamera()
    {
        if (!File.Exists(InstalledDllPath))
        {
            return (true, "Virtual Camera is not currently registered.");
        }
        try
        {
            var psi = new ProcessStartInfo("regsvr32.exe", $"/u /s \"{InstalledDllPath}\"")
            {
                Verb = "runas",
                UseShellExecute = true
            };
            using var proc = Process.Start(psi);
            proc?.WaitForExit(15_000);
            try { File.Delete(InstalledDllPath); } catch { }
            return (true, "Virtual Camera unregistered.");
        }
        catch (Exception ex)
        {
            return (false, ex.Message);
        }
    }

    public void Dispose()
    {
        _accessor?.Dispose();
        _mmf?.Dispose();
        _accessor = null;
        _mmf = null;
    }
}
