using System.Text;
using System.Text.Json;
using System.Text.Json.Serialization;

namespace MovoDesk.Protocol;

/// <summary>
/// JSON control-plane envelope for MovoDesk v1.
/// </summary>
public sealed record ControlEnvelope(
    [property: JsonPropertyName("v")] int Version,
    [property: JsonPropertyName("type")] string Type,
    [property: JsonPropertyName("id")] string? Id,
    [property: JsonPropertyName("seq")] uint Sequence,
    [property: JsonPropertyName("ts")] long TimestampMs,
    [property: JsonPropertyName("payload")] JsonElement Payload
);

public static class ControlEnvelopeCodec
{
    private static readonly JsonSerializerOptions SerializerOptions = new()
    {
        PropertyNamingPolicy = JsonNamingPolicy.CamelCase,
        DefaultIgnoreCondition = JsonIgnoreCondition.Never
    };

    public static string Encode(ControlEnvelope envelope)
    {
        ValidateEnvelope(envelope);
        var json = JsonSerializer.Serialize(envelope, SerializerOptions);
        if (Encoding.UTF8.GetByteCount(json) > ProtocolConstants.MaxJsonFrameBytes)
        {
            throw new FormatException($"Control envelope exceeds max size of {ProtocolConstants.MaxJsonFrameBytes} bytes.");
        }
        return json;
    }

    public static ControlEnvelope Decode(string json)
    {
        if (string.IsNullOrWhiteSpace(json))
        {
            throw new FormatException("Control envelope JSON cannot be empty.");
        }

        if (Encoding.UTF8.GetByteCount(json) > ProtocolConstants.MaxJsonFrameBytes)
        {
            throw new FormatException($"Control envelope exceeds max size of {ProtocolConstants.MaxJsonFrameBytes} bytes.");
        }

        using var doc = JsonDocument.Parse(json);
        if (doc.RootElement.ValueKind != JsonValueKind.Object)
        {
            throw new FormatException("Control envelope root must be a JSON object.");
        }

        var envelope = doc.RootElement.Deserialize<ControlEnvelope>(SerializerOptions)
            ?? throw new FormatException("Failed to deserialize control envelope.");

        ValidateEnvelope(envelope);
        return envelope;
    }

    private static void ValidateEnvelope(ControlEnvelope envelope)
    {
        if (envelope.Version != ProtocolConstants.MajorVersion)
        {
            throw new FormatException($"Unsupported protocol version: {envelope.Version}.");
        }
        if (string.IsNullOrWhiteSpace(envelope.Type))
        {
            throw new FormatException("Envelope 'type' must be non-empty.");
        }
        if (envelope.Sequence == 0)
        {
            throw new FormatException("Control envelope 'seq' must be >= 1.");
        }
        if (envelope.Payload.ValueKind != JsonValueKind.Object)
        {
            throw new FormatException("Envelope 'payload' must be a JSON object.");
        }
    }
}
