using System.Security.Cryptography;
using System.Text.Json;
using MovoDesk.Core;
using MovoDesk.Protocol;
using Xunit;

namespace MovoDesk.Core.Tests;

public sealed class CaptureConsentTests
{
    private sealed class FakeInputInjector : IInputInjector
    {
        public InputResult MovePointerRelative(int dx, int dy) => InputResult.Ok;
        public InputResult MouseButton(MouseButtonCode button, MouseButtonAction action) => InputResult.Ok;
        public InputResult Scroll(int scrollX, int scrollY) => InputResult.Ok;
        public InputResult TypeUnicodeText(string text) => InputResult.Ok;
        public InputResult KeyEvent(CanonicalKey key, KeyAction action, ModifierMask modifiers = ModifierMask.None) => InputResult.Ok;
        public InputResult Media(MediaAction action) => InputResult.Ok;
        public InputResult System(SystemAction action) => InputResult.Ok;
        public void ReleaseAllActiveInputs() { }
    }

    private sealed class FakeCaptureService : IScreenCaptureService
    {
        public bool IsRecording { get; private set; }
        public string? ActiveRecordingPath { get; private set; }
        public int RecordedFrameCount { get; private set; }
        public int StopCalls { get; private set; }

        public ScreenshotResult CaptureScreenshot() =>
            new(true, "movodesk-test.png", @"C:\Pictures\MovoDesk", 2048);

        public RecordingStateResult StartRecording()
        {
            IsRecording = true;
            ActiveRecordingPath = @"C:\Videos\MovoDesk\rec-1";
            RecordedFrameCount = 3;
            return new(true, true, RecordedFrameCount, ActiveRecordingPath);
        }

        public RecordingStateResult StopRecording()
        {
            StopCalls++;
            string? prev = ActiveRecordingPath;
            IsRecording = false;
            ActiveRecordingPath = null;
            return new(true, false, RecordedFrameCount, prev);
        }
    }

    private sealed class FakeHostIdentity : IHostIdentityProvider
    {
        public string HostId => "win-m8-host";
        public byte[] CertificateSha256 { get; } = new byte[32];
        public string CertificateSha256Base64Url => CryptoTranscripts.ToBase64Url(CertificateSha256);
    }

    private sealed class InMemoryDeviceStore : ITrustedDeviceStore
    {
        private readonly Dictionary<string, PairedDevice> _devices = [];
        public IReadOnlyList<PairedDevice> ListDevices() => _devices.Values.ToList();
        public PairedDevice? FindDevice(string deviceId) => _devices.GetValueOrDefault(deviceId);
        public void SaveDevice(PairedDevice device) => _devices[device.DeviceId] = device;
        public bool RemoveDevice(string deviceId) => _devices.Remove(deviceId);
    }

    private sealed class FakeSender : IConnectionSender
    {
        public List<ControlEnvelope> Sent { get; } = [];
        public bool Closed { get; private set; }
        public Task SendTextAsync(string json, CancellationToken cancellationToken)
        {
            Sent.Add(ControlEnvelopeCodec.Decode(json));
            return Task.CompletedTask;
        }
        public Task CloseAsync(string reason, CancellationToken cancellationToken)
        {
            Closed = true;
            return Task.CompletedTask;
        }
    }

    private static string Env(uint seq, string type, object payload) =>
        ControlEnvelopeCodec.Encode(new ControlEnvelope(1, type, $"id-{seq}", seq, 1000 + seq, JsonSerializer.SerializeToElement(payload)));

    private static async Task<(SessionManager mgr, string sid, FakeSender sender, FakeCaptureService cap)> CreateAuthedAsync(bool allowShot, bool allowRec)
    {
        var host = new FakeHostIdentity();
        var store = new InMemoryDeviceStore();
        var cap = new FakeCaptureService();
        var consent = new CaptureConsentPolicy { AllowScreenshotCapture = allowShot, AllowScreenRecording = allowRec };
        var mgr = new SessionManager(host, store, EcdsaP256Verifier.Instance, new FakeInputInjector(), captureService: cap, captureConsent: consent);

        using var key = ECDsa.Create(ECCurve.NamedCurves.nistP256);
        store.SaveDevice(new PairedDevice("dev-1", "Pixel", CryptoTranscripts.ToBase64Url(key.ExportSubjectPublicKeyInfo()), DateTimeOffset.UtcNow));

        var sender = new FakeSender();
        string sid = mgr.RegisterSession("192.168.1.40", sender);
        await mgr.HandleTextMessageAsync(sid, Env(1, "session.hello", new { deviceId = "dev-1", major = 1 }), default);
        byte[] nonce = CryptoTranscripts.FromBase64Url(sender.Sent.Last(m => m.Type == "auth.challenge").Payload.GetProperty("nonce").GetString()!);
        byte[] sig = key.SignData(CryptoTranscripts.BuildAuthTranscript(nonce, host.HostId, "dev-1"), HashAlgorithmName.SHA256, DSASignatureFormat.IeeeP1363FixedFieldConcatenation);
        await mgr.HandleTextMessageAsync(sid, Env(2, "auth.response", new { signature = CryptoTranscripts.ToBase64Url(sig) }), default);
        return (mgr, sid, sender, cap);
    }

    [Fact]
    public async Task CaptureCommands_RejectedWhenUnauthenticated()
    {
        var mgr = new SessionManager(new FakeHostIdentity(), new InMemoryDeviceStore(), EcdsaP256Verifier.Instance, new FakeInputInjector(),
            captureService: new FakeCaptureService(),
            captureConsent: new CaptureConsentPolicy { AllowScreenshotCapture = true, AllowScreenRecording = true });
        var sender = new FakeSender();
        string sid = mgr.RegisterSession("192.168.1.41", sender);

        await mgr.HandleTextMessageAsync(sid, Env(1, "capture.screenshot", new { }), default);
        Assert.Contains(sender.Sent, m => m.Type == "error" && m.Payload.GetProperty("code").GetString() == "UNAUTHENTICATED");
        Assert.True(sender.Closed);
    }

    [Fact]
    public async Task CaptureCommands_GatedByHostConsentFlags()
    {
        var (mgr, sid, sender, cap) = await CreateAuthedAsync(allowShot: false, allowRec: false);

        var ack = sender.Sent.First(m => m.Type == "session.hello_ack");
        var caps = ack.Payload.GetProperty("capabilities").EnumerateArray().Select(e => e.GetString()).ToList();
        Assert.DoesNotContain("screenshot_capture", caps);
        Assert.DoesNotContain("screen_recording", caps);

        await mgr.HandleTextMessageAsync(sid, Env(3, "capture.screenshot", new { }), default);
        await mgr.HandleTextMessageAsync(sid, Env(4, "capture.record_start", new { }), default);
        Assert.Equal(2, sender.Sent.Count(m => m.Type == "error" && m.Payload.GetProperty("code").GetString() == "CAPABILITY_UNSUPPORTED"));
        Assert.False(cap.IsRecording);
    }

    [Fact]
    public async Task CaptureCommands_WorkWhenConsented_AndStopRecordingOnBye()
    {
        var (mgr, sid, sender, cap) = await CreateAuthedAsync(allowShot: true, allowRec: true);

        var ack = sender.Sent.First(m => m.Type == "session.hello_ack");
        var caps = ack.Payload.GetProperty("capabilities").EnumerateArray().Select(e => e.GetString()).ToList();
        Assert.Contains("screenshot_capture", caps);
        Assert.Contains("screen_recording", caps);

        await mgr.HandleTextMessageAsync(sid, Env(3, "capture.screenshot", new { }), default);
        Assert.Contains(sender.Sent, m => m.Type == "capture.screenshot_ack" && m.Payload.GetProperty("saved").GetBoolean());

        await mgr.HandleTextMessageAsync(sid, Env(4, "capture.record_start", new { }), default);
        Assert.True(cap.IsRecording);
        Assert.True(mgr.GetSnapshot().IsRecording);

        await mgr.HandleTextMessageAsync(sid, Env(5, "session.bye", new { }), default);
        Assert.False(cap.IsRecording);
        Assert.Equal(1, cap.StopCalls);
    }

    [Fact]
    public async Task FileUpload_IssuesSingleUseToken_AndSanitizesPathTraversal()
    {
        var (mgr, sid, sender, _) = await CreateAuthedAsync(allowShot: false, allowRec: false);

        await mgr.HandleTextMessageAsync(sid, Env(3, "file.upload_init", new { fileName = "../../secret.jpg", sizeBytes = 1024 }), default);
        var ready = sender.Sent.Last(m => m.Type == "file.upload_ready");
        string token = ready.Payload.GetProperty("uploadToken").GetString()!;
        Assert.Equal("secret.jpg", ready.Payload.GetProperty("fileName").GetString());

        Assert.True(mgr.ConsumeUploadToken(token, out string safeName, out long maxBytes));
        Assert.Equal("secret.jpg", safeName);
        Assert.Equal(1024, maxBytes);
        // Token must be single-use.
        Assert.False(mgr.ConsumeUploadToken(token, out _, out _));
    }

    [Fact]
    public async Task ScreenPreview_GatedByConsent_AndRejectedWhenDisabled()
    {
        var (mgr, sid, sender, _) = await CreateAuthedAsync(allowShot: false, allowRec: false);

        await mgr.HandleTextMessageAsync(sid, Env(3, "capture.preview_start", new { }), default);
        Assert.Contains(sender.Sent, m => m.Type == "error" && m.Payload.GetProperty("code").GetString() == "CAPABILITY_UNSUPPORTED");
        Assert.False(mgr.GetSnapshot().IsPreviewActive);
    }

    [Fact]
    public async Task ClipboardSync_GatedByConsent_AndSendsAckWhenEnabled()
    {
        var (mgr, sid, sender, _) = await CreateAuthedAsync(allowShot: false, allowRec: false);
        string? consentPrompt = null;
        mgr.CaptureConsentNeeded += kind => consentPrompt = kind;

        await mgr.HandleTextMessageAsync(sid, Env(3, "clipboard.text", new { text = "https://example.com" }), default);
        Assert.Equal("clipboard", consentPrompt);
        Assert.Contains(sender.Sent, m => m.Type == "error" && m.Payload.GetProperty("code").GetString() == "CAPABILITY_UNSUPPORTED");

        mgr.CaptureConsent.AllowClipboardSync = true;
        string? received = null;
        mgr.ClipboardTextReceived += t => received = t;

        await mgr.HandleTextMessageAsync(sid, Env(4, "clipboard.text", new { text = "https://example.com" }), default);
        Assert.Equal("https://example.com", received);
        Assert.Contains(sender.Sent, m => m.Type == "clipboard.ack" && m.Payload.GetProperty("ok").GetBoolean());
        Assert.Contains(sender.Sent, m => m.Type == "clipboard.result" && m.Payload.GetProperty("ok").GetBoolean());
    }

    [Fact]
    public async Task ClipboardSync_ReturnsNackWithReason_WhenWriterFails()
    {
        var (mgr, sid, sender, _) = await CreateAuthedAsync(allowShot: false, allowRec: false);
        mgr.CaptureConsent.AllowClipboardSync = true;
        mgr.ClipboardTextWriter = _ => Task.FromResult(new ClipboardWriteResult(false, "text", 11, "CLIPBRD_E_CANT_OPEN (0x800401D0): locked"));

        await mgr.HandleTextMessageAsync(sid, Env(3, "clipboard.text", new { text = "hello world" }), default);
        var result = sender.Sent.LastOrDefault(m => m.Type == "clipboard.result");
        Assert.NotNull(result);
        Assert.False(result!.Payload.GetProperty("ok").GetBoolean());
        Assert.Contains("CLIPBRD_E_CANT_OPEN", result.Payload.GetProperty("reason").GetString());
        Assert.DoesNotContain(sender.Sent, m => m.Type == "clipboard.ack");
    }
}
