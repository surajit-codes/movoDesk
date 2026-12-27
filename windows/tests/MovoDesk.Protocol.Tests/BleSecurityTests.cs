using System.Security.Cryptography;
using System.Text;
using MovoDesk.Protocol;
using Xunit;

namespace MovoDesk.Protocol.Tests;

public sealed class BleSecurityTests
{
    [Fact]
    public void EcdhHkdfAesGcm_RoundTrips_AndRejectsTamperedTagAndReplay()
    {
        using var clientEcdh = ECDiffieHellman.Create(ECCurve.NamedCurves.nistP256);
        using var hostEcdh = ECDiffieHellman.Create(ECCurve.NamedCurves.nistP256);

        byte[] clientSecret = clientEcdh.DeriveRawSecretAgreement(hostEcdh.PublicKey);
        byte[] hostSecret = hostEcdh.DeriveRawSecretAgreement(clientEcdh.PublicKey);
        Assert.Equal(clientSecret, hostSecret);

        byte[] cNonce = RandomNumberGenerator.GetBytes(32);
        byte[] hNonce = RandomNumberGenerator.GetBytes(32);

        using var clientCrypto = BleSessionCrypto.Derive(clientSecret, cNonce, hNonce, isHost: false);
        using var hostCrypto = BleSessionCrypto.Derive(hostSecret, cNonce, hNonce, isHost: true);

        byte[] fastPayload = BinaryFrameCodec.Encode(new PointerDeltaFrame(1, 12, -8, true, false));
        byte[] encrypted = clientCrypto.Encrypt(BleConstants.HeaderFastInput, fastPayload);
        Assert.Equal(30, encrypted.Length); // 9B pointer frame + 21B AEAD overhead

        // Valid decrypt
        var decrypted = hostCrypto.DecryptAndCheckReplay(encrypted);
        Assert.NotNull(decrypted);
        Assert.Equal(BleConstants.HeaderFastInput, decrypted!.Value.HeaderByte);
        Assert.Equal(fastPayload, decrypted.Value.Plaintext);

        // Duplicate replay dropped
        Assert.Null(hostCrypto.DecryptAndCheckReplay(encrypted));

        // Tampered tag rejected
        byte[] tampered = (byte[])encrypted.Clone();
        tampered[^1] ^= 0xFF;
        Assert.ThrowsAny<CryptographicException>(() => hostCrypto.DecryptAndCheckReplay(tampered));
    }

    [Fact]
    public void ReplayWindow32_RejectsDuplicatesAndTooOld()
    {
        var window = new ReplayWindow32();
        Assert.Equal(ReplayCheckResult.Accept, window.CheckAndRecord(1));
        Assert.Equal(ReplayCheckResult.Duplicate, window.CheckAndRecord(1));
        Assert.Equal(ReplayCheckResult.Accept, window.CheckAndRecord(100));
        Assert.Equal(ReplayCheckResult.Accept, window.CheckAndRecord(50));
        Assert.Equal(ReplayCheckResult.Duplicate, window.CheckAndRecord(50));
        Assert.Equal(ReplayCheckResult.TooOld, window.CheckAndRecord(10));
    }

    [Fact]
    public void ChunkCodec_SplitsAndReassembles_AtMinimumAttMtu23()
    {
        byte[] handshakeJson = Encoding.UTF8.GetBytes(new string('A', 380));
        var chunks = BleChunkCodec.Split(handshakeJson, attMtu: BleConstants.MinimumAttMtu);
        Assert.True(chunks.Count > 15);
        Assert.All(chunks, c => Assert.InRange(c.Length, 1, 20));

        var reassembler = new BleChunkCodec.Reassembler();
        byte[]? result = null;
        foreach (byte[] chunk in chunks)
        {
            result = reassembler.Feed(chunk);
        }
        Assert.Equal(handshakeJson, result);

        // Also test 30-byte encrypted pointer delta at MTU=23 (splits into 2 chunks)
        byte[] encFrame = Enumerable.Range(0, 30).Select(i => (byte)i).ToArray();
        var smallChunks = BleChunkCodec.Split(encFrame, attMtu: 23);
        Assert.Equal(2, smallChunks.Count);
        Assert.Null(reassembler.Feed(smallChunks[0]));
        Assert.Equal(encFrame, reassembler.Feed(smallChunks[1]));
    }
}
