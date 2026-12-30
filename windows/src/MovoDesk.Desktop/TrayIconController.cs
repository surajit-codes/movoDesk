using System.Drawing;
using System.IO;
using System.Windows.Forms;

namespace MovoDesk.Desktop;

/// <summary>
/// Isolated WinForms NotifyIcon wrapper loading the embedded MovoDesk icon.
/// Menu: Open MovoDesk | Disconnect Phone | Quit MovoDesk
/// </summary>
internal sealed class TrayIconController : IDisposable
{
    private readonly NotifyIcon _notifyIcon;
    private readonly Icon? _customIcon;

    public TrayIconController(Action onShow, Action onDisconnect, Action onExit)
    {
        var menu = new ContextMenuStrip();
        menu.Items.Add("Open MovoDesk", null, (_, _) => onShow());
        menu.Items.Add("Disconnect Phone", null, (_, _) => onDisconnect());
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add("Quit MovoDesk", null, (_, _) => onExit());

        _customIcon = LoadEmbeddedIcon();
        _notifyIcon = new NotifyIcon
        {
            Icon = _customIcon ?? SystemIcons.Application,
            Text = "MovoDesk Desktop Host",
            Visible = true,
            ContextMenuStrip = menu
        };
        _notifyIcon.DoubleClick += (_, _) => onShow();
    }

    private static Icon? LoadEmbeddedIcon()
    {
        try
        {
            var sri = System.Windows.Application.GetResourceStream(
                new Uri("pack://application:,,,/Assets/movodesk.ico", UriKind.Absolute));
            if (sri?.Stream is Stream s)
            {
                using (s) return new Icon(s);
            }
        }
        catch { }
        return null;
    }

    public void UpdateTooltip(string status)
    {
        _notifyIcon.Text = status.Length > 63 ? status[..63] : status;
    }

    public void ShowNotification(string title, string message)
    {
        try
        {
            string t = string.IsNullOrWhiteSpace(title) ? "MovoDesk" : title;
            string m = string.IsNullOrWhiteSpace(message) ? "Done" : (message.Length > 180 ? message[..177] + "..." : message);
            _notifyIcon.ShowBalloonTip(3500, t, m, ToolTipIcon.Info);
        }
        catch { }
    }

    public void Dispose()
    {
        _notifyIcon.Visible = false;
        _notifyIcon.Dispose();
        _customIcon?.Dispose();
    }
}
