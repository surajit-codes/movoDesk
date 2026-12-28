using System.IO;
using System.Windows;
using System.Windows.Media.Imaging;

namespace MovoDesk.Desktop;

/// <summary>
/// Independent top-level window for Phone -> PC screen mirroring (stays open
/// even when the main MovoDesk dashboard is minimized).
/// </summary>
public partial class PhoneMirrorWindow : Window
{
    private byte[]? _lastFrameBytes;
    private int _frameCount;
    private DateTimeOffset _fpsWindowStart = DateTimeOffset.UtcNow;
    private bool _isFullscreen;
    private WindowState _prevWindowState;
    private WindowStyle _prevWindowStyle;

    public PhoneMirrorWindow()
    {
        InitializeComponent();
    }

    public void UpdateFrame(byte[] jpegBytes)
    {
        try
        {
            var bmp = new BitmapImage();
            using var ms = new MemoryStream(jpegBytes);
            bmp.BeginInit();
            bmp.CacheOption = BitmapCacheOption.OnLoad;
            bmp.StreamSource = ms;
            bmp.EndInit();
            bmp.Freeze();

            _lastFrameBytes = jpegBytes;
            MirrorImage.Source = bmp;
            PlaceholderText.Visibility = Visibility.Collapsed;

            _frameCount++;
            double elapsed = (DateTimeOffset.UtcNow - _fpsWindowStart).TotalSeconds;
            if (elapsed >= 1.0)
            {
                double fps = _frameCount / elapsed;
                MirrorStatsText.Text = $"{bmp.PixelWidth}×{bmp.PixelHeight} • {fps:F1} FPS • LAN";
                _frameCount = 0;
                _fpsWindowStart = DateTimeOffset.UtcNow;
            }
        }
        catch
        {
            // Ignore malformed single frame cleanly without crashing window.
        }
    }

    private void OnPinClick(object sender, RoutedEventArgs e)
    {
        Topmost = !Topmost;
        PinBtn.Content = Topmost ? "Pinned" : "Pin";
    }

    private void OnRotateClick(object sender, RoutedEventArgs e)
    {
        MirrorRotate.Angle = (MirrorRotate.Angle + 90) % 360;
    }

    private void OnSnapshotClick(object sender, RoutedEventArgs e)
    {
        if (_lastFrameBytes is null)
        {
            MirrorStatsText.Text = "No frame to save yet.";
            return;
        }
        string dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.MyPictures), "MovoDesk");
        Directory.CreateDirectory(dir);
        string path = Path.Combine(dir, $"phone-mirror-{DateTime.Now:yyyyMMdd-HHmmss}.jpg");
        File.WriteAllBytes(path, _lastFrameBytes);
        MirrorStatsText.Text = $"Saved {Path.GetFileName(path)}";
    }

    private void OnFullscreenClick(object sender, RoutedEventArgs e)
    {
        if (!_isFullscreen)
        {
            _prevWindowState = WindowState;
            _prevWindowStyle = WindowStyle;
            WindowStyle = WindowStyle.None;
            WindowState = WindowState.Maximized;
            _isFullscreen = true;
        }
        else
        {
            WindowStyle = _prevWindowStyle;
            WindowState = _prevWindowState;
            _isFullscreen = false;
        }
    }

    private void OnCloseClick(object sender, RoutedEventArgs e) => Close();
}
