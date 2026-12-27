using System.Diagnostics;
using System.Runtime.InteropServices;
using MovoDesk.Core;

namespace MovoDesk.Platform.Windows;

/// <summary>
/// Real Windows Core Audio microphone mute toggle and WMI laptop display brightness control.
/// Reports CAPABILITY_UNSUPPORTED honestly when no mic or controllable internal display exists.
/// </summary>
internal static class WindowsSystemControls
{
    private const int ECapture = 1;
    private const int EConsole = 0;
    private const uint ClsCtxAll = 23;
    private const int BrightnessStep = 10;

    public static InputResult ToggleMicMute()
    {
        try
        {
            var enumerator = (IMMDeviceEnumerator)new MMDeviceEnumeratorComObject();
            int hr = enumerator.GetDefaultAudioEndpoint(ECapture, EConsole, out IMMDevice? device);
            if (hr != 0 || device is null)
            {
                return InputResult.Failed("CAPABILITY_UNSUPPORTED", "No default microphone capture device found.");
            }

            try
            {
                Guid iidEndpointVolume = typeof(IAudioEndpointVolume).GUID;
                hr = device.Activate(ref iidEndpointVolume, ClsCtxAll, IntPtr.Zero, out object volumeObj);
                if (hr != 0 || volumeObj is not IAudioEndpointVolume endpointVolume)
                {
                    return InputResult.Failed("CAPABILITY_UNSUPPORTED", "Microphone volume interface unavailable.");
                }

                try
                {
                    hr = endpointVolume.GetMute(out bool isMuted);
                    if (hr != 0)
                    {
                        return InputResult.Failed("AUDIO_ERROR", $"Unable to query mic mute state (0x{hr:X8}).");
                    }

                    Guid ctx = Guid.Empty;
                    hr = endpointVolume.SetMute(!isMuted, ref ctx);
                    if (hr != 0)
                    {
                        return InputResult.Failed("AUDIO_ERROR", $"Unable to toggle mic mute (0x{hr:X8}).");
                    }

                    return InputResult.Ok;
                }
                finally
                {
                    Marshal.ReleaseComObject(endpointVolume);
                }
            }
            finally
            {
                Marshal.ReleaseComObject(device);
                Marshal.ReleaseComObject(enumerator);
            }
        }
        catch (COMException ex)
        {
            return InputResult.Failed("CAPABILITY_UNSUPPORTED", $"Microphone control unavailable: {ex.Message}");
        }
        catch (Exception ex)
        {
            return InputResult.Failed("AUDIO_ERROR", ex.Message);
        }
    }

    public static InputResult AdjustBrightness(int deltaPercent)
    {
        try
        {
            int delta = deltaPercent == 0 ? BrightnessStep : deltaPercent;
            // Uses WmiMonitorBrightness / WmiMonitorBrightnessMethods (internal laptop panels).
            string script =
                "$b = Get-CimInstance -Namespace root/WMI -ClassName WmiMonitorBrightness -ErrorAction Stop | Select-Object -First 1; " +
                "$m = Get-CimInstance -Namespace root/WMI -ClassName WmiMonitorBrightnessMethods -ErrorAction Stop | Select-Object -First 1; " +
                $"$next = [Math]::Max(0, [Math]::Min(100, [int]$b.CurrentBrightness + ({delta}))); " +
                "Invoke-CimMethod -InputObject $m -MethodName WmiSetBrightness -Arguments @{ Timeout = 1; Brightness = [byte]$next } | Out-Null; " +
                "Write-Output $next";

            using var proc = Process.Start(new ProcessStartInfo
            {
                FileName = "powershell.exe",
                Arguments = $"-NoProfile -NonInteractive -WindowStyle Hidden -Command \"{script}\"",
                RedirectStandardOutput = true,
                RedirectStandardError = true,
                UseShellExecute = false,
                CreateNoWindow = true
            });

            if (proc is null)
            {
                return InputResult.Failed("CAPABILITY_UNSUPPORTED", "Unable to invoke WMI brightness control.");
            }

            if (!proc.WaitForExit(3500))
            {
                try { proc.Kill(); } catch { }
                return InputResult.Failed("BRIGHTNESS_TIMEOUT", "Display brightness query timed out.");
            }

            if (proc.ExitCode != 0)
            {
                return InputResult.Failed(
                    "CAPABILITY_UNSUPPORTED",
                    "This display does not expose WMI brightness control (common on external desktop monitors).");
            }

            return InputResult.Ok;
        }
        catch (Exception ex)
        {
            return InputResult.Failed("CAPABILITY_UNSUPPORTED", $"Brightness unavailable: {ex.Message}");
        }
    }

    [ComImport]
    [Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")]
    private class MMDeviceEnumeratorComObject { }

    [ComImport]
    [Guid("A95664D2-9614-4F35-A746-DE8DB63617E6")]
    [InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IMMDeviceEnumerator
    {
        int EnumAudioEndpoints(int dataFlow, int dwStateMask, out IntPtr ppDevices);

        [PreserveSig]
        int GetDefaultAudioEndpoint(int dataFlow, int role, out IMMDevice? ppEndpoint);
    }

    [ComImport]
    [Guid("D666063F-1587-4E43-81F1-B948E807363F")]
    [InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IMMDevice
    {
        [PreserveSig]
        int Activate(ref Guid iid, uint dwClsCtx, IntPtr pActivationParams, [MarshalAs(UnmanagedType.IUnknown)] out object ppInterface);
    }

    [ComImport]
    [Guid("5CDF2C82-841E-4546-9722-0CF74078229A")]
    [InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IAudioEndpointVolume
    {
        int RegisterControlChangeNotify(IntPtr pNotify);
        int UnregisterControlChangeNotify(IntPtr pNotify);
        int GetChannelCount(out uint pnChannelCount);
        int SetMasterVolumeLevel(float fLevelDB, ref Guid pguidEventContext);
        int SetMasterVolumeLevelScalar(float fLevel, ref Guid pguidEventContext);
        int GetMasterVolumeLevel(out float pfLevelDB);
        int GetMasterVolumeLevelScalar(out float pfLevel);
        int SetChannelVolumeLevel(uint nChannel, float fLevelDB, ref Guid pguidEventContext);
        int SetChannelVolumeLevelScalar(uint nChannel, float fLevel, ref Guid pguidEventContext);
        int GetChannelVolumeLevel(uint nChannel, out float pfLevelDB);
        int GetChannelVolumeLevelScalar(uint nChannel, out float pfLevel);

        [PreserveSig]
        int SetMute([MarshalAs(UnmanagedType.Bool)] bool bMute, ref Guid pguidEventContext);

        [PreserveSig]
        int GetMute([MarshalAs(UnmanagedType.Bool)] out bool pbMute);
    }
}
