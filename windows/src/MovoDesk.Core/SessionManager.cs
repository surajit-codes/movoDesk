using System.Security.Cryptography;
using System.Text.Json;
using MovoDesk.Protocol;

namespace MovoDesk.Core;

/// <summary>
/// Single authority for session state transitions, QR/SAS pairing, ECDSA P-256 auth,
/// monotonic per-connection control seq, single-active-session policy, and cleanup.
/// </summary>
public sealed class SessionManager
{
    public const long DefaultMaxUploadBytes = 10L * 1024 * 1024 * 1024; // 10 GB default LAN upload cap
    public long MaxUploadBytes { get; set; } = DefaultMaxUploadBytes;
    public const byte ScreenPreviewOpcode = 0x10;
    public static readonly TimeSpan UploadTokenTtl = TimeSpan.FromSeconds(120);
    public static readonly TimeSpan PairingWindowDuration = TimeSpan.FromSeconds(120);
    public static readonly TimeSpan UnauthTimeout = TimeSpan.FromSeconds(10);
    public static readonly TimeSpan ApprovalTimeout = TimeSpan.FromSeconds(30);
    public static readonly TimeSpan HeartbeatTimeout = TimeSpan.FromSeconds(3);

    private readonly object _lock = new();
    private readonly IHostIdentityProvider _hostIdentity;
    private readonly ITrustedDeviceStore _deviceStore;
    private readonly IEcdsaVerifier _verifier;
    private readonly InputStateTracker _inputTracker;
    private readonly IScreenCaptureService? _captureService;
    private readonly CaptureConsentPolicy _captureConsent;
    private readonly IClock _clock;
    private readonly PairingRateLimiter _rateLimiter;
    private readonly Func<string, bool>? _allowPreemptCallback;

    private readonly Dictionary<string, SessionContext> _sessions = [];
    private readonly Dictionary<string, PendingUploadToken> _uploadTokens = [];
    private CancellationTokenSource? _previewCts;
    private string? _activeAuthenticatedSessionId;
    private ActivePairingWindow? _pairingWindow;

    public event Action<SessionSnapshot>? SnapshotChanged;
    public event Action<PairingApprovalRequest>? PairingApprovalRequested;
    public event Action<string>? CursorStyleChanged;
    public event Action<string, string, long>? FileReceived;
    public event Action<byte[]>? MirrorFrameReceived;
    public event Action<byte[]>? CameraFrameReceived;
    public event Action<byte[]>? CameraAudioReceived;
    public event Action<bool, string, bool, bool, string?>? CameraStatusReceived;
    public event Action<bool, string, int, string>? PhoneStorageStatusReceived;
    public event Action<string, bool>? SettingsSyncReceived;

    public void NotifyMirrorFrame(byte[] jpegBytes) => MirrorFrameReceived?.Invoke(jpegBytes);
    public void NotifyCameraFrame(byte[] jpegBytes) => CameraFrameReceived?.Invoke(jpegBytes);
    public void NotifyCameraAudio(byte[] pcmBytes) => CameraAudioReceived?.Invoke(pcmBytes);

    public async Task DisconnectActiveSessionAsync(CancellationToken ct = default)
    {
        string? sid;
        lock (_lock) sid = _activeAuthenticatedSessionId;
        if (sid is null) return;
        await CleanupSessionAsync(sid, "HOST_DISCONNECTED", ct);
    }

    public async Task SendCommandToActiveSessionAsync(string type, object payload, CancellationToken ct = default)
    {
        SessionContext? ctx;
        lock (_lock)
        {
            if (_activeAuthenticatedSessionId is null || !_sessions.TryGetValue(_activeAuthenticatedSessionId, out ctx))
                return;
        }
        await SendEnvelopeAsync(ctx, type, null, payload, ct);
    }
    public event Action<string>? CaptureConsentNeeded;
    public event Action<string, string>? ScreenshotSaved;
    public event Action<string>? LaunchUrlRequested;
    public event Action<string>? ClipboardTextReceived;
    public event Action<byte[]>? ClipboardImageReceived;
    public Func<string, Task<ClipboardWriteResult>>? ClipboardTextWriter { get; set; }
    public Func<byte[], Task<ClipboardWriteResult>>? ClipboardImageWriter { get; set; }
    public IVirtualGamepadBackend? VirtualGamepadBackend { get; set; }

    public SessionManager(
        IHostIdentityProvider hostIdentity,
        ITrustedDeviceStore deviceStore,
        IEcdsaVerifier verifier,
        IInputInjector inputInjector,
        IClock? clock = null,
        Func<string, bool>? allowPreemptCallback = null,
        IScreenCaptureService? captureService = null,
        CaptureConsentPolicy? captureConsent = null)
    {
        _hostIdentity = hostIdentity;
        _deviceStore = deviceStore;
        _verifier = verifier;
        _inputTracker = new InputStateTracker(inputInjector);
        _captureService = captureService;
        _captureConsent = captureConsent ?? new CaptureConsentPolicy();
        _clock = clock ?? SystemClock.Instance;
        _rateLimiter = new PairingRateLimiter(_clock);
        _allowPreemptCallback = allowPreemptCallback;
    }

    public CaptureConsentPolicy CaptureConsent => _captureConsent;

    public InputStateTracker InputTracker => _inputTracker;

    public SessionSnapshot GetSnapshot()
    {
        lock (_lock)
        {
            ExpirePairingWindowIfNeeded_Locked();
            SessionContext? active = _activeAuthenticatedSessionId is not null &&
                                     _sessions.TryGetValue(_activeAuthenticatedSessionId, out var ctx)
                ? ctx
                : null;

            return new SessionSnapshot(
                ActiveSessionId: active?.SessionId,
                ActiveDeviceId: active?.DeviceId,
                ActiveDeviceName: active?.DeviceName,
                State: active?.State ?? SessionState.Closed,
                LastRttMs: active?.LastRttMs,
                PairingActive: _pairingWindow is not null,
                PairingExpiresAtUtc: _pairingWindow?.ExpiresAtUtc,
                PairingTokenBase64Url: _pairingWindow is { TokenConsumed: false } ? _pairingWindow.TokenBase64Url : null,
                IsRecording: _captureService?.IsRecording ?? false,
                ActiveRecordingPath: _captureService?.ActiveRecordingPath,
                IsPreviewActive: _previewCts is not null
            );
        }
    }

    public ActivePairingWindow StartPairingWindow()
    {
        ActivePairingWindow window;
        lock (_lock)
        {
            byte[] token = RandomNumberGenerator.GetBytes(16);
            window = new ActivePairingWindow(
                TokenBytes: token,
                TokenBase64Url: CryptoTranscripts.ToBase64Url(token),
                ExpiresAtUtc: _clock.UtcNow + PairingWindowDuration,
                TokenConsumed: false,
                FailuresInWindow: 0
            );
            _pairingWindow = window;
        }
        RaiseSnapshotChanged();
        return window;
    }

    public void StopPairingWindow()
    {
        lock (_lock)
        {
            _pairingWindow = null;
        }
        RaiseSnapshotChanged();
    }

    public string RegisterSession(string remoteIp, IConnectionSender sender)
    {
        string sessionId = Guid.NewGuid().ToString("N");
        lock (_lock)
        {
            _sessions[sessionId] = new SessionContext(sessionId, remoteIp, sender, _clock.UtcNow);
        }
        return sessionId;
    }

    public void MarkExternalSessionAuthenticated(string sessionId, string deviceId, string deviceName)
    {
        lock (_lock)
        {
            if (!_sessions.TryGetValue(sessionId, out var ctx))
            {
                return;
            }
            ctx.DeviceId = deviceId;
            ctx.DeviceName = deviceName;
            ctx.State = SessionState.Authenticated;
            ctx.LastSeenUtc = _clock.UtcNow;
        }
        RaiseSnapshotChanged();
    }

    public async Task HandleTextMessageAsync(string sessionId, string rawJson, CancellationToken ct)
    {
        ControlEnvelope env;
        try
        {
            env = ControlEnvelopeCodec.Decode(rawJson);
        }
        catch (Exception ex)
        {
            await SendErrorAsync(sessionId, "MALFORMED_FRAME", ex.Message, fatal: true, ct);
            await CleanupSessionAsync(sessionId, "MALFORMED_FRAME", ct);
            return;
        }

        SessionContext? ctx;
        lock (_lock)
        {
            if (!_sessions.TryGetValue(sessionId, out ctx))
            {
                return;
            }
            if (env.Sequence <= ctx.LastInboundControlSeq)
            {
                // Strictly monotonic per socket connection
                ctx = null;
            }
            else
            {
                ctx.LastInboundControlSeq = env.Sequence;
                ctx.LastSeenUtc = _clock.UtcNow;
            }
        }

        if (ctx is null)
        {
            await SendErrorAsync(sessionId, "MALFORMED_FRAME", "Control seq must be strictly increasing per connection.", fatal: true, ct);
            await CleanupSessionAsync(sessionId, "SEQ_REPLAY", ct);
            return;
        }

        switch (env.Type)
        {
            case "session.hello":
                await HandleHelloAsync(ctx, env, ct);
                break;
            case "pair.request":
                await HandleQrPairRequestAsync(ctx, env, ct);
                break;
            case "pair.sas_init":
                await HandleSasInitAsync(ctx, env, ct);
                break;
            case "pair.sas_confirm":
                await HandleSasConfirmAsync(ctx, env, ct);
                break;
            case "auth.response":
                await HandleAuthResponseAsync(ctx, env, ct);
                break;
            case "session.ping":
                await HandlePingAsync(ctx, env, ct);
                break;
            case "session.bye":
                await CleanupSessionAsync(sessionId, "CLIENT_BYE", ct);
                break;
            case "input.button":
                await HandleAuthenticatedControlInputAsync(ctx, () => DispatchJsonButton(ctx, env.Payload), ct);
                break;
            case "input.text":
                await HandleAuthenticatedControlInputAsync(ctx, () => DispatchJsonText(ctx, env.Payload), ct);
                break;
            case "input.key":
                await HandleAuthenticatedControlInputAsync(ctx, () => DispatchJsonKey(ctx, env.Payload), ct);
                break;
            case "media.action":
                await HandleAuthenticatedControlInputAsync(ctx, () => DispatchMediaAction(ctx, env.Payload), ct);
                break;
            case "media.launch_app":
                await HandleLaunchAppAsync(ctx, env, ct);
                break;
            case "media.launch_url":
                await HandleLaunchUrlAsync(ctx, env, ct);
                break;
            case "system.action":
                await HandleAuthenticatedControlInputAsync(ctx, () => DispatchSystemAction(ctx, env.Payload), ct);
                break;
            case "capture.screenshot":
                await HandleScreenshotAsync(ctx, env, ct);
                break;
            case "capture.record_start":
                await HandleRecordStartAsync(ctx, env, ct);
                break;
            case "capture.record_stop":
                await HandleRecordStopAsync(ctx, env, ct);
                break;
            case "capture.preview_start":
                await HandlePreviewStartAsync(ctx, env, ct);
                break;
            case "capture.preview_stop":
                await HandlePreviewStopAsync(ctx, env, ct);
                break;
            case "file.upload_init":
                await HandleFileUploadInitAsync(ctx, env, ct);
                break;
            case "files.browse_pc":
                await HandleBrowsePcAsync(ctx, env, ct);
                break;
            case "phone.storage.status":
                if (ctx.State == SessionState.Authenticated)
                {
                    bool granted = env.Payload.TryGetProperty("granted", out var gEl) && gEl.ValueKind == JsonValueKind.True;
                    string ip = env.Payload.TryGetProperty("ip", out var ipEl) ? (ipEl.GetString() ?? "") : "";
                    int port = env.Payload.TryGetProperty("port", out var pEl) && pEl.TryGetInt32(out int pVal) ? pVal : 0;
                    string tok = env.Payload.TryGetProperty("token", out var tEl) ? (tEl.GetString() ?? "") : "";
                    PhoneStorageStatusReceived?.Invoke(granted, ip, port, tok);
                }
                break;
            case "settings.sync":
                if (ctx.State == SessionState.Authenticated)
                {
                    string key = env.Payload.TryGetProperty("key", out var kEl) ? (kEl.GetString() ?? "") : "";
                    bool val = env.Payload.TryGetProperty("value", out var vEl) && vEl.ValueKind == JsonValueKind.True;
                    if (!string.IsNullOrEmpty(key))
                    {
                        switch (key)
                        {
                            case "clipboardSync": CaptureConsent.AllowClipboardSync = val; break;
                            case "autoOpenLinks": CaptureConsent.AllowAutoOpenLinks = val; break;
                            case "screenshot": CaptureConsent.AllowScreenshotCapture = val; break;
                            case "recording": CaptureConsent.AllowScreenRecording = val; break;
                            case "preview": CaptureConsent.AllowScreenPreview = val; break;
                            case "fileBrowsing": CaptureConsent.AllowFileBrowsing = val; break;
                        }
                        SettingsSyncReceived?.Invoke(key, val);
                    }
                }
                break;
            case "camera.status":
                if (ctx.State == SessionState.Authenticated)
                {
                    bool active = env.Payload.TryGetProperty("active", out var aEl) && aEl.ValueKind == JsonValueKind.True;
                    string lens = env.Payload.TryGetProperty("lens", out var lEl) ? (lEl.GetString() ?? "back") : "back";
                    bool torch = env.Payload.TryGetProperty("torchOn", out var torEl) && torEl.ValueKind == JsonValueKind.True;
                    bool muted = env.Payload.TryGetProperty("micMuted", out var mEl) && mEl.ValueKind == JsonValueKind.True;
                    string? err = env.Payload.TryGetProperty("error", out var eEl) && eEl.ValueKind == JsonValueKind.String ? eEl.GetString() : null;
                    CameraStatusReceived?.Invoke(active, lens, torch, muted, err);
                }
                break;
            case "clipboard.text":
                await HandleClipboardTextAsync(ctx, env, ct);
                break;
            case "clipboard.image_init":
                await HandleClipboardImageInitAsync(ctx, env, ct);
                break;
            case "session.cursor_style":
                if (ctx.State == SessionState.Authenticated &&
                    env.Payload.TryGetProperty("style", out var styleEl) &&
                    styleEl.ValueKind == JsonValueKind.String)
                {
                    string style = (styleEl.GetString() ?? "system").ToLowerInvariant();
                    if (style is "system" or "aero" or "crosshair" or "dot")
                    {
                        CursorStyleChanged?.Invoke(style);
                    }
                }
                break;
            default:
                if (ctx.State != SessionState.Authenticated)
                {
                    await SendErrorAsync(sessionId, "UNAUTHENTICATED", $"Message '{env.Type}' requires authentication.", fatal: true, ct);
                    await CleanupSessionAsync(sessionId, "UNAUTHENTICATED", ct);
                }
                else
                {
                    await SendErrorAsync(sessionId, "CAPABILITY_UNSUPPORTED", $"Message '{env.Type}' is not supported.", fatal: false, ct);
                }
                break;
        }
    }

    public async Task HandleBinaryFrameAsync(string sessionId, ReadOnlyMemory<byte> frameBytes, CancellationToken ct)
    {
        SessionContext? ctx;
        lock (_lock)
        {
            if (!_sessions.TryGetValue(sessionId, out ctx))
            {
                return;
            }
        }

        if (ctx.State != SessionState.Authenticated)
        {
            await SendErrorAsync(sessionId, "UNAUTHENTICATED", "Binary input frames require an authenticated session.", fatal: true, ct);
            await CleanupSessionAsync(sessionId, "UNAUTHENTICATED", ct);
            return;
        }

        BinaryFrame frame;
        try
        {
            frame = BinaryFrameCodec.Decode(frameBytes.Span);
        }
        catch (FormatException ex)
        {
            bool fatal;
            lock (_lock)
            {
                var now = _clock.UtcNow;
                ctx.MalformedBinaryTimestamps.RemoveAll(t => now - t > TimeSpan.FromSeconds(5));
                ctx.MalformedBinaryTimestamps.Add(now);
                fatal = ctx.MalformedBinaryTimestamps.Count >= 10;
            }
            await SendErrorAsync(sessionId, "MALFORMED_FRAME", ex.Message, fatal, ct);
            if (fatal)
            {
                await CleanupSessionAsync(sessionId, "MALFORMED_FLOOD", ct);
            }
            return;
        }

        ReplayCheckResult replayResult;
        lock (_lock)
        {
            replayResult = ctx.BinaryReplayWindow.CheckAndRecord(frame.Sequence);
            ctx.LastSeenUtc = _clock.UtcNow;
        }

        if (replayResult != ReplayCheckResult.Accept)
        {
            return; // Silently drop duplicate/stale frames per PROTOCOL.md §4.4
        }

        InputResult result = frame switch
        {
            PointerDeltaFrame p => _inputTracker.MovePointerRelative(sessionId, p.Dx, p.Dy),
            ScrollDeltaFrame s => _inputTracker.Scroll(sessionId, s.ScrollX, s.ScrollY),
            ButtonEventFrame b => _inputTracker.MouseButton(sessionId, b.Button, b.Action),
            GamepadStateFrame g => VirtualGamepadBackend is not null
                ? VirtualGamepadBackend.SubmitState(sessionId, g)
                : InputResult.Failed("VIGEM_UNAVAILABLE", "Analog Xbox 360 backend is not enabled on this host."),
            _ => InputResult.Failed("CAPABILITY_UNSUPPORTED", "Unsupported binary frame.")
        };

        if (!result.Succeeded && result.ErrorCode is not null)
        {
            await SendErrorAsync(sessionId, result.ErrorCode, result.Message ?? result.ErrorCode, fatal: false, ct);
        }
    }

    public async Task ApprovePendingPairingAsync(string sessionId, CancellationToken ct)
    {
        SessionContext? ctx;
        PairedDevice? saved = null;

        lock (_lock)
        {
            if (!_sessions.TryGetValue(sessionId, out ctx) ||
                ctx.State != SessionState.PairingPending ||
                ctx.PendingPublicKeySpki is null ||
                ctx.DeviceId is null ||
                ctx.DeviceName is null)
            {
                return;
            }

            if (ctx.PendingSasMode && !ctx.ClientSasConfirmed)
            {
                return;
            }

            saved = new PairedDevice(
                DeviceId: ctx.DeviceId,
                DeviceName: ctx.DeviceName,
                PublicKeySpkiBase64Url: CryptoTranscripts.ToBase64Url(ctx.PendingPublicKeySpki),
                PairedAtUtc: _clock.UtcNow
            );
            _deviceStore.SaveDevice(saved);
            ctx.PendingPublicKeySpki = null;
            ctx.PendingSasMode = false;
            ctx.ClientSasConfirmed = false;
            ctx.State = SessionState.HelloExchanged;
            _pairingWindow = null;
        }

        await SendEnvelopeAsync(ctx, "pair.complete", null, new
        {
            hostId = _hostIdentity.HostId,
            deviceId = saved.DeviceId,
            pairedAtUtc = saved.PairedAtUtc.ToUnixTimeMilliseconds()
        }, ct);

        await IssueAuthChallengeAsync(ctx, ct);
        RaiseSnapshotChanged();
    }

    public async Task RejectPendingPairingAsync(string sessionId, CancellationToken ct)
    {
        await SendErrorAsync(sessionId, "PAIR_TOKEN_INVALID", "Pairing rejected by host user.", fatal: true, ct);
        await CleanupSessionAsync(sessionId, "PAIR_REJECTED", ct);
    }

    public async Task RevokeDeviceAsync(string deviceId, CancellationToken ct)
    {
        _deviceStore.RemoveDevice(deviceId);
        List<string> toClose;
        lock (_lock)
        {
            toClose = _sessions.Values
                .Where(s => string.Equals(s.DeviceId, deviceId, StringComparison.Ordinal))
                .Select(s => s.SessionId)
                .ToList();
        }
        foreach (string sid in toClose)
        {
            await SendErrorAsync(sid, "AUTH_FAILED", "Device trust revoked by host.", fatal: true, ct);
            await CleanupSessionAsync(sid, "DEVICE_REVOKED", ct);
        }
        RaiseSnapshotChanged();
    }

    public async Task CleanupSessionAsync(string sessionId, string reason, CancellationToken ct)
    {
        SessionContext? removed;
        bool wasActive = false;
        lock (_lock)
        {
            if (!_sessions.Remove(sessionId, out removed))
            {
                return;
            }
            removed.State = SessionState.Closed;
            if (_activeAuthenticatedSessionId == sessionId)
            {
                _activeAuthenticatedSessionId = null;
                wasActive = true;
            }
        }

        if (wasActive)
        {
            _inputTracker.ReleaseAll(sessionId);
            VirtualGamepadBackend?.ReleaseSession(sessionId);
            StopPreviewInternal();
            if (_captureService is { IsRecording: true })
            {
                _captureService.StopRecording();
            }
            lock (_lock)
            {
                foreach (var kv in _uploadTokens.Where(kv => kv.Value.SessionId == sessionId).ToList())
                {
                    _uploadTokens.Remove(kv.Key);
                }
            }
        }

        try
        {
            await removed.Sender.CloseAsync(reason, ct);
        }
        catch
        {
            // Ignore socket close errors during teardown.
        }
        RaiseSnapshotChanged();
    }

    private async Task HandleHelloAsync(SessionContext ctx, ControlEnvelope env, CancellationToken ct)
    {
        int major = env.Payload.TryGetProperty("major", out var majEl) ? majEl.GetInt32() : ProtocolConstants.MajorVersion;
        if (major != ProtocolConstants.MajorVersion)
        {
            await SendErrorAsync(ctx.SessionId, "UNSUPPORTED_VERSION", $"Host supports v{ProtocolConstants.MajorVersion}.", fatal: true, ct);
            await CleanupSessionAsync(ctx.SessionId, "UNSUPPORTED_VERSION", ct);
            return;
        }

        string deviceId = env.Payload.TryGetProperty("deviceId", out var devEl) ? devEl.GetString() ?? "" : "";
        string deviceName = env.Payload.TryGetProperty("deviceName", out var nameEl) ? nameEl.GetString() ?? "Android Device" : "Android Device";
        if (string.IsNullOrWhiteSpace(deviceId))
        {
            await SendErrorAsync(ctx.SessionId, "MALFORMED_FRAME", "session.hello requires deviceId.", fatal: true, ct);
            await CleanupSessionAsync(ctx.SessionId, "MALFORMED_FRAME", ct);
            return;
        }

        lock (_lock)
        {
            ctx.DeviceId = deviceId;
            ctx.DeviceName = deviceName;
            ctx.State = SessionState.HelloExchanged;
        }

        var caps = new List<string> { "trackpad", "keyboard_unicode", "keyboard_keys", "media_controls", "binary_fast_path" };
        if (_captureService is not null && _captureConsent.AllowScreenshotCapture)
        {
            caps.Add("screenshot_capture");
        }
        if (_captureService is not null && _captureConsent.AllowScreenRecording)
        {
            caps.Add("screen_recording");
        }
        if (_captureService is not null && _captureConsent.AllowScreenPreview)
        {
            caps.Add("screen_preview");
        }
        caps.Add("file_transfer");

        await SendEnvelopeAsync(ctx, "session.hello_ack", env.Id, new
        {
            hostId = _hostIdentity.HostId,
            major = ProtocolConstants.MajorVersion,
            minor = ProtocolConstants.MinorVersion,
            maxJsonFrameBytes = ProtocolConstants.MaxJsonFrameBytes,
            pointerScale = ProtocolConstants.DefaultPointerScale,
            capabilities = caps
        }, ct);

        if (_deviceStore.FindDevice(deviceId) is not null)
        {
            await IssueAuthChallengeAsync(ctx, ct);
        }
    }

    private async Task HandleQrPairRequestAsync(SessionContext ctx, ControlEnvelope env, CancellationToken ct)
    {
        if (!TryGetRequiredString(env.Payload, "publicKeySpki", out string spkiB64) ||
            !TryGetRequiredString(env.Payload, "pairToken", out string tokenB64))
        {
            await FailPairingAsync(ctx, "MALFORMED_FRAME", "pair.request missing publicKeySpki or pairToken.", ct);
            return;
        }

        string deviceName = env.Payload.TryGetProperty("deviceName", out var nameEl)
            ? nameEl.GetString() ?? ctx.DeviceName ?? "Android Device"
            : ctx.DeviceName ?? "Android Device";

        byte[] suppliedToken;
        byte[] pubKeySpki;
        try
        {
            suppliedToken = CryptoTranscripts.FromBase64Url(tokenB64);
            pubKeySpki = CryptoTranscripts.FromBase64Url(spkiB64);
        }
        catch (FormatException)
        {
            await FailPairingAsync(ctx, "PAIR_TOKEN_INVALID", "Invalid Base64url encoding in pair.request.", ct);
            return;
        }

        int retryAfterSeconds = 0;
        lock (_lock)
        {
            ExpirePairingWindowIfNeeded_Locked();
            if (_rateLimiter.IsIpBlocked(ctx.RemoteIp))
            {
                retryAfterSeconds = _rateLimiter.GetRemainingCooldownSeconds(ctx.RemoteIp);
                goto RateLimited;
            }

            if (_pairingWindow is null)
            {
                // Pairing mode is simply OFF — inform cleanly without burning the failed-token rate limit.
                goto PairingClosed;
            }

            if (_pairingWindow.TokenConsumed ||
                !CryptographicOperations.FixedTimeEquals(_pairingWindow.TokenBytes, suppliedToken))
            {
                RecordPairingFailure_Locked(ctx.RemoteIp);
                goto TokenInvalid;
            }

            _pairingWindow = _pairingWindow with { TokenConsumed = true };
            ctx.DeviceName = deviceName;
            ctx.PendingPublicKeySpki = pubKeySpki;
            ctx.PendingSasMode = false;
            ctx.State = SessionState.PairingPending;
            RaiseSnapshotChanged();
            PairingApprovalRequested?.Invoke(new PairingApprovalRequest(
                ctx.SessionId, ctx.DeviceId ?? "unknown", deviceName, "QR", null, ctx.RemoteIp));
            return;
        }

    RateLimited:
        await SendErrorAsync(ctx.SessionId, "RATE_LIMITED", $"Too many failed pairing attempts from this IP. Try again in ~{retryAfterSeconds}s or restart Pairing Mode on Windows.", fatal: true, ct);
        await CleanupSessionAsync(ctx.SessionId, "RATE_LIMITED", ct);
        return;

    PairingClosed:
        await SendErrorAsync(ctx.SessionId, "PAIRING_CLOSED", "Pairing mode is turned off on Windows. Click 'Start Pairing Mode' on your PC first.", fatal: true, ct);
        await CleanupSessionAsync(ctx.SessionId, "PAIRING_CLOSED", ct);
        return;

    TokenInvalid:
        await SendErrorAsync(ctx.SessionId, "PAIR_TOKEN_INVALID", "Pairing token is invalid, expired, or already used.", fatal: true, ct);
        await CleanupSessionAsync(ctx.SessionId, "PAIR_TOKEN_INVALID", ct);
    }

    private async Task HandleSasInitAsync(SessionContext ctx, ControlEnvelope env, CancellationToken ct)
    {
        if (!TryGetRequiredString(env.Payload, "publicKeySpki", out string spkiB64) ||
            !TryGetRequiredString(env.Payload, "clientNonce", out string clientNonceB64))
        {
            await FailPairingAsync(ctx, "MALFORMED_FRAME", "pair.sas_init missing publicKeySpki or clientNonce.", ct);
            return;
        }

        string deviceName = env.Payload.TryGetProperty("deviceName", out var nameEl)
            ? nameEl.GetString() ?? ctx.DeviceName ?? "Android Device"
            : ctx.DeviceName ?? "Android Device";

        byte[] clientNonce;
        byte[] pubKeySpki;
        try
        {
            clientNonce = CryptoTranscripts.FromBase64Url(clientNonceB64);
            pubKeySpki = CryptoTranscripts.FromBase64Url(spkiB64);
        }
        catch (FormatException)
        {
            await FailPairingAsync(ctx, "MALFORMED_FRAME", "Invalid Base64url in pair.sas_init.", ct);
            return;
        }

        if (clientNonce.Length != 32)
        {
            await FailPairingAsync(ctx, "MALFORMED_FRAME", "clientNonce must be 32 bytes.", ct);
            return;
        }

        byte[] hostNonce = RandomNumberGenerator.GetBytes(32);
        string sasCode;
        int retryAfterSeconds = 0;

        lock (_lock)
        {
            ExpirePairingWindowIfNeeded_Locked();
            if (_rateLimiter.IsIpBlocked(ctx.RemoteIp))
            {
                retryAfterSeconds = _rateLimiter.GetRemainingCooldownSeconds(ctx.RemoteIp);
                goto RateLimited;
            }
            if (_pairingWindow is null)
            {
                // Pairing mode is OFF — inform the user without burning the 3/IP/60s attack limiter.
                goto PairingClosed;
            }

            sasCode = CryptoTranscripts.ComputeSasCode(
                _hostIdentity.CertificateSha256,
                _hostIdentity.HostId,
                ctx.DeviceId ?? "",
                pubKeySpki,
                clientNonce,
                hostNonce);

            ctx.DeviceName = deviceName;
            ctx.PendingPublicKeySpki = pubKeySpki;
            ctx.PendingSasMode = true;
            ctx.PendingSasCode = sasCode;
            ctx.ClientSasConfirmed = false;
            ctx.State = SessionState.PairingPending;
        }

        await SendEnvelopeAsync(ctx, "pair.sas_challenge", env.Id, new
        {
            hostId = _hostIdentity.HostId,
            hostTlsCertSha256 = _hostIdentity.CertificateSha256Base64Url,
            hostNonce = CryptoTranscripts.ToBase64Url(hostNonce)
        }, ct);

        PairingApprovalRequested?.Invoke(new PairingApprovalRequest(
            ctx.SessionId, ctx.DeviceId ?? "unknown", deviceName, "SAS", sasCode, ctx.RemoteIp));
        return;

    RateLimited:
        await SendErrorAsync(ctx.SessionId, "RATE_LIMITED", $"Too many failed pairing attempts from this IP. Try again in ~{retryAfterSeconds}s or restart Pairing Mode on Windows.", fatal: true, ct);
        await CleanupSessionAsync(ctx.SessionId, "RATE_LIMITED", ct);
        return;

    PairingClosed:
        await SendErrorAsync(ctx.SessionId, "PAIRING_CLOSED", "Pairing mode is turned off on Windows. Click 'Start Pairing Mode' on your PC first.", fatal: true, ct);
        await CleanupSessionAsync(ctx.SessionId, "PAIRING_CLOSED", ct);
    }

    private Task HandleSasConfirmAsync(SessionContext ctx, ControlEnvelope env, CancellationToken ct)
    {
        lock (_lock)
        {
            if (ctx.State == SessionState.PairingPending && ctx.PendingSasMode)
            {
                ctx.ClientSasConfirmed = true;
            }
        }
        return Task.CompletedTask;
    }

    private async Task IssueAuthChallengeAsync(SessionContext ctx, CancellationToken ct)
    {
        byte[] nonce = RandomNumberGenerator.GetBytes(32);
        lock (_lock)
        {
            ctx.ActiveChallengeNonce = nonce;
            ctx.State = SessionState.AuthChallenge;
        }
        await SendEnvelopeAsync(ctx, "auth.challenge", null, new
        {
            nonce = CryptoTranscripts.ToBase64Url(nonce),
            hostId = _hostIdentity.HostId
        }, ct);
    }

    private async Task HandleAuthResponseAsync(SessionContext ctx, ControlEnvelope env, CancellationToken ct)
    {
        if (!TryGetRequiredString(env.Payload, "signature", out string sigB64))
        {
            await SendErrorAsync(ctx.SessionId, "AUTH_FAILED", "auth.response missing signature.", fatal: true, ct);
            await CleanupSessionAsync(ctx.SessionId, "AUTH_FAILED", ct);
            return;
        }

        byte[] signature;
        try
        {
            signature = CryptoTranscripts.FromBase64Url(sigB64);
        }
        catch (FormatException)
        {
            await SendErrorAsync(ctx.SessionId, "AUTH_FAILED", "Invalid Base64url signature.", fatal: true, ct);
            await CleanupSessionAsync(ctx.SessionId, "AUTH_FAILED", ct);
            return;
        }

        byte[]? nonce;
        string? deviceId;
        lock (_lock)
        {
            nonce = ctx.ActiveChallengeNonce;
            deviceId = ctx.DeviceId;
            ctx.ActiveChallengeNonce = null;
        }

        if (nonce is null || deviceId is null)
        {
            await SendErrorAsync(ctx.SessionId, "AUTH_FAILED", "No active auth challenge.", fatal: true, ct);
            await CleanupSessionAsync(ctx.SessionId, "AUTH_FAILED", ct);
            return;
        }

        PairedDevice? device = _deviceStore.FindDevice(deviceId);
        if (device is null)
        {
            await SendErrorAsync(ctx.SessionId, "AUTH_FAILED", "Unknown or revoked device.", fatal: true, ct);
            await CleanupSessionAsync(ctx.SessionId, "AUTH_FAILED", ct);
            return;
        }

        byte[] spki = CryptoTranscripts.FromBase64Url(device.PublicKeySpkiBase64Url);
        byte[] transcript = CryptoTranscripts.BuildAuthTranscript(nonce, _hostIdentity.HostId, deviceId);
        if (!_verifier.VerifyP1363(spki, transcript, signature))
        {
            await SendErrorAsync(ctx.SessionId, "AUTH_FAILED", "Invalid ECDSA P-256 signature.", fatal: true, ct);
            await CleanupSessionAsync(ctx.SessionId, "AUTH_FAILED", ct);
            return;
        }

        string? preemptedSessionId = null;
        lock (_lock)
        {
            if (_activeAuthenticatedSessionId is not null && _activeAuthenticatedSessionId != ctx.SessionId)
            {
                bool allow = _allowPreemptCallback?.Invoke(deviceId) ?? false;
                if (!allow)
                {
                    goto SessionBusy;
                }
                preemptedSessionId = _activeAuthenticatedSessionId;
            }
            _activeAuthenticatedSessionId = ctx.SessionId;
            ctx.State = SessionState.Authenticated;
            ctx.DeviceName = device.DeviceName;
        }

        if (preemptedSessionId is not null)
        {
            await SendErrorAsync(preemptedSessionId, "SESSION_BUSY", "Preempted by newly authenticated session.", fatal: true, ct);
            await CleanupSessionAsync(preemptedSessionId, "PREEMPTED", ct);
        }

        await SendEnvelopeAsync(ctx, "auth.ok", env.Id, new
        {
            hostId = _hostIdentity.HostId,
            deviceId = device.DeviceId
        }, ct);
        RaiseSnapshotChanged();
        return;

    SessionBusy:
        await SendErrorAsync(ctx.SessionId, "SESSION_BUSY", "Another paired device currently owns the active control session.", fatal: true, ct);
        await CleanupSessionAsync(ctx.SessionId, "SESSION_BUSY", ct);
    }

    private async Task HandlePingAsync(SessionContext ctx, ControlEnvelope env, CancellationToken ct)
    {
        if (env.Payload.TryGetProperty("lastRttMs", out var rttEl) && rttEl.TryGetInt64(out long rtt))
        {
            lock (_lock)
            {
                ctx.LastRttMs = rtt;
            }
            RaiseSnapshotChanged();
        }

        await SendEnvelopeAsync(ctx, "session.pong", env.Id, new
        {
            echoTs = env.TimestampMs
        }, ct);
    }

    private async Task FailPairingAsync(SessionContext ctx, string code, string message, CancellationToken ct)
    {
        lock (_lock)
        {
            RecordPairingFailure_Locked(ctx.RemoteIp);
        }
        await SendErrorAsync(ctx.SessionId, code, message, fatal: true, ct);
        await CleanupSessionAsync(ctx.SessionId, code, ct);
    }

    private void RecordPairingFailure_Locked(string remoteIp)
    {
        _rateLimiter.RecordFailure(remoteIp);
        if (_pairingWindow is null) return;

        int failures = _pairingWindow.FailuresInWindow + 1;
        if (failures >= PairingRateLimiter.MaxFailuresPerPairingWindow)
        {
            _pairingWindow = null;
        }
        else
        {
            _pairingWindow = _pairingWindow with { FailuresInWindow = failures };
        }
    }

    private void ExpirePairingWindowIfNeeded_Locked()
    {
        if (_pairingWindow is not null && _clock.UtcNow >= _pairingWindow.ExpiresAtUtc)
        {
            _pairingWindow = null;
        }
    }

    private Task SendErrorAsync(string sessionId, string code, string message, bool fatal, CancellationToken ct)
    {
        SessionContext? ctx;
        lock (_lock)
        {
            if (!_sessions.TryGetValue(sessionId, out ctx))
            {
                return Task.CompletedTask;
            }
        }
        return SendEnvelopeAsync(ctx, "error", null, new { code, message, fatal }, ct);
    }

    private async Task SendEnvelopeAsync(SessionContext ctx, string type, string? id, object payloadObj, CancellationToken ct)
    {
        uint seq;
        lock (_lock)
        {
            seq = ++ctx.LastOutboundControlSeq;
        }
        var payloadElement = JsonSerializer.SerializeToElement(payloadObj);
        var env = new ControlEnvelope(
            Version: ProtocolConstants.MajorVersion,
            Type: type,
            Id: id,
            Sequence: seq,
            TimestampMs: _clock.UtcNow.ToUnixTimeMilliseconds(),
            Payload: payloadElement
        );
        await ctx.Sender.SendTextAsync(ControlEnvelopeCodec.Encode(env), ct);
    }

    private async Task HandleAuthenticatedControlInputAsync(SessionContext ctx, Func<InputResult> dispatch, CancellationToken ct)
    {
        if (ctx.State != SessionState.Authenticated)
        {
            await SendErrorAsync(ctx.SessionId, "UNAUTHENTICATED", "Input commands require an authenticated session.", fatal: true, ct);
            await CleanupSessionAsync(ctx.SessionId, "UNAUTHENTICATED", ct);
            return;
        }

        InputResult result = dispatch();
        if (!result.Succeeded && result.ErrorCode is not null)
        {
            await SendErrorAsync(ctx.SessionId, result.ErrorCode, result.Message ?? result.ErrorCode, fatal: false, ct);
        }
    }

    private InputResult DispatchJsonButton(SessionContext ctx, JsonElement payload)
    {
        string btnStr = payload.TryGetProperty("button", out var b) ? b.GetString() ?? "" : "";
        string actStr = payload.TryGetProperty("action", out var a) ? a.GetString() ?? "" : "";
        if (!Enum.TryParse<MouseButtonCode>(btnStr, ignoreCase: true, out var btn) ||
            !Enum.TryParse<MouseButtonAction>(actStr, ignoreCase: true, out var act))
        {
            return InputResult.Failed("MALFORMED_FRAME", "Invalid input.button payload.");
        }
        return _inputTracker.MouseButton(ctx.SessionId, btn, act);
    }

    private InputResult DispatchJsonText(SessionContext ctx, JsonElement payload)
    {
        if (!TryGetRequiredString(payload, "text", out string text))
        {
            return InputResult.Failed("MALFORMED_FRAME", "input.text requires non-empty text.");
        }
        return _inputTracker.TypeUnicodeText(ctx.SessionId, text);
    }

    private InputResult DispatchJsonKey(SessionContext ctx, JsonElement payload)
    {
        string keyStr = payload.TryGetProperty("key", out var k) ? k.GetString() ?? "" : "";
        string actStr = payload.TryGetProperty("action", out var a) ? a.GetString() ?? "press" : "press";
        int modInt = payload.TryGetProperty("modifiers", out var m) && m.TryGetInt32(out int mv) ? mv : 0;
        if (!Enum.TryParse<CanonicalKey>(keyStr, ignoreCase: true, out var key) ||
            !Enum.TryParse<KeyAction>(actStr, ignoreCase: true, out var action))
        {
            return InputResult.Failed("MALFORMED_FRAME", "Invalid input.key payload.");
        }
        return _inputTracker.KeyEvent(ctx.SessionId, key, action, (ModifierMask)modInt);
    }

    private InputResult DispatchMediaAction(SessionContext ctx, JsonElement payload)
    {
        string actStr = (payload.TryGetProperty("action", out var a) ? a.GetString() ?? "" : "").Replace("_", "");
        if (!Enum.TryParse<MediaAction>(actStr, ignoreCase: true, out var action))
        {
            return InputResult.Failed("MALFORMED_FRAME", "Invalid media.action payload.");
        }
        return _inputTracker.Media(ctx.SessionId, action);
    }

    private InputResult DispatchSystemAction(SessionContext ctx, JsonElement payload)
    {
        string actStr = (payload.TryGetProperty("action", out var a) ? a.GetString() ?? "" : "").Replace("_", "");
        if (!Enum.TryParse<SystemAction>(actStr, ignoreCase: true, out var action))
        {
            return InputResult.Failed("CAPABILITY_UNSUPPORTED", "Unsupported system.action.");
        }
        return _inputTracker.System(ctx.SessionId, action);
    }

    private async Task HandleScreenshotAsync(SessionContext ctx, ControlEnvelope env, CancellationToken ct)
    {
        if (ctx.State != SessionState.Authenticated)
        {
            await SendErrorAsync(ctx.SessionId, "UNAUTHENTICATED", "Screenshot capture requires authentication.", fatal: true, ct);
            await CleanupSessionAsync(ctx.SessionId, "UNAUTHENTICATED", ct);
            return;
        }
        if (_captureService is null || !_captureConsent.AllowScreenshotCapture)
        {
            CaptureConsentNeeded?.Invoke("screenshot");
            await SendErrorAsync(ctx.SessionId, "CAPABILITY_UNSUPPORTED", "Enable Screenshot permission on your Windows MovoDesk app (Consent & Diagnostics).", fatal: false, ct);
            return;
        }

        var result = _captureService.CaptureScreenshot();
        if (!result.Succeeded)
        {
            await SendErrorAsync(ctx.SessionId, result.ErrorCode ?? "CAPTURE_FAILED", result.Message ?? "Screenshot failed.", fatal: false, ct);
            return;
        }

        ScreenshotSaved?.Invoke(result.FileName ?? "screenshot.png", result.Directory ?? "");
        await SendEnvelopeAsync(ctx, "capture.screenshot_ack", env.Id, new
        {
            saved = true,
            fileName = result.FileName,
            directory = result.Directory,
            bytes = result.Bytes
        }, ct);
    }

    private async Task HandleRecordStartAsync(SessionContext ctx, ControlEnvelope env, CancellationToken ct)
    {
        if (ctx.State != SessionState.Authenticated)
        {
            await SendErrorAsync(ctx.SessionId, "UNAUTHENTICATED", "Screen recording requires authentication.", fatal: true, ct);
            await CleanupSessionAsync(ctx.SessionId, "UNAUTHENTICATED", ct);
            return;
        }
        if (_captureService is null || !_captureConsent.AllowScreenRecording)
        {
            CaptureConsentNeeded?.Invoke("recording");
            await SendErrorAsync(ctx.SessionId, "CAPABILITY_UNSUPPORTED", "Enable Screen Recording permission on your Windows MovoDesk app (Consent & Diagnostics).", fatal: false, ct);
            return;
        }

        var result = _captureService.StartRecording();
        if (!result.Succeeded)
        {
            await SendErrorAsync(ctx.SessionId, result.ErrorCode ?? "RECORD_FAILED", result.Message ?? "Unable to start recording.", fatal: false, ct);
            return;
        }

        await SendEnvelopeAsync(ctx, "capture.record_state", env.Id, new
        {
            recording = result.IsRecording,
            frameCount = result.FrameCount,
            outputPath = result.OutputPath
        }, ct);
        RaiseSnapshotChanged();
    }

    private async Task HandleRecordStopAsync(SessionContext ctx, ControlEnvelope env, CancellationToken ct)
    {
        if (ctx.State != SessionState.Authenticated)
        {
            await SendErrorAsync(ctx.SessionId, "UNAUTHENTICATED", "Screen recording requires authentication.", fatal: true, ct);
            await CleanupSessionAsync(ctx.SessionId, "UNAUTHENTICATED", ct);
            return;
        }
        if (_captureService is null)
        {
            await SendErrorAsync(ctx.SessionId, "CAPABILITY_UNSUPPORTED", "Screen recording service unavailable.", fatal: false, ct);
            return;
        }

        var result = _captureService.StopRecording();
        await SendEnvelopeAsync(ctx, "capture.record_state", env.Id, new
        {
            recording = result.IsRecording,
            frameCount = result.FrameCount,
            outputPath = result.OutputPath
        }, ct);
        RaiseSnapshotChanged();
    }

    public void StopPreview()
    {
        StopPreviewInternal();
        RaiseSnapshotChanged();
    }

    private void StopPreviewInternal()
    {
        CancellationTokenSource? cts;
        lock (_lock)
        {
            cts = _previewCts;
            _previewCts = null;
        }
        if (cts is not null)
        {
            cts.Cancel();
            cts.Dispose();
        }
    }

    public bool ConsumeUploadToken(string token, out string sanitizedFileName, out long maxBytes)
    {
        lock (_lock)
        {
            DateTimeOffset now = _clock.UtcNow;
            foreach (var expired in _uploadTokens.Where(kv => now >= kv.Value.ExpiresAtUtc).Select(kv => kv.Key).ToList())
            {
                _uploadTokens.Remove(expired);
            }

            if (_uploadTokens.Remove(token, out var entry) &&
                _activeAuthenticatedSessionId == entry.SessionId)
            {
                sanitizedFileName = entry.SanitizedFileName;
                maxBytes = entry.MaxBytes;
                return true;
            }
        }
        sanitizedFileName = "";
        maxBytes = 0;
        return false;
    }

    private string? _activeBrowseToken;
    private string? _activeBrowseSessionId;
    private DateTimeOffset _activeBrowseExpiryUtc;

    public string IssueBrowseToken(string sessionId)
    {
        lock (_lock)
        {
            if (_activeBrowseToken is not null &&
                _activeBrowseSessionId == sessionId &&
                _clock.UtcNow < _activeBrowseExpiryUtc)
            {
                return _activeBrowseToken;
            }
            _activeBrowseToken = CryptoTranscripts.ToBase64Url(RandomNumberGenerator.GetBytes(24));
            _activeBrowseSessionId = sessionId;
            _activeBrowseExpiryUtc = _clock.UtcNow.AddMinutes(30);
            return _activeBrowseToken;
        }
    }

    public bool ValidateBrowseToken(string token)
    {
        if (string.IsNullOrWhiteSpace(token)) return false;
        lock (_lock)
        {
            return _activeBrowseToken is not null &&
                   _activeAuthenticatedSessionId == _activeBrowseSessionId &&
                   _clock.UtcNow < _activeBrowseExpiryUtc &&
                   string.Equals(_activeBrowseToken, token, StringComparison.Ordinal);
        }
    }

    private async Task HandleBrowsePcAsync(SessionContext ctx, ControlEnvelope env, CancellationToken ct)
    {
        if (ctx.State != SessionState.Authenticated)
        {
            await SendErrorAsync(ctx.SessionId, "UNAUTHENTICATED", "File browsing requires authentication.", fatal: true, ct);
            await CleanupSessionAsync(ctx.SessionId, "UNAUTHENTICATED", ct);
            return;
        }
        if (!CaptureConsent.AllowFileBrowsing)
        {
            await SendErrorAsync(ctx.SessionId, "CAPABILITY_UNSUPPORTED", "File browsing is turned off on Windows.", fatal: false, ct);
            return;
        }
        string root = env.Payload.TryGetProperty("root", out var rEl) ? rEl.GetString() ?? "Downloads" : "Downloads";
        string path = env.Payload.TryGetProperty("path", out var pEl) ? pEl.GetString() ?? "" : "";
        var entries = FileOrganizer.ListDirectory(root, path);
        string browseToken = IssueBrowseToken(ctx.SessionId);
        await SendEnvelopeAsync(ctx, "files.pc_listing", env.Id, new
        {
            root,
            path,
            browseToken,
            entries = entries.Select(e => new
            {
                name = e.Name,
                relativePath = e.RelativePath,
                isDirectory = e.IsDirectory,
                sizeBytes = e.SizeBytes,
                category = e.Category
            })
        }, ct);
    }

    public void NotifyFileReceived(string fileName, string savedPath, long bytes)
    {
        FileReceived?.Invoke(fileName, savedPath, bytes);
    }

    private async Task HandlePreviewStartAsync(SessionContext ctx, ControlEnvelope env, CancellationToken ct)
    {
        if (ctx.State != SessionState.Authenticated)
        {
            await SendErrorAsync(ctx.SessionId, "UNAUTHENTICATED", "Live screen view requires authentication.", fatal: true, ct);
            await CleanupSessionAsync(ctx.SessionId, "UNAUTHENTICATED", ct);
            return;
        }
        if (_captureService is null || !_captureConsent.AllowScreenPreview)
        {
            CaptureConsentNeeded?.Invoke("preview");
            await SendErrorAsync(ctx.SessionId, "CAPABILITY_UNSUPPORTED", "Enable Live Screen Preview permission on your Windows MovoDesk app (Consent & Diagnostics).", fatal: false, ct);
            return;
        }

        StopPreviewInternal();
        var cts = new CancellationTokenSource();
        lock (_lock)
        {
            _previewCts = cts;
        }

        await SendEnvelopeAsync(ctx, "capture.preview_state", env.Id, new { active = true }, ct);
        RaiseSnapshotChanged();

        _ = Task.Run(async () =>
        {
            var token = cts.Token;
            try
            {
                const int targetFrameMs = 33; // ~30 FPS frame budget
                while (!token.IsCancellationRequested)
                {
                    if (!_captureConsent.AllowScreenPreview)
                    {
                        break;
                    }
                    long startTick = Environment.TickCount64;
                    byte[]? jpeg = _captureService.CapturePreviewJpeg(maxWidth: 1280, quality: 78);
                    if (jpeg is { Length: > 0 })
                    {
                        byte[] frame = new byte[1 + jpeg.Length];
                        frame[0] = ScreenPreviewOpcode;
                        Buffer.BlockCopy(jpeg, 0, frame, 1, jpeg.Length);
                        await ctx.Sender.SendBinaryAsync(frame, token);
                    }
                    int elapsed = (int)(Environment.TickCount64 - startTick);
                    int waitMs = Math.Max(4, targetFrameMs - elapsed);
                    await Task.Delay(waitMs, token);
                }
            }
            catch (OperationCanceledException) { }
            catch { }
            finally
            {
                lock (_lock)
                {
                    if (ReferenceEquals(_previewCts, cts))
                    {
                        _previewCts = null;
                    }
                }
                RaiseSnapshotChanged();
            }
        });
    }

    private async Task HandlePreviewStopAsync(SessionContext ctx, ControlEnvelope env, CancellationToken ct)
    {
        if (ctx.State != SessionState.Authenticated)
        {
            await SendErrorAsync(ctx.SessionId, "UNAUTHENTICATED", "Live screen view requires authentication.", fatal: true, ct);
            await CleanupSessionAsync(ctx.SessionId, "UNAUTHENTICATED", ct);
            return;
        }
        StopPreviewInternal();
        await SendEnvelopeAsync(ctx, "capture.preview_state", env.Id, new { active = false }, ct);
        RaiseSnapshotChanged();
    }

    private async Task HandleFileUploadInitAsync(SessionContext ctx, ControlEnvelope env, CancellationToken ct)
    {
        if (ctx.State != SessionState.Authenticated)
        {
            await SendErrorAsync(ctx.SessionId, "UNAUTHENTICATED", "File transfer requires authentication.", fatal: true, ct);
            await CleanupSessionAsync(ctx.SessionId, "UNAUTHENTICATED", ct);
            return;
        }
        if (!TryGetRequiredString(env.Payload, "fileName", out string rawName))
        {
            await SendErrorAsync(ctx.SessionId, "MALFORMED_FRAME", "file.upload_init requires fileName.", fatal: false, ct);
            return;
        }
        long sizeBytes = env.Payload.TryGetProperty("sizeBytes", out var szEl) && szEl.TryGetInt64(out long s) ? s : -1;
        if (sizeBytes <= 0 || sizeBytes > MaxUploadBytes)
        {
            await SendErrorAsync(ctx.SessionId, "FILE_TOO_LARGE", $"File must be between 1 byte and {MaxUploadBytes / (1024 * 1024)} MB.", fatal: false, ct);
            return;
        }

        string safeName = SanitizeFileName(rawName);
        string token = CryptoTranscripts.ToBase64Url(RandomNumberGenerator.GetBytes(16));
        lock (_lock)
        {
            _uploadTokens[token] = new PendingUploadToken(
                ctx.SessionId,
                safeName,
                sizeBytes,
                _clock.UtcNow + UploadTokenTtl);
        }

        await SendEnvelopeAsync(ctx, "file.upload_ready", env.Id, new
        {
            uploadToken = token,
            path = "/api/v1/files",
            fileName = safeName,
            maxBytes = sizeBytes
        }, ct);
    }

    private static string SanitizeFileName(string rawName)
    {
        string name = Path.GetFileName(rawName.Trim());
        if (string.IsNullOrWhiteSpace(name))
        {
            name = $"upload-{DateTimeOffset.UtcNow.ToUnixTimeSeconds()}.bin";
        }
        foreach (char c in Path.GetInvalidFileNameChars())
        {
            name = name.Replace(c, '_');
        }
        return name.Length > 120 ? name[^120..] : name;
    }

    public async Task PushClipboardTextAsync(string text, CancellationToken ct = default)
    {
        if (!_captureConsent.AllowClipboardSync || !ClipboardValidator.IsValidTextPayload(text))
        {
            return;
        }
        SessionContext? active;
        lock (_lock)
        {
            active = _activeAuthenticatedSessionId is not null && _sessions.TryGetValue(_activeAuthenticatedSessionId, out var c)
                ? c : null;
        }
        if (active is null) return;
        await SendEnvelopeAsync(active, "clipboard.text", null, new { text }, ct);
    }

    public async Task PushClipboardImagePngAsync(byte[] pngBytes, CancellationToken ct = default)
    {
        if (!_captureConsent.AllowClipboardSync || !ClipboardValidator.IsValidPng(pngBytes))
        {
            return;
        }
        SessionContext? active;
        lock (_lock)
        {
            active = _activeAuthenticatedSessionId is not null && _sessions.TryGetValue(_activeAuthenticatedSessionId, out var c)
                ? c : null;
        }
        if (active is null) return;

        byte[] frame = new byte[1 + pngBytes.Length];
        frame[0] = ClipboardValidator.ClipboardImageOpcode;
        Buffer.BlockCopy(pngBytes, 0, frame, 1, pngBytes.Length);
        await active.Sender.SendBinaryAsync(frame, ct);
    }

    public void NotifyClipboardImageReceived(byte[] pngBytes)
    {
        if (ClipboardValidator.IsValidPng(pngBytes))
        {
            ClipboardImageReceived?.Invoke(pngBytes);
        }
    }

    private async Task HandleClipboardTextAsync(SessionContext ctx, ControlEnvelope env, CancellationToken ct)
    {
        if (ctx.State != SessionState.Authenticated)
        {
            await SendErrorAsync(ctx.SessionId, "UNAUTHENTICATED", "Clipboard sync requires authentication.", fatal: true, ct);
            await CleanupSessionAsync(ctx.SessionId, "UNAUTHENTICATED", ct);
            return;
        }
        if (!_captureConsent.AllowClipboardSync)
        {
            CaptureConsentNeeded?.Invoke("clipboard");
            const string reason = "Clipboard Sync is OFF on Windows";
            await SendEnvelopeAsync(ctx, "clipboard.result", env.Id, new { ok = false, kind = "text", bytes = 0, reason }, ct);
            await SendErrorAsync(ctx.SessionId, "CAPABILITY_UNSUPPORTED", reason, fatal: false, ct);
            return;
        }
        if (!TryGetRequiredString(env.Payload, "text", out string text) || !ClipboardValidator.IsValidTextPayload(text))
        {
            const string reason = "Invalid or oversized clipboard text";
            await SendEnvelopeAsync(ctx, "clipboard.result", env.Id, new { ok = false, kind = "text", bytes = 0, reason }, ct);
            await SendErrorAsync(ctx.SessionId, "MALFORMED_FRAME", reason, fatal: false, ct);
            return;
        }

        ClipboardWriteResult result;
        if (ClipboardTextWriter is not null)
        {
            result = await ClipboardTextWriter(text);
        }
        else
        {
            ClipboardTextReceived?.Invoke(text);
            result = new ClipboardWriteResult(true, "text", System.Text.Encoding.UTF8.GetByteCount(text));
        }

        await SendEnvelopeAsync(ctx, "clipboard.result", env.Id, new
        {
            ok = result.Ok,
            kind = result.Kind,
            bytes = result.Bytes,
            reason = result.Reason
        }, ct);
        if (result.Ok)
        {
            await SendEnvelopeAsync(ctx, "clipboard.ack", env.Id, new { ok = true, kind = "text" }, ct);
        }
    }

    private async Task HandleClipboardImageInitAsync(SessionContext ctx, ControlEnvelope env, CancellationToken ct)
    {
        if (ctx.State != SessionState.Authenticated)
        {
            await SendErrorAsync(ctx.SessionId, "UNAUTHENTICATED", "Clipboard sync requires authentication.", fatal: true, ct);
            await CleanupSessionAsync(ctx.SessionId, "UNAUTHENTICATED", ct);
            return;
        }
        if (!_captureConsent.AllowClipboardSync)
        {
            CaptureConsentNeeded?.Invoke("clipboard");
            const string reason = "Clipboard Sync is OFF on Windows";
            await SendEnvelopeAsync(ctx, "clipboard.result", env.Id, new { ok = false, kind = "image", bytes = 0, reason }, ct);
            await SendErrorAsync(ctx.SessionId, "CAPABILITY_UNSUPPORTED", reason, fatal: false, ct);
            return;
        }
        long sizeBytes = env.Payload.TryGetProperty("sizeBytes", out var szEl) && szEl.TryGetInt64(out long s) ? s : -1;
        if (sizeBytes <= 0 || sizeBytes > ClipboardValidator.MaxClipboardImageBytes)
        {
            await SendErrorAsync(ctx.SessionId, "FILE_TOO_LARGE", "Clipboard PNG must be between 1 byte and 10 MB.", fatal: false, ct);
            return;
        }
        string token = CryptoTranscripts.ToBase64Url(RandomNumberGenerator.GetBytes(16));
        lock (_lock)
        {
            _uploadTokens[token] = new PendingUploadToken(ctx.SessionId, "clipboard.png", sizeBytes, _clock.UtcNow + UploadTokenTtl);
        }
        await SendEnvelopeAsync(ctx, "clipboard.image_ready", env.Id, new
        {
            uploadToken = token,
            path = "/api/v1/clipboard",
            maxBytes = sizeBytes
        }, ct);
    }

    private async Task HandleLaunchAppAsync(SessionContext ctx, ControlEnvelope env, CancellationToken ct)
    {
        if (ctx.State != SessionState.Authenticated)
        {
            await SendErrorAsync(ctx.SessionId, "UNAUTHENTICATED", "Launching apps requires authentication.", fatal: true, ct);
            await CleanupSessionAsync(ctx.SessionId, "UNAUTHENTICATED", ct);
            return;
        }
        if (!TryGetRequiredString(env.Payload, "appId", out string appId) ||
            !OttUrlValidator.TryResolveKnownApp(appId, out string url))
        {
            await SendErrorAsync(ctx.SessionId, "CAPABILITY_UNSUPPORTED", "App ID is not in the MovoDesk allowlist.", fatal: false, ct);
            return;
        }
        LaunchUrlRequested?.Invoke(url);
        await SendEnvelopeAsync(ctx, "media.launch_ack", env.Id, new { launched = true, url }, ct);
    }

    private async Task HandleLaunchUrlAsync(SessionContext ctx, ControlEnvelope env, CancellationToken ct)
    {
        if (ctx.State != SessionState.Authenticated)
        {
            await SendErrorAsync(ctx.SessionId, "UNAUTHENTICATED", "Launching URLs requires authentication.", fatal: true, ct);
            await CleanupSessionAsync(ctx.SessionId, "UNAUTHENTICATED", ct);
            return;
        }
        if (!TryGetRequiredString(env.Payload, "url", out string rawUrl) ||
            !OttUrlValidator.TryValidateHttpsUrl(rawUrl, out string url))
        {
            await SendErrorAsync(ctx.SessionId, "MALFORMED_FRAME", "Only valid https:// URLs are allowed.", fatal: false, ct);
            return;
        }
        LaunchUrlRequested?.Invoke(url);
        await SendEnvelopeAsync(ctx, "media.launch_ack", env.Id, new { launched = true, url }, ct);
    }

    private static bool TryGetRequiredString(JsonElement obj, string propName, out string value)
    {
        if (obj.TryGetProperty(propName, out var el) && el.ValueKind == JsonValueKind.String)
        {
            value = el.GetString() ?? "";
            return value.Length > 0;
        }
        value = "";
        return false;
    }

    private void RaiseSnapshotChanged() => SnapshotChanged?.Invoke(GetSnapshot());

    private sealed record PendingUploadToken(string SessionId, string SanitizedFileName, long MaxBytes, DateTimeOffset ExpiresAtUtc);

    private sealed class SessionContext(string sessionId, string remoteIp, IConnectionSender sender, DateTimeOffset now)
    {
        public string SessionId { get; } = sessionId;
        public string RemoteIp { get; } = remoteIp;
        public IConnectionSender Sender { get; } = sender;
        public SessionState State { get; set; } = SessionState.Connecting;
        public DateTimeOffset LastSeenUtc { get; set; } = now;
        public uint LastInboundControlSeq { get; set; }
        public uint LastOutboundControlSeq { get; set; }
        public string? DeviceId { get; set; }
        public string? DeviceName { get; set; }
        public byte[]? ActiveChallengeNonce { get; set; }
        public byte[]? PendingPublicKeySpki { get; set; }
        public bool PendingSasMode { get; set; }
        public string? PendingSasCode { get; set; }
        public bool ClientSasConfirmed { get; set; }
        public long? LastRttMs { get; set; }
        public ReplayWindow BinaryReplayWindow { get; } = new();
        public List<DateTimeOffset> MalformedBinaryTimestamps { get; } = [];
    }
}
