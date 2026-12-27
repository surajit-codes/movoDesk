using System.IO;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Media.Imaging;
using MovoDesk.Core;

namespace MovoDesk.Desktop;

/// <summary>
/// Resilient WPF STA-thread clipboard setter with retry/backoff for CLIPBRD_E_CANT_OPEN (0x800401D0)
/// and direct Win32 CF_UNICODETEXT fallback if WPF/OLE Flush() fails.
/// </summary>
internal static class WindowsClipboardHelper
{
    private const uint CF_UNICODETEXT = 13;
    private const uint GMEM_MOVEABLE = 0x0002;
    private const int MaxAttempts = 5;
    private const int BackoffMs = 50;

    [DllImport("user32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool OpenClipboard(IntPtr hWndNewOwner);

    [DllImport("user32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool CloseClipboard();

    [DllImport("user32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool EmptyClipboard();

    [DllImport("user32.dll", SetLastError = true)]
    private static extern IntPtr SetClipboardData(uint uFormat, IntPtr hMem);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern IntPtr GlobalAlloc(uint uFlags, UIntPtr dwBytes);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern IntPtr GlobalLock(IntPtr hMem);

    [DllImport("kernel32.dll", SetLastError = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GlobalUnlock(IntPtr hMem);

    [DllImport("kernel32.dll", SetLastError = true)]
    private static extern IntPtr GlobalFree(IntPtr hMem);

    public static ClipboardWriteResult SetTextOnSta(string text)
    {
        long byteCount = System.Text.Encoding.UTF8.GetByteCount(text);
        Exception? lastError = null;

        for (int attempt = 1; attempt <= MaxAttempts; attempt++)
        {
            try
            {
                // copy: false avoids an extra OLE Flush() call that frequently triggers CLIPBRD_E_CANT_OPEN.
                System.Windows.Clipboard.SetDataObject(text, copy: false);
                return new ClipboardWriteResult(true, "text", byteCount);
            }
            catch (COMException ex)
            {
                lastError = ex;
                Thread.Sleep(BackoffMs);
            }
            catch (Exception ex)
            {
                lastError = ex;
                break;
            }
        }

        // Direct Win32 CF_UNICODETEXT fallback if WPF/OLE failed.
        if (TrySetUnicodeTextWin32(text, out string? win32Err))
        {
            return new ClipboardWriteResult(true, "text", byteCount);
        }

        string reason = FormatClipboardError(lastError, win32Err);
        return new ClipboardWriteResult(false, "text", byteCount, reason);
    }

    public static ClipboardWriteResult SetPngImageOnSta(byte[] pngBytes)
    {
        BitmapImage bmp;
        try
        {
            using var ms = new MemoryStream(pngBytes);
            bmp = new BitmapImage();
            bmp.BeginInit();
            bmp.CacheOption = BitmapCacheOption.OnLoad;
            bmp.StreamSource = ms;
            bmp.EndInit();
            bmp.Freeze();
        }
        catch (Exception ex)
        {
            return new ClipboardWriteResult(false, "image", pngBytes.Length, $"Invalid PNG decode: {ex.Message}");
        }

        Exception? lastError = null;
        for (int attempt = 1; attempt <= MaxAttempts; attempt++)
        {
            try
            {
                System.Windows.Clipboard.SetImage(bmp);
                return new ClipboardWriteResult(true, "image", pngBytes.Length);
            }
            catch (COMException ex)
            {
                lastError = ex;
                Thread.Sleep(BackoffMs);
            }
            catch (Exception ex)
            {
                lastError = ex;
                break;
            }
        }

        return new ClipboardWriteResult(false, "image", pngBytes.Length, FormatClipboardError(lastError, null));
    }

    private static bool TrySetUnicodeTextWin32(string text, out string? error)
    {
        error = null;
        for (int attempt = 1; attempt <= MaxAttempts; attempt++)
        {
            if (!OpenClipboard(IntPtr.Zero))
            {
                error = $"OpenClipboard error {Marshal.GetLastWin32Error()}";
                Thread.Sleep(BackoffMs);
                continue;
            }

            IntPtr hGlobal = IntPtr.Zero;
            try
            {
                EmptyClipboard();
                byte[] utf16 = System.Text.Encoding.Unicode.GetBytes(text + "\0");
                hGlobal = GlobalAlloc(GMEM_MOVEABLE, (UIntPtr)utf16.Length);
                if (hGlobal == IntPtr.Zero)
                {
                    error = "GlobalAlloc failed";
                    return false;
                }

                IntPtr ptr = GlobalLock(hGlobal);
                if (ptr == IntPtr.Zero)
                {
                    error = "GlobalLock failed";
                    GlobalFree(hGlobal);
                    return false;
                }

                Marshal.Copy(utf16, 0, ptr, utf16.Length);
                GlobalUnlock(hGlobal);

                if (SetClipboardData(CF_UNICODETEXT, hGlobal) == IntPtr.Zero)
                {
                    error = $"SetClipboardData error {Marshal.GetLastWin32Error()}";
                    GlobalFree(hGlobal);
                    return false;
                }

                // Ownership transferred to Windows clipboard on success.
                hGlobal = IntPtr.Zero;
                return true;
            }
            finally
            {
                if (hGlobal != IntPtr.Zero)
                {
                    GlobalFree(hGlobal);
                }
                CloseClipboard();
            }
        }
        return false;
    }

    private static string FormatClipboardError(Exception? wpfEx, string? win32Err)
    {
        if (wpfEx is COMException com && unchecked((uint)com.HResult) == 0x800401D0u)
        {
            return "Windows clipboard locked by another app (CLIPBRD_E_CANT_OPEN)";
        }
        if (!string.IsNullOrWhiteSpace(win32Err))
        {
            return $"Windows clipboard write failed ({win32Err})";
        }
        return wpfEx?.Message ?? "Unknown clipboard write error";
    }
}
