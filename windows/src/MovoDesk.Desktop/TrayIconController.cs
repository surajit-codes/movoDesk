using System.Drawing;
using System.Windows.Forms;

namespace MovoDesk.Desktop;

/// <summary>
/// Isolated WinForms NotifyIcon wrapper so WPF views avoid WinForms namespace collisions.
/// </summary>
internal sealed class TrayIconController : IDisposable
{
    private readonly NotifyIcon _notifyIcon;

    public TrayIconController(Action onShow, Action onExit)
    {
        var menu = new ContextMenuStrip();
        menu.Items.Add("Show MovoDesk", null, (_, _) => onShow());
        menu.Items.Add(new ToolStripSeparator());
        menu.Items.Add("Exit", null, (_, _) => onExit());

        _notifyIcon = new NotifyIcon
        {
            Icon = SystemIcons.Application,
            Text = "MovoDesk Desktop Host",
            Visible = true,
            ContextMenuStrip = menu
        };
        _notifyIcon.DoubleClick += (_, _) => onShow();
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
    }
}
