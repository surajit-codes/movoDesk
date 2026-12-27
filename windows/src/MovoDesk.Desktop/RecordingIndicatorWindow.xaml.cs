using System.Windows;

namespace MovoDesk.Desktop;

public partial class RecordingIndicatorWindow : Window
{
    public RecordingIndicatorWindow()
    {
        InitializeComponent();
        Left = SystemParameters.PrimaryScreenWidth - 220;
        Top = 16;
    }
}
