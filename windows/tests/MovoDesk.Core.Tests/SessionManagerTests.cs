using System.Security.Cryptography;
using System.Text.Json;
using MovoDesk.Core;
using MovoDesk.Protocol;
using Xunit;

namespace MovoDesk.Core.Tests;

public sealed class SessionManagerTests
{
    private sealed class FakeClock : IClock
    {
        public DateTimeOffset UtcNow { get; set; } = new(2026, 12, 27, 15, 0, 0, TimeSpan.Zero);
    }

    private sealed class FakeHostIdentity : IHostIdentityProvider
    {
        public string HostId => "win-test-host";
        public byte[] CertificateSha256 { get; } = Enumerable.Range(0, 32).Select(i => (byte)i).ToArray();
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

    private sealed class FakeInputInjector : IInputInjector
    {
        public int ReleaseCount { get; private set; }
        public InputResult MovePointerRelative(int dx, int dy) => InputResult.Ok;
        public InputResult MouseButton(MouseButtonCode button, MouseButtonAction action) => InputResult.Ok;
        public InputResult Scroll(int scrollX, int scrollY) => InputResult.Ok;
        public InputResult TypeUnicodeText(string text) => InputResult.Ok;
        public InputResult KeyEvent(CanonicalKey key, KeyAction action, ModifierMask modifiers = ModifierMask.None) => InputResult.Ok;
        public InputResult Media(MediaAction action) => InputResult.Ok;
        public InputResult System(SystemAction action) => InputResult.Ok;
        public void ReleaseAllActiveInputs() => ReleaseCount++;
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

    private static (string spkiB64, ECDsa key) CreateClientKey()
    {
        var ecdsa = ECDsa.Create(ECCurve.NamedCurves.nistP256);
        return (CryptoTranscripts.ToBase64Url(ecdsa.ExportSubjectPublicKeyInfo()), ecdsa);
    }

    private static string Envelope(uint seq, string type, object payload) =>
        ControlEnvelopeCodec.Encode(new ControlEnvelope(1, type, $"id-{seq}", seq, 1000 + seq, JsonSerializer.SerializeToElement(payload)));

    [Fact]
    public async Task QrPairing_TokenSingleUseAndExpiry_Enforced()
    {
        var clock = new FakeClock();
        var host = new FakeHostIdentity();
        var store = new InMemoryDeviceStore();
        var injector = new FakeInputInjector();
        var mgr = new SessionManager(host, store, EcdsaP256Verifier.Instance, injector, clock);
        var (spki, key) = CreateClientKey();
        using var _ = key;

        // 1. Expired token rejected
        var w1 = mgr.StartPairingWindow();
        clock.UtcNow += TimeSpan.FromSeconds(121);
        var s1 = new FakeSender();
        string sid1 = mgr.RegisterSession("192.168.1.10", s1);
        await mgr.HandleTextMessageAsync(sid1, Envelope(1, "session.hello", new { deviceId = "d1", deviceName = "Phone", major = 1 }), default);
        await mgr.HandleTextMessageAsync(sid1, Envelope(2, "pair.request", new { publicKeySpki = spki, pairToken = w1.TokenBase64Url }), default);
        Assert.Contains(s1.Sent, m => m.Type == "error" && m.Payload.GetProperty("code").GetString() == "PAIR_TOKEN_INVALID");
        Assert.True(s1.Closed);

        // 2. Valid token consumed once; second attempt rejected
        var w2 = mgr.StartPairingWindow();
        var s2 = new FakeSender();
        string sid2 = mgr.RegisterSession("192.168.1.11", s2);
        await mgr.HandleTextMessageAsync(sid2, Envelope(1, "session.hello", new { deviceId = "d2", deviceName = "Phone 2", major = 1 }), default);
        await mgr.HandleTextMessageAsync(sid2, Envelope(2, "pair.request", new { publicKeySpki = spki, pairToken = w2.TokenBase64Url }), default);

        var s3 = new FakeSender();
        string sid3 = mgr.RegisterSession("192.168.1.12", s3);
        await mgr.HandleTextMessageAsync(sid3, Envelope(1, "session.hello", new { deviceId = "d3", deviceName = "Phone 3", major = 1 }), default);
        await mgr.HandleTextMessageAsync(sid3, Envelope(2, "pair.request", new { publicKeySpki = spki, pairToken = w2.TokenBase64Url }), default);
        Assert.Contains(s3.Sent, m => m.Type == "error" && m.Payload.GetProperty("code").GetString() == "PAIR_TOKEN_INVALID");

        // Approve s2 -> receives pair.complete + auth.challenge
        await mgr.ApprovePendingPairingAsync(sid2, default);
        Assert.NotNull(store.FindDevice("d2"));
        Assert.Contains(s2.Sent, m => m.Type == "pair.complete");
        Assert.Contains(s2.Sent, m => m.Type == "auth.challenge");
    }

    [Fact]
    public async Task RateLimiter_BlocksAfterThreeFailuresPerIp()
    {
        var clock = new FakeClock();
        var mgr = new SessionManager(new FakeHostIdentity(), new InMemoryDeviceStore(), EcdsaP256Verifier.Instance, new FakeInputInjector(), clock);
        var (spki, key) = CreateClientKey();
        using var _ = key;
        mgr.StartPairingWindow();
        string badToken = CryptoTranscripts.ToBase64Url(new byte[16]);

        for (int i = 0; i < 3; i++)
        {
            var s = new FakeSender();
            string sid = mgr.RegisterSession("192.168.1.50", s);
            await mgr.HandleTextMessageAsync(sid, Envelope(1, "session.hello", new { deviceId = $"d{i}", major = 1 }), default);
            await mgr.HandleTextMessageAsync(sid, Envelope(2, "pair.request", new { publicKeySpki = spki, pairToken = badToken }), default);
            Assert.Contains(s.Sent, m => m.Type == "error" && m.Payload.GetProperty("code").GetString() == "PAIR_TOKEN_INVALID");
        }

        var blocked = new FakeSender();
        string bsid = mgr.RegisterSession("192.168.1.50", blocked);
        await mgr.HandleTextMessageAsync(bsid, Envelope(1, "session.hello", new { deviceId = "dX", major = 1 }), default);
        await mgr.HandleTextMessageAsync(bsid, Envelope(2, "pair.request", new { publicKeySpki = spki, pairToken = badToken }), default);
        Assert.Contains(blocked.Sent, m => m.Type == "error" && m.Payload.GetProperty("code").GetString() == "RATE_LIMITED");
    }

    [Fact]
    public async Task Auth_RejectsBadSignature_AcceptsValid_AndRevokeReleasesInputs()
    {
        var host = new FakeHostIdentity();
        var store = new InMemoryDeviceStore();
        var injector = new FakeInputInjector();
        var mgr = new SessionManager(host, store, EcdsaP256Verifier.Instance, injector);
        var (spki, key) = CreateClientKey();
        using var _ = key;
        store.SaveDevice(new PairedDevice("dev-1", "Pixel", spki, DateTimeOffset.UtcNow));

        // Bad signature
        var sBad = new FakeSender();
        string sidBad = mgr.RegisterSession("192.168.1.20", sBad);
        await mgr.HandleTextMessageAsync(sidBad, Envelope(1, "session.hello", new { deviceId = "dev-1", major = 1 }), default);
        await mgr.HandleTextMessageAsync(sidBad, Envelope(2, "auth.response", new { signature = CryptoTranscripts.ToBase64Url(new byte[64]) }), default);
        Assert.Contains(sBad.Sent, m => m.Type == "error" && m.Payload.GetProperty("code").GetString() == "AUTH_FAILED");

        // Valid signature (no double-hashing!)
        var sGood = new FakeSender();
        string sidGood = mgr.RegisterSession("192.168.1.20", sGood);
        await mgr.HandleTextMessageAsync(sidGood, Envelope(1, "session.hello", new { deviceId = "dev-1", major = 1 }), default);
        byte[] nonce = CryptoTranscripts.FromBase64Url(sGood.Sent.Last(m => m.Type == "auth.challenge").Payload.GetProperty("nonce").GetString()!);
        byte[] transcript = CryptoTranscripts.BuildAuthTranscript(nonce, host.HostId, "dev-1");
        byte[] sig = key.SignData(transcript, HashAlgorithmName.SHA256, DSASignatureFormat.IeeeP1363FixedFieldConcatenation);
        await mgr.HandleTextMessageAsync(sidGood, Envelope(2, "auth.response", new { signature = CryptoTranscripts.ToBase64Url(sig) }), default);
        Assert.Contains(sGood.Sent, m => m.Type == "auth.ok");
        Assert.Equal(SessionState.Authenticated, mgr.GetSnapshot().State);

        // Second device blocked by single-active-session policy (SESSION_BUSY)
        var (spki2, key2) = CreateClientKey();
        using var _2 = key2;
        store.SaveDevice(new PairedDevice("dev-2", "Galaxy", spki2, DateTimeOffset.UtcNow));
        var sBusy = new FakeSender();
        string sidBusy = mgr.RegisterSession("192.168.1.21", sBusy);
        await mgr.HandleTextMessageAsync(sidBusy, Envelope(1, "session.hello", new { deviceId = "dev-2", major = 1 }), default);
        byte[] nonce2 = CryptoTranscripts.FromBase64Url(sBusy.Sent.Last(m => m.Type == "auth.challenge").Payload.GetProperty("nonce").GetString()!);
        byte[] sig2 = key2.SignData(CryptoTranscripts.BuildAuthTranscript(nonce2, host.HostId, "dev-2"), HashAlgorithmName.SHA256, DSASignatureFormat.IeeeP1363FixedFieldConcatenation);
        await mgr.HandleTextMessageAsync(sidBusy, Envelope(2, "auth.response", new { signature = CryptoTranscripts.ToBase64Url(sig2) }), default);
        Assert.Contains(sBusy.Sent, m => m.Type == "error" && m.Payload.GetProperty("code").GetString() == "SESSION_BUSY");

        // Revocation disconnects active session & releases active inputs
        await mgr.RevokeDeviceAsync("dev-1", default);
        Assert.True(sGood.Closed);
        Assert.Equal(1, injector.ReleaseCount);
        Assert.Null(store.FindDevice("dev-1"));
    }

    [Fact]
    public void SasCode_IsSixDigitsAndSensitiveToCertFingerprint()
    {
        byte[] certA = Enumerable.Repeat((byte)0xAA, 32).ToArray();
        byte[] certB = Enumerable.Repeat((byte)0xBB, 32).ToArray();
        byte[] pub = Enumerable.Repeat((byte)0x11, 91).ToArray();
        byte[] cNonce = Enumerable.Repeat((byte)0x22, 32).ToArray();
        byte[] hNonce = Enumerable.Repeat((byte)0x33, 32).ToArray();

        string codeA = CryptoTranscripts.ComputeSasCode(certA, "win-1", "and-1", pub, cNonce, hNonce);
        string codeB = CryptoTranscripts.ComputeSasCode(certB, "win-1", "and-1", pub, cNonce, hNonce);

        Assert.Equal(6, codeA.Length);
        Assert.True(codeA.All(char.IsDigit));
        Assert.NotEqual(codeA, codeB);
    }
}
