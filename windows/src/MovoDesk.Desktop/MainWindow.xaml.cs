using System.ComponentModel;
using System.Diagnostics;
using System.IO;
using System.Net.Http;
using System.Runtime.InteropServices;
using System.Text.Json;
using System.Windows;
using System.Windows.Interop;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using MovoDesk.Core;
using MovoDesk.Infrastructure;
using MovoDesk.Platform.Windows;
using QRCoder;
using Velopack;
using Velopack.Sources;

namespace MovoDesk.Desktop;

public partial class MainWindow : Window
{
    [DllImport("dwmapi.dll")]
    private static extern int DwmSetWindowAttribute(IntPtr hwnd, int attr, ref int attrValue, int attrSize);
    private const int DWMWA_USE_IMMERSIVE_DARK_MODE = 20;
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
    private PhoneMirrorWindow? _mirrorWindow;
    private PhoneCameraWindow? _cameraWindow;
    private readonly PhoneAudioPlayer _audioPlayer = new();
    private readonly VirtualCamBridge _vcamBridge = new();
    private readonly ExtensionBridgeServer _extensionBridge;
    private readonly ViGEmGamepadBackend _gamepadBackend = new();
    private UpdateManager? _updateManager;
    private UpdateInfo? _pendingUpdate;
    private string _selectedCameraRes = "720p";
    private int _selectedCameraFps = 30;
    private byte[]? _lastCameraJpeg;
    private bool _cameraActive;
    private readonly HttpClient _phoneHttp = new() { Timeout = TimeSpan.FromSeconds(15) };
    private bool _phoneStorageGranted;
    private string _phoneStorageIp = "";
    private int _phoneStoragePort;
    private string _phoneStorageToken = "";
    private int _phoneLoadSeq;
    private bool _suppressSettingsSync;
    private sealed record DeskClipItem(string Text, string Meta, System.Windows.Media.ImageSource? Thumbnail = null, bool ShowSend = true, string ContentHash = "")
    {
        public string? FirstUrl
        {
            get
            {
                var m = System.Text.RegularExpressions.Regex.Match(
                    Text,
                    @"https?://[^\s<>""{}|\\^`\[\]]+",
                    System.Text.RegularExpressions.RegexOptions.IgnoreCase);
                return m.Success ? m.Value.TrimEnd('.', ',', ')', ';') : null;
            }
        }
        public Visibility VisitVisibility => FirstUrl is not null ? Visibility.Visible : Visibility.Collapsed;
        public Visibility ImageVisibility => Thumbnail is not null ? Visibility.Visible : Visibility.Collapsed;
        public Visibility TextVisibility => Thumbnail is null ? Visibility.Visible : Visibility.Collapsed;
        public Visibility SendVisibility => ShowSend ? Visibility.Visible : Visibility.Collapsed;
    }
    private readonly List<DeskClipItem> _deskClipHistory = [];
    private readonly List<DeskClipItem> _phoneClipHistory = [];
    private string _activeClipTab = "Desk";
    private string _phoneRoot = "Pictures";
    private string _phonePath = "";
    private string _phoneSearch = "";
    private string _phoneViewMode = "List";
    private List<PhoneFileViewModel> _phoneItems = [];
    private readonly System.Windows.Threading.DispatcherTimer _recTimer;
    private readonly System.Windows.Threading.DispatcherTimer _clipboardTimer;
    private readonly System.Windows.Threading.DispatcherTimer _fileBatchTimer;
    private int _fileBatchCount;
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
            captureService: _captureService)
        {
            VirtualGamepadBackend = _gamepadBackend
        };
        _wsServer = new MovoDeskWebSocketServer(_hostIdentity, _sessionManager, ShellThumbnailProvider.GetThumbnailJpeg);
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
            onDisconnect: () => Dispatcher.Invoke(() =>
            {
                _ = DisconnectPhoneAsync();
            }),
            onExit: () => Dispatcher.Invoke(() =>
            {
                _isExplicitExit = true;
                _ = DisconnectPhoneAsync();
                Close();
            }));

        _cursorOverlay = new CursorOverlayWindow();
        _recTimer = new System.Windows.Threading.DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
        _recTimer.Tick += (_, _) =>
        {
            var elapsed = DateTimeOffset.UtcNow - _recStartedUtc;
            RecordingBannerText.Text = $"REC {elapsed:mm\\:ss} — Recording screen";
        };
        _clipboardTimer = new System.Windows.Threading.DispatcherTimer { Interval = TimeSpan.FromMilliseconds(450) };
        _clipboardTimer.Tick += OnClipboardPollTick;
        _fileBatchTimer = new System.Windows.Threading.DispatcherTimer { Interval = TimeSpan.FromSeconds(6) };
        _fileBatchTimer.Tick += (_, _) =>
        {
            _fileBatchTimer.Stop();
            _fileBatchCount = 0;
            FileReceivedBanner.Visibility = Visibility.Collapsed;
        };
        _sessionManager.SnapshotChanged += OnSnapshotChanged;
        _sessionManager.PairingApprovalRequested += OnPairingApprovalRequested;
        _sessionManager.CursorStyleChanged += style => Dispatcher.Invoke(() => ApplyCursorStyleFromRemote(style));
        _sessionManager.MirrorFrameReceived += frame => Dispatcher.Invoke(() =>
        {
            bool created = false;
            if (_mirrorWindow is null || !_mirrorWindow.IsLoaded)
            {
                _mirrorWindow = new PhoneMirrorWindow();
                _mirrorWindow.Closed += (_, _) => _mirrorWindow = null;
                _mirrorWindow.Show();
                created = true;
            }
            if (created || _mirrorWindow.WindowState == WindowState.Minimized)
            {
                _mirrorWindow.WindowState = WindowState.Normal;
                _mirrorWindow.Topmost = true;
                _mirrorWindow.Activate();
                _mirrorWindow.Topmost = false;
            }
            _mirrorWindow.UpdateFrame(frame);
        });
        _sessionManager.CameraFrameReceived += frame => Dispatcher.Invoke(() =>
        {
            if (!_cameraActive) return;
            _lastCameraJpeg = frame;
            _vcamBridge.PublishJpegFrame(frame);
            try
            {
                using var ms = new MemoryStream(frame);
                var bmp = new BitmapImage();
                bmp.BeginInit();
                bmp.CacheOption = BitmapCacheOption.OnLoad;
                bmp.StreamSource = ms;
                bmp.EndInit();
                bmp.Freeze();
                CameraPreviewImage.Source = bmp;
                CameraPlaceholderText.Visibility = Visibility.Collapsed;
            }
            catch { }
            if (_cameraWindow is { IsLoaded: true })
            {
                _cameraWindow.UpdateFrame(frame);
            }
        });
        _sessionManager.CameraAudioReceived += pcm => _audioPlayer.WritePcm(pcm);
        _audioPlayer.LevelChanged += lvl => Dispatcher.BeginInvoke(() => MicLevelBar.Value = lvl);
        PopulateAudioOutputDevices();
        UpdateVcamStatusUi();
        UpdateVigemStatusUi();
        InitializeUpdateManager();
        _extensionBridge = new ExtensionBridgeServer(
            _sessionManager,
            text => Dispatcher.BeginInvoke(() =>
            {
                RecordClipHistory(_deskClipHistory, text, "From Browser");
            }),
            async filePath =>
            {
                var fi = new FileInfo(filePath);
                string token = _wsServer.RegisterHostPushFile(fi.FullName);
                await _sessionManager.SendCommandToActiveSessionAsync("host.file_offer", new
                {
                    fileName = fi.Name,
                    sizeBytes = fi.Length,
                    token
                });
            });
        _extensionBridge.Start();
        SourceInitialized += (_, _) => ApplyNativeWindowIcon();
        try
        {
            string themePath = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "MovoDesk", "theme.txt");
            string savedTheme = File.Exists(themePath) ? File.ReadAllText(themePath).Trim() : "VoltDark";
            if (string.IsNullOrWhiteSpace(savedTheme)) savedTheme = "VoltDark";
            ApplyTheme(savedTheme);
            var active = (Style)FindResource("AccentButton");
            var ghost = (Style)FindResource("GhostButton");
            var accentBrush = (System.Windows.Media.Brush)FindResource("AccentBrush");
            void SetStartPill(System.Windows.Controls.Button btn, bool on)
            {
                btn.Style = on ? active : ghost;
                btn.Background = on ? accentBrush : System.Windows.Media.Brushes.Transparent;
                btn.BorderThickness = new Thickness(0);
            }
            SetStartPill(ThemeVoltDarkBtn, savedTheme == "VoltDark");
            SetStartPill(ThemeOledBtn, savedTheme == "SlateOled");
            SetStartPill(ThemeCoralBtn, savedTheme == "CoralSlate");
            SetStartPill(ThemePaperVoltBtn, savedTheme == "PaperVolt");
            SetStartPill(ThemeLightBtn, savedTheme == "CleanLight");
        }
        catch { }
        _sessionManager.CameraStatusReceived += (active, lens, torchOn, micMuted, err) => Dispatcher.Invoke(() =>
        {
            _cameraActive = active;
            CameraStartStopBtn.Content = active ? "Stop Camera" : "Start Camera";
            CameraTorchBtn.Content = torchOn ? "Torch: ON" : "Toggle Torch";
            CameraMicBtn.Content = micMuted ? "Unmute Mic" : "Mute Mic";
            CameraStatusText.Text = !string.IsNullOrWhiteSpace(err)
                ? $"Camera error: {err}"
                : active
                    ? $"Live ({lens} lens) • Torch {(torchOn ? "ON" : "OFF")} • Mic {(micMuted ? "Muted" : "Active")}"
                    : $"Stopped ({lens} lens)";
            if (!active)
            {
                ClearCameraPreviewUi();
            }
        });
        _sessionManager.PhoneStorageStatusReceived += (granted, ip, port, tok) => Dispatcher.Invoke(() =>
        {
            _phoneStorageGranted = granted;
            _phoneStorageIp = ip;
            _phoneStoragePort = port;
            _phoneStorageToken = tok;
            UpdatePhoneAccessUi();
            if (granted && !string.IsNullOrWhiteSpace(ip) && port > 0)
            {
                _ = LoadPhoneDirectoryAsync(_phoneRoot, _phonePath);
            }
        });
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
        _sessionManager.SettingsSyncReceived += (key, val) => Dispatcher.Invoke(() =>
        {
            _suppressSettingsSync = true;
            try
            {
                switch (key)
                {
                    case "clipboardSync": AllowClipboardSyncCheckBox.IsChecked = val; break;
                    case "autoOpenLinks": AllowAutoOpenLinksCheckBox.IsChecked = val; break;
                    case "screenshot": AllowScreenshotCheckBox.IsChecked = val; break;
                    case "recording": AllowRecordingCheckBox.IsChecked = val; break;
                    case "preview": AllowPreviewCheckBox.IsChecked = val; break;
                    case "fileBrowsing": AllowFileBrowsingCheckBox.IsChecked = val; break;
                    case "cam_720p_30": if (val) ApplyCameraPresetUi("720p", 30); break;
                    case "cam_720p_60": if (val) ApplyCameraPresetUi("720p", 60); break;
                    case "cam_1080p_30": if (val) ApplyCameraPresetUi("1080p", 30); break;
                }
                OnConsentToggled(this, new RoutedEventArgs());
            }
            finally
            {
                _suppressSettingsSync = false;
            }
        });
        _sessionManager.ClipboardTextWriter = async text =>
        {
            if (text.StartsWith("clip_delete_hash:", StringComparison.OrdinalIgnoreCase))
            {
                var targetHash = text["clip_delete_hash:".Length..].Trim();
                await System.Windows.Application.Current.Dispatcher.InvokeAsync(() =>
                {
                    _deskClipHistory.RemoveAll(i => string.Equals(i.ContentHash, targetHash, StringComparison.OrdinalIgnoreCase));
                    _phoneClipHistory.RemoveAll(i => string.Equals(i.ContentHash, targetHash, StringComparison.OrdinalIgnoreCase));
                    RefreshClipboardHistoryUi();
                });
                return new ClipboardWriteResult(true, "text", 0);
            }
            if (text.StartsWith("clip_delete:", StringComparison.OrdinalIgnoreCase))
            {
                var target = text["clip_delete:".Length..].Trim();
                var targetHash = HashString("T:" + target);
                await System.Windows.Application.Current.Dispatcher.InvokeAsync(() =>
                {
                    _deskClipHistory.RemoveAll(i => string.Equals(i.Text.Trim(), target, StringComparison.Ordinal) || string.Equals(i.ContentHash, targetHash, StringComparison.OrdinalIgnoreCase));
                    _phoneClipHistory.RemoveAll(i => string.Equals(i.Text.Trim(), target, StringComparison.Ordinal) || string.Equals(i.ContentHash, targetHash, StringComparison.OrdinalIgnoreCase));
                    RefreshClipboardHistoryUi();
                });
                return new ClipboardWriteResult(true, "text", 0);
            }
            if (text.StartsWith("open_url:", StringComparison.OrdinalIgnoreCase))
            {
                var targetUrl = text["open_url:".Length..].Trim();
                if (targetUrl.StartsWith("http://", StringComparison.OrdinalIgnoreCase) ||
                    targetUrl.StartsWith("https://", StringComparison.OrdinalIgnoreCase))
                {
                    await System.Windows.Application.Current.Dispatcher.InvokeAsync(() =>
                    {
                        try
                        {
                            Process.Start(new ProcessStartInfo(targetUrl) { UseShellExecute = true });
                            RecordClipHistory(_phoneClipHistory, targetUrl, "Opened on PC");
                        }
                        catch { }
                    });
                    return new ClipboardWriteResult(true, "Opened on PC", targetUrl.Length);
                }
            }
            return await System.Windows.Application.Current.Dispatcher.InvokeAsync(() =>
            {
                _lastClipboardHash = HashString("T:" + text);
                var res = WindowsClipboardHelper.SetTextOnSta(text);
                if (res.Ok && !string.IsNullOrWhiteSpace(text))
                {
                    RecordClipHistory(_phoneClipHistory, text, "From Phone");
                }
                ClipboardLogText.Text = res.Ok
                    ? $"[{DateTime.Now:HH:mm:ss}] RX text ({res.Bytes} B) — OK"
                    : $"[{DateTime.Now:HH:mm:ss}] RX text ({res.Bytes} B) — FAIL: {res.Reason}";
                ClipboardBannerText.Text = res.Ok
                    ? $"Clipboard synced from phone ({res.Bytes} B text)"
                    : $"Clipboard error: {res.Reason}";
                ClipboardBanner.Visibility = Visibility.Visible;
                if (res.Ok)
                {
                    _tray.ShowNotification("Clipboard from Phone", text.Length > 90 ? text[..87] + "..." : text);
                }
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
                if (res.Ok)
                {
                    System.Windows.Media.Imaging.BitmapImage? thumb = null;
                    try
                    {
                        using var tms = new MemoryStream(pngBytes);
                        thumb = new System.Windows.Media.Imaging.BitmapImage();
                        thumb.BeginInit();
                        thumb.CacheOption = System.Windows.Media.Imaging.BitmapCacheOption.OnLoad;
                        thumb.DecodePixelWidth = 220;
                        thumb.StreamSource = tms;
                        thumb.EndInit();
                        thumb.Freeze();
                    }
                    catch { thumb = null; }
                    RecordClipHistory(_phoneClipHistory, $"[Image • {res.Bytes / 1024} KB PNG]", "From Phone", thumb, HashBytes(pngBytes));
                    _tray.ShowNotification("Image from Phone", $"Copied {res.Bytes / 1024} KB PNG to Windows clipboard");
                }
                return res;
            });
        };
        _sessionManager.ClipboardImageReceived += pngBytes => _ = _sessionManager.ClipboardImageWriter(pngBytes);
        _sessionManager.FileReceived += (name, path, bytes) => Dispatcher.Invoke(() =>
        {
            _fileBatchCount++;
            _fileBatchTimer.Stop();
            _fileBatchTimer.Start();
            FileReceivedText.Text = _fileBatchCount > 1
                ? $"Received {_fileBatchCount} files in Downloads\\MovoDesk\\ (latest: {name})"
                : $"Received file: {name} ({bytes / 1024.0:F1} KB) → Downloads\\MovoDesk\\{FileOrganizer.Categorize(name)}\\";
            FileReceivedBanner.Visibility = Visibility.Visible;
            _tray.UpdateTooltip(_fileBatchCount > 1
                ? $"MovoDesk: Received {_fileBatchCount} files"
                : $"MovoDesk: Saved {name}");
            _tray.ShowNotification(
                _fileBatchCount > 1 ? $"Received {_fileBatchCount} Files" : "File Received from Phone",
                $"{name} ({bytes / 1024.0:F1} KB) saved to Downloads\\MovoDesk");
            RefreshFilesHub();
        });
        _sessionManager.CaptureConsentNeeded += kind => Dispatcher.Invoke(() =>
        {
            Show();
            WindowState = WindowState.Normal;
            Activate();
            ShowPage("Settings");
            ConsentHighlightText.Text = $"Your phone requested {kind}. Turn ON the highlighted switch below to allow it.";
            ConsentHighlightBanner.Visibility = Visibility.Visible;
            ConsentCardBorder.BorderThickness = new Thickness(1.5);
            ConsentCardBorder.BorderBrush = new SolidColorBrush(System.Windows.Media.Color.FromRgb(191, 255, 0));

            // Clear previous row highlights
            var allRows = new[] { ClipSyncRowBorder, ScreenshotRowBorder, RecordingRowBorder, PreviewRowBorder, FileBrowseRowBorder };
            foreach (var r in allRows)
            {
                r.BorderBrush = System.Windows.Media.Brushes.Transparent;
                r.Background = System.Windows.Media.Brushes.Transparent;
            }

            var k = (kind ?? "").ToLowerInvariant();
            System.Windows.Controls.Border? target = k switch
            {
                var s when s.Contains("clip") => ClipSyncRowBorder,
                var s when s.Contains("shot") => ScreenshotRowBorder,
                var s when s.Contains("rec") => RecordingRowBorder,
                var s when s.Contains("prev") || s.Contains("mirror") => PreviewRowBorder,
                var s when s.Contains("file") || s.Contains("browse") => FileBrowseRowBorder,
                _ => null
            };
            if (target is not null)
            {
                target.BorderBrush = new SolidColorBrush(System.Windows.Media.Color.FromRgb(191, 255, 0));
                target.Background = new SolidColorBrush(System.Windows.Media.Color.FromArgb(32, 191, 255, 0));
                target.BringIntoView();
            }
        });

        CertFingerprintText.Text = _hostIdentity.CertificateSha256Base64Url;
        UipiStatusText.Text = UipiDetector.IsCurrentProcessElevated()
            ? "Privilege Mode: Elevated (Administrator)"
            : "Privilege Mode: Standard user (recommended; elevated windows report UIPI_BLOCKED)";
        AutostartCheckBox.IsChecked = StartupManager.IsEnabled();
        FirewallHintText.Text = FirewallStatusHelper.GetNetworkProfileHint();
        FirewallCmdBox.Text = FirewallStatusHelper.GetFirewallCommandHint(MovoDeskWebSocketServer.DefaultPort);

        RefreshDeviceList();
        SourceInitialized += (_, _) => SetTitleBarDarkMode(dark: true);
        Loaded += async (_, _) =>
        {
            LoadPersistedSettings();
            if (!_wsServer.IsRunning)
            {
                await StartWifiServerInternalAsync(showBusyDialog: false);
            }
        };
        Closing += OnWindowClosing;
        Closed += OnWindowClosed;
    }

    private async void OnSendFilesToPhoneClick(object sender, RoutedEventArgs e)
    {
        var snap = _sessionManager.GetSnapshot();
        if (snap.State != SessionState.Authenticated)
        {
            System.Windows.MessageBox.Show("Connect your Android phone first to send files.", "MovoDesk", MessageBoxButton.OK, MessageBoxImage.Information);
            return;
        }
        var dlg = new Microsoft.Win32.OpenFileDialog
        {
            Title = "Send Files to Phone",
            Multiselect = true,
            CheckFileExists = true
        };
        if (dlg.ShowDialog(this) != true || dlg.FileNames.Length == 0) return;

        int sentCount = 0;
        foreach (string path in dlg.FileNames)
        {
            try
            {
                var fi = new FileInfo(path);
                string token = _wsServer.RegisterHostPushFile(fi.FullName);
                await _sessionManager.SendCommandToActiveSessionAsync("host.file_offer", new
                {
                    fileName = fi.Name,
                    sizeBytes = fi.Length,
                    token
                });
                sentCount++;
            }
            catch (Exception ex)
            {
                System.Windows.MessageBox.Show($"Could not send {Path.GetFileName(path)}: {ex.Message}", "MovoDesk", MessageBoxButton.OK, MessageBoxImage.Warning);
            }
        }
        if (sentCount > 0)
        {
            FileReceivedText.Text = sentCount == 1
                ? $"Offered {Path.GetFileName(dlg.FileNames[0])} to your phone!"
                : $"Offered {sentCount} files to your phone!";
            FileReceivedBanner.Visibility = Visibility.Visible;
            _fileBatchTimer.Stop();
            _fileBatchTimer.Start();
        }
    }

    private void OnGentleMouseWheelScroll(object sender, System.Windows.Input.MouseWheelEventArgs e)
    {
        if (sender is System.Windows.Controls.ScrollViewer sv && sv.ScrollableHeight > 0)
        {
            double step = (e.Delta / 120.0) * 54.0;
            double target = Math.Clamp(sv.VerticalOffset - step, 0, sv.ScrollableHeight);
            sv.ScrollToVerticalOffset(target);
            e.Handled = true;
        }
    }

    private void OnDismissFileReceivedBannerClick(object sender, RoutedEventArgs e)
    {
        _fileBatchTimer.Stop();
        _fileBatchCount = 0;
        FileReceivedBanner.Visibility = Visibility.Collapsed;
    }

    private void OnDismissClipboardBannerClick(object sender, RoutedEventArgs e)
    {
        ClipboardBanner.Visibility = Visibility.Collapsed;
    }

    private async Task<bool> StartWifiServerInternalAsync(bool showBusyDialog)
    {
        try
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
            // Auto-show QR code immediately when Wi-Fi server starts (easier first-time pairing)
            if (_sessionManager.GetSnapshot().State != SessionState.Authenticated)
            {
                ActivatePairingQrDisplay();
            }
            return true;
        }
        catch (Exception ex)
        {
            bool addrInUse = ex.Message.Contains("address already in use", StringComparison.OrdinalIgnoreCase)
                || ex is System.Net.Sockets.SocketException se && se.SocketErrorCode == System.Net.Sockets.SocketError.AddressAlreadyInUse;
            string msg = addrInUse
                ? $"Port {MovoDeskWebSocketServer.DefaultPort} is already in use by another process or a previous MovoDesk instance.\n\nClose the other app using port {MovoDeskWebSocketServer.DefaultPort} and click Start Wi-Fi Server again."
                : $"Server error: {ex.Message}";
            ServerStatusText.Text = "Port busy";
            ServerStatusText.Foreground = new SolidColorBrush(System.Windows.Media.Color.FromRgb(245, 158, 11));
            if (showBusyDialog)
            {
                System.Windows.MessageBox.Show(msg, "MovoDesk", MessageBoxButton.OK, MessageBoxImage.Warning);
            }
            return false;
        }
    }

    private void SetTitleBarDarkMode(bool dark)
    {
        try
        {
            var hwnd = new WindowInteropHelper(this).Handle;
            if (hwnd != IntPtr.Zero)
            {
                int useDark = dark ? 1 : 0;
                DwmSetWindowAttribute(hwnd, DWMWA_USE_IMMERSIVE_DARK_MODE, ref useDark, sizeof(int));
            }
        }
        catch { }
    }

    private async void OnToggleServerClick(object sender, RoutedEventArgs e)
    {
        ToggleServerButton.IsEnabled = false;
        try
        {
            if (!_wsServer.IsRunning)
            {
                await StartWifiServerInternalAsync(showBusyDialog: true);
            }
            else
            {
                _sessionManager.StopPairingWindow();
                _mdns.Stop();
                await _sessionManager.DisconnectActiveSessionAsync();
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

    private void OnCursorStyleButtonClick(object sender, RoutedEventArgs e)
    {
        CursorStylePopup.IsOpen = !CursorStylePopup.IsOpen;
    }

    private void OnCursorStyleOptionClick(object sender, RoutedEventArgs e)
    {
        CursorStylePopup.IsOpen = false;
        if (sender is System.Windows.Controls.Button { Tag: string style, Content: string label })
        {
            _currentCursorStyle = style;
            CursorStyleBtn.Content = $"{label}  ▾";
            _cursorOverlay?.ApplyStyle(style);
            SavePersistedSettings();
            _ = _sessionManager.SendCommandToActiveSessionAsync("session.cursor_style", new { style });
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
            CursorStyleBtn.Content = "Custom Local PNG  ▾";
        }
    }

    private void ApplyCursorStyleFromRemote(string style)
    {
        _cursorOverlay.ApplyStyle(style);
        string label = style.ToLowerInvariant() switch
        {
            "aero" => "Aero Pointer (PNG)",
            "crosshair" => "Crosshair Reticle (PNG)",
            "dot" => "Presenter Dot (PNG)",
            "custom" => "Custom Local PNG",
            _ => "System Default"
        };
        CursorStyleBtn.Content = $"{label}  ▾";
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

    private void OnClipAutoOpenToggled(object sender, RoutedEventArgs e)
    {
        AllowAutoOpenLinksCheckBox.IsChecked = ClipAutoOpenCheckBox.IsChecked == true;
        OnConsentToggled(sender, e);
    }

    private void OnConsentToggled(object sender, RoutedEventArgs e)
    {
        _sessionManager.CaptureConsent.AllowScreenshotCapture = AllowScreenshotCheckBox.IsChecked == true;
        _sessionManager.CaptureConsent.AllowScreenRecording = AllowRecordingCheckBox.IsChecked == true;
        _sessionManager.CaptureConsent.AllowScreenPreview = AllowPreviewCheckBox.IsChecked == true;
        _sessionManager.CaptureConsent.AllowClipboardSync = AllowClipboardSyncCheckBox.IsChecked == true;
        _sessionManager.CaptureConsent.AllowAutoOpenLinks = AllowAutoOpenLinksCheckBox.IsChecked == true;
        ClipAutoOpenCheckBox.IsChecked = _sessionManager.CaptureConsent.AllowAutoOpenLinks;
        _sessionManager.CaptureConsent.AllowFileBrowsing = AllowFileBrowsingCheckBox.IsChecked == true;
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
        AutoOpenDot.Fill = _sessionManager.CaptureConsent.AllowAutoOpenLinks ? activeBrush : offBrush;
        AutoOpenDescText.Text = _sessionManager.CaptureConsent.AllowAutoOpenLinks ? "Active — copied links auto-open immediately on phone" : "Off — shows Open button notification only when links are copied";
        ShotDot.Fill = _sessionManager.CaptureConsent.AllowScreenshotCapture ? activeBrush : offBrush;
        ShotDescText.Text = _sessionManager.CaptureConsent.AllowScreenshotCapture ? "Active — saves PNG to Pictures\\MovoDesk" : "Off — saves to Pictures\\MovoDesk when enabled";
        RecDot.Fill = _sessionManager.CaptureConsent.AllowScreenRecording ? activeBrush : offBrush;
        if (!_suppressSettingsSync)
        {
            _ = _sessionManager.SendCommandToActiveSessionAsync("settings.sync", new { key = "clipboardSync", value = _sessionManager.CaptureConsent.AllowClipboardSync });
            _ = _sessionManager.SendCommandToActiveSessionAsync("settings.sync", new { key = "autoOpenLinks", value = _sessionManager.CaptureConsent.AllowAutoOpenLinks });
            _ = _sessionManager.SendCommandToActiveSessionAsync("settings.sync", new { key = "screenshot", value = _sessionManager.CaptureConsent.AllowScreenshotCapture });
            _ = _sessionManager.SendCommandToActiveSessionAsync("settings.sync", new { key = "recording", value = _sessionManager.CaptureConsent.AllowScreenRecording });
            _ = _sessionManager.SendCommandToActiveSessionAsync("settings.sync", new { key = "preview", value = _sessionManager.CaptureConsent.AllowScreenPreview });
            _ = _sessionManager.SendCommandToActiveSessionAsync("settings.sync", new { key = "fileBrowsing", value = _sessionManager.CaptureConsent.AllowFileBrowsing });
        }
        RecDescText.Text = _sessionManager.CaptureConsent.AllowScreenRecording ? "Active — saves frames to Videos\\MovoDesk" : "Off — saves frames to Videos\\MovoDesk";
        PrevDot.Fill = _sessionManager.CaptureConsent.AllowScreenPreview ? activeBrush : offBrush;
        PrevDescText.Text = _sessionManager.CaptureConsent.AllowScreenPreview ? "Active — streaming ~10 FPS JPEG on request" : "Off — ~10 FPS JPEG preview on phone";
        BrowseDot.Fill = _sessionManager.CaptureConsent.AllowFileBrowsing ? activeBrush : offBrush;
        BrowseDescText.Text = _sessionManager.CaptureConsent.AllowFileBrowsing ? "Active — Browse & stream Downloads/Media to phone" : "Off — phone cannot browse PC folders";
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
        SavePersistedSettings();
    }

    private static string SettingsFilePath =>
        Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "MovoDesk", "settings.json");

    private sealed record PersistedSettings(
        bool ClipboardSync = false,
        bool AutoOpenLinks = false,
        bool Screenshot = false,
        bool Recording = false,
        bool Preview = false,
        bool FileBrowsing = true,
        string CursorStyle = "system"
    );

    private string _currentCursorStyle = "system";

    private void SavePersistedSettings()
    {
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(SettingsFilePath)!);
            var data = new PersistedSettings(
                _sessionManager.CaptureConsent.AllowClipboardSync,
                _sessionManager.CaptureConsent.AllowAutoOpenLinks,
                _sessionManager.CaptureConsent.AllowScreenshotCapture,
                _sessionManager.CaptureConsent.AllowScreenRecording,
                _sessionManager.CaptureConsent.AllowScreenPreview,
                _sessionManager.CaptureConsent.AllowFileBrowsing,
                _currentCursorStyle
            );
            File.WriteAllText(SettingsFilePath, System.Text.Json.JsonSerializer.Serialize(data));
        }
        catch { }
    }

    private void LoadPersistedSettings()
    {
        try
        {
            if (!File.Exists(SettingsFilePath)) return;
            var data = System.Text.Json.JsonSerializer.Deserialize<PersistedSettings>(File.ReadAllText(SettingsFilePath));
            if (data is null) return;
            _suppressSettingsSync = true;
            try
            {
                AllowClipboardSyncCheckBox.IsChecked = data.ClipboardSync;
                AllowAutoOpenLinksCheckBox.IsChecked = data.AutoOpenLinks;
                ClipAutoOpenCheckBox.IsChecked = data.AutoOpenLinks;
                AllowScreenshotCheckBox.IsChecked = data.Screenshot;
                AllowRecordingCheckBox.IsChecked = data.Recording;
                AllowPreviewCheckBox.IsChecked = data.Preview;
                AllowFileBrowsingCheckBox.IsChecked = data.FileBrowsing;
                _currentCursorStyle = string.IsNullOrWhiteSpace(data.CursorStyle) ? "system" : data.CursorStyle;
                ApplyCursorStyleFromRemote(_currentCursorStyle);
                OnConsentToggled(this, new RoutedEventArgs());
            }
            finally
            {
                _suppressSettingsSync = false;
            }
        }
        catch { }
    }

    private void PushAllSettingsToActiveSession()
    {
        _ = _sessionManager.SendCommandToActiveSessionAsync("settings.sync", new { key = "clipboardSync", value = _sessionManager.CaptureConsent.AllowClipboardSync });
        _ = _sessionManager.SendCommandToActiveSessionAsync("settings.sync", new { key = "autoOpenLinks", value = _sessionManager.CaptureConsent.AllowAutoOpenLinks });
        _ = _sessionManager.SendCommandToActiveSessionAsync("settings.sync", new { key = "screenshot", value = _sessionManager.CaptureConsent.AllowScreenshotCapture });
        _ = _sessionManager.SendCommandToActiveSessionAsync("settings.sync", new { key = "recording", value = _sessionManager.CaptureConsent.AllowScreenRecording });
        _ = _sessionManager.SendCommandToActiveSessionAsync("settings.sync", new { key = "preview", value = _sessionManager.CaptureConsent.AllowScreenPreview });
        _ = _sessionManager.SendCommandToActiveSessionAsync("settings.sync", new { key = "fileBrowsing", value = _sessionManager.CaptureConsent.AllowFileBrowsing });
        _ = _sessionManager.SendCommandToActiveSessionAsync("session.cursor_style", new { style = _currentCursorStyle });
    }

    private void ActivatePairingQrDisplay()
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

    private async void OnTogglePairingClick(object sender, RoutedEventArgs e)
    {
        if (!_wsServer.IsRunning)
        {
            bool started = await StartWifiServerInternalAsync(showBusyDialog: true);
            if (!started) return;
        }
        var snap = _sessionManager.GetSnapshot();
        if (!snap.PairingActive)
        {
            ActivatePairingQrDisplay();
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
            darkColorRgba: [248, 250, 252, 255],
            lightColorRgba: [5, 5, 7, 255]);

        var image = new BitmapImage();
        using var ms = new MemoryStream(bytes);
        image.BeginInit();
        image.CacheOption = BitmapCacheOption.OnLoad;
        image.StreamSource = ms;
        image.EndInit();
        image.Freeze();
        return image;
    }

    private bool _wasAuthenticated;

    private void OnSnapshotChanged(SessionSnapshot snapshot)
    {
        Dispatcher.Invoke(() =>
        {
            bool nowAuth = snapshot.State == SessionState.Authenticated;
            if (nowAuth && !_wasAuthenticated)
            {
                PushAllSettingsToActiveSession();
            }
            _wasAuthenticated = nowAuth;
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
                DisconnectReminderText.Visibility = Visibility.Visible;
                // Auto-hide pairing QR once connected cleanly.
                // Clear UI FIRST before StopPairingWindow() because StopPairingWindow fires SnapshotChanged synchronously!
                if (snapshot.State == SessionState.Authenticated && QrImage.Visibility == Visibility.Visible)
                {
                    ClearQrDisplay();
                    ApprovalPanel.Visibility = Visibility.Collapsed;
                    _pendingSessionId = null;
                    _sessionManager.StopPairingWindow();
                }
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
            Topmost = true;
            Activate();
            Topmost = false;
            ShowPage("Overview");
            _pendingSessionId = req.SessionId;
            ApprovalHeaderText.Text = $"Pending {req.Mode} Pairing Request";
            ApprovalDetailText.Text = $"{req.DeviceName} ({req.DeviceId}) • {req.RemoteIp}";
            SasCodeText.Text = req.SasCode is not null ? req.SasCode : "QR Token Verified";
            ApprovalPanel.Visibility = Visibility.Visible;
        });
    }

    private string _activeFileCategory = "All";
    private string _activeFileSort = "Date";
    private string _activeFileView = "List";
    private string _activeFileQuery = "";

    private void OnFileSearchChanged(object sender, System.Windows.Controls.TextChangedEventArgs e)
    {
        _activeFileQuery = FileSearchBox?.Text?.Trim() ?? "";
        if (FileSearchPlaceholder is not null)
            FileSearchPlaceholder.Visibility = string.IsNullOrEmpty(FileSearchBox?.Text) ? Visibility.Visible : Visibility.Collapsed;
        if (IsLoaded) RefreshFilesHub();
    }

    private void OnSortPillClick(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button { Tag: string sort })
        {
            _activeFileSort = sort;
            var active = (Style)FindResource("AccentButton");
            var ghost = (Style)FindResource("GhostButton");
            void SetSortPill(System.Windows.Controls.Button btn, bool on)
            {
                btn.ClearValue(BackgroundProperty);
                btn.Style = on ? active : ghost;
                if (!on) btn.Background = System.Windows.Media.Brushes.Transparent;
                btn.BorderThickness = new Thickness(0);
            }
            SetSortPill(SortDateBtn, sort == "Date");
            SetSortPill(SortNameBtn, sort == "Name");
            SetSortPill(SortSizeBtn, sort == "Size");
            if (IsLoaded) RefreshFilesHub();
        }
    }

    private void OnFileViewModeClick(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button { Tag: string mode })
        {
            _activeFileView = mode;
            ReceivedFilesGridScroll.Visibility = mode == "Grid" ? Visibility.Visible : Visibility.Collapsed;
            ReceivedFilesTableBorder.Visibility = mode == "List" ? Visibility.Visible : Visibility.Collapsed;
            ReceivedFilesListBox.Visibility = mode == "List" ? Visibility.Visible : Visibility.Collapsed;
            var active = (Style)FindResource("AccentButton");
            var ghost = (Style)FindResource("GhostButton");
            var accent = (System.Windows.Media.Brush)FindResource("AccentBrush");
            ViewGridBtn.Style = mode == "Grid" ? active : ghost;
            ViewGridBtn.Background = mode == "Grid" ? accent : System.Windows.Media.Brushes.Transparent;
            ViewGridBtn.BorderThickness = new Thickness(0);
            ViewListBtn.Style = mode == "List" ? active : ghost;
            ViewListBtn.Background = mode == "List" ? accent : System.Windows.Media.Brushes.Transparent;
            ViewListBtn.BorderThickness = new Thickness(0);
        }
    }

    private sealed class ReceivedFileViewModel : INotifyPropertyChanged
    {
        private ImageSource? _thumbnail;
        public required string Name { get; init; }
        public required string RelativePath { get; init; }
        public required string Category { get; init; }
        public required string SizeText { get; init; }
        public required string DateText { get; init; }
        public required string Badge { get; init; }
        public ImageSource? Thumbnail
        {
            get => _thumbnail;
            set
            {
                if (!ReferenceEquals(_thumbnail, value))
                {
                    _thumbnail = value;
                    PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(Thumbnail)));
                }
            }
        }
        public event PropertyChangedEventHandler? PropertyChanged;
    }

    private static readonly System.Collections.Concurrent.ConcurrentDictionary<string, ImageSource> _photoThumbCache = new(StringComparer.OrdinalIgnoreCase);

    private void ShowPage(string page)
    {
        OverviewPanel.Visibility = page == "Overview" ? Visibility.Visible : Visibility.Collapsed;
        FilesHubCard.Visibility = page == "Files" ? Visibility.Visible : Visibility.Collapsed;
        BrowsePhonePanel.Visibility = page == "BrowsePhone" ? Visibility.Visible : Visibility.Collapsed;
        CameraPanel.Visibility = page == "Camera" ? Visibility.Visible : Visibility.Collapsed;
        ClipboardPanel.Visibility = page == "Clipboard" ? Visibility.Visible : Visibility.Collapsed;
        SettingsPanel.Visibility = page == "Settings" ? Visibility.Visible : Visibility.Collapsed;

        var active = (Style)FindResource("NavButtonActive");
        var normal = (Style)FindResource("NavButton");
        NavOverviewBtn.Style = page == "Overview" ? active : normal;
        NavFilesBtn.Style = page == "Files" ? active : normal;
        NavBrowsePhoneBtn.Style = page == "BrowsePhone" ? active : normal;
        NavCameraBtn.Style = page == "Camera" ? active : normal;
        NavClipboardBtn.Style = page == "Clipboard" ? active : normal;
        NavSettingsBtn.Style = page == "Settings" ? active : normal;
    }

    private void OnOpenPhoneMirrorClick(object sender, RoutedEventArgs e)
    {
        if (_mirrorWindow is null || !_mirrorWindow.IsLoaded)
        {
            _mirrorWindow = new PhoneMirrorWindow();
            _mirrorWindow.Closed += (_, _) => _mirrorWindow = null;
            _mirrorWindow.Show();
        }
        else
        {
            _mirrorWindow.Activate();
        }
    }

    private void OnNavOverviewClick(object sender, RoutedEventArgs e) => ShowPage("Overview");

    private void OnNavFilesClick(object sender, RoutedEventArgs e)
    {
        ShowPage("Files");
        RefreshFilesHub();
    }

    private void OnNavBrowsePhoneClick(object sender, RoutedEventArgs e)
    {
        ShowPage("BrowsePhone");
        UpdatePhoneAccessUi();
        if (_phoneStorageGranted && !string.IsNullOrWhiteSpace(_phoneStorageIp) && _phoneStoragePort > 0)
        {
            _ = LoadPhoneDirectoryAsync(_phoneRoot, _phonePath);
        }
        else
        {
            PhoneBrowseStatusText.Text = $"Requesting /{_phoneRoot} from phone...";
            _ = _sessionManager.SendCommandToActiveSessionAsync("phone.storage.query", new { });
        }
    }

    private void OnNavClipboardClick(object sender, RoutedEventArgs e)
    {
        ShowPage("Clipboard");
        RefreshClipboardHistoryUi();
    }

    private void RecordClipHistory(List<DeskClipItem> target, string text, string source, System.Windows.Media.ImageSource? thumbnail = null, string contentHash = "")
    {
        var clean = text.Trim();
        if (clean.Length == 0) return;
        bool showSend = ReferenceEquals(target, _deskClipHistory);
        string resolvedHash = !string.IsNullOrWhiteSpace(contentHash) ? contentHash : (thumbnail is null ? HashString("T:" + clean) : "");
        target.RemoveAll(i =>
            (!string.IsNullOrEmpty(resolvedHash) && string.Equals(i.ContentHash, resolvedHash, StringComparison.OrdinalIgnoreCase)) ||
            (thumbnail is null && i.Thumbnail is null && string.Equals(i.Text, clean, StringComparison.Ordinal)));
        target.Insert(0, new DeskClipItem(clean, $"{source} • {DateTime.Now:HH:mm:ss}", thumbnail, showSend, resolvedHash));
        if (target.Count > 50) target.RemoveAt(target.Count - 1);
        RefreshClipboardHistoryUi();
    }

    private void RefreshClipboardHistoryUi()
    {
        if (ClipboardHistoryList is null) return;
        var items = _activeClipTab == "Desk" ? _deskClipHistory : _phoneClipHistory;
        ClipboardHistoryList.ItemsSource = null;
        ClipboardHistoryList.ItemsSource = items;
        if (ClipboardEmptyState is not null)
        {
            ClipboardEmptyState.Visibility = items.Count == 0 ? Visibility.Visible : Visibility.Collapsed;
            ClipboardEmptyTitle.Text = _activeClipTab == "Desk" ? "No desk clips yet" : "No phone clips yet";
            ClipboardEmptySub.Text = _activeClipTab == "Desk"
                ? "Click Send Desk Clip to Phone or type text above."
                : "Send a clip from your phone to view it here.";
        }
        var accent = (Style)FindResource("AccentButton");
        var ghost = (Style)FindResource("GhostButton");
        ClipTabDeskBtn.Style = _activeClipTab == "Desk" ? accent : ghost;
        ClipTabPhoneBtn.Style = _activeClipTab == "Phone" ? accent : ghost;
        ClipTabDeskBtn.ClearValue(System.Windows.Controls.Control.ForegroundProperty);
        ClipTabPhoneBtn.ClearValue(System.Windows.Controls.Control.ForegroundProperty);
        if (DeskClipsTabLabel is not null)
            DeskClipsTabLabel.Text = _deskClipHistory.Count > 0 ? $"Desk Clips ({_deskClipHistory.Count})" : "Desk Clips";
        if (PhoneClipsTabLabel is not null)
            PhoneClipsTabLabel.Text = _phoneClipHistory.Count > 0 ? $"Phone Clips ({_phoneClipHistory.Count})" : "Phone Clips";
    }

    private void OnClipTabDeskClick(object sender, RoutedEventArgs e) { _activeClipTab = "Desk"; RefreshClipboardHistoryUi(); }
    private void OnClipTabPhoneClick(object sender, RoutedEventArgs e) { _activeClipTab = "Phone"; RefreshClipboardHistoryUi(); }

    private void OnDeskClipboardClearClick(object sender, RoutedEventArgs e)
    {
        if (_activeClipTab == "Desk") _deskClipHistory.Clear();
        else _phoneClipHistory.Clear();
        RefreshClipboardHistoryUi();
    }

    private async void OnSendDeskClipboardToPhoneClick(object sender, RoutedEventArgs e)
    {
        try
        {
            if (!System.Windows.Clipboard.ContainsText()) return;
            string txt = System.Windows.Clipboard.GetText();
            if (string.IsNullOrWhiteSpace(txt)) return;
            RecordClipHistory(_deskClipHistory, txt, "From Desk");
            await _sessionManager.SendCommandToActiveSessionAsync("clipboard.text", new { text = txt });
        }
        catch { }
    }

    private void OnDeskManualClipTextChanged(object sender, System.Windows.Controls.TextChangedEventArgs e)
    {
        if (DeskManualClipPlaceholder is not null)
            DeskManualClipPlaceholder.Visibility = string.IsNullOrEmpty(DeskManualClipBox.Text) ? Visibility.Visible : Visibility.Collapsed;
    }

    private async void OnSendManualClipClick(object sender, RoutedEventArgs e)
    {
        string txt = DeskManualClipBox.Text?.Trim() ?? "";
        if (txt.Length == 0) return;
        DeskManualClipBox.Text = "";
        RecordClipHistory(_deskClipHistory, txt, "Manual Send");
        await _sessionManager.SendCommandToActiveSessionAsync("clipboard.text", new { text = txt });
    }

    private void OnCopyClipItemClick(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button { Tag: string txt })
        {
            _lastClipboardHash = HashString("T:" + txt);
            WindowsClipboardHelper.SetTextOnSta(txt);
        }
    }

    private async void OnSendClipItemClick(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button { Tag: string txt })
        {
            RecordClipHistory(_deskClipHistory, txt, "Resent");
            await _sessionManager.SendCommandToActiveSessionAsync("clipboard.text", new { text = txt });
        }
    }

    private async void OnDeleteClipItemClick(object sender, RoutedEventArgs e)
    {
        if (sender is not System.Windows.Controls.Button { DataContext: DeskClipItem item }) return;
        var choice = System.Windows.MessageBox.Show(
            "Delete for BOTH devices?\n\n• Yes — Delete from PC & Phone\n• No — Delete only on PC\n• Cancel — Keep item",
            "Delete Clipboard Item",
            MessageBoxButton.YesNoCancel,
            MessageBoxImage.Question);
        if (choice == MessageBoxResult.Cancel) return;

        _deskClipHistory.Remove(item);
        _phoneClipHistory.Remove(item);
        RefreshClipboardHistoryUi();

        if (choice == MessageBoxResult.Yes)
        {
            string payload = !string.IsNullOrWhiteSpace(item.ContentHash)
                ? $"clip_delete_hash:{item.ContentHash}"
                : $"clip_delete:{item.Text}";
            await _sessionManager.SendCommandToActiveSessionAsync("clipboard.text", new { text = payload });
        }
    }

    private void OnNavCameraClick(object sender, RoutedEventArgs e) => ShowPage("Camera");

    private void OnVisitClipItemClick(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button { Tag: string url } &&
            !string.IsNullOrWhiteSpace(url) &&
            (url.StartsWith("http://", StringComparison.OrdinalIgnoreCase) || url.StartsWith("https://", StringComparison.OrdinalIgnoreCase)))
        {
            try
            {
                Process.Start(new ProcessStartInfo(url) { UseShellExecute = true });
            }
            catch { }
        }
    }

    private void OnNavSettingsClick(object sender, RoutedEventArgs e) => ShowPage("Settings");

    // ------------------------------------------------------------------
    // REAL PHONE CAMERA (CameraX over authenticated LAN)
    // ------------------------------------------------------------------
    private void OnCameraResButtonClick(object sender, RoutedEventArgs e)
        => CameraResPopup.IsOpen = !CameraResPopup.IsOpen;

    private void ApplyCameraPresetUi(string res, int fps)
    {
        _selectedCameraRes = res;
        _selectedCameraFps = fps;
        CameraResBtn.Content = $"{res} ({fps} fps)  ▾";
    }

    private void OnCameraResOptionClick(object sender, RoutedEventArgs e)
    {
        CameraResPopup.IsOpen = false;
        if (sender is System.Windows.Controls.Button { Tag: string tag, Content: string label })
        {
            var parts = tag.Split('|');
            if (parts.Length == 2)
            {
                _selectedCameraRes = parts[0];
                if (int.TryParse(parts[1], out int f)) _selectedCameraFps = f;
                _ = _sessionManager.SendCommandToActiveSessionAsync("settings.sync", new { key = $"cam_{_selectedCameraRes}_{_selectedCameraFps}", value = true });
                if (_cameraActive)
                {
                    _ = _sessionManager.SendCommandToActiveSessionAsync("camera.start", new { lens = "back", resolution = _selectedCameraRes, fps = _selectedCameraFps });
                }
            }
            CameraResBtn.Content = $"{label}  ▾";
        }
    }

    private void ClearCameraPreviewUi()
    {
        _cameraActive = false;
        _lastCameraJpeg = null;
        _vcamBridge.StopVirtualCamera();
        CameraStartStopBtn.Content = "Start Camera";
        CameraPreviewImage.Source = null;
        CameraPlaceholderText.Visibility = Visibility.Visible;
        if (_cameraWindow is not null)
        {
            try { _cameraWindow.Close(); } catch { }
            _cameraWindow = null;
        }
    }

    private async void OnCameraStartStopClick(object sender, RoutedEventArgs e)
    {
        if (!_cameraActive)
        {
            _cameraActive = true;
            CameraStartStopBtn.Content = "Stop Camera";
            CameraStatusText.Text = "Requesting phone camera...";
            if (VirtualCamBridge.IsInstalled)
            {
                var (vcOk, vcMsg) = _vcamBridge.StartVirtualCamera();
                VcamStatusText.Text = vcOk ? vcMsg : $"Virtual Camera: {vcMsg}";
            }
            await _sessionManager.SendCommandToActiveSessionAsync("camera.start", new { lens = "back", resolution = _selectedCameraRes, fps = _selectedCameraFps });
        }
        else
        {
            await _sessionManager.SendCommandToActiveSessionAsync("camera.stop", new { });
            CameraStatusText.Text = "Idle — Camera stopped.";
            ClearCameraPreviewUi();
        }
    }

    private async void OnCameraSwitchLensClick(object sender, RoutedEventArgs e)
        => await _sessionManager.SendCommandToActiveSessionAsync("camera.switch_lens", new { });

    private async void OnCameraToggleTorchClick(object sender, RoutedEventArgs e)
        => await _sessionManager.SendCommandToActiveSessionAsync("camera.toggle_torch", new { });

    private async void OnCameraMuteMicClick(object sender, RoutedEventArgs e)
    {
        _audioPlayer.Muted = !_audioPlayer.Muted;
        CameraMicBtn.Content = _audioPlayer.Muted ? "Unmute Mic" : "Mute Mic";
        await _sessionManager.SendCommandToActiveSessionAsync("camera.mute_mic", new { });
    }

    private void PopulateAudioOutputDevices()
    {
        var devices = _audioPlayer.GetOutputDevices();
        AudioOutputItemsPanel.Children.Clear();
        int autoIdx = 0;
        bool hasVb = false;
        var rowStyle = (Style)FindResource("PickerRowButton");
        for (int i = 0; i < devices.Count; i++)
        {
            var d = devices[i];
            if (d.IsVbCable)
            {
                autoIdx = i;
                hasVb = true;
            }
            var label = d.IsVbCable ? $"★ {d.Name} (Meeting Mic)" : d.Name;
            var btn = new System.Windows.Controls.Button
            {
                Content = label,
                Tag = d.DeviceNumber,
                Style = rowStyle
            };
            btn.Click += OnAudioOutputOptionClick;
            AudioOutputItemsPanel.Children.Add(btn);
        }
        VbCableBanner.Visibility = hasVb ? Visibility.Collapsed : Visibility.Visible;
        if (devices.Count > 0)
        {
            var sel = devices[autoIdx];
            AudioOutputBtn.Content = sel.IsVbCable ? $"★ {sel.Name}  ▾" : $"{sel.Name}  ▾";
            _audioPlayer.SelectDevice(sel.DeviceNumber);
        }
        else
        {
            AudioOutputBtn.Content = "No audio output  ▾";
        }
    }

    private void OnAudioOutputButtonClick(object sender, RoutedEventArgs e)
        => AudioOutputPopup.IsOpen = !AudioOutputPopup.IsOpen;

    private void OnAudioOutputOptionClick(object sender, RoutedEventArgs e)
    {
        AudioOutputPopup.IsOpen = false;
        if (sender is System.Windows.Controls.Button { Tag: int devNum, Content: string label })
        {
            _audioPlayer.SelectDevice(devNum);
            AudioOutputBtn.Content = $"{label}  ▾";
        }
    }

    private void OnMicGainChanged(object sender, RoutedPropertyChangedEventArgs<double> e)
    {
        if (_audioPlayer is not null) _audioPlayer.Gain = e.NewValue;
    }

    private void OnDownloadVbCableClick(object sender, RoutedEventArgs e)
    {
        try { Process.Start(new ProcessStartInfo("https://vb-audio.com/Cable/") { UseShellExecute = true }); }
        catch { }
    }

    private void OnRefreshAudioDevicesClick(object sender, RoutedEventArgs e) => PopulateAudioOutputDevices();

    private void UpdateVcamStatusUi()
    {
        if (VirtualCamBridge.IsInstalled)
        {
            VcamStatusText.Text = "Virtual Camera: Active (Registered system-wide)";
            EnableVcamBtn.Visibility = Visibility.Visible;
            EnableVcamBtn.Content = "Re-register Virtual Camera";
        }
        else if (VirtualCamBridge.IsNativeDllBundled)
        {
            VcamStatusText.Text = "Virtual Camera: Ready to register (Admin required)";
            EnableVcamBtn.Visibility = Visibility.Visible;
            EnableVcamBtn.Content = "Enable Virtual Camera (Admin)";
        }
        else
        {
            VcamStatusText.Text = "Live Preview Ready — System virtual camera driver not bundled in this build (use Pop Out window to share in calls).";
            EnableVcamBtn.Visibility = Visibility.Collapsed;
        }
    }

    private void OnInstallVcamClick(object sender, RoutedEventArgs e)
    {
        var (ok, msg) = VirtualCamBridge.InstallVirtualCamera();
        if (ok)
        {
            var (startOk, startMsg) = _vcamBridge.StartVirtualCamera();
            VcamStatusText.Text = startOk
                ? "Virtual Camera: Live (MovoDesk Camera)"
                : $"Registered — {startMsg}";
            System.Windows.MessageBox.Show(
                startOk
                    ? "MovoDesk Camera is now registered and live!\n\nOpen Windows Camera, WhatsApp, Zoom, Google Meet, Discord, or OBS and pick 'MovoDesk Camera'."
                    : $"DLL registered, but starting virtual camera returned:\n{startMsg}",
                "MovoDesk Virtual Camera",
                MessageBoxButton.OK,
                startOk ? MessageBoxImage.Information : MessageBoxImage.Warning);
        }
        else
        {
            VcamStatusText.Text = msg;
            System.Windows.MessageBox.Show(msg, "MovoDesk Virtual Camera", MessageBoxButton.OK, MessageBoxImage.Information);
        }
        UpdateVcamStatusUi();
    }

    private void OnUninstallVcamClick(object sender, RoutedEventArgs e)
    {
        _vcamBridge.StopVirtualCamera();
        var (_, msg) = VirtualCamBridge.UninstallVirtualCamera();
        UpdateVcamStatusUi();
        VcamStatusText.Text = msg;
    }

    private void UpdateVigemStatusUi()
    {
        if (_gamepadBackend.IsDriverInstalled)
        {
            VigemStatusText.Text = "ViGEmBus: Installed — Analog Xbox 360 ready";
            InstallVigemBtn.Content = "Reinstall ViGEmBus 1.22.0";
        }
        else
        {
            VigemStatusText.Text = "ViGEmBus: Not installed (WASD mode still works)";
            InstallVigemBtn.Content = "Install ViGEmBus 1.22.0";
        }
    }

    private void OnRefreshVigemClick(object sender, RoutedEventArgs e)
    {
        _gamepadBackend.RefreshDriverStatus();
        UpdateVigemStatusUi();
    }

    private void OnInstallVigemClick(object sender, RoutedEventArgs e)
    {
        try
        {
            Process.Start(new ProcessStartInfo(ViGEmGamepadBackend.ViGEmBusDownloadUrl) { UseShellExecute = true });
        }
        catch (Exception ex)
        {
            VigemStatusText.Text = $"Could not open link: {ex.Message}";
        }
    }

    private void InitializeUpdateManager()
    {
        var version = typeof(MainWindow).Assembly.GetName().Version;
        string displayVersion = version is not null ? $"{version.Major}.{version.Minor}.{version.Build}" : "1.0.0";
        AppVersionText.Text = $"Current version: {displayVersion}";

        try
        {
            var source = new GithubSource("https://github.com/surajit-codes/movoDesk", accessToken: null, prerelease: false);
            _updateManager = new UpdateManager(source);
            if (!_updateManager.IsInstalled)
            {
                UpdateStatusText.Text = "Portable run — download Setup.exe from GitHub Releases for auto-updates.";
            }
        }
        catch
        {
            _updateManager = null;
            UpdateStatusText.Text = "Portable run — auto-updater inactive.";
        }
    }

    private async void OnCheckUpdatesClick(object sender, RoutedEventArgs e)
    {
        if (_updateManager is null)
        {
            InitializeUpdateManager();
        }

        if (_updateManager is null || !_updateManager.IsInstalled)
        {
            CheckUpdatesBtn.IsEnabled = false;
            UpdateStatusText.Text = "Checking GitHub Releases...";
            try
            {
                using var http = new HttpClient { Timeout = TimeSpan.FromSeconds(8) };
                http.DefaultRequestHeaders.UserAgent.ParseAdd("MovoDesk-Desktop/1.0");
                http.DefaultRequestHeaders.Accept.ParseAdd("application/vnd.github+json");
                var resp = await http.GetAsync("https://api.github.com/repos/surajit-codes/movoDesk/releases/latest");
                if (resp.StatusCode == System.Net.HttpStatusCode.NotFound)
                {
                    UpdateStatusText.Text = "No published release found yet.";
                    return;
                }
                if (!resp.IsSuccessStatusCode)
                {
                    UpdateStatusText.Text = $"Could not check updates (HTTP {(int)resp.StatusCode}).";
                    return;
                }
                using var doc = JsonDocument.Parse(await resp.Content.ReadAsStringAsync());
                string tag = doc.RootElement.TryGetProperty("tag_name", out var tEl)
                    ? (tEl.GetString() ?? "").TrimStart('v', 'V').Trim()
                    : "";
                var cur = typeof(MainWindow).Assembly.GetName().Version;
                string curStr = cur is not null ? $"{cur.Major}.{cur.Minor}.{cur.Build}" : "1.0.0";
                if (!string.IsNullOrEmpty(tag) &&
                    Version.TryParse(tag, out var latestVer) &&
                    Version.TryParse(curStr, out var currentVer) &&
                    latestVer > currentVer)
                {
                    UpdateStatusText.Text = $"Update available: v{tag} (you have v{curStr}).";
                }
                else
                {
                    UpdateStatusText.Text = $"You are on the latest version (v{curStr}).";
                }
            }
            catch
            {
                UpdateStatusText.Text = "Offline or unable to reach GitHub Releases.";
            }
            finally
            {
                CheckUpdatesBtn.IsEnabled = true;
            }
            return;
        }

        CheckUpdatesBtn.IsEnabled = false;
        DownloadUpdateBtn.Visibility = Visibility.Collapsed;
        _pendingUpdate = null;
        UpdateStatusText.Text = "Checking GitHub Releases...";
        try
        {
            var info = await _updateManager.CheckForUpdatesAsync();
            if (info is null)
            {
                UpdateStatusText.Text = "You are running the latest version.";
            }
            else
            {
                _pendingUpdate = info;
                UpdateStatusText.Text = $"Update available: v{info.TargetFullRelease.Version}";
                DownloadUpdateBtn.Visibility = Visibility.Visible;
            }
        }
        catch (HttpRequestException)
        {
            UpdateStatusText.Text = "Offline, rate-limited, or no published Velopack release yet.";
        }
        catch (Exception ex)
        {
            UpdateStatusText.Text = $"Update check failed: {ex.Message}";
        }
        finally
        {
            CheckUpdatesBtn.IsEnabled = true;
        }
    }

    private async void OnDownloadUpdateClick(object sender, RoutedEventArgs e)
    {
        if (_updateManager is null || _pendingUpdate is null) return;
        DownloadUpdateBtn.IsEnabled = false;
        CheckUpdatesBtn.IsEnabled = false;
        UpdateStatusText.Text = "Downloading update...";
        try
        {
            await _updateManager.DownloadUpdatesAsync(_pendingUpdate, progress =>
            {
                Dispatcher.Invoke(() => UpdateStatusText.Text = $"Downloading update... {progress}%");
            });
            UpdateStatusText.Text = "Restarting to apply update...";
            _isExplicitExit = true;
            _updateManager.ApplyUpdatesAndRestart(_pendingUpdate);
        }
        catch (Exception ex)
        {
            UpdateStatusText.Text = $"Download failed: {ex.Message}";
            DownloadUpdateBtn.IsEnabled = true;
            CheckUpdatesBtn.IsEnabled = true;
        }
    }

    private async Task DisconnectPhoneAsync()
    {
        try
        {
            await _sessionManager.DisconnectActiveSessionAsync();
            _cameraActive = false;
            CameraStartStopBtn.Content = "Start Camera";
            CameraPlaceholderText.Visibility = Visibility.Visible;
            SessionStatusText.Text = "Idle — No device";
            DisconnectReminderText.Visibility = Visibility.Collapsed;
            _tray.UpdateTooltip("MovoDesk: Disconnected");
        }
        catch { }
    }

    private async void OnDisconnectPhoneClick(object sender, RoutedEventArgs e) => await DisconnectPhoneAsync();

    private void OnQuitAppClick(object sender, RoutedEventArgs e)
    {
        _isExplicitExit = true;
        _ = DisconnectPhoneAsync();
        Close();
    }

    private void OnCameraSnapshotClick(object sender, RoutedEventArgs e)
    {
        if (_lastCameraJpeg is not { Length: > 0 })
        {
            CameraStatusText.Text = "No camera frame available yet.";
            return;
        }
        try
        {
            string dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.MyPictures), "MovoDesk");
            Directory.CreateDirectory(dir);
            string file = Path.Combine(dir, $"PhoneCam_{DateTime.Now:yyyyMMdd_HHmmss}.jpg");
            File.WriteAllBytes(file, _lastCameraJpeg);
            CameraStatusText.Text = $"Saved snapshot: {Path.GetFileName(file)}";
        }
        catch (Exception ex)
        {
            CameraStatusText.Text = $"Snapshot failed: {ex.Message}";
        }
    }

    private void OnCameraPopOutClick(object sender, RoutedEventArgs e)
    {
        if (_cameraWindow is null || !_cameraWindow.IsLoaded)
        {
            _cameraWindow = new PhoneCameraWindow();
            _cameraWindow.Closed += (_, _) => _cameraWindow = null;
            _cameraWindow.Show();
            if (_lastCameraJpeg is { Length: > 0 })
                _cameraWindow.UpdateFrame(_lastCameraJpeg);
        }
        else
        {
            _cameraWindow.Activate();
        }
    }

    // ------------------------------------------------------------------
    // REAL TWO-WAY PHONE STORAGE BROWSER
    // ------------------------------------------------------------------
    private sealed class PhoneFileViewModel : INotifyPropertyChanged
    {
        private ImageSource? _thumbnail;
        public required string Name { get; init; }
        public required string RelativePath { get; init; }
        public required bool IsDirectory { get; init; }
        public required string Category { get; init; }
        public required string SizeText { get; init; }
        public required string DateText { get; init; }
        public required string Badge { get; init; }
        public ImageSource? Thumbnail
        {
            get => _thumbnail;
            set { _thumbnail = value; PropertyChanged?.Invoke(this, new PropertyChangedEventArgs(nameof(Thumbnail))); }
        }
        public event PropertyChangedEventHandler? PropertyChanged;
    }

    private void UpdatePhoneAccessUi()
    {
        bool ready = _phoneStorageGranted && !string.IsNullOrWhiteSpace(_phoneStorageIp) && _phoneStoragePort > 0;
        PhoneAccessBanner.Visibility = ready ? Visibility.Collapsed : Visibility.Visible;
        PhonePermRequestBtn.Visibility = ready ? Visibility.Collapsed : Visibility.Visible;
        PhoneBrowseToolbar.Visibility = ready ? Visibility.Visible : Visibility.Collapsed;
        PhoneFolderTabs.Visibility = ready ? Visibility.Visible : Visibility.Collapsed;
        PhoneFilesTableBorder.Visibility = ready && _phoneViewMode == "List" ? Visibility.Visible : Visibility.Collapsed;
        PhoneFilesDataGrid.Visibility = ready && _phoneViewMode == "List" ? Visibility.Visible : Visibility.Collapsed;
        PhoneFilesGridScroll.Visibility = ready && _phoneViewMode == "Grid" ? Visibility.Visible : Visibility.Collapsed;
        if (!ready)
        {
            PhoneBrowseStatusText.Text = _phoneStoragePort == 0
                ? "Connect your phone via Wi-Fi, then click Request Access on Phone."
                : "All Files Access is OFF on your phone. Click Request Access on Phone.";
        }
    }

    private async void OnRequestPhoneStorageClick(object sender, RoutedEventArgs e)
    {
        PhoneBrowseStatusText.Text = "Opening All Files Access screen on your phone...";
        await _sessionManager.SendCommandToActiveSessionAsync("phone.storage.request_permission", new { });
    }

    private async void OnRefreshPhoneFilesClick(object sender, RoutedEventArgs e)
    {
        await _sessionManager.SendCommandToActiveSessionAsync("phone.storage.query", new { });
        if (_phoneStorageGranted && !string.IsNullOrWhiteSpace(_phoneStorageIp) && _phoneStoragePort > 0)
            await LoadPhoneDirectoryAsync(_phoneRoot, _phonePath);
    }

    private async void OnPhoneRootTabClick(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button { Tag: string root })
        {
            _phoneRoot = root;
            _phonePath = "";
            foreach (var child in PhoneFolderTabs.Children)
            {
                if (child is System.Windows.Controls.Button btn && btn.Tag is string t)
                    btn.Style = (Style)FindResource(t == root ? "AccentButton" : "GhostButton");
            }
            await LoadPhoneDirectoryAsync(_phoneRoot, _phonePath);
        }
    }

    private async void OnPhoneUpClick(object sender, RoutedEventArgs e)
    {
        if (string.IsNullOrEmpty(_phonePath)) return;
        int idx = _phonePath.TrimEnd('/').LastIndexOf('/');
        _phonePath = idx >= 0 ? _phonePath[..idx] : "";
        await LoadPhoneDirectoryAsync(_phoneRoot, _phonePath);
    }

    private void OnPhoneSearchChanged(object sender, System.Windows.Controls.TextChangedEventArgs e)
    {
        _phoneSearch = PhoneSearchBox.Text.Trim();
        if (PhoneSearchPlaceholder is not null)
            PhoneSearchPlaceholder.Visibility = string.IsNullOrEmpty(PhoneSearchBox.Text) ? Visibility.Visible : Visibility.Collapsed;
        ApplyPhoneFilter();
    }

    private void OnPhoneViewModeClick(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button { Tag: string mode })
        {
            _phoneViewMode = mode;
            PhoneViewDetailsBtn.Style = (Style)FindResource(mode == "List" ? "AccentButton" : "GhostButton");
            PhoneViewGalleryBtn.Style = (Style)FindResource(mode == "Grid" ? "AccentButton" : "GhostButton");
            UpdatePhoneAccessUi();
        }
    }

    private async Task LoadPhoneDirectoryAsync(string root, string path)
    {
        if (string.IsNullOrWhiteSpace(_phoneStorageIp) || _phoneStoragePort <= 0) return;
        int mySeq = System.Threading.Interlocked.Increment(ref _phoneLoadSeq);
        // Immediately clear previous folder's items so switching tabs never shows stale files
        _phoneItems = [];
        ApplyPhoneFilter();
        PhoneBreadcrumbText.Text = string.IsNullOrEmpty(path) ? $"/{root}" : $"/{root}/{path}";
        PhoneBrowseStatusText.Text = $"Loading /{root}{(string.IsNullOrEmpty(path) ? "" : "/" + path)}...";
        try
        {
            string url = $"http://{_phoneStorageIp}:{_phoneStoragePort}/api/phone/list?root={Uri.EscapeDataString(root)}&path={Uri.EscapeDataString(path)}&token={Uri.EscapeDataString(_phoneStorageToken)}";
            string json;
            try
            {
                json = await _phoneHttp.GetStringAsync(url);
            }
            catch
            {
                // Transient retry once (e.g., if Android PhoneStorageServer just spun up)
                await Task.Delay(250);
                if (mySeq != _phoneLoadSeq) return;
                json = await _phoneHttp.GetStringAsync(url);
            }
            if (mySeq != _phoneLoadSeq) return;
            using var doc = JsonDocument.Parse(json);
            var list = new List<PhoneFileViewModel>();
            if (doc.RootElement.TryGetProperty("entries", out var entries) && entries.ValueKind == JsonValueKind.Array)
            {
                foreach (var el in entries.EnumerateArray())
                {
                    bool isDir = el.TryGetProperty("isDirectory", out var dEl) && dEl.ValueKind == JsonValueKind.True;
                    long sz = el.TryGetProperty("sizeBytes", out var sEl) && sEl.TryGetInt64(out long sv) ? sv : 0;
                    long modMs = el.TryGetProperty("modifiedMs", out var mEl) && mEl.TryGetInt64(out long mv) ? mv : 0;
                    string cat = el.TryGetProperty("category", out var cEl) ? (cEl.GetString() ?? "Other") : "Other";
                    string name = el.TryGetProperty("name", out var nEl) ? (nEl.GetString() ?? "") : "";
                    string rel = el.TryGetProperty("relativePath", out var rEl) ? (rEl.GetString() ?? "") : "";
                    string badge = cat switch
                    {
                        "Folder" => "DIR",
                        "Videos" => "VID",
                        "Photos" => "IMG",
                        "Audio" => "AUD",
                        "APKs" => "APK",
                        "Docs" => "DOC",
                        "Archives" => "ZIP",
                        _ => "FILE"
                    };
                    string dateText = modMs > 0 ? DateTimeOffset.FromUnixTimeMilliseconds(modMs).LocalDateTime.ToString("MMM d, HH:mm") : "—";
                    list.Add(new PhoneFileViewModel
                    {
                        Name = name,
                        RelativePath = rel,
                        IsDirectory = isDir,
                        Category = cat,
                        SizeText = isDir ? "Folder" : FileOrganizer.FormatBytes(sz),
                        DateText = dateText,
                        Badge = badge
                    });
                }
            }
            _phoneItems = list;
            PhoneBrowseStatusText.Text = $"/{root}{(string.IsNullOrEmpty(path) ? "" : "/" + path)} • {list.Count} item(s)";
            ApplyPhoneFilter();

            // Fetch real thumbnails asynchronously for photos & videos
            foreach (var vm in list.Where(i => i.Category is "Photos" or "Videos").Take(60))
            {
                _ = LoadPhoneThumbAsync(vm, root);
            }
        }
        catch (Exception ex)
        {
            PhoneBrowseStatusText.Text = $"Phone browse error: {ex.Message}";
        }
    }

    private void ApplyPhoneFilter()
    {
        var filtered = string.IsNullOrWhiteSpace(_phoneSearch)
            ? _phoneItems
            : _phoneItems.Where(i => i.Name.Contains(_phoneSearch, StringComparison.OrdinalIgnoreCase)).ToList();
        PhoneFilesDataGrid.ItemsSource = filtered;
        PhoneFilesGrid.ItemsSource = filtered;
    }

    private async Task LoadPhoneThumbAsync(PhoneFileViewModel vm, string root)
    {
        try
        {
            string url = $"http://{_phoneStorageIp}:{_phoneStoragePort}/api/phone/thumb?root={Uri.EscapeDataString(root)}&path={Uri.EscapeDataString(vm.RelativePath)}&token={Uri.EscapeDataString(_phoneStorageToken)}&size=240";
            byte[] bytes = await _phoneHttp.GetByteArrayAsync(url);
            if (bytes.Length == 0) return;
            using var ms = new MemoryStream(bytes);
            var bmp = new BitmapImage();
            bmp.BeginInit();
            bmp.CacheOption = BitmapCacheOption.OnLoad;
            bmp.StreamSource = ms;
            bmp.EndInit();
            bmp.Freeze();
            Dispatcher.Invoke(() => vm.Thumbnail = bmp);
        }
        catch { }
    }

    private void OpenPhoneEntry(PhoneFileViewModel vm)
    {
        if (vm.IsDirectory)
        {
            _phonePath = vm.RelativePath;
            _ = LoadPhoneDirectoryAsync(_phoneRoot, _phonePath);
            return;
        }
        string url = $"http://{_phoneStorageIp}:{_phoneStoragePort}/api/phone/stream?root={Uri.EscapeDataString(_phoneRoot)}&path={Uri.EscapeDataString(vm.RelativePath)}&token={Uri.EscapeDataString(_phoneStorageToken)}";
        try { Process.Start(new ProcessStartInfo(url) { UseShellExecute = true }); }
        catch (Exception ex) { PhoneBrowseStatusText.Text = $"Open error: {ex.Message}"; }
    }

    private async Task DownloadPhoneEntryAsync(PhoneFileViewModel vm)
    {
        if (vm.IsDirectory) return;
        try
        {
            string url = $"http://{_phoneStorageIp}:{_phoneStoragePort}/api/phone/stream?root={Uri.EscapeDataString(_phoneRoot)}&path={Uri.EscapeDataString(vm.RelativePath)}&token={Uri.EscapeDataString(_phoneStorageToken)}";
            string destDir = Path.Combine(FileOrganizer.GetReceivedRoot(), FileOrganizer.Categorize(vm.Name));
            Directory.CreateDirectory(destDir);
            string dest = Path.Combine(destDir, vm.Name);
            using var resp = await _phoneHttp.GetAsync(url, HttpCompletionOption.ResponseHeadersRead);
            resp.EnsureSuccessStatusCode();
            await using var src = await resp.Content.ReadAsStreamAsync();
            await using var dst = File.Create(dest);
            await src.CopyToAsync(dst);
            PhoneBrowseStatusText.Text = $"Downloaded {vm.Name} → Downloads\\MovoDesk\\{FileOrganizer.Categorize(vm.Name)}\\";
            RefreshFilesHub();
        }
        catch (Exception ex)
        {
            PhoneBrowseStatusText.Text = $"Download error: {ex.Message}";
        }
    }

    private void OnPhoneRowDoubleClick(object sender, System.Windows.Input.MouseButtonEventArgs e)
    {
        if (PhoneFilesDataGrid.SelectedItem is PhoneFileViewModel vm) OpenPhoneEntry(vm);
    }

    private void OnPhoneContextOpenClick(object sender, RoutedEventArgs e)
    {
        if (PhoneFilesDataGrid.SelectedItem is PhoneFileViewModel vm) OpenPhoneEntry(vm);
    }

    private void OnPhoneContextDownloadClick(object sender, RoutedEventArgs e)
    {
        if (PhoneFilesDataGrid.SelectedItem is PhoneFileViewModel vm) _ = DownloadPhoneEntryAsync(vm);
    }

    private void OnPhoneTileMouseDown(object sender, System.Windows.Input.MouseButtonEventArgs e)
    {
        if (e.ClickCount == 2 && sender is FrameworkElement { Tag: string rel })
        {
            var vm = _phoneItems.FirstOrDefault(i => i.RelativePath == rel);
            if (vm is not null) OpenPhoneEntry(vm);
        }
    }

    private void OnPhoneTileOpenClick(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.MenuItem { Tag: string rel })
        {
            var vm = _phoneItems.FirstOrDefault(i => i.RelativePath == rel);
            if (vm is not null) OpenPhoneEntry(vm);
        }
    }

    private void OnPhoneTileDownloadClick(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.MenuItem { Tag: string rel })
        {
            var vm = _phoneItems.FirstOrDefault(i => i.RelativePath == rel);
            if (vm is not null) _ = DownloadPhoneEntryAsync(vm);
        }
    }

    private void OnFileCategoryFilterClick(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button { Tag: string cat })
        {
            _activeFileCategory = cat;
            var active = (Style)FindResource("AccentButton");
            var ghost = (Style)FindResource("GhostButton");
            foreach (var child in FileCategoryTabsPanel.Children)
            {
                if (child is System.Windows.Controls.Button btn && btn.Tag is string tag)
                {
                    btn.ClearValue(BackgroundProperty);
                    btn.Style = tag == cat ? active : ghost;
                }
            }
            RefreshFilesHub();
        }
    }

    private void OnThemePillClick(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.Button { Tag: string theme })
        {
            var active = (Style)FindResource("AccentButton");
            var ghost = (Style)FindResource("GhostButton");
            void SetPill(System.Windows.Controls.Button btn, bool on)
            {
                btn.ClearValue(BackgroundProperty);
                btn.Style = on ? active : ghost;
                if (!on) btn.Background = System.Windows.Media.Brushes.Transparent;
                btn.BorderThickness = new Thickness(0);
            }
            ApplyTheme(theme);
            SetPill(ThemeVoltDarkBtn, theme == "VoltDark");
            SetPill(ThemeOledBtn, theme == "SlateOled");
            SetPill(ThemeCoralBtn, theme == "CoralSlate");
            SetPill(ThemePaperVoltBtn, theme == "PaperVolt");
            SetPill(ThemeLightBtn, theme == "CleanLight");
            try
            {
                string dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "MovoDesk");
                Directory.CreateDirectory(dir);
                File.WriteAllText(Path.Combine(dir, "theme.txt"), theme);
            }
            catch { }
        }
    }

    private void OnCopyFirewallCmdClick(object sender, RoutedEventArgs e)
    {
        if (!string.IsNullOrWhiteSpace(FirewallCmdBox.Text))
        {
            try { System.Windows.Clipboard.SetText(FirewallCmdBox.Text); }
            catch { }
        }
    }

    [System.Runtime.InteropServices.DllImport("user32.dll", CharSet = System.Runtime.InteropServices.CharSet.Auto)]
    private static extern IntPtr SendMessage(IntPtr hWnd, int Msg, IntPtr wParam, IntPtr lParam);

    [System.Runtime.InteropServices.DllImport("user32.dll", EntryPoint = "SetClassLongPtrW")]
    private static extern IntPtr SetClassLongPtr64(IntPtr hWnd, int nIndex, IntPtr dwNewLong);

    private System.Drawing.Icon? _nativeBigIcon;
    private System.Drawing.Icon? _nativeSmallIcon;

    private void ApplyNativeWindowIcon()
    {
        try
        {
            var hwnd = new System.Windows.Interop.WindowInteropHelper(this).Handle;
            if (hwnd == IntPtr.Zero) return;
            var res = System.Windows.Application.GetResourceStream(new Uri("pack://application:,,,/Assets/movodesk.ico"));
            if (res?.Stream is null) return;
            using var ms = new MemoryStream();
            res.Stream.CopyTo(ms);
            byte[] icoBytes = ms.ToArray();
            using var bigStream = new MemoryStream(icoBytes);
            using var smallStream = new MemoryStream(icoBytes);
            _nativeBigIcon = new System.Drawing.Icon(bigStream, 48, 48);
            _nativeSmallIcon = new System.Drawing.Icon(smallStream, 16, 16);
            const int WM_SETICON = 0x0080;
            SendMessage(hwnd, WM_SETICON, (IntPtr)1, _nativeBigIcon.Handle);   // ICON_BIG (taskbar/Alt+Tab)
            SendMessage(hwnd, WM_SETICON, (IntPtr)0, _nativeSmallIcon.Handle); // ICON_SMALL (title bar)
            if (IntPtr.Size == 8)
            {
                SetClassLongPtr64(hwnd, -14, _nativeBigIcon.Handle);   // GCLP_HICON
                SetClassLongPtr64(hwnd, -34, _nativeSmallIcon.Handle); // GCLP_HICONSM
            }
        }
        catch { }
    }

    private void OnRestoreDefaultSettingsClick(object sender, RoutedEventArgs e)
    {
        var confirm = System.Windows.MessageBox.Show(
            "Restore all MovoDesk desktop settings to their defaults?\n\n" +
            "• Theme → Volt Dark\n" +
            "• Capture & Sync permissions → Default\n" +
            "• Launch at startup & minimize to tray → Off\n" +
            "• Mic gain → 100%\n\n" +
            "Your paired Android devices will NOT be removed.",
            "Restore Default Settings",
            MessageBoxButton.YesNo,
            MessageBoxImage.Question);
        if (confirm != MessageBoxResult.Yes) return;

        // Theme → Volt Dark
        var active = (Style)FindResource("AccentButton");
        var ghost = (Style)FindResource("GhostButton");
        void SetPill(System.Windows.Controls.Button btn, bool on)
        {
            btn.ClearValue(BackgroundProperty);
            btn.Style = on ? active : ghost;
            if (!on) btn.Background = System.Windows.Media.Brushes.Transparent;
            btn.BorderThickness = new Thickness(0);
        }
        ApplyTheme("VoltDark");
        SetPill(ThemeVoltDarkBtn, true);
        SetPill(ThemeOledBtn, false);
        SetPill(ThemeCoralBtn, false);
        SetPill(ThemePaperVoltBtn, false);
        SetPill(ThemeLightBtn, false);
        try
        {
            string dir = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ApplicationData), "MovoDesk");
            Directory.CreateDirectory(dir);
            File.WriteAllText(Path.Combine(dir, "theme.txt"), "VoltDark");
        }
        catch { }

        // Reset toggles & sliders
        _suppressSettingsSync = true;
        try
        {
            AllowClipboardSyncCheckBox.IsChecked = true;
            AllowScreenshotCheckBox.IsChecked = false;
            AllowRecordingCheckBox.IsChecked = false;
            AllowPreviewCheckBox.IsChecked = false;
            AllowFileBrowsingCheckBox.IsChecked = true;
            MinimizeToTrayCheckBox.IsChecked = false;
            AutostartCheckBox.IsChecked = false;
            MicGainSlider.Value = 1.0;
        }
        finally
        {
            _suppressSettingsSync = false;
        }

        OnConsentToggled(this, new RoutedEventArgs());

        try
        {
            string exePath = Environment.ProcessPath ?? Path.Combine(AppContext.BaseDirectory, "MovoDesk.Desktop.exe");
            StartupManager.SetEnabled(false, exePath);
        }
        catch { }

        System.Windows.MessageBox.Show("Default settings restored.", "MovoDesk", MessageBoxButton.OK, MessageBoxImage.Information);
    }

    private void ApplyTheme(string theme)
    {
        bool isLight = theme is "CleanLight" or "PaperVolt";
        SetTitleBarDarkMode(!isLight);
        var res = System.Windows.Application.Current.Resources;
        var conv = new BrushConverter();
        SolidColorBrush B(string hex) => (SolidColorBrush)conv.ConvertFromString(hex)!;

        if (theme == "VoltDark")
        {
            res["BgBrush"] = B("#050505");
            res["SidebarBrush"] = B("#0A0A0B");
            res["SurfaceBrush"] = B("#111113");
            res["SurfaceAltBrush"] = B("#19191D");
            res["BorderHairline"] = B("#1AFFFFFF");
            res["TextPrimaryBrush"] = B("#FFFFFF");
            res["TextMutedBrush"] = B("#A1A1AA");
            res["AccentBrush"] = B("#BFFF00");
            res["AccentSoftBrush"] = B("#22BFFF00");
            res["AccentTextBrush"] = B("#050505");
            res["HoverBrush"] = B("#232329");
            res["DangerSoftBrush"] = B("#2A1418");
            res["TableHeaderBrush"] = B("#141418");
            res["RowAltBrush"] = B("#0AFFFFFF");
        }
        else if (theme == "PaperVolt")
        {
            res["BgBrush"] = B("#F6F7F4");
            res["SidebarBrush"] = B("#FFFFFF");
            res["SurfaceBrush"] = B("#FFFFFF");
            res["SurfaceAltBrush"] = B("#EAECE6");
            res["BorderHairline"] = B("#1F0A0A0B");
            res["TextPrimaryBrush"] = B("#0A0A0B");
            res["TextMutedBrush"] = B("#52525B");
            res["AccentBrush"] = B("#4D7C0F");
            res["AccentSoftBrush"] = B("#1F65A30D");
            res["AccentTextBrush"] = B("#FFFFFF");
            res["HoverBrush"] = B("#DFE2DA");
            res["DangerSoftBrush"] = B("#FEE2E2");
            res["TableHeaderBrush"] = B("#F0F2EC");
            res["RowAltBrush"] = B("#080A0A0B");
        }
        else if (theme == "CoralSlate")
        {
            res["BgBrush"] = B("#23262E");
            res["SidebarBrush"] = B("#1B1E25");
            res["SurfaceBrush"] = B("#2E323C");
            res["SurfaceAltBrush"] = B("#383D49");
            res["BorderHairline"] = B("#38AED9E0");
            res["TextPrimaryBrush"] = B("#FAF3DD");
            res["TextMutedBrush"] = B("#AED9E0");
            res["AccentBrush"] = B("#FFA69E");
            res["AccentSoftBrush"] = B("#28FFA69E");
            res["AccentTextBrush"] = B("#23262E");
            res["HoverBrush"] = B("#434958");
            res["DangerSoftBrush"] = B("#3A2328");
            res["TableHeaderBrush"] = B("#262A33");
            res["RowAltBrush"] = B("#0CFFFFFF");
        }
        else if (isLight)
        {
            res["BgBrush"] = B("#F1F5F9");
            res["SidebarBrush"] = B("#FFFFFF");
            res["SurfaceBrush"] = B("#FFFFFF");
            res["SurfaceAltBrush"] = B("#E8EEF5");
            res["BorderHairline"] = B("#1F0F172A");
            res["TextPrimaryBrush"] = B("#0F172A");
            res["TextMutedBrush"] = B("#475569");
            res["AccentBrush"] = B("#059690");
            res["AccentSoftBrush"] = B("#1A059690");
            res["AccentTextBrush"] = B("#FFFFFF");
            res["HoverBrush"] = B("#DCE5F0");
            res["DangerSoftBrush"] = B("#FEE2E2");
            res["TableHeaderBrush"] = B("#F8FAFC");
            res["RowAltBrush"] = B("#080F172A");
        }
        else
        {
            res["BgBrush"] = B("#050507");
            res["SidebarBrush"] = B("#090A0D");
            res["SurfaceBrush"] = B("#101218");
            res["SurfaceAltBrush"] = B("#171A22");
            res["BorderHairline"] = B("#1FFFFFFF");
            res["TextPrimaryBrush"] = B("#F8FAFC");
            res["TextMutedBrush"] = B("#94A3B8");
            res["AccentBrush"] = B("#07BEB8");
            res["AccentSoftBrush"] = B("#2007BEB8");
            res["AccentTextBrush"] = B("#041213");
            res["HoverBrush"] = B("#20242E");
            res["DangerSoftBrush"] = B("#2A1418");
            res["TableHeaderBrush"] = B("#14171F");
            res["RowAltBrush"] = B("#0BFFFFFF");
        }
    }

    private void OnVisitWebsiteClick(object sender, RoutedEventArgs e)
    {
        try
        {
            Process.Start(new ProcessStartInfo("https://movodesk.pages.dev") { UseShellExecute = true });
        }
        catch { }
    }

    private void OnRefreshFilesHubClick(object sender, RoutedEventArgs e) => RefreshFilesHub();

    private void OnOrganizeExistingFilesClick(object sender, RoutedEventArgs e)
    {
        int moved = FileOrganizer.OrganizeExistingRootFiles();
        RefreshFilesHub();
        FilesHubSummaryText.Text = moved > 0
            ? $"Organized {moved} loose file(s) into category subfolders."
            : "All files are already organized into subfolders.";
    }

    private void OnOpenReceivedFolderClick(object sender, RoutedEventArgs e)
    {
        string dir = FileOrganizer.GetReceivedRoot();
        Process.Start(new ProcessStartInfo("explorer.exe", dir) { UseShellExecute = true });
    }

    private void OpenByRelativePath(string rel)
    {
        if (FileOrganizer.TryResolveSafePath(FileOrganizer.GetReceivedRoot(), rel, out string full))
        {
            if (!File.Exists(full))
            {
                FilesHubSummaryText.Text = $"File not found: {rel}";
                return;
            }
            try
            {
                Process.Start(new ProcessStartInfo(full) { UseShellExecute = true });
            }
            catch (Exception ex)
            {
                System.Windows.MessageBox.Show($"Could not open {Path.GetFileName(full)}: {ex.Message}", "MovoDesk", MessageBoxButton.OK, MessageBoxImage.Error);
            }
        }
    }

    private void RevealByRelativePath(string rel)
    {
        if (FileOrganizer.TryResolveSafePath(FileOrganizer.GetReceivedRoot(), rel, out string full) && File.Exists(full))
        {
            Process.Start(new ProcessStartInfo("explorer.exe", $"/select,\"{full}\"") { UseShellExecute = true });
        }
    }

    private void DeleteByRelativePath(string rel)
    {
        if (FileOrganizer.TryResolveSafePath(FileOrganizer.GetReceivedRoot(), rel, out string full) && File.Exists(full))
        {
            var res = System.Windows.MessageBox.Show($"Delete {Path.GetFileName(full)}?", "Delete Received File", MessageBoxButton.YesNo, MessageBoxImage.Question);
            if (res == MessageBoxResult.Yes)
            {
                File.Delete(full);
                RefreshFilesHub();
            }
        }
    }

    private List<string> GetSelectedFullPaths()
    {
        var list = new List<string>();
        string root = FileOrganizer.GetReceivedRoot();
        foreach (var item in ReceivedFilesListBox.SelectedItems)
        {
            if (item is ReceivedFileViewModel vm &&
                FileOrganizer.TryResolveSafePath(root, vm.RelativePath, out string full) &&
                File.Exists(full))
            {
                list.Add(full);
            }
        }
        return list;
    }

    private void OnFileSelectionChanged(object sender, System.Windows.Controls.SelectionChangedEventArgs e)
    {
        SelectionActionBar.Visibility = ReceivedFilesListBox.SelectedItems.Count > 0
            ? Visibility.Visible
            : Visibility.Collapsed;
    }

    private void OnFileRowDoubleClick(object sender, System.Windows.Input.MouseButtonEventArgs e)
    {
        if (ReceivedFilesListBox.SelectedItem is ReceivedFileViewModel vm)
            OpenByRelativePath(vm.RelativePath);
    }

    private void OnSelectedOpenClick(object sender, RoutedEventArgs e)
    {
        if (ReceivedFilesListBox.SelectedItem is ReceivedFileViewModel vm)
            OpenByRelativePath(vm.RelativePath);
    }

    private void OnSelectedRevealClick(object sender, RoutedEventArgs e)
    {
        if (ReceivedFilesListBox.SelectedItem is ReceivedFileViewModel vm)
            RevealByRelativePath(vm.RelativePath);
    }

    private void OnSelectedCopyClick(object sender, RoutedEventArgs e)
    {
        var paths = GetSelectedFullPaths();
        if (paths.Count == 0) return;
        try
        {
            var dropList = new System.Collections.Specialized.StringCollection();
            foreach (var p in paths) dropList.Add(p);
            System.Windows.Clipboard.SetFileDropList(dropList);
            _tray.ShowNotification("Files Copied", $"Copied {paths.Count} file(s) to clipboard.");
        }
        catch (Exception ex)
        {
            System.Windows.MessageBox.Show($"Could not copy files: {ex.Message}", "MovoDesk", MessageBoxButton.OK, MessageBoxImage.Warning);
        }
    }

    private void OnSelectedMoveClick(object sender, RoutedEventArgs e)
    {
        var paths = GetSelectedFullPaths();
        if (paths.Count == 0) return;
        var dlg = new Microsoft.Win32.OpenFolderDialog { Title = $"Move {paths.Count} file(s) to..." };
        if (dlg.ShowDialog() != true) return;
        int moved = 0;
        foreach (var src in paths)
        {
            try
            {
                string dest = Path.Combine(dlg.FolderName, Path.GetFileName(src));
                int idx = 1;
                while (File.Exists(dest))
                {
                    dest = Path.Combine(dlg.FolderName, $"{Path.GetFileNameWithoutExtension(src)} ({idx++}){Path.GetExtension(src)}");
                }
                File.Move(src, dest);
                moved++;
            }
            catch { }
        }
        RefreshFilesHub();
        _tray.ShowNotification("Files Moved", $"Moved {moved} file(s) to {Path.GetFileName(dlg.FolderName)}.");
    }

    private void OnSelectedDeleteClick(object sender, RoutedEventArgs e)
    {
        var paths = GetSelectedFullPaths();
        if (paths.Count == 0) return;
        string prompt = paths.Count == 1
            ? $"Move {Path.GetFileName(paths[0])} to Recycle Bin?"
            : $"Move {paths.Count} selected files to Recycle Bin?";
        if (System.Windows.MessageBox.Show(prompt, "Delete Received File(s)", MessageBoxButton.YesNo, MessageBoxImage.Question) != MessageBoxResult.Yes)
            return;
        foreach (var p in paths)
        {
            try
            {
                Microsoft.VisualBasic.FileIO.FileSystem.DeleteFile(
                    p,
                    Microsoft.VisualBasic.FileIO.UIOption.OnlyErrorDialogs,
                    Microsoft.VisualBasic.FileIO.RecycleOption.SendToRecycleBin);
            }
            catch { }
        }
        RefreshFilesHub();
    }

    private void OnGalleryTileMouseDown(object sender, System.Windows.Input.MouseButtonEventArgs e)
    {
        if (e.ClickCount == 2 && sender is FrameworkElement { Tag: string rel })
            OpenByRelativePath(rel);
    }

    private void OnTileContextOpenClick(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.MenuItem { Tag: string rel })
            OpenByRelativePath(rel);
    }

    private void OnTileContextRevealClick(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.MenuItem { Tag: string rel })
            RevealByRelativePath(rel);
    }

    private void OnTileContextDeleteClick(object sender, RoutedEventArgs e)
    {
        if (sender is System.Windows.Controls.MenuItem { Tag: string rel })
            DeleteByRelativePath(rel);
    }

    private static ImageSource? TryLoadPhotoThumbnail(string fullPath, string category)
    {
        if (category != "Photos") return null;
        try
        {
            string ext = Path.GetExtension(fullPath).ToLowerInvariant();
            if (ext is not (".jpg" or ".jpeg" or ".png" or ".bmp" or ".gif" or ".webp")) return null;
            var bmp = new BitmapImage();
            bmp.BeginInit();
            bmp.UriSource = new Uri(fullPath);
            bmp.DecodePixelWidth = 240;
            bmp.CacheOption = BitmapCacheOption.OnLoad;
            bmp.EndInit();
            bmp.Freeze();
            return bmp;
        }
        catch
        {
            return null;
        }
    }

    private void RefreshFilesHub()
    {
        string root = FileOrganizer.GetReceivedRoot();
        var raw = FileOrganizer.ListReceivedFiles(_activeFileCategory);
        IEnumerable<SharedFileEntry> query = string.IsNullOrWhiteSpace(_activeFileQuery)
            ? raw
            : raw.Where(f => f.Name.Contains(_activeFileQuery, StringComparison.OrdinalIgnoreCase));
        query = _activeFileSort switch
        {
            "Name" => query.OrderBy(f => f.Name, StringComparer.OrdinalIgnoreCase),
            "Size" => query.OrderByDescending(f => f.SizeBytes),
            "Type" => query.OrderBy(f => f.Category).ThenBy(f => f.Name, StringComparer.OrdinalIgnoreCase),
            _ => query.OrderByDescending(f => f.LastModifiedUtc)
        };
        var files = query.ToList();
        long totalBytes = files.Sum(f => f.SizeBytes);
        FilesHubSummaryText.Text = $"{_activeFileCategory}: {files.Count} file(s) • {FileOrganizer.FormatBytes(totalBytes)} in Downloads\\MovoDesk\\";
        var toLoad = new List<(ReceivedFileViewModel Vm, string FullPath)>();
        var vms = files
            .Select(f =>
            {
                string full = Path.Combine(root, f.RelativePath.Replace('/', Path.DirectorySeparatorChar));
                string badge = f.Category switch
                {
                    "Videos" => "VID",
                    "APKs" => "APK",
                    "Docs" => "DOC",
                    "Audio" => "AUD",
                    "Archives" => "ZIP",
                    "Photos" => "IMG",
                    _ => "FILE"
                };
                _photoThumbCache.TryGetValue(full, out var cachedThumb);
                var vm = new ReceivedFileViewModel
                {
                    Name = f.Name,
                    RelativePath = f.RelativePath,
                    Category = f.Category,
                    SizeText = FileOrganizer.FormatBytes(f.SizeBytes),
                    DateText = $"{f.LastModifiedUtc.ToLocalTime():MMM d, HH:mm}",
                    Badge = badge,
                    Thumbnail = cachedThumb
                };
                if (cachedThumb is null && f.Category == "Photos")
                {
                    toLoad.Add((vm, full));
                }
                return vm;
            })
            .ToList();
        ReceivedFilesListBox.ItemsSource = vms;
        ReceivedFilesGrid.ItemsSource = vms;

        if (toLoad.Count > 0)
        {
            _ = Task.Run(() =>
            {
                foreach (var (vm, full) in toLoad)
                {
                    var img = TryLoadPhotoThumbnail(full, "Photos");
                    if (img is not null)
                    {
                        _photoThumbCache[full] = img;
                        Dispatcher.BeginInvoke(() => vm.Thumbnail = img);
                    }
                }
            });
        }
    }

    private sealed record PairedDeviceDisplay(string DeviceId, string DeviceName, string BrandLabel, Uri ImageUri);

    private static (string BrandLabel, string FileName) ResolvePhoneAsset(string? deviceName)
    {
        var n = (deviceName ?? "").ToLowerInvariant();
        if (n.Contains("vivo") || n.Contains("iqoo") || n.StartsWith("v2") || n.StartsWith("i2"))
            return ("vivo", "vivo.png");
        if (n.Contains("samsung") || n.Contains("galaxy") || n.Contains("sm-"))
            return ("Samsung", "samsung.png");
        if (n.Contains("oppo") || n.Contains("cph"))
            return ("OPPO", "oppo.png");
        if (n.Contains("realme") || n.Contains("rmx"))
            return ("realme", "realme.png");
        if (n.Contains("poco"))
            return ("POCO", "poco.png");
        if (n.Contains("redmi") || n.Contains("xiaomi") || n.Contains("mi "))
            return ("Redmi", "redmi.png");
        if (n.Contains("oneplus"))
            return ("OnePlus", "oneplus.png");
        if (n.Contains("pixel"))
            return ("Pixel", "pixel.png");
        if (n.Contains("nothing"))
            return ("Nothing", "nothing.png");
        return ("Android", "generic.png");
    }

    private void RefreshDeviceList()
    {
        DevicesListBox.ItemsSource = null;
        var items = _deviceStore.ListDevices()
            .Select(d =>
            {
                var (brand, file) = ResolvePhoneAsset(d.DeviceName);
                return new PairedDeviceDisplay(
                    d.DeviceId,
                    d.DeviceName,
                    brand,
                    new Uri($"pack://application:,,,/Assets/Phones/{file}", UriKind.Absolute));
            })
            .ToList();
        DevicesListBox.ItemsSource = items;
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
        if (_sessionManager.GetSnapshot().State != SessionState.Authenticated) return;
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
                        System.Windows.Media.Imaging.BitmapImage? thumb = null;
                        try
                        {
                            using var tms = new MemoryStream(png);
                            thumb = new System.Windows.Media.Imaging.BitmapImage();
                            thumb.BeginInit();
                            thumb.CacheOption = System.Windows.Media.Imaging.BitmapCacheOption.OnLoad;
                            thumb.DecodePixelWidth = 220;
                            thumb.StreamSource = tms;
                            thumb.EndInit();
                            thumb.Freeze();
                        }
                        catch { thumb = null; }
                        RecordClipHistory(_deskClipHistory, $"[Image • {png.Length / 1024} KB PNG]", "Auto-Sync", thumb, hash);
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
                        RecordClipHistory(_deskClipHistory, text, "Auto-Sync");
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
        _extensionBridge.Stop();
        _clipboardTimer.Stop();
        _recTimer.Stop();
        _cursorOverlay.Close();
        _mirrorWindow?.Close();
        _cameraWindow?.Close();
        _audioPlayer.Dispose();
        _vcamBridge.Dispose();
        _gamepadBackend.Dispose();
        _phoneHttp.Dispose();
        _recordingIndicator?.Close();
        _bleServer.Dispose();
        _captureService.Dispose();
        _tray.Dispose();
        _mdns.Dispose();
        await _wsServer.DisposeAsync();
        _hostIdentity.Dispose();
    }
}
