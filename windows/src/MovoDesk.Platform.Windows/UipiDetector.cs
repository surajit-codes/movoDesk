using System.Runtime.InteropServices;

namespace MovoDesk.Platform.Windows;

/// <summary>
/// Detects when UIPI (User Interface Privilege Isolation) blocks SendInput into an elevated
/// foreground window while MovoDesk runs unelevated. Never requests elevation.
/// </summary>
public static class UipiDetector
{
    public static bool IsCurrentProcessElevated() =>
        IsTokenElevated(Win32Native.GetCurrentProcess(), out bool elevated) && elevated;

    public static bool IsForegroundWindowBlockedByUipi()
    {
        if (IsCurrentProcessElevated())
        {
            return false;
        }

        IntPtr hwnd = Win32Native.GetForegroundWindow();
        if (hwnd == IntPtr.Zero)
        {
            return false;
        }

        _ = Win32Native.GetWindowThreadProcessId(hwnd, out uint pid);
        if (pid == 0 || pid == (uint)Environment.ProcessId)
        {
            return false;
        }

        IntPtr proc = Win32Native.OpenProcess(Win32Native.PROCESS_QUERY_LIMITED_INFORMATION, false, pid);
        if (proc == IntPtr.Zero)
        {
            int err = Marshal.GetLastWin32Error();
            return err == Win32Native.ERROR_ACCESS_DENIED;
        }

        try
        {
            if (IsTokenElevated(proc, out bool targetElevated))
            {
                return targetElevated;
            }
            return false;
        }
        finally
        {
            Win32Native.CloseHandle(proc);
        }
    }

    private static bool IsTokenElevated(IntPtr processHandle, out bool elevated)
    {
        elevated = false;
        if (!Win32Native.OpenProcessToken(processHandle, Win32Native.TOKEN_QUERY, out IntPtr token))
        {
            return false;
        }
        try
        {
            int size = Marshal.SizeOf<Win32Native.TOKEN_ELEVATION>();
            if (!Win32Native.GetTokenInformation(token, Win32Native.TokenElevation, out var info, size, out _))
            {
                return false;
            }
            elevated = info.TokenIsElevated != 0;
            return true;
        }
        finally
        {
            Win32Native.CloseHandle(token);
        }
    }
}
