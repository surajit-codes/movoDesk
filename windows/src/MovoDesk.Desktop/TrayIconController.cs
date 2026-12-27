using System.Drawing;
using System.IO;
using System.Windows.Forms;

namespace MovoDesk.Desktop;

/// <summary>
/// Isolated WinForms NotifyIcon wrapper loading the embedded MovoDesk icon.
/// </summary>
internal sealed class TrayIconController : IDisposable
{
    private readonly NotifyIcon _notifyIcon;
    private readonly Icon? _customIcon;

    public TrayIconController(Action onShow, Action onExit)
    {
        var menu = new ContextMenuStrip();
        menu.Items.Add("Show MovoDesk", null, (_, _) => onShow());
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add("Exit", null, (_, _) => onExit());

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
                using (s)
                {
                    return new Icon(s);
                }
            }
        }
        catch
        {
            // Fall back to system icon if resource load fails.
        }
        return null;
    }

    public void UpdateTooltip(string status)
    {
        // NotifyIcon.Text enforces a 63-character limit on Windows.
        _notifyIcon.Text = status.Length > 63 ? status[..63] : status;
    }

    public void Dispose()
    {
        _notifyIcon.Visible = false;
        _notifyIcon.Dispose();
        _customIcon?.Dispose();
    }
}
