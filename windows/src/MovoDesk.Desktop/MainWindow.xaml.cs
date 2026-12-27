using System.ComponentModel;
using System.Diagnostics;
using System.Windows;
using MovoDesk.Core;
using MovoDesk.Infrastructure;
using MovoDesk.Platform.Windows;

namespace MovoDesk.Desktop;

public partial class MainWindow : Window
{
    private readonly DpapiHostIdentityProvider _hostIdentity;
    private readonly DpapiTrustedDeviceStore _deviceStore;
    private readonly SessionManager _sessionManager;
    private readonly MovoDeskWebSocketServer _wsServer;
    private readonly MdnsServiceAdvertiser _mdns;
    private readonly BleGattServer _bleServer;
    private readonly WindowsScreenCaptureService _captureService;
    private readonly TrayIconController _tray;
    private RecordingIndicatorWindow? _recordingIndicator;
    private string? _pendingSessionId;
    private bool _isExplicitExit;

    public MainWindow()
    {
        InitializeComponent();

        _hostIdentity = new DpapiHostIdentityProvider();
        _deviceStore = new DpapiTrustedDeviceStore();
        _captureService = new WindowsScreenCaptureService();
        _sessionManager = new SessionManager(
            _hostIdentity,
            _deviceStore,
            EcdsaP256Verifier.Instance,
            new WindowsInputInjector(),
            captureService: _captureService);
        _wsServer = new MovoDeskWebSocketServer(_hostIdentity, _sessionManager);
        _mdns = new MdnsServiceAdvertiser();
        _bleServer = new BleGattServer(_hostIdentity, _deviceStore, _sessionManager);
        _bleServer.StatusChanged += s => Dispatcher.Invoke(() => BleStatusText.Text = $"BLE Secondary Transport: {s}");
        _tray = new TrayIconController(
            onShow: () => Dispatcher.Invoke(() =>
            {
                Show();
                WindowState = WindowState.Normal;
                Activate();
            }),
            onExit: () => Dispatcher.Invoke(() =>
            {
                _isExplicitExit = true;
                Close();
            }));

        _sessionManager.SnapshotChanged += OnSnapshotChanged;
        _sessionManager.PairingApprovalRequested += OnPairingApprovalRequested;

        CertFingerprintText.Text = $"TLS Cert SHA-256: {_hostIdentity.CertificateSha256Base64Url}";
        UipiStatusText.Text = UipiDetector.IsCurrentProcessElevated()
            ? "Privilege Mode: Elevated (Administrator)"
            : "Privilege Mode: Standard user (recommended; elevated windows report UIPI_BLOCKED)";
        AutostartCheckBox.IsChecked = StartupManager.IsEnabled();
        FirewallHintText.Text = FirewallStatusHelper.GetNetworkProfileHint();
        FirewallCmdBox.Text = FirewallStatusHelper.GetFirewallCommandHint(MovoDeskWebSocketServer.DefaultPort);

        RefreshDeviceList();
        Closing += OnWindowClosing;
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
                _tray.UpdateTooltip($"MovoDesk: Running ({ip}:{_wsServer.Port})");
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
                _tray.UpdateTooltip("MovoDesk: Stopped");
            }
        }
        catch (Exception ex)
        {
            System.Windows.MessageBox.Show($"Server error: {ex.Message}", "MovoDesk", MessageBoxButton.OK, MessageBoxImage.Error);
        }
        finally
        {
            ToggleServerButton.IsEnabled = true;
        }
    }

    private async void OnToggleBleClick(object sender, RoutedEventArgs e)
    {
        ToggleBleButton.IsEnabled = false;
        try
        {
            if (!_bleServer.IsRunning)
            {
                await _bleServer.StartAsync();
                ToggleBleButton.Content = _bleServer.IsRunning ? "Stop BLE" : "Start BLE";
            }
            else
            {
                _bleServer.Stop();
                ToggleBleButton.Content = "Start BLE";
            }
        }
        finally
        {
            ToggleBleButton.IsEnabled = true;
        }
    }

    private void OnAutostartToggled(object sender, RoutedEventArgs e)
    {
        try
        {
            bool enable = AutostartCheckBox.IsChecked == true;
            string exePath = Process.GetCurrentProcess().MainModule?.FileName ?? "";
            StartupManager.SetEnabled(enable, exePath);
        }
        catch (Exception ex)
        {
            System.Windows.MessageBox.Show($"Unable to update startup setting: {ex.Message}", "MovoDesk", MessageBoxButton.OK, MessageBoxImage.Warning);
            AutostartCheckBox.IsChecked = StartupManager.IsEnabled();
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
        if (sender is System.Windows.Controls.Button { Tag: string deviceId })
        {
            var confirm = System.Windows.MessageBox.Show(
                "Revoke this device? Any active session will be disconnected immediately.",
                "Revoke Paired Device",
                MessageBoxButton.YesNo,
                MessageBoxImage.Question);
            if (confirm != MessageBoxResult.Yes) return;

            await _sessionManager.RevokeDeviceAsync(deviceId, CancellationToken.None);
            RefreshDeviceList();
        }
    }

    private void OnConsentToggled(object sender, RoutedEventArgs e)
    {
        _sessionManager.CaptureConsent.AllowScreenshotCapture = AllowScreenshotCheckBox.IsChecked == true;
        _sessionManager.CaptureConsent.AllowScreenRecording = AllowRecordingCheckBox.IsChecked == true;
        if (!_sessionManager.CaptureConsent.AllowScreenRecording && _captureService.IsRecording)
        {
            _captureService.StopRecording();
            UpdateRecordingIndicator(false);
        }
    }

    private void UpdateRecordingIndicator(bool recording)
    {
        if (recording)
        {
            _recordingIndicator ??= new RecordingIndicatorWindow();
            _recordingIndicator.Show();
        }
        else
        {
            _recordingIndicator?.Hide();
        }
    }

    private void OnSnapshotChanged(SessionSnapshot snapshot)
    {
        Dispatcher.Invoke(() =>
        {
            UpdateRecordingIndicator(snapshot.IsRecording);
            string rtt = snapshot.LastRttMs is long ms ? $" | RTT: {ms} ms" : "";
            string rec = snapshot.IsRecording ? " | REC" : "";
            SessionStatusText.Text = snapshot.ActiveDeviceName is not null
                ? $"Active Session: {snapshot.ActiveDeviceName} ({snapshot.State}){rtt}{rec}"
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
            Show();
            WindowState = WindowState.Normal;
            Activate();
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

    private void OnWindowClosing(object? sender, CancelEventArgs e)
    {
        if (!_isExplicitExit && MinimizeToTrayCheckBox.IsChecked == true)
        {
            e.Cancel = true;
            Hide();
        }
    }

    private async void OnWindowClosed(object? sender, EventArgs e)
    {
        _recordingIndicator?.Close();
        _bleServer.Dispose();
        _captureService.Dispose();
        _tray.Dispose();
        _mdns.Dispose();
        await _wsServer.DisposeAsync();
        _hostIdentity.Dispose();
    }
}
