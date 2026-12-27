using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Windows;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using MovoDesk.Core;
using MovoDesk.Infrastructure;
using MovoDesk.Platform.Windows;
using QRCoder;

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
    private readonly CursorOverlayWindow _cursorOverlay;
    private RecordingIndicatorWindow? _recordingIndicator;
    private readonly System.Windows.Threading.DispatcherTimer _recTimer;
    private readonly System.Windows.Threading.DispatcherTimer _clipboardTimer;
    private string _lastClipboardHash = "";
    private DateTimeOffset _recStartedUtc;
    private string _lastScreenshotDir = "";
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
        _bleServer.StatusChanged += s => Dispatcher.Invoke(() => BleStatusText.Text = s);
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

        _cursorOverlay = new CursorOverlayWindow();
        _recTimer = new System.Windows.Threading.DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
        _recTimer.Tick += (_, _) =>
        {
            var elapsed = DateTimeOffset.UtcNow - _recStartedUtc;
            RecordingBannerText.Text = $"REC {elapsed:mm\\:ss} — Recording screen";
        };
        _clipboardTimer = new System.Windows.Threading.DispatcherTimer { Interval = TimeSpan.FromMilliseconds(1200) };
        _clipboardTimer.Tick += OnClipboardPollTick;
        _sessionManager.SnapshotChanged += OnSnapshotChanged;
        _sessionManager.PairingApprovalRequested += OnPairingApprovalRequested;
        _sessionManager.CursorStyleChanged += style => Dispatcher.Invoke(() => ApplyCursorStyleFromRemote(style));
        _sessionManager.ScreenshotSaved += (fileName, dir) => Dispatcher.Invoke(() =>
        {
            _lastScreenshotDir = dir;
            ScreenshotBannerText.Text = $"Saved screenshot: {fileName}";
            ScreenshotBanner.Visibility = Visibility.Visible;
        });
        _sessionManager.LaunchUrlRequested += url => Dispatcher.Invoke(() =>
        {
            if (OttUrlValidator.TryValidateHttpsUrl(url, out string safeUrl))
            {
                try
                {
                    Process.Start(new ProcessStartInfo(safeUrl) { UseShellExecute = true });
                }
                catch { }
            }
        });
        _sessionManager.ClipboardTextWriter = async text =>
        {
            return await System.Windows.Application.Current.Dispatcher.InvokeAsync(() =>
            {
                _lastClipboardHash = HashString("T:" + text);
                var res = WindowsClipboardHelper.SetTextOnSta(text);
                ClipboardLogText.Text = res.Ok
                    ? $"[{DateTime.Now:HH:mm:ss}] RX text ({res.Bytes} B) — OK"
                    : $"[{DateTime.Now:HH:mm:ss}] RX text ({res.Bytes} B) — FAIL: {res.Reason}";
                ClipboardBannerText.Text = res.Ok
                    ? $"Clipboard synced from phone ({res.Bytes} B text)"
                    : $"Clipboard error: {res.Reason}";
                ClipboardBanner.Visibility = Visibility.Visible;
                return res;
            });
        };
        _sessionManager.ClipboardImageWriter = async pngBytes =>
        {
            return await System.Windows.Application.Current.Dispatcher.InvokeAsync(() =>
            {
                _lastClipboardHash = HashBytes(pngBytes);
                var res = WindowsClipboardHelper.SetPngImageOnSta(pngBytes);
                ClipboardLogText.Text = res.Ok
                    ? $"[{DateTime.Now:HH:mm:ss}] RX image ({res.Bytes / 1024} KB PNG) — OK"
                    : $"[{DateTime.Now:HH:mm:ss}] RX image ({res.Bytes / 1024} KB) — FAIL: {res.Reason}";
                ClipboardBannerText.Text = res.Ok
                    ? $"Clipboard synced from phone ({res.Bytes / 1024} KB PNG)"
                    : $"Clipboard error: {res.Reason}";
                ClipboardBanner.Visibility = Visibility.Visible;
                return res;
            });
        };
        _sessionManager.ClipboardImageReceived += pngBytes => _ = _sessionManager.ClipboardImageWriter(pngBytes);
        _sessionManager.FileReceived += (name, path, bytes) => Dispatcher.Invoke(() =>
        {
            FileReceivedText.Text = $"Received file: {name} ({bytes / 1024.0:F1} KB) → Downloads\\MovoDesk\\";
            FileReceivedBanner.Visibility = Visibility.Visible;
            _tray.UpdateTooltip($"MovoDesk: Saved {name}");
        });
        _sessionManager.CaptureConsentNeeded += kind => Dispatcher.Invoke(() =>
        {
            Show();
            WindowState = WindowState.Normal;
            Activate();
            ConsentExpander.IsExpanded = true;
            ConsentHighlightText.Text = $"Your phone requested {kind}. Enable the checkbox below to allow it.";
            ConsentHighlightBanner.Visibility = Visibility.Visible;
            ConsentCardBorder.BorderThickness = new Thickness(1.5);
            ConsentCardBorder.BorderBrush = new SolidColorBrush(System.Windows.Media.Color.FromRgb(7, 190, 184));
        });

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
                ServerStatusText.Text = "Running";
                ServerStatusText.Foreground = new SolidColorBrush(System.Windows.Media.Color.FromRgb(34, 197, 94));
                EndpointText.Text = $"wss://{ip}:{_wsServer.Port}/ws/v1";
                ToggleServerButton.Content = "Stop Wi-Fi Server";
                TogglePairingButton.IsEnabled = true;
                ResetPairingButton.IsEnabled = true;
                _tray.UpdateTooltip($"MovoDesk: Running ({ip}:{_wsServer.Port})");
            }
            else
            {
                _sessionManager.StopPairingWindow();
                _mdns.Stop();
                await _wsServer.StopAsync();
                ServerStatusText.Text = "Stopped";
                ServerStatusText.Foreground = new SolidColorBrush(System.Windows.Media.Color.FromRgb(148, 163, 184));
                EndpointText.Text = "wss://—";
                ToggleServerButton.Content = "Start Wi-Fi Server";
                TogglePairingButton.IsEnabled = false;
                ResetPairingButton.IsEnabled = false;
                ClearQrDisplay();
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

    private void OnCursorStyleSelectionChanged(object sender, System.Windows.Controls.SelectionChangedEventArgs e)
    {
        if (_cursorOverlay is null) return;
        if (CursorStyleCombo.SelectedItem is System.Windows.Controls.ComboBoxItem { Tag: string style })
        {
            _cursorOverlay.ApplyStyle(style);
        }
    }

    private void OnLoadCustomCursorClick(object sender, RoutedEventArgs e)
    {
        var dlg = new Microsoft.Win32.OpenFileDialog
        {
            Title = "Select Custom Cursor Overlay PNG",
            Filter = "PNG Images (*.png)|*.png"
        };
        if (dlg.ShowDialog() == true && _cursorOverlay.ApplyCustomPng(dlg.FileName))
        {
            CursorStyleCombo.SelectedIndex = 4; // Custom Local PNG
        }
    }

    private void ApplyCursorStyleFromRemote(string style)
    {
        _cursorOverlay.ApplyStyle(style);
        for (int i = 0; i < CursorStyleCombo.Items.Count; i++)
        {
            if (CursorStyleCombo.Items[i] is System.Windows.Controls.ComboBoxItem item &&
                string.Equals(item.Tag as string, style, StringComparison.OrdinalIgnoreCase))
            {
                CursorStyleCombo.SelectedIndex = i;
                break;
            }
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

    private void OnConsentToggled(object sender, RoutedEventArgs e)
    {
        _sessionManager.CaptureConsent.AllowScreenshotCapture = AllowScreenshotCheckBox.IsChecked == true;
        _sessionManager.CaptureConsent.AllowScreenRecording = AllowRecordingCheckBox.IsChecked == true;
        _sessionManager.CaptureConsent.AllowScreenPreview = AllowPreviewCheckBox.IsChecked == true;
        _sessionManager.CaptureConsent.AllowClipboardSync = AllowClipboardSyncCheckBox.IsChecked == true;
        if (_sessionManager.CaptureConsent.AllowClipboardSync)
        {
            _clipboardTimer.Start();
        }
        else
        {
            _clipboardTimer.Stop();
        }
        var activeBrush = new SolidColorBrush(System.Windows.Media.Color.FromRgb(7, 190, 184));
        var offBrush = new SolidColorBrush(System.Windows.Media.Color.FromRgb(100, 116, 139));
        ClipDot.Fill = _sessionManager.CaptureConsent.AllowClipboardSync ? activeBrush : offBrush;
        ClipDescText.Text = _sessionManager.CaptureConsent.AllowClipboardSync ? "Active — ready to sync text & PNG" : "Off — phone cannot paste or read clipboard";
        ShotDot.Fill = _sessionManager.CaptureConsent.AllowScreenshotCapture ? activeBrush : offBrush;
        ShotDescText.Text = _sessionManager.CaptureConsent.AllowScreenshotCapture ? "Active — saves PNG to Pictures\\MovoDesk" : "Off — saves to Pictures\\MovoDesk when enabled";
        RecDot.Fill = _sessionManager.CaptureConsent.AllowScreenRecording ? activeBrush : offBrush;
        RecDescText.Text = _sessionManager.CaptureConsent.AllowScreenRecording ? "Active — saves frames to Videos\\MovoDesk" : "Off — saves frames to Videos\\MovoDesk";
        PrevDot.Fill = _sessionManager.CaptureConsent.AllowScreenPreview ? activeBrush : offBrush;
        PrevDescText.Text = _sessionManager.CaptureConsent.AllowScreenPreview ? "Active — streaming ~10 FPS JPEG on request" : "Off — ~10 FPS JPEG preview on phone";
        if (!_sessionManager.CaptureConsent.AllowScreenRecording && _captureService.IsRecording)
        {
            _captureService.StopRecording();
        }
        if (!_sessionManager.CaptureConsent.AllowScreenPreview)
        {
            _sessionManager.StopPreview();
        }
        ConsentHighlightBanner.Visibility = Visibility.Collapsed;
        ConsentCardBorder.BorderThickness = new Thickness(0);
        UpdateRecordingIndicator(_captureService.IsRecording || _sessionManager.GetSnapshot().IsPreviewActive);
    }

    private void OnTogglePairingClick(object sender, RoutedEventArgs e)
    {
        var snap = _sessionManager.GetSnapshot();
        if (!snap.PairingActive)
        {
            var window = _sessionManager.StartPairingWindow();
            var ip = MdnsServiceAdvertiser.GetPrimaryLanIpv4();
            string uri = CryptoTranscripts.BuildQrPairingUri(
                _hostIdentity.HostId,
                $"{ip}:{_wsServer.Port}",
                _hostIdentity.CertificateSha256Base64Url,
                window.TokenBase64Url);

            QrUriBox.Text = uri;
            QrImage.Source = RenderQrBitmap(uri);
            QrImage.Visibility = Visibility.Visible;
            QrPlaceholderText.Visibility = Visibility.Collapsed;
            CopyQrButton.IsEnabled = true;
            TogglePairingButton.Content = "Stop Pairing";
        }
        else
        {
            _sessionManager.StopPairingWindow();
            ClearQrDisplay();
            ApprovalPanel.Visibility = Visibility.Collapsed;
            _pendingSessionId = null;
        }
    }

    private void OnResetPairingClick(object sender, RoutedEventArgs e)
    {
        if (!_wsServer.IsRunning) return;
        _sessionManager.StopPairingWindow();
        var window = _sessionManager.StartPairingWindow();
        var ip = MdnsServiceAdvertiser.GetPrimaryLanIpv4();
        string uri = CryptoTranscripts.BuildQrPairingUri(
            _hostIdentity.HostId,
            $"{ip}:{_wsServer.Port}",
            _hostIdentity.CertificateSha256Base64Url,
            window.TokenBase64Url);

        QrUriBox.Text = uri;
        QrImage.Source = RenderQrBitmap(uri);
        QrImage.Visibility = Visibility.Visible;
        QrPlaceholderText.Visibility = Visibility.Collapsed;
        CopyQrButton.IsEnabled = true;
        TogglePairingButton.Content = "Stop Pairing";
    }

    private void OnCopyQrUriClick(object sender, RoutedEventArgs e)
    {
        if (!string.IsNullOrEmpty(QrUriBox.Text))
        {
            System.Windows.Clipboard.SetText(QrUriBox.Text);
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

    private void OnOpenScreenshotsFolderClick(object sender, RoutedEventArgs e)
    {
        string dir = string.IsNullOrWhiteSpace(_lastScreenshotDir)
            ? Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.MyPictures), "MovoDesk")
            : _lastScreenshotDir;
        Directory.CreateDirectory(dir);
        Process.Start(new ProcessStartInfo("explorer.exe", dir) { UseShellExecute = true });
    }

    private void OnStopRecordingClick(object sender, RoutedEventArgs e)
    {
        if (_captureService.IsRecording)
        {
            _captureService.StopRecording();
        }
        UpdateRecordingIndicator(false);
    }

    private void UpdateRecordingIndicator(bool recording)
    {
        if (recording)
        {
            _recordingIndicator ??= new RecordingIndicatorWindow();
            _recordingIndicator.Show();
            if (!_recTimer.IsEnabled)
            {
                _recStartedUtc = DateTimeOffset.UtcNow;
                RecordingBannerText.Text = "REC 00:00 — Recording screen";
                _recTimer.Start();
            }
            RecordingBanner.Visibility = Visibility.Visible;
        }
        else
        {
            _recTimer.Stop();
            RecordingBanner.Visibility = Visibility.Collapsed;
            _recordingIndicator?.Hide();
        }
    }

    private void ClearQrDisplay()
    {
        QrUriBox.Text = "";
        QrImage.Source = null;
        QrImage.Visibility = Visibility.Collapsed;
        QrPlaceholderText.Visibility = Visibility.Visible;
        CopyQrButton.IsEnabled = false;
        TogglePairingButton.Content = "Start Pairing Mode";
    }

    private static BitmapImage RenderQrBitmap(string content)
    {
        using var generator = new QRCodeGenerator();
        using var data = generator.CreateQrCode(content, QRCodeGenerator.ECCLevel.M);
        var pngQr = new PngByteQRCode(data);
        byte[] bytes = pngQr.GetGraphic(
            pixelsPerModule: 8,
            darkColorRgba: [196, 255, 249, 255],
            lightColorRgba: [7, 19, 20, 255]);

        var image = new BitmapImage();
        using var ms = new MemoryStream(bytes);
        image.BeginInit();
        image.CacheOption = BitmapCacheOption.OnLoad;
        image.StreamSource = ms;
        image.EndInit();
        image.Freeze();
        return image;
    }

    private void OnSnapshotChanged(SessionSnapshot snapshot)
    {
        Dispatcher.Invoke(() =>
        {
            UpdateRecordingIndicator(snapshot.IsRecording || snapshot.IsPreviewActive);
            string rtt = snapshot.LastRttMs is long ms ? $" • {ms} ms" : "";
            if (snapshot.IsRecording)
            {
                StatusDot.Fill = new SolidColorBrush(System.Windows.Media.Color.FromRgb(239, 68, 68));
                SessionStatusText.Text = $"REC • {snapshot.ActiveDeviceName ?? "Active"}";
            }
            else if (snapshot.IsPreviewActive)
            {
                StatusDot.Fill = new SolidColorBrush(System.Windows.Media.Color.FromRgb(61, 204, 199));
                SessionStatusText.Text = $"VIEWING • {snapshot.ActiveDeviceName ?? "Active"}";
            }
            else if (snapshot.ActiveDeviceName is not null)
            {
                StatusDot.Fill = new SolidColorBrush(System.Windows.Media.Color.FromRgb(7, 190, 184));
                SessionStatusText.Text = $"{snapshot.ActiveDeviceName}{rtt}";
            }
            else
            {
                StatusDot.Fill = new SolidColorBrush(System.Windows.Media.Color.FromRgb(104, 216, 214));
                SessionStatusText.Text = "Idle — No device";
            }

            PairingWindowText.Text = snapshot.PairingActive && snapshot.PairingExpiresAtUtc is not null
                ? $"Pairing active until {snapshot.PairingExpiresAtUtc.Value.ToLocalTime():HH:mm:ss}"
                : "Pairing mode is off by default (120s window).";

            if (!snapshot.PairingActive)
            {
                ClearQrDisplay();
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
            ApprovalDetailText.Text = $"{req.DeviceName} ({req.DeviceId}) • {req.RemoteIp}";
            SasCodeText.Text = req.SasCode is not null ? req.SasCode : "QR Token Verified";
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

    private async void OnClipboardPollTick(object? sender, EventArgs e)
    {
        if (!_sessionManager.CaptureConsent.AllowClipboardSync) return;
        try
        {
            if (System.Windows.Clipboard.ContainsImage())
            {
                var img = System.Windows.Clipboard.GetImage();
                if (img is not null)
                {
                    var encoder = new PngBitmapEncoder();
                    encoder.Frames.Add(BitmapFrame.Create(img));
                    using var ms = new MemoryStream();
                    encoder.Save(ms);
                    byte[] png = ms.ToArray();
                    string hash = HashBytes(png);
                    if (hash != _lastClipboardHash && ClipboardValidator.IsValidPng(png))
                    {
                        _lastClipboardHash = hash;
                        await _sessionManager.PushClipboardImagePngAsync(png);
                        ClipboardLogText.Text = $"[{DateTime.Now:HH:mm:ss}] TX image ({png.Length / 1024} KB PNG) — pushed to phone";
                    }
                }
            }
            else if (System.Windows.Clipboard.ContainsText())
            {
                string text = System.Windows.Clipboard.GetText();
                if (!string.IsNullOrEmpty(text))
                {
                    string hash = HashString("T:" + text);
                    if (hash != _lastClipboardHash && ClipboardValidator.IsValidTextPayload(text))
                    {
                        _lastClipboardHash = hash;
                        await _sessionManager.PushClipboardTextAsync(text);
                        int bytes = System.Text.Encoding.UTF8.GetByteCount(text);
                        ClipboardLogText.Text = $"[{DateTime.Now:HH:mm:ss}] TX text ({bytes} B) — pushed to phone";
                    }
                }
            }
        }
        catch (Exception ex)
        {
            ClipboardLogText.Text = $"[{DateTime.Now:HH:mm:ss}] Poll error: {ex.GetType().Name}: {ex.Message}";
        }
    }

    private static string HashString(string value) =>
        Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(System.Text.Encoding.UTF8.GetBytes(value)));

    private static string HashBytes(byte[] value) =>
        Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(value));

    private async void OnWindowClosed(object? sender, EventArgs e)
    {
        _clipboardTimer.Stop();
        _recTimer.Stop();
        _cursorOverlay.Close();
        _recordingIndicator?.Close();
        _bleServer.Dispose();
        _captureService.Dispose();
        _tray.Dispose();
        _mdns.Dispose();
        await _wsServer.DisposeAsync();
        _hostIdentity.Dispose();
    }
}
