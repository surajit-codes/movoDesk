using System.Collections.Concurrent;
using System.Drawing;
using System.Drawing.Imaging;
using System.IO;
using System.Runtime.InteropServices;

namespace MovoDesk.Platform.Windows;

/// <summary>
/// Extracts fast JPEG thumbnails for BOTH photos and videos (.mp4, .mkv, .mov, .avi, .webm)
/// using Windows Shell's built-in IShellItemImageFactory (zero external FFmpeg dependency)
/// with a bounded in-memory LRU cache.
/// </summary>
public static class ShellThumbnailProvider
{
    private const int MaxCacheEntries = 250;
    private static readonly ConcurrentDictionary<string, byte[]> Cache = new(StringComparer.OrdinalIgnoreCase);

    [DllImport("shell32.dll", CharSet = CharSet.Unicode, PreserveSig = false)]
    private static extern void SHCreateItemFromParsingName(
        [MarshalAs(UnmanagedType.LPWStr)] string pszPath,
        IntPtr pbc,
        [MarshalAs(UnmanagedType.LPStruct)] Guid riid,
        [MarshalAs(UnmanagedType.Interface)] out IShellItemImageFactory ppv);

    [DllImport("gdi32.dll")]
    private static extern bool DeleteObject(IntPtr hObject);

    [ComImport]
    [InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    [Guid("bcc18b79-ba16-442f-80c4-8a59c30c463b")]
    private interface IShellItemImageFactory
    {
        [PreserveSig]
        int GetImage(SIZE size, SIIGBF flags, out IntPtr phbm);
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct SIZE
    {
        public int cx;
        public int cy;
        public SIZE(int cx, int cy) { this.cx = cx; this.cy = cy; }
    }

    [Flags]
    private enum SIIGBF
    {
        SIIGBF_RESIZETOFIT = 0x00,
        SIIGBF_BIGGERSIZEOK = 0x01,
        SIIGBF_THUMBNAILONLY = 0x08,
        SIIGBF_SCALEUP = 0x100
    }

    private static readonly Guid ShellItemImageFactoryGuid = new("bcc18b79-ba16-442f-80c4-8a59c30c463b");

    public static byte[]? GetThumbnailJpeg(string fullPath, int size = 320)
    {
        if (!File.Exists(fullPath)) return null;
        size = Math.Clamp(size, 64, 640);

        string cacheKey = $"{fullPath}|{File.GetLastWriteTimeUtc(fullPath).Ticks}|{size}";
        if (Cache.TryGetValue(cacheKey, out byte[]? cached))
        {
            return cached;
        }

        byte[]? result = null;
        var thread = new Thread(() =>
        {
            IntPtr hBitmap = IntPtr.Zero;
            try
            {
                SHCreateItemFromParsingName(fullPath, IntPtr.Zero, ShellItemImageFactoryGuid, out var factory);
                int hr = factory.GetImage(new SIZE(size, size), SIIGBF.SIIGBF_RESIZETOFIT | SIIGBF.SIIGBF_THUMBNAILONLY, out hBitmap);
                if (hr != 0 || hBitmap == IntPtr.Zero)
                {
                    hr = factory.GetImage(new SIZE(size, size), SIIGBF.SIIGBF_RESIZETOFIT, out hBitmap);
                }
                if (hr == 0 && hBitmap != IntPtr.Zero)
                {
                    using var bmp = Image.FromHbitmap(hBitmap);
                    using var ms = new MemoryStream();
                    var encoder = ImageCodecInfo.GetImageEncoders().FirstOrDefault(e => e.MimeType == "image/jpeg");
                    if (encoder is not null)
                    {
                        using var ep = new EncoderParameters(1);
                        ep.Param[0] = new EncoderParameter(Encoder.Quality, 76L);
                        bmp.Save(ms, encoder, ep);
                    }
                    else
                    {
                        bmp.Save(ms, ImageFormat.Jpeg);
                    }
                    result = ms.ToArray();
                }
            }
            catch
            {
                result = null;
            }
            finally
            {
                if (hBitmap != IntPtr.Zero)
                {
                    DeleteObject(hBitmap);
                }
            }
        });
        thread.SetApartmentState(ApartmentState.STA);
        thread.IsBackground = true;
        thread.Start();
        thread.Join(TimeSpan.FromSeconds(4));

        if (result is { Length: > 0 })
        {
            if (Cache.Count >= MaxCacheEntries)
            {
                Cache.Clear();
            }
            Cache[cacheKey] = result;
        }
        return result;
    }
}
