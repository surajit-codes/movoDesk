using System.Diagnostics;
using System.IO;
using System.IO.MemoryMappedFiles;
using System.Runtime.InteropServices;

namespace MovoDesk.Desktop;

/// <summary>
/// Cross-process Named Shared Memory frame publisher + Windows 11 MFCreateVirtualCamera
/// session registrar for `MovoDeskVirtualCam.dll` (placed under C:\ProgramData\MovoDesk\vcam\
/// so Windows FrameServer Local Service can load it without Desktop ACL errors).
/// </summary>
public sealed class VirtualCamBridge : IDisposable
{
    public const string SharedMemoryName = "Local\\MovoDeskVirtualCamFrame";
    public const string InstallDir = @"C:\ProgramData\MovoDesk\vcam";
    public const string DllName = "MovoDeskVirtualCam.dll";
    public const string ClsidString = "{B8E7A2C1-5F4D-4E91-9B1A-8D6C3E2F4A10}";
    public const string FriendlyName = "MovoDesk Camera";
    private const int MaxFrameBytes = 4 * 1024 * 1024; // 4 MB JPEG buffer

    private MemoryMappedFile? _mmf;
    private MemoryMappedViewAccessor? _accessor;
    private long _seq;
    private IntPtr _virtualCameraPtr;
    private bool _mfStarted;

    // Media Foundation P/Invokes (Windows 11 22H2+ mfsensorgroup.dll)
    private const uint MF_VERSION = 0x00020070;

    [DllImport("mfplat.dll", ExactSpelling = true)]
    private static extern int MFStartup(uint version, uint dwFlags);

    [DllImport("mfplat.dll", ExactSpelling = true)]
    private static extern int MFShutdown();

    [DllImport("mfsensorgroup.dll", CharSet = CharSet.Unicode, ExactSpelling = true)]
    private static extern int MFCreateVirtualCamera(
        int type,
        int lifetime,
        int access,
        string friendlyName,
        string sourceId,
        IntPtr categories,
        uint categoryCount,
        out IntPtr virtualCamera);

    [UnmanagedFunctionPointer(CallingConvention.StdCall)]
    private delegate int StartFn(IntPtr self, IntPtr pCallback);

    [UnmanagedFunctionPointer(CallingConvention.StdCall)]
    private delegate int NoArgFn(IntPtr self);

    public bool IsVirtualCameraActive => _virtualCameraPtr != IntPtr.Zero;

    public static string InstalledDllPath => Path.Combine(InstallDir, DllName);
    public static string LiveFramePath => Path.Combine(InstallDir, "live_frame.jpg");
    public static string LiveFrameTempPath => Path.Combine(InstallDir, "live_frame.tmp");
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

    /// <summary>
    /// Registers and starts `MovoDesk Camera` with Windows 11 FrameServer so apps like
    /// Camera, WhatsApp, Zoom, Google Meet, Discord, and OBS list it in their dropdown.
    /// </summary>
    public (bool Ok, string Message) StartVirtualCamera()
    {
        if (!IsInstalled)
        {
            return (false, "Virtual Camera DLL not installed yet. Click Enable Virtual Camera first.");
        }
        if (_virtualCameraPtr != IntPtr.Zero)
        {
            return (true, "MovoDesk Camera is active.");
        }
        try
        {
            if (!_mfStarted)
            {
                int mfHr = MFStartup(MF_VERSION, 0);
                if (mfHr < 0)
                {
                    return (false, $"MFStartup failed (0x{mfHr:X8}).");
                }
                _mfStarted = true;
            }

            // MFVirtualCameraType_SoftwareCameraSource (0),
            // MFVirtualCameraLifetime_Session (0),
            // MFVirtualCameraAccess_CurrentUser (0)
            int hr = MFCreateVirtualCamera(
                type: 0,
                lifetime: 0,
                access: 0,
                friendlyName: FriendlyName,
                sourceId: ClsidString,
                categories: IntPtr.Zero,
                categoryCount: 0,
                out IntPtr camPtr);

            if (hr < 0 || camPtr == IntPtr.Zero)
            {
                return (false, $"MFCreateVirtualCamera failed (0x{hr:X8}).");
            }

            // IMFVirtualCamera vtable: IUnknown (3) + IMFAttributes (30) + AddDeviceSourceInfo (33)
            // + AddProperty (34) + AddRegistryEntry (35) + Start (36)
            IntPtr vtable = Marshal.ReadIntPtr(camPtr);
            IntPtr startPtr = Marshal.ReadIntPtr(vtable, 36 * IntPtr.Size);
            var start = Marshal.GetDelegateForFunctionPointer<StartFn>(startPtr);
            int startHr = start(camPtr, IntPtr.Zero);
            if (startHr < 0)
            {
                ReleaseVirtualCameraPointer(camPtr);
                return (false, $"IMFVirtualCamera.Start failed (0x{startHr:X8}).");
            }

            _virtualCameraPtr = camPtr;
            return (true, "MovoDesk Camera is live in Windows Camera / Zoom / Meet / WhatsApp.");
        }
        catch (DllNotFoundException)
        {
            return (false, "Windows 11 Virtual Camera API (mfsensorgroup.dll) not available on this OS.");
        }
        catch (Exception ex)
        {
            return (false, $"Virtual Camera start error: {ex.Message}");
        }
    }

    public void StopVirtualCamera()
    {
        var camPtr = _virtualCameraPtr;
        _virtualCameraPtr = IntPtr.Zero;
        if (camPtr != IntPtr.Zero)
        {
            ReleaseVirtualCameraPointer(camPtr);
        }
        try { if (File.Exists(LiveFramePath)) File.Delete(LiveFramePath); } catch { }
    }

    private static void ReleaseVirtualCameraPointer(IntPtr camPtr)
    {
        try
        {
            IntPtr vtable = Marshal.ReadIntPtr(camPtr);
            // Stop = 37, Remove = 38, Shutdown = 43
            var stop = Marshal.GetDelegateForFunctionPointer<NoArgFn>(Marshal.ReadIntPtr(vtable, 37 * IntPtr.Size));
            stop(camPtr);
            var remove = Marshal.GetDelegateForFunctionPointer<NoArgFn>(Marshal.ReadIntPtr(vtable, 38 * IntPtr.Size));
            remove(camPtr);
            var shutdown = Marshal.GetDelegateForFunctionPointer<NoArgFn>(Marshal.ReadIntPtr(vtable, 43 * IntPtr.Size));
            shutdown(camPtr);
        }
        catch { }
        try { Marshal.Release(camPtr); } catch { }
    }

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

        // Cross-session handoff for Windows 11 FrameServer (Session 0 LOCAL SERVICE cannot open Session 1 Local\ MMF).
        try
        {
            if (Directory.Exists(InstallDir))
            {
                File.WriteAllBytes(LiveFrameTempPath, jpegBytes);
                File.Move(LiveFrameTempPath, LiveFramePath, overwrite: true);
            }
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
        StopVirtualCamera();
        if (_mfStarted)
        {
            _mfStarted = false;
            try { MFShutdown(); } catch { }
        }
        _accessor?.Dispose();
        _mmf?.Dispose();
        _accessor = null;
        _mmf = null;
    }
}
