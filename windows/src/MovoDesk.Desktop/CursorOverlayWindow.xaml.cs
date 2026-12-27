using System.IO;
using System.Runtime.InteropServices;
using System.Windows;
using System.Windows.Interop;
using System.Windows.Media.Imaging;
using System.Windows.Threading;

namespace MovoDesk.Desktop;

/// <summary>
/// Click-through, topmost transparent overlay rendering bundled or user-selected PNG cursor images.
/// Uses WS_EX_TRANSPARENT | WS_EX_LAYERED | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE so clicks pass straight through.
/// Does NOT replace OS-wide .cur/.ani cursor files.
/// </summary>
public partial class CursorOverlayWindow : Window
{
    private const int GWL_EXSTYLE = -20;
    private const int WS_EX_TRANSPARENT = 0x00000020;
    private const int WS_EX_LAYERED = 0x00080000;
    private const int WS_EX_TOOLWINDOW = 0x00000080;
    private const int WS_EX_NOACTIVATE = 0x08000000;

    [StructLayout(LayoutKind.Sequential)]
    private struct POINT { public int X; public int Y; }

    [DllImport("user32.dll")]
    private static extern int GetWindowLong(IntPtr hwnd, int index);

    [DllImport("user32.dll")]
    private static extern int SetWindowLong(IntPtr hwnd, int index, int newStyle);

    [DllImport("user32.dll")]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool GetCursorPos(out POINT lpPoint);

    private readonly DispatcherTimer _followTimer;
    private string _style = "system";
    private string? _customPngPath;

    public CursorOverlayWindow()
    {
        InitializeComponent();
        _followTimer = new DispatcherTimer { Interval = TimeSpan.FromMilliseconds(16) };
        _followTimer.Tick += OnFollowTick;
    }

    protected override void OnSourceInitialized(EventArgs e)
    {
        base.OnSourceInitialized(e);
        IntPtr hwnd = new WindowInteropHelper(this).Handle;
        int exStyle = GetWindowLong(hwnd, GWL_EXSTYLE);
        SetWindowLong(hwnd, GWL_EXSTYLE, exStyle | WS_EX_TRANSPARENT | WS_EX_LAYERED | WS_EX_TOOLWINDOW | WS_EX_NOACTIVATE);
    }

    public void ApplyStyle(string style)
    {
        _style = style.ToLowerInvariant();
        if (_style == "system")
        {
            CursorImage.Source = null;
            _followTimer.Stop();
            Hide();
            return;
        }

        if (_style == "custom" && _customPngPath is not null && File.Exists(_customPngPath))
        {
            CursorImage.Source = LoadFileBitmap(_customPngPath);
        }
        else if (_style is "aero" or "crosshair" or "dot")
        {
            var bmp = new BitmapImage();
            bmp.BeginInit();
            bmp.UriSource = new Uri($"pack://application:,,,/Assets/Cursors/{_style}.png", UriKind.Absolute);
            bmp.CacheOption = BitmapCacheOption.OnLoad;
            bmp.EndInit();
            bmp.Freeze();
            CursorImage.Source = bmp;
        }
        else
        {
            CursorImage.Source = null;
            _followTimer.Stop();
            Hide();
            return;
        }

        Show();
        _followTimer.Start();
        UpdatePosition();
    }

    public bool ApplyCustomPng(string filePath)
    {
        if (!File.Exists(filePath)) return false;
        _customPngPath = filePath;
        ApplyStyle("custom");
        return true;
    }

    private static BitmapImage LoadFileBitmap(string path)
    {
        var bmp = new BitmapImage();
        bmp.BeginInit();
        bmp.UriSource = new Uri(path, UriKind.Absolute);
        bmp.CacheOption = BitmapCacheOption.OnLoad;
        bmp.EndInit();
        bmp.Freeze();
        return bmp;
    }

    private void OnFollowTick(object? sender, EventArgs e) => UpdatePosition();

    private void UpdatePosition()
    {
        if (!GetCursorPos(out var pt)) return;
        double dpiX = 1.0, dpiY = 1.0;
        var src = PresentationSource.FromVisual(this);
        if (src?.CompositionTarget is not null)
        {
            dpiX = src.CompositionTarget.TransformToDevice.M11;
            dpiY = src.CompositionTarget.TransformToDevice.M22;
        }
        double x = pt.X / dpiX;
        double y = pt.Y / dpiY;

        if (_style is "aero" or "custom")
        {
            Left = x - 4;
            Top = y - 3;
        }
        else
        {
            Left = x - 22;
            Top = y - 22;
        }
    }

    protected override void OnClosed(EventArgs e)
    {
        _followTimer.Stop();
        base.OnClosed(e);
    }
}
