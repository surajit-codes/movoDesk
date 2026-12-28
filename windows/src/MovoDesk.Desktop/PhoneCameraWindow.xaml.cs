using System.IO;
using System.Windows;
using System.Windows.Media.Imaging;

namespace MovoDesk.Desktop;

public partial class PhoneCameraWindow : Window
{
    public PhoneCameraWindow()
    {
        InitializeComponent();
    }

    public void UpdateFrame(byte[] jpegBytes)
    {
        try
        {
            using var ms = new MemoryStream(jpegBytes);
            var bmp = new BitmapImage();
            bmp.BeginInit();
            bmp.CacheOption = BitmapCacheOption.OnLoad;
            bmp.StreamSource = ms;
            bmp.EndInit();
            bmp.Freeze();
            CameraImage.Source = bmp;
            WaitingText.Visibility = Visibility.Collapsed;
        }
        catch { }
    }
}
