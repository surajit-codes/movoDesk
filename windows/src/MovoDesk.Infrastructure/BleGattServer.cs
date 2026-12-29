using System.Runtime.InteropServices.WindowsRuntime;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Text.Json;
using MovoDesk.Core;
using MovoDesk.Protocol;
using Windows.Devices.Bluetooth;
using Windows.Devices.Bluetooth.GenericAttributeProfile;

namespace MovoDesk.Infrastructure;

/// <summary>
/// Secondary BLE GATT peripheral server (ADR-002) using Windows GattServiceProvider.
/// - Tracks AdvertisementStatus strictly via AdvertisementStatusChanged (Realtek quirk caught in M2.5).
/// - Requires mandatory application-level ECDH P-256 + HKDF-SHA256 + AES-256-GCM; NEVER accepts plaintext input.
/// - Uses 1-byte chunking header for BOTH handshake JSON and post-handshake encrypted frames.
/// </summary>
public sealed class BleGattServer : IDisposable
{
    private readonly DpapiHostIdentityProvider _hostIdentity;
    private readonly DpapiTrustedDeviceStore _deviceStore;
    private readonly SessionManager _sessionManager;
    private readonly IEcdsaVerifier _verifier;

    private GattServiceProvider? _provider;
    private GattLocalCharacteristic? _controlTxChar;
    private BleSessionCrypto? _activeCrypto;
    private string? _activeSessionId;
    private string? _pendingDeviceId;
    private string? _pendingDeviceName;
    private bool _handshakeComplete;
    private readonly BleChunkCodec.Reassembler _controlReassembler = new();
    private readonly BleChunkCodec.Reassembler _fastReassembler = new();
    private readonly object _lock = new();

    public string Status { get; private set; } = "Stopped";
    public bool IsRunning => _provider is not null;
    public event Action<string>? StatusChanged;

    public BleGattServer(
        DpapiHostIdentityProvider hostIdentity,
        DpapiTrustedDeviceStore deviceStore,
        SessionManager sessionManager,
        IEcdsaVerifier? verifier = null)
    {
        _hostIdentity = hostIdentity;
        _deviceStore = deviceStore;
        _sessionManager = sessionManager;
        _verifier = verifier ?? EcdsaP256Verifier.Instance;
    }

    public async Task StartAsync()
    {
        if (_provider is not null) return;

        var adapter = await BluetoothAdapter.GetDefaultAsync();
        if (adapter is null || !adapter.IsLowEnergySupported || !adapter.IsPeripheralRoleSupported)
        {
            SetStatus("Unavailable (adapter lacks BLE peripheral role)");
            return;
        }

        var result = await GattServiceProvider.CreateAsync(BleConstants.ServiceUuid);
        if (result.Error != BluetoothError.Success)
        {
            SetStatus($"Error: {result.Error} (is Bluetooth ON?)");
            return;
        }

        var provider = result.ServiceProvider;
        provider.AdvertisementStatusChanged += (_, args) =>
        {
            SetStatus(args.Status == GattServiceProviderAdvertisementStatus.Started
                ? "Ready — connect from Android (Pair PC → BLE)"
                : $"Bluetooth status: {args.Status}");
        };

        var controlRx = await provider.Service.CreateCharacteristicAsync(
            BleConstants.ControlRxUuid,
            new GattLocalCharacteristicParameters
            {
                CharacteristicProperties = GattCharacteristicProperties.Write | GattCharacteristicProperties.WriteWithoutResponse,
                WriteProtectionLevel = GattProtectionLevel.Plain
            });
        var controlTx = await provider.Service.CreateCharacteristicAsync(
            BleConstants.ControlTxUuid,
            new GattLocalCharacteristicParameters
            {
                CharacteristicProperties = GattCharacteristicProperties.Notify,
                ReadProtectionLevel = GattProtectionLevel.Plain
            });
        var fastInputRx = await provider.Service.CreateCharacteristicAsync(
            BleConstants.FastInputRxUuid,
            new GattLocalCharacteristicParameters
            {
                CharacteristicProperties = GattCharacteristicProperties.WriteWithoutResponse,
                WriteProtectionLevel = GattProtectionLevel.Plain
            });
        var deviceInfo = await provider.Service.CreateCharacteristicAsync(
            BleConstants.DeviceInfoUuid,
            new GattLocalCharacteristicParameters
            {
                CharacteristicProperties = GattCharacteristicProperties.Read,
                StaticValue = Encoding.UTF8.GetBytes($"v={ProtocolConstants.MajorVersion}.{ProtocolConstants.MinorVersion};aead=aes256gcm").AsBuffer()
            });

        if (controlRx.Error != BluetoothError.Success ||
            controlTx.Error != BluetoothError.Success ||
            fastInputRx.Error != BluetoothError.Success ||
            deviceInfo.Error != BluetoothError.Success)
        {
            SetStatus("Error creating GATT characteristics");
            return;
        }

        _controlTxChar = controlTx.Characteristic;
        controlRx.Characteristic.WriteRequested += OnControlRxWriteRequested;
        fastInputRx.Characteristic.WriteRequested += OnFastInputWriteRequested;
        controlTx.Characteristic.SubscribedClientsChanged += OnSubscribedClientsChanged;

        _provider = provider;
        SetStatus("Starting advertising...");
        provider.StartAdvertising(new GattServiceProviderAdvertisingParameters
        {
            IsConnectable = true,
            IsDiscoverable = true
        });
    }

    public void Stop()
    {
        TeardownActiveSession("BLE_SERVER_STOP");
        var provider = _provider;
        _provider = null;
        _controlTxChar = null;
        if (provider is not null)
        {
            try { provider.StopAdvertising(); } catch { }
        }
        SetStatus("Stopped");
    }

    private void OnSubscribedClientsChanged(GattLocalCharacteristic sender, object args)
    {
        if (sender.SubscribedClients.Count == 0)
        {
            TeardownActiveSession("BLE_CLIENT_DISCONNECTED");
        }
    }

    private async void OnControlRxWriteRequested(GattLocalCharacteristic sender, GattWriteRequestedEventArgs args)
    {
        var deferral = args.GetDeferral();
        try
        {
            var req = await args.GetRequestAsync();
            if (req is null) return;

            byte[] chunk = req.Value.ToArray();
            byte[]? fullMessage;
            lock (_lock)
            {
                fullMessage = _controlReassembler.Feed(chunk);
            }
            if (fullMessage is null) return;

            BleSessionCrypto? crypto;
            bool handshakeDone;
            lock (_lock)
            {
                crypto = _activeCrypto;
                handshakeDone = _handshakeComplete;
            }

            if (crypto is null)
            {
                // Only ble.hello is accepted before session keys are established (never plaintext input!).
                await HandleBleHelloAsync(fullMessage);
                return;
            }

            // Post-handshake: ALL frames MUST decrypt and pass uint32 replay check.
            var decrypted = crypto.DecryptAndCheckReplay(fullMessage);
            if (decrypted is null) return; // Duplicate/stale frame dropped silently.

            if (decrypted.Value.HeaderByte != BleConstants.HeaderControl) return;
            string json = Encoding.UTF8.GetString(decrypted.Value.Plaintext);

            if (!handshakeDone)
            {
                var env = ControlEnvelopeCodec.Decode(json);
                if (env.Type == BleConstants.ConfirmMessageType && _activeSessionId is not null)
                {
                    string devId;
                    string devName;
                    string authSid;
                    lock (_lock)
                    {
                        _handshakeComplete = true;
                        authSid = _activeSessionId;
                        devId = _pendingDeviceId ?? "";
                        devName = _pendingDeviceName ?? "Android Phone";
                    }
                    _sessionManager.MarkExternalSessionAuthenticated(authSid, devId, devName);
                    SetStatus($"BLE Connected: {devName}");
                }
                return;
            }

            if (_activeSessionId is string sid)
            {
                await _sessionManager.HandleTextMessageAsync(sid, json, CancellationToken.None);
            }
        }
        catch
        {
            TeardownActiveSession("BLE_SECURITY_ERROR");
        }
        finally
        {
            deferral.Complete();
        }
    }

    private async void OnFastInputWriteRequested(GattLocalCharacteristic sender, GattWriteRequestedEventArgs args)
    {
        var deferral = args.GetDeferral();
        try
        {
            var req = await args.GetRequestAsync();
            if (req is null) return;

            byte[] chunk = req.Value.ToArray();
            byte[]? fullFrame;
            BleSessionCrypto? crypto;
            string? sid;
            bool handshakeDone;
            lock (_lock)
            {
                fullFrame = _fastReassembler.Feed(chunk);
                crypto = _activeCrypto;
                sid = _activeSessionId;
                handshakeDone = _handshakeComplete;
            }

            // Fail-closed: NEVER accept plaintext or pre-confirm Fast Input frames!
            if (fullFrame is null || crypto is null || sid is null || !handshakeDone)
            {
                return;
            }

            var decrypted = crypto.DecryptAndCheckReplay(fullFrame);
            if (decrypted is null || decrypted.Value.HeaderByte != BleConstants.HeaderFastInput)
            {
                return;
            }

            await _sessionManager.HandleBinaryFrameAsync(sid, decrypted.Value.Plaintext, CancellationToken.None);
        }
        catch
        {
            // Drop malformed / tampered Fast Input frames without compromising session.
        }
        finally
        {
            deferral.Complete();
        }
    }

    private async Task HandleBleHelloAsync(byte[] rawJsonBytes)
    {
        string rawJson = Encoding.UTF8.GetString(rawJsonBytes);
        var env = ControlEnvelopeCodec.Decode(rawJson);
        if (env.Type != "ble.hello")
        {
            return;
        }

        string deviceId = env.Payload.GetProperty("deviceId").GetString() ?? "";
        var device = _deviceStore.FindDevice(deviceId);
        if (device is null)
        {
            SetStatus($"Rejected unpaired BLE device: {deviceId}");
            return;
        }

        byte[] clientEphSpki = CryptoTranscripts.FromBase64Url(env.Payload.GetProperty("ephPubSpki").GetString()!);
        byte[] clientNonce = CryptoTranscripts.FromBase64Url(env.Payload.GetProperty("nonce").GetString()!);
        byte[] clientSig = CryptoTranscripts.FromBase64Url(env.Payload.GetProperty("signature").GetString()!);

        using var hostEcdh = ECDiffieHellman.Create(ECCurve.NamedCurves.nistP256);
        byte[] hostEphSpki = hostEcdh.ExportSubjectPublicKeyInfo();
        byte[] hostNonce = RandomNumberGenerator.GetBytes(32);

        // Verify client identity signature over canonical transcript bound to client's ephemeral key.
        byte[] verifyTranscript = new TranscriptBuilder()
            .AppendUtf8("MovoDesk-BLE-Hello-v1")
            .AppendUtf8(deviceId)
            .AppendBytes(clientEphSpki)
            .AppendBytes(clientNonce)
            .Build();
        byte[] clientIdPub = CryptoTranscripts.FromBase64Url(device.PublicKeySpkiBase64Url);
        if (!_verifier.VerifyP1363(clientIdPub, verifyTranscript, clientSig))
        {
            SetStatus("BLE auth failed: invalid client signature");
            return;
        }

        using var clientEphPub = ECDiffieHellman.Create();
        clientEphPub.ImportSubjectPublicKeyInfo(clientEphSpki, out _);
        byte[] sharedSecret = hostEcdh.DeriveRawSecretAgreement(clientEphPub.PublicKey);
        var crypto = BleSessionCrypto.Derive(sharedSecret, clientNonce, hostNonce, isHost: true);
        CryptographicOperations.ZeroMemory(sharedSecret);

        using var hostKey = _hostIdentity.TlsCertificate.GetECDsaPrivateKey()
            ?? throw new CryptographicException("Host ECDSA P-256 private key unavailable.");
        byte[] bleTranscript = BleSessionCrypto.BuildBleTranscript(
            _hostIdentity.HostId, deviceId, clientEphSpki, hostEphSpki, clientNonce, hostNonce);
        byte[] hostSig = hostKey.SignData(bleTranscript, HashAlgorithmName.SHA256, DSASignatureFormat.IeeeP1363FixedFieldConcatenation);

        var ackEnvelope = new ControlEnvelope(
            Version: ProtocolConstants.MajorVersion,
            Type: "ble.hello_ack",
            Id: env.Id,
            Sequence: 1,
            TimestampMs: DateTimeOffset.UtcNow.ToUnixTimeMilliseconds(),
            Payload: JsonSerializer.SerializeToElement(new
            {
                hostId = _hostIdentity.HostId,
                ephPubSpki = CryptoTranscripts.ToBase64Url(hostEphSpki),
                nonce = CryptoTranscripts.ToBase64Url(hostNonce),
                signature = CryptoTranscripts.ToBase64Url(hostSig)
            }));

        string sid = _sessionManager.RegisterSession("BLE", new BleConnectionSender(this));
        lock (_lock)
        {
            _activeCrypto?.Dispose();
            _activeCrypto = crypto;
            _activeSessionId = sid;
            _pendingDeviceId = device.DeviceId;
            _pendingDeviceName = device.DeviceName;
            _handshakeComplete = false;
        }

        await SendChunkedNotifyAsync(Encoding.UTF8.GetBytes(ControlEnvelopeCodec.Encode(ackEnvelope)));
    }

    private async Task SendChunkedNotifyAsync(byte[] payload)
    {
        var tx = _controlTxChar;
        if (tx is null) return;
        int attMtu = BleConstants.MinimumAttMtu;
        try
        {
            if (tx.SubscribedClients.Count > 0)
            {
                int minPdu = tx.SubscribedClients.Min(c => (int)c.Session.MaxPduSize);
                if (minPdu >= BleConstants.MinimumAttMtu)
                {
                    attMtu = Math.Min(minPdu, BleConstants.TargetAttMtu);
                }
            }
        }
        catch { }

        foreach (byte[] chunk in BleChunkCodec.Split(payload, attMtu: attMtu))
        {
            await tx.NotifyValueAsync(chunk.AsBuffer());
        }
    }

    private void TeardownActiveSession(string reason)
    {
        BleSessionCrypto? oldCrypto;
        string? oldSid;
        lock (_lock)
        {
            oldCrypto = _activeCrypto;
            oldSid = _activeSessionId;
            _activeCrypto = null;
            _activeSessionId = null;
            _pendingDeviceId = null;
            _pendingDeviceName = null;
            _handshakeComplete = false;
            _controlReassembler.Reset();
            _fastReassembler.Reset();
        }
        oldCrypto?.Dispose();
        if (oldSid is not null)
        {
            _ = _sessionManager.CleanupSessionAsync(oldSid, reason, CancellationToken.None);
        }
    }

    private void SetStatus(string status)
    {
        Status = status;
        StatusChanged?.Invoke(status);
    }

    public void Dispose() => Stop();

    private sealed class BleConnectionSender(BleGattServer server) : IConnectionSender
    {
        public async Task SendTextAsync(string json, CancellationToken cancellationToken)
        {
            var crypto = server._activeCrypto;
            if (crypto is null) return;
            byte[] encrypted = crypto.Encrypt(BleConstants.HeaderControl, Encoding.UTF8.GetBytes(json));
            await server.SendChunkedNotifyAsync(encrypted);
        }

        public Task CloseAsync(string reason, CancellationToken cancellationToken)
        {
            server.TeardownActiveSession(reason);
            return Task.CompletedTask;
        }
    }
}
