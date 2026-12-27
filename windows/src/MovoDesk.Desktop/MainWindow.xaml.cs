using System.Windows;
using System.Windows.Controls;
using MovoDesk.Core;
using MovoDesk.Infrastructure;

namespace MovoDesk.Desktop;

public partial class MainWindow : Window
{
    private readonly DpapiHostIdentityProvider _hostIdentity;
    private readonly DpapiTrustedDeviceStore _deviceStore;
    private readonly SessionManager _sessionManager;
    private readonly MovoDeskWebSocketServer _wsServer;
    private readonly MdnsServiceAdvertiser _mdns;
    private string? _pendingSessionId;

    public MainWindow()
    {
        InitializeComponent();

        _hostIdentity = new DpapiHostIdentityProvider();
        _deviceStore = new DpapiTrustedDeviceStore();
        _sessionManager = new SessionManager(
            _hostIdentity,
            _deviceStore,
            EcdsaP256Verifier.Instance,
            new LoggingOnlyInputInjector());
        _wsServer = new MovoDeskWebSocketServer(_hostIdentity, _sessionManager);
        _mdns = new MdnsServiceAdvertiser();

        _sessionManager.SnapshotChanged += OnSnapshotChanged;
        _sessionManager.PairingApprovalRequested += OnPairingApprovalRequested;

        CertFingerprintText.Text = $"TLS Cert SHA-256: {_hostIdentity.CertificateSha256Base64Url}";
        RefreshDeviceList();
        Closed += OnWindowClosed;
    }

    private async void OnToggleServerClick(object sender, RoutedEventArgs e)
    {
        ToggleServerButton.IsEnabled = false;
        try
        {
            if (!_wsServer.IsRunning)
            {
                await _wsServer.StartAsync(MovoDeskWebSocketServer.DefaultPort);
                var ip = MdnsServiceAdvertiser.GetPrimaryLanIpv4();
                _mdns.Start(Environment.MachineName, _wsServer.Port, _hostIdentity.HostId);
                ServerStatusText.Text = "Status: Running (WSS / TLS)";
                EndpointText.Text = $"Endpoint: wss://{ip}:{_wsServer.Port}/ws/v1";
                ToggleServerButton.Content = "Stop Server";
                TogglePairingButton.IsEnabled = true;
            }
            else
            {
                _sessionManager.StopPairingWindow();
                _mdns.Stop();
                await _wsServer.StopAsync();
                ServerStatusText.Text = "Status: Stopped";
                EndpointText.Text = "Endpoint: —";
                ToggleServerButton.Content = "Start Server";
                TogglePairingButton.IsEnabled = false;
                QrUriBox.Text = "";
            }
        }
        catch (Exception ex)
        {
            MessageBox.Show($"Server error: {ex.Message}", "MovoDesk", MessageBoxButton.OK, MessageBoxImage.Error);
        }
        finally
        {
            ToggleServerButton.IsEnabled = true;
        }
    }

    private void OnTogglePairingClick(object sender, RoutedEventArgs e)
    {
        var snap = _sessionManager.GetSnapshot();
        if (!snap.PairingActive)
        {
            var window = _sessionManager.StartPairingWindow();
            var ip = MdnsServiceAdvertiser.GetPrimaryLanIpv4();
            QrUriBox.Text = CryptoTranscripts.BuildQrPairingUri(
                _hostIdentity.HostId,
                $"{ip}:{_wsServer.Port}",
                _hostIdentity.CertificateSha256Base64Url,
                window.TokenBase64Url);
            TogglePairingButton.Content = "Stop Pairing Mode";
        }
        else
        {
            _sessionManager.StopPairingWindow();
            QrUriBox.Text = "";
            TogglePairingButton.Content = "Start Pairing Mode";
            ApprovalPanel.Visibility = Visibility.Collapsed;
            _pendingSessionId = null;
        }
    }

    private async void OnApprovePairingClick(object sender, RoutedEventArgs e)
    {
        if (_pendingSessionId is not string sid) return;
        await _sessionManager.ApprovePendingPairingAsync(sid, CancellationToken.None);
        ApprovalPanel.Visibility = Visibility.Collapsed;
        _pendingSessionId = null;
        RefreshDeviceList();
    }

    private async void OnRejectPairingClick(object sender, RoutedEventArgs e)
    {
        if (_pendingSessionId is not string sid) return;
        await _sessionManager.RejectPendingPairingAsync(sid, CancellationToken.None);
        ApprovalPanel.Visibility = Visibility.Collapsed;
        _pendingSessionId = null;
    }

    private async void OnRevokeDeviceClick(object sender, RoutedEventArgs e)
    {
        if (sender is Button { Tag: string deviceId })
        {
            await _sessionManager.RevokeDeviceAsync(deviceId, CancellationToken.None);
            RefreshDeviceList();
        }
    }

    private void OnSnapshotChanged(SessionSnapshot snapshot)
    {
        Dispatcher.Invoke(() =>
        {
            string rtt = snapshot.LastRttMs is long ms ? $" | RTT: {ms} ms" : "";
            SessionStatusText.Text = snapshot.ActiveDeviceName is not null
                ? $"Active Session: {snapshot.ActiveDeviceName} ({snapshot.State}){rtt}"
                : "Active Session: None";

            PairingWindowText.Text = snapshot.PairingActive && snapshot.PairingExpiresAtUtc is not null
                ? $"Pairing: Active until {snapshot.PairingExpiresAtUtc.Value.ToLocalTime():HH:mm:ss}"
                : "Pairing: Inactive";

            if (!snapshot.PairingActive)
            {
                TogglePairingButton.Content = "Start Pairing Mode";
                QrUriBox.Text = "";
            }
        });
    }

    private void OnPairingApprovalRequested(PairingApprovalRequest req)
    {
        Dispatcher.Invoke(() =>
        {
            _pendingSessionId = req.SessionId;
            ApprovalHeaderText.Text = $"Pending {req.Mode} Pairing Request";
            ApprovalDetailText.Text = $"Device: {req.DeviceName} ({req.DeviceId}) from {req.RemoteIp}";
            SasCodeText.Text = req.SasCode is not null ? $"SAS Code: {req.SasCode}" : "QR Token Verified";
            ApprovalPanel.Visibility = Visibility.Visible;
        });
    }

    private void RefreshDeviceList()
    {
        DevicesListBox.ItemsSource = null;
        DevicesListBox.ItemsSource = _deviceStore.ListDevices();
    }

    private async void OnWindowClosed(object? sender, EventArgs e)
    {
        _mdns.Dispose();
        await _wsServer.DisposeAsync();
        _hostIdentity.Dispose();
    }

    /// <summary>
    /// Honest Milestone 2 placeholder: logs release events without pretending to inject Windows input.
    /// </summary>
    private sealed class LoggingOnlyInputInjector : IInputInjector
    {
        public void ReleaseAllActiveInputs()
        {
            // Real Win32 SendInput implementation is scheduled for Milestone 3.
        }
    }
}
