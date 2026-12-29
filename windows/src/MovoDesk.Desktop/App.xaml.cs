using System.Runtime.InteropServices;
using System.Threading;
using System.Threading.Tasks;
using System.Windows;
using Velopack;

namespace MovoDesk.Desktop;

public partial class App : System.Windows.Application
{
    [DllImport("shell32.dll", CharSet = CharSet.Unicode, SetLastError = true)]
    private static extern int SetCurrentProcessExplicitAppUserModelID(string appId);

    private const string SingleInstanceMutexName = "Local\\MovoDesk_Desktop_SingleInstance";
    private const string ShowWindowEventName = "Local\\MovoDesk_Desktop_ShowWindow";

    private static Mutex? _singleInstanceMutex;
    private static EventWaitHandle? _showWindowEvent;
    private static bool _ownsMutex;

    protected override void OnStartup(StartupEventArgs e)
    {
        try { SetCurrentProcessExplicitAppUserModelID("MovoDesk.Desktop"); } catch { }

        // Velopack lifecycle hook: handles install/update/uninstall shortcuts cleanly.
        VelopackApp.Build().Run();

        _singleInstanceMutex = new Mutex(initiallyOwned: true, SingleInstanceMutexName, out _ownsMutex);
        if (!_ownsMutex)
        {
            // Signal the existing instance (even if minimized/hidden in tray) to come to the front!
            try
            {
                using var evt = EventWaitHandle.OpenExisting(ShowWindowEventName);
                evt.Set();
            }
            catch
            {
                // If event isn't ready yet, show a subtle fallback message.
                System.Windows.MessageBox.Show(
                    "MovoDesk is already starting or running in the system tray.",
                    "MovoDesk",
                    MessageBoxButton.OK,
                    MessageBoxImage.Information);
            }
            Shutdown();
            return;
        }

        _showWindowEvent = new EventWaitHandle(initialState: false, EventResetMode.AutoReset, ShowWindowEventName);
        _ = Task.Run(() =>
        {
            while (_showWindowEvent is not null)
            {
                try
                {
                    if (!_showWindowEvent.WaitOne()) break;
                    Dispatcher.Invoke(() =>
                    {
                        var win = Current?.MainWindow;
                        if (win is not null)
                        {
                            win.Show();
                            if (win.WindowState == WindowState.Minimized)
                                win.WindowState = WindowState.Normal;
                            win.Topmost = true;
                            win.Activate();
                            win.Topmost = false;
                        }
                    });
                }
                catch { break; }
            }
        });

        base.OnStartup(e);
    }

    protected override void OnExit(ExitEventArgs e)
    {
        try
        {
            _showWindowEvent?.Dispose();
            _showWindowEvent = null;
            if (_ownsMutex)
            {
                _singleInstanceMutex?.ReleaseMutex();
            }
            _singleInstanceMutex?.Dispose();
        }
        catch { /* ignore release errors */ }
        base.OnExit(e);
    }
}
