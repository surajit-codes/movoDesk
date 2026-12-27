using System.Security.Cryptography;
using System.Text.Json;
using MovoDesk.Core;
using MovoDesk.Protocol;
using Xunit;

namespace MovoDesk.Core.Tests;

public sealed class InputStateTrackerTests
{
    private sealed class RecordingInputInjector : IInputInjector
    {
        public List<string> Events { get; } = [];
        public int ReleaseAllCalls { get; private set; }
        public bool SimulateUipiBlocked { get; set; }

        public InputResult MovePointerRelative(int dx, int dy)
        {
            if (SimulateUipiBlocked) return InputResult.UipiBlocked();
            Events.Add($"move:{dx},{dy}");
            return InputResult.Ok;
        }

        public InputResult MouseButton(MouseButtonCode button, MouseButtonAction action)
        {
            Events.Add($"btn:{button}:{action}");
            return InputResult.Ok;
        }

        public InputResult Scroll(int scrollX, int scrollY)
        {
            Events.Add($"scroll:{scrollX},{scrollY}");
            return InputResult.Ok;
        }

        public InputResult TypeUnicodeText(string text)
        {
            Events.Add($"text:{text}");
            return InputResult.Ok;
        }

        public InputResult KeyEvent(CanonicalKey key, KeyAction action, ModifierMask modifiers = ModifierMask.None)
        {
            Events.Add($"key:{key}:{action}:{modifiers}");
            return InputResult.Ok;
        }

        public InputResult Media(MediaAction action)
        {
            Events.Add($"media:{action}");
            return InputResult.Ok;
        }

        public InputResult System(SystemAction action)
        {
            Events.Add($"sys:{action}");
            return InputResult.Ok;
        }

        public void ReleaseAllActiveInputs() => ReleaseAllCalls++;
    }

    private sealed class FakeHostIdentity : IHostIdentityProvider
    {
        public string HostId => "win-m3-host";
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

    private static async Task<(SessionManager mgr, string sid, FakeSender sender, RecordingInputInjector inj)> CreateAuthenticatedSessionAsync()
    {
        var host = new FakeHostIdentity();
        var store = new InMemoryDeviceStore();
        var inj = new RecordingInputInjector();
        var mgr = new SessionManager(host, store, EcdsaP256Verifier.Instance, inj);

        using var key = ECDsa.Create(ECCurve.NamedCurves.nistP256);
        string spki = CryptoTranscripts.ToBase64Url(key.ExportSubjectPublicKeyInfo());
        store.SaveDevice(new PairedDevice("dev-1", "Pixel", spki, DateTimeOffset.UtcNow));

        var sender = new FakeSender();
        string sid = mgr.RegisterSession("192.168.1.10", sender);
        await mgr.HandleTextMessageAsync(sid, Env(1, "session.hello", new { deviceId = "dev-1", major = 1 }), default);
        byte[] nonce = CryptoTranscripts.FromBase64Url(sender.Sent.Last(m => m.Type == "auth.challenge").Payload.GetProperty("nonce").GetString()!);
        byte[] sig = key.SignData(CryptoTranscripts.BuildAuthTranscript(nonce, host.HostId, "dev-1"), HashAlgorithmName.SHA256, DSASignatureFormat.IeeeP1363FixedFieldConcatenation);
        await mgr.HandleTextMessageAsync(sid, Env(2, "auth.response", new { signature = CryptoTranscripts.ToBase64Url(sig) }), default);
        Assert.Equal(SessionState.Authenticated, mgr.GetSnapshot().State);
        return (mgr, sid, sender, inj);
    }

    [Fact]
    public void InputStateTracker_ReleasesAllHeldButtonsAndKeys()
    {
        var inj = new RecordingInputInjector();
        var tracker = new InputStateTracker(inj);

        tracker.MouseButton("s1", MouseButtonCode.Left, MouseButtonAction.Down);
        tracker.KeyEvent("s1", CanonicalKey.LeftCtrl, KeyAction.Down);
        tracker.KeyEvent("s1", CanonicalKey.LeftShift, KeyAction.Down);
        Assert.Equal((1, 2), tracker.GetHeldCounts("s1"));

        tracker.ReleaseAll("s1");

        Assert.Equal((0, 0), tracker.GetHeldCounts("s1"));
        Assert.Contains("btn:Left:Up", inj.Events);
        Assert.Contains("key:LeftCtrl:Up:None", inj.Events);
        Assert.Contains("key:LeftShift:Up:None", inj.Events);
        Assert.Equal(1, inj.ReleaseAllCalls);
    }

    [Fact]
    public async Task UnauthenticatedSession_RejectsBinaryAndControlInputs()
    {
        var inj = new RecordingInputInjector();
        var mgr = new SessionManager(new FakeHostIdentity(), new InMemoryDeviceStore(), EcdsaP256Verifier.Instance, inj);

        // Unauthenticated binary frame
        var s1 = new FakeSender();
        string sid1 = mgr.RegisterSession("192.168.1.30", s1);
        byte[] move = BinaryFrameCodec.Encode(new PointerDeltaFrame(0, 10, 10, false, false));
        await mgr.HandleBinaryFrameAsync(sid1, move, default);
        Assert.Contains(s1.Sent, m => m.Type == "error" && m.Payload.GetProperty("code").GetString() == "UNAUTHENTICATED");
        Assert.True(s1.Closed);
        Assert.Empty(inj.Events);

        // Unauthenticated JSON input.text
        var s2 = new FakeSender();
        string sid2 = mgr.RegisterSession("192.168.1.31", s2);
        await mgr.HandleTextMessageAsync(sid2, Env(1, "input.text", new { text = "hello" }), default);
        Assert.Contains(s2.Sent, m => m.Type == "error" && m.Payload.GetProperty("code").GetString() == "UNAUTHENTICATED");
        Assert.True(s2.Closed);
        Assert.Empty(inj.Events);
    }

    [Fact]
    public async Task AuthenticatedSession_ReleasesHeldInputsOnByeAndDropsDuplicateBinaryFrames()
    {
        var (mgr, sid, sender, inj) = await CreateAuthenticatedSessionAsync();

        // Hold button and Ctrl key
        byte[] btnDown = BinaryFrameCodec.Encode(new ButtonEventFrame(0, MouseButtonCode.Left, MouseButtonAction.Down));
        await mgr.HandleBinaryFrameAsync(sid, btnDown, default);
        // Duplicate seq=0 must be ignored
        await mgr.HandleBinaryFrameAsync(sid, btnDown, default);
        await mgr.HandleTextMessageAsync(sid, Env(3, "input.key", new { key = "LeftCtrl", action = "down" }), default);
        Assert.Single(inj.Events, e => e == "btn:Left:Down");

        // Graceful bye triggers release-all
        await mgr.HandleTextMessageAsync(sid, Env(4, "session.bye", new { }), default);
        Assert.True(sender.Closed);
        Assert.Contains("btn:Left:Up", inj.Events);
        Assert.Contains("key:LeftCtrl:Up:None", inj.Events);
    }

    [Fact]
    public async Task UipiBlocked_IsReportedNonFatalWithoutClosingSession()
    {
        var (mgr, sid, sender, inj) = await CreateAuthenticatedSessionAsync();
        inj.SimulateUipiBlocked = true;

        byte[] move = BinaryFrameCodec.Encode(new PointerDeltaFrame(0, 5, -5, false, false));
        await mgr.HandleBinaryFrameAsync(sid, move, default);

        Assert.Contains(sender.Sent, m =>
            m.Type == "error" &&
            m.Payload.GetProperty("code").GetString() == "UIPI_BLOCKED" &&
            !m.Payload.GetProperty("fatal").GetBoolean());
        Assert.False(sender.Closed);
    }
}
