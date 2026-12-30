using System.Drawing;
using System.Drawing.Imaging;
using System.Runtime.InteropServices;
using System.Windows.Forms;
using MovoDesk.Core;

namespace MovoDesk.Platform.Windows;

/// <summary>
/// Real GDI+ screen capture service saving PNG screenshots and timestamped PNG frame-sequence
/// recordings locally on Windows (zero external codecs/FFmpeg required).
/// </summary>
public sealed class WindowsScreenCaptureService : IScreenCaptureService, IDisposable
{
    private readonly object _lock = new();
    private CancellationTokenSource? _recordCts;
    private Task? _recordTask;
    private string? _activeDir;
    private int _frameCount;

    public bool IsRecording
    {
        get { lock (_lock) { return _recordCts is not null; } }
    }

    public string? ActiveRecordingPath
    {
        get { lock (_lock) { return _activeDir; } }
    }

    public int RecordedFrameCount
    {
        get { lock (_lock) { return _frameCount; } }
    }

    public ScreenshotResult CaptureScreenshot()
    {
        try
        {
            string dir = Path.Combine(
                Environment.GetFolderPath(Environment.SpecialFolder.MyPictures),
                "MovoDesk");
            Directory.CreateDirectory(dir);

            string fileName = $"movodesk-{DateTime.Now:yyyyMMdd-HHmmss-fff}.png";
            string fullPath = Path.Combine(dir, fileName);

            using var bmp = CapturePrimaryScreenBitmap();
            bmp.Save(fullPath, ImageFormat.Png);
            long size = new FileInfo(fullPath).Length;

            return new ScreenshotResult(Succeeded: true, FileName: fileName, Directory: dir, Bytes: size);
        }
        catch (Exception ex)
        {
            return new ScreenshotResult(Succeeded: false, ErrorCode: "CAPTURE_FAILED", Message: ex.Message);
        }
    }

    public RecordingStateResult StartRecording()
    {
        lock (_lock)
        {
            if (_recordCts is not null)
            {
                return new RecordingStateResult(
                    Succeeded: true,
                    IsRecording: true,
                    FrameCount: _frameCount,
                    OutputPath: _activeDir);
            }

            try
            {
                string dir = Path.Combine(
                    Environment.GetFolderPath(Environment.SpecialFolder.MyVideos),
                    "MovoDesk",
                    $"recording-{DateTime.Now:yyyyMMdd-HHmmss}");
                Directory.CreateDirectory(dir);

                _activeDir = dir;
                _frameCount = 0;
                _recordCts = new CancellationTokenSource();
                var ct = _recordCts.Token;

                // Honest frame-sequence recording (~5 FPS PNG frames, no external codec needed).
                _recordTask = Task.Run(async () =>
                {
                    while (!ct.IsCancellationRequested)
                    {
                        try
                        {
                            int index;
                            lock (_lock) { index = ++_frameCount; }
                            string framePath = Path.Combine(dir, $"frame-{index:D6}.png");
                            using var bmp = CapturePrimaryScreenBitmap();
                            bmp.Save(framePath, ImageFormat.Png);
                            await Task.Delay(200, ct);
                        }
                        catch (OperationCanceledException)
                        {
                            break;
                        }
                        catch
                        {
                            break;
                        }
                    }
                }, ct);

                return new RecordingStateResult(
                    Succeeded: true,
                    IsRecording: true,
                    FrameCount: 0,
                    OutputPath: dir);
            }
            catch (Exception ex)
            {
                _recordCts?.Dispose();
                _recordCts = null;
                _activeDir = null;
                return new RecordingStateResult(
                    Succeeded: false,
                    IsRecording: false,
                    ErrorCode: "RECORD_FAILED",
                    Message: ex.Message);
            }
        }
    }

    public RecordingStateResult StopRecording()
    {
        CancellationTokenSource? cts;
        Task? task;
        string? dir;
        int frames;

        lock (_lock)
        {
            cts = _recordCts;
            task = _recordTask;
            dir = _activeDir;
            frames = _frameCount;
            _recordCts = null;
            _recordTask = null;
            _activeDir = null;
        }

        if (cts is not null)
        {
            cts.Cancel();
            try { task?.Wait(TimeSpan.FromSeconds(2)); } catch { }
            cts.Dispose();
        }

        return new RecordingStateResult(
            Succeeded: true,
            IsRecording: false,
            FrameCount: frames,
            OutputPath: dir);
    }

    private static readonly ImageCodecInfo? CachedJpegCodec =
        ImageCodecInfo.GetImageEncoders().FirstOrDefault(c => c.FormatID == ImageFormat.Jpeg.Guid);

    public byte[]? CapturePreviewJpeg(int maxWidth = 1280, long quality = 78)
    {
        try
        {
            using var full = CapturePrimaryScreenBitmap();
            int targetW = full.Width > maxWidth ? maxWidth : full.Width;
            int targetH = full.Width > maxWidth
                ? Math.Max(1, (int)Math.Round(full.Height * (maxWidth / (double)full.Width)))
                : full.Height;

            using var resized = new Bitmap(targetW, targetH, PixelFormat.Format24bppRgb);
            using (var g = Graphics.FromImage(resized))
            {
                g.CompositingQuality = System.Drawing.Drawing2D.CompositingQuality.HighSpeed;
                g.InterpolationMode = System.Drawing.Drawing2D.InterpolationMode.Bilinear;
                g.SmoothingMode = System.Drawing.Drawing2D.SmoothingMode.HighSpeed;
                g.DrawImage(full, 0, 0, targetW, targetH);
            }

            if (CachedJpegCodec is null)
            {
                return null;
            }

            using var encoderParams = new EncoderParameters(1);
            encoderParams.Param[0] = new EncoderParameter(Encoder.Quality, Math.Clamp(quality, 30L, 92L));
            using var ms = new MemoryStream(131072);
            resized.Save(ms, CachedJpegCodec, encoderParams);
            return ms.ToArray();
        }
        catch
        {
            return null;
        }
    }

    private const int CURSOR_SHOWING = 0x00000001;
    private const int DI_NORMAL = 0x0003;

    [StructLayout(LayoutKind.Sequential)]
    private struct POINT { public int X; public int Y; }

    [StructLayout(LayoutKind.Sequential)]
    private struct CURSORINFO
    {
        public int cbSize;
        public int flags;
        public IntPtr hCursor;
        public POINT ptScreenPos;
    }

    [DllImport("user32.dll")]
    private static extern bool GetCursorInfo(ref CURSORINFO pci);

    [DllImport("user32.dll")]
    private static extern bool DrawIconEx(IntPtr hdc, int xLeft, int yTop, IntPtr hIcon, int cxWidth, int cyWidth, int istepIfAniCur, IntPtr hbrFlickerFreeDraw, int diFlags);

    private static Bitmap CapturePrimaryScreenBitmap()
    {
        Rectangle bounds = Screen.PrimaryScreen?.Bounds ?? new Rectangle(0, 0, 1280, 720);
        var bmp = new Bitmap(bounds.Width, bounds.Height, PixelFormat.Format32bppArgb);
        using var g = Graphics.FromImage(bmp);
        // Try CaptureBlt first for layered overlays; fall back to standard SourceCopy if driver rejects it
        try
        {
            g.CopyFromScreen(
                bounds.Location,
                Point.Empty,
                bounds.Size,
                CopyPixelOperation.SourceCopy | CopyPixelOperation.CaptureBlt);
        }
        catch
        {
            g.CopyFromScreen(bounds.Location, Point.Empty, bounds.Size);
        }

        // Always composite the live Windows mouse cursor onto the mirrored frame
        try
        {
            var ci = new CURSORINFO { cbSize = Marshal.SizeOf<CURSORINFO>() };
            if (GetCursorInfo(ref ci) && (ci.flags & CURSOR_SHOWING) != 0)
            {
                int cx = ci.ptScreenPos.X - bounds.Left;
                int cy = ci.ptScreenPos.Y - bounds.Top;
                bool drawn = false;
                if (ci.hCursor != IntPtr.Zero)
                {
                    IntPtr hdc = g.GetHdc();
                    try
                    {
                        drawn = DrawIconEx(hdc, cx, cy, ci.hCursor, 32, 32, 0, IntPtr.Zero, DI_NORMAL);
                    }
                    finally
                    {
                        g.ReleaseHdc(hdc);
                    }
                }
                if (!drawn)
                {
                    // Crisp high-visibility fallback pointer so cursor is never invisible on PC Mirror
                    var pts = new[]
                    {
                        new Point(cx, cy),
                        new Point(cx, cy + 22),
                        new Point(cx + 6, cy + 16),
                        new Point(cx + 12, cy + 24),
                        new Point(cx + 15, cy + 22),
                        new Point(cx + 9, cy + 14),
                        new Point(cx + 17, cy + 14)
                    };
                    g.FillPolygon(Brushes.White, pts);
                    using var outline = new Pen(Color.Black, 1.5f);
                    g.DrawPolygon(outline, pts);
                }
            }
        }
        catch { }
        return bmp;
    }

    public void Dispose() => StopRecording();
}
