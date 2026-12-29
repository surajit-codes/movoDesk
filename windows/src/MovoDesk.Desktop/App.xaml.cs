using System.Windows;
using Velopack;

namespace MovoDesk.Desktop;

public partial class App : System.Windows.Application
{
    protected override void OnStartup(StartupEventArgs e)
    {
        // Velopack lifecycle hook: handles install/update/uninstall shortcuts cleanly.
        VelopackApp.Build().Run();
        base.OnStartup(e);
    }
}
