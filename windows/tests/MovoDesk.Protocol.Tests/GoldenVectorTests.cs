using System.Text.Json;
using MovoDesk.Protocol;
using Xunit;

namespace MovoDesk.Protocol.Tests;

public sealed class GoldenVectorTests
{
    private static JsonDocument LoadVectors()
    {
        string path = Path.GetFullPath(Path.Combine(
            AppContext.BaseDirectory,
            "..", "..", "..", "..", "..", "..",
            "protocol", "test-vectors", "v1-vectors.json"));

        Assert.True(File.Exists(path), $"Golden vectors file not found at: {path}");
        return JsonDocument.Parse(File.ReadAllText(path));
    }

    [Fact]
    public void ControlEnvelopes_MatchGoldenVectors()
    {
        using var doc = LoadVectors();
        foreach (var item in doc.RootElement.GetProperty("controlEnvelopes").EnumerateArray())
        {
            string rawJson = item.GetProperty("json").GetString()!;
            var env = ControlEnvelopeCodec.Decode(rawJson);

            Assert.Equal(item.GetProperty("expectedV").GetInt32(), env.Version);
            Assert.Equal(item.GetProperty("expectedType").GetString(), env.Type);
            Assert.Equal(
                item.GetProperty("expectedId").ValueKind == JsonValueKind.Null ? null : item.GetProperty("expectedId").GetString(),
                env.Id);
            Assert.Equal(item.GetProperty("expectedSeq").GetUInt32(), env.Sequence);
            Assert.Equal(item.GetProperty("expectedTs").GetInt64(), env.TimestampMs);

            string reEncoded = ControlEnvelopeCodec.Encode(env);
            var roundTrip = ControlEnvelopeCodec.Decode(reEncoded);
            Assert.Equal(env.Type, roundTrip.Type);
            Assert.Equal(env.Sequence, roundTrip.Sequence);
        }
    }

    [Fact]
    public void ControlEnvelope_RejectsOversizedAndZeroSeq()
    {
        string huge = new('a', ProtocolConstants.MaxJsonFrameBytes + 1);
        Assert.Throws<FormatException>(() => ControlEnvelopeCodec.Decode(huge));

        string zeroSeq = "{\"v\":1,\"type\":\"session.ping\",\"id\":null,\"seq\":0,\"ts\":1,\"payload\":{}}";
        Assert.Throws<FormatException>(() => ControlEnvelopeCodec.Decode(zeroSeq));
    }

    [Fact]
    public void BinaryFrames_MatchGoldenVectors()
    {
        using var doc = LoadVectors();
        foreach (var item in doc.RootElement.GetProperty("binaryFrames").EnumerateArray())
        {
            byte[] expectedBytes = Convert.FromHexString(item.GetProperty("hex").GetString()!);
            var decoded = BinaryFrameCodec.Decode(expectedBytes);
            byte[] reEncoded = BinaryFrameCodec.Encode(decoded);

            Assert.Equal(expectedBytes, reEncoded);
            Assert.Equal(item.GetProperty("seq").GetUInt16(), decoded.Sequence);

            switch (decoded)
            {
                case PointerDeltaFrame p:
                    Assert.Equal(item.GetProperty("dx").GetInt16(), p.Dx);
                    Assert.Equal(item.GetProperty("dy").GetInt16(), p.Dy);
                    Assert.Equal(item.GetProperty("isAirMouse").GetBoolean(), p.IsAirMouse);
                    Assert.Equal(item.GetProperty("coalesced").GetBoolean(), p.Coalesced);
                    break;
                case ScrollDeltaFrame s:
                    Assert.Equal(item.GetProperty("scrollX").GetInt16(), s.ScrollX);
                    Assert.Equal(item.GetProperty("scrollY").GetInt16(), s.ScrollY);
                    break;
                case ButtonEventFrame b:
                    Assert.Equal((MouseButtonCode)item.GetProperty("button").GetByte(), b.Button);
                    Assert.Equal((MouseButtonAction)item.GetProperty("action").GetByte(), b.Action);
                    break;
                case GamepadStateFrame g:
                    Assert.Equal(item.GetProperty("buttons").GetUInt16(), g.Buttons);
                    Assert.Equal(item.GetProperty("lx").GetInt16(), g.LeftStickX);
                    Assert.Equal(item.GetProperty("ly").GetInt16(), g.LeftStickY);
                    Assert.Equal(item.GetProperty("rx").GetInt16(), g.RightStickX);
                    Assert.Equal(item.GetProperty("ry").GetInt16(), g.RightStickY);
                    Assert.Equal(item.GetProperty("lt").GetByte(), g.LeftTrigger);
                    Assert.Equal(item.GetProperty("rt").GetByte(), g.RightTrigger);
                    break;
                default:
                    Assert.Fail($"Unexpected frame type: {decoded.GetType().Name}");
                    break;
            }
        }
    }

    [Fact]
    public void MalformedBinaryFrames_AreRejected()
    {
        using var doc = LoadVectors();
        foreach (var item in doc.RootElement.GetProperty("malformedBinaryFrames").EnumerateArray())
        {
            byte[] bytes = Convert.FromHexString(item.GetProperty("hex").GetString()!);
            Assert.Throws<FormatException>(() => BinaryFrameCodec.Decode(bytes));
        }
    }

    [Fact]
    public void ReplayWindow_MatchesGoldenWraparoundSequence()
    {
        using var doc = LoadVectors();
        var window = new ReplayWindow();

        foreach (var item in doc.RootElement.GetProperty("replayWindowCases").EnumerateArray())
        {
            ushort seq = item.GetProperty("seq").GetUInt16();
            var expected = Enum.Parse<ReplayCheckResult>(item.GetProperty("expected").GetString()!);
            Assert.Equal(expected, window.CheckAndRecord(seq));
        }

        window.Reset();
        Assert.Equal(ReplayCheckResult.Accept, window.CheckAndRecord(0));
    }

    [Fact]
    public void EcdsaP1363DerConversion_MatchesGoldenVectors()
    {
        using var doc = LoadVectors();
        foreach (var item in doc.RootElement.GetProperty("ecdsaP1363DerVectors").EnumerateArray())
        {
            byte[] p1363 = Convert.FromHexString(item.GetProperty("p1363Hex").GetString()!);
            byte[] expectedDer = Convert.FromHexString(item.GetProperty("derHex").GetString()!);

            Assert.Equal(expectedDer, EcdsaSignatureFormat.P1363ToDer(p1363));
            Assert.Equal(p1363, EcdsaSignatureFormat.DerToP1363(expectedDer));
        }
    }

    [Fact]
    public void TranscriptBuilder_UsesBigEndianLengthPrefixing()
    {
        byte[] bytes = new TranscriptBuilder()
            .AppendUtf8("MovoDesk-Auth-v1")
            .AppendBytes([0x0A, 0x0B])
            .Build();

        // 2 + 16 + 2 + 2 = 22 bytes
        Assert.Equal(22, bytes.Length);
        Assert.Equal(0x00, bytes[0]);
        Assert.Equal(16, bytes[1]);
        Assert.Equal(0x00, bytes[18]);
        Assert.Equal(0x02, bytes[19]);
        Assert.Equal(0x0A, bytes[20]);
        Assert.Equal(0x0B, bytes[21]);
    }
}
