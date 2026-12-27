using System.Buffers.Binary;
using System.Security.Cryptography;
using System.Text;

namespace MovoDesk.Protocol;

/// <summary>
/// Mandatory BLE application-level AEAD session crypto (ADR-002):
/// ECDH P-256 ephemeral key exchange -> HKDF-SHA256 -> AES-256-GCM.
///
/// Endianness note:
/// - AEAD 12-byte nonce (IV_dir || epoch || seq) and 5-byte AAD (headerByte || seq) are BIG-ENDIAN.
/// - Decrypted Fast Path binary payloads inside ciphertext remain LITTLE-ENDIAN.
/// </summary>
public sealed class BleSessionCrypto : IDisposable
{
    private readonly byte[] _sendKey;
    private readonly byte[] _sendIvPrefix;
    private readonly byte[] _recvKey;
    private readonly byte[] _recvIvPrefix;
    private readonly uint _epoch;
    private readonly ReplayWindow32 _controlReplay = new();
    private readonly ReplayWindow32 _fastInputReplay = new();
    private uint _sendControlSeq;
    private uint _sendFastInputSeq;
    private bool _disposed;

    private BleSessionCrypto(byte[] sendKey, byte[] sendIvPrefix, byte[] recvKey, byte[] recvIvPrefix, uint epoch)
    {
        _sendKey = sendKey;
        _sendIvPrefix = sendIvPrefix;
        _recvKey = recvKey;
        _recvIvPrefix = recvIvPrefix;
        _epoch = epoch;
    }

    public static BleSessionCrypto Derive(
        byte[] sharedSecret,
        byte[] clientNonce,
        byte[] hostNonce,
        bool isHost,
        uint epoch = 1)
    {
        byte[] salt = new byte[clientNonce.Length + hostNonce.Length];
        Buffer.BlockCopy(clientNonce, 0, salt, 0, clientNonce.Length);
        Buffer.BlockCopy(hostNonce, 0, salt, clientNonce.Length, hostNonce.Length);

        byte[] prk = HkdfExtract(salt, sharedSecret);
        byte[] c2h = HkdfExpand(prk, Encoding.UTF8.GetBytes("movodesk-ble-v1-c2h"), 36);
        byte[] h2c = HkdfExpand(prk, Encoding.UTF8.GetBytes("movodesk-ble-v1-h2c"), 36);
        CryptographicOperations.ZeroMemory(prk);

        byte[] c2hKey = c2h[..32];
        byte[] c2hIv = c2h[32..36];
        byte[] h2cKey = h2c[..32];
        byte[] h2cIv = h2c[32..36];

        return isHost
            ? new BleSessionCrypto(sendKey: h2cKey, sendIvPrefix: h2cIv, recvKey: c2hKey, recvIvPrefix: c2hIv, epoch: epoch)
            : new BleSessionCrypto(sendKey: c2hKey, sendIvPrefix: c2hIv, recvKey: h2cKey, recvIvPrefix: h2cIv, epoch: epoch);
    }

    public static byte[] BuildBleTranscript(
        string hostId,
        string deviceId,
        ReadOnlySpan<byte> clientEphPubSpki,
        ReadOnlySpan<byte> hostEphPubSpki,
        ReadOnlySpan<byte> clientNonce,
        ReadOnlySpan<byte> hostNonce) =>
        new TranscriptBuilder()
            .AppendUtf8("MovoDesk-BLE-v1")
            .AppendUtf8(hostId)
            .AppendUtf8(deviceId)
            .AppendBytes(clientEphPubSpki)
            .AppendBytes(hostEphPubSpki)
            .AppendBytes(clientNonce)
            .AppendBytes(hostNonce)
            .Build();

    public byte[] Encrypt(byte headerByte, ReadOnlySpan<byte> plaintext)
    {
        ObjectDisposedException.ThrowIf(_disposed, this);
        uint seq = headerByte == BleConstants.HeaderFastInput ? ++_sendFastInputSeq : ++_sendControlSeq;

        byte[] nonce = BuildNonce(_sendIvPrefix, _epoch, seq);
        byte[] aad = BuildAad(headerByte, seq);
        byte[] output = new byte[BleConstants.AeadHeaderBytes + plaintext.Length + BleConstants.AeadTagBytes];

        output[0] = headerByte;
        BinaryPrimitives.WriteUInt32BigEndian(output.AsSpan(1, 4), seq);

        using var aes = new AesGcm(_sendKey, BleConstants.AeadTagBytes);
        aes.Encrypt(
            nonce,
            plaintext,
            output.AsSpan(BleConstants.AeadHeaderBytes, plaintext.Length),
            output.AsSpan(BleConstants.AeadHeaderBytes + plaintext.Length, BleConstants.AeadTagBytes),
            aad);

        return output;
    }

    public (byte HeaderByte, byte[] Plaintext)? DecryptAndCheckReplay(ReadOnlySpan<byte> envelope)
    {
        ObjectDisposedException.ThrowIf(_disposed, this);
        if (envelope.Length < BleConstants.AeadTotalOverheadBytes)
        {
            throw new CryptographicException("BLE AEAD envelope is truncated.");
        }

        byte headerByte = envelope[0];
        uint seq = BinaryPrimitives.ReadUInt32BigEndian(envelope.Slice(1, 4));
        int cipherLen = envelope.Length - BleConstants.AeadTotalOverheadBytes;

        byte[] nonce = BuildNonce(_recvIvPrefix, _epoch, seq);
        byte[] aad = BuildAad(headerByte, seq);
        byte[] plaintext = new byte[cipherLen];

        using var aes = new AesGcm(_recvKey, BleConstants.AeadTagBytes);
        aes.Decrypt(
            nonce,
            envelope.Slice(BleConstants.AeadHeaderBytes, cipherLen),
            envelope.Slice(BleConstants.AeadHeaderBytes + cipherLen, BleConstants.AeadTagBytes),
            plaintext,
            aad);

        // Only advance replay window AFTER AEAD authentication succeeds.
        ReplayWindow32 window = headerByte == BleConstants.HeaderFastInput ? _fastInputReplay : _controlReplay;
        if (window.CheckAndRecord(seq) != ReplayCheckResult.Accept)
        {
            return null;
        }

        return (headerByte, plaintext);
    }

    private static byte[] BuildNonce(byte[] ivPrefix, uint epoch, uint seq)
    {
        byte[] nonce = new byte[BleConstants.AeadNonceBytes];
        Buffer.BlockCopy(ivPrefix, 0, nonce, 0, BleConstants.IvPrefixBytes);
        BinaryPrimitives.WriteUInt32BigEndian(nonce.AsSpan(4, 4), epoch);
        BinaryPrimitives.WriteUInt32BigEndian(nonce.AsSpan(8, 4), seq);
        return nonce;
    }

    private static byte[] BuildAad(byte headerByte, uint seq)
    {
        byte[] aad = new byte[BleConstants.AeadHeaderBytes];
        aad[0] = headerByte;
        BinaryPrimitives.WriteUInt32BigEndian(aad.AsSpan(1, 4), seq);
        return aad;
    }

    private static byte[] HkdfExtract(byte[] salt, byte[] ikm)
    {
        using var hmac = new HMACSHA256(salt);
        return hmac.ComputeHash(ikm);
    }

    private static byte[] HkdfExpand(byte[] prk, byte[] info, int length)
    {
        byte[] okm = new byte[length];
        byte[] previous = [];
        int offset = 0;
        byte counter = 1;

        using var hmac = new HMACSHA256(prk);
        while (offset < length)
        {
            byte[] input = new byte[previous.Length + info.Length + 1];
            Buffer.BlockCopy(previous, 0, input, 0, previous.Length);
            Buffer.BlockCopy(info, 0, input, previous.Length, info.Length);
            input[^1] = counter++;

            previous = hmac.ComputeHash(input);
            int copy = Math.Min(previous.Length, length - offset);
            Buffer.BlockCopy(previous, 0, okm, offset, copy);
            offset += copy;
        }
        return okm;
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        CryptographicOperations.ZeroMemory(_sendKey);
        CryptographicOperations.ZeroMemory(_sendIvPrefix);
        CryptographicOperations.ZeroMemory(_recvKey);
        CryptographicOperations.ZeroMemory(_recvIvPrefix);
        _controlReplay.Reset();
        _fastInputReplay.Reset();
    }
}
