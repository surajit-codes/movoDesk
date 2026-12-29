using System.Buffers.Binary;

namespace MovoDesk.Protocol;

public enum MouseButtonCode : byte
{
    Left = 1,
    Right = 2,
    Middle = 3
}

public enum MouseButtonAction : byte
{
    Up = 0,
    Down = 1,
    Click = 2
}

public abstract record BinaryFrame(ushort Sequence);

public sealed record PointerDeltaFrame(
    ushort Sequence,
    short Dx,
    short Dy,
    bool IsAirMouse,
    bool Coalesced
) : BinaryFrame(Sequence);

public sealed record ScrollDeltaFrame(
    ushort Sequence,
    short ScrollX,
    short ScrollY
) : BinaryFrame(Sequence);

public sealed record ButtonEventFrame(
    ushort Sequence,
    MouseButtonCode Button,
    MouseButtonAction Action
) : BinaryFrame(Sequence);

public sealed record GamepadStateFrame(
    ushort Sequence,
    ushort Buttons,
    short LeftStickX,
    short LeftStickY,
    short RightStickX,
    short RightStickY,
    byte LeftTrigger,
    byte RightTrigger
) : BinaryFrame(Sequence);

/// <summary>
/// Little-endian codec for MovoDesk v1 binary fast-path frames (opcodes 0x01..0x04).
/// </summary>
public static class BinaryFrameCodec
{
    public static byte[] Encode(BinaryFrame frame) => frame switch
    {
        PointerDeltaFrame p => EncodePointerDelta(p),
        ScrollDeltaFrame s => EncodeScrollDelta(s),
        ButtonEventFrame b => EncodeButtonEvent(b),
        GamepadStateFrame g => EncodeGamepadState(g),
        _ => throw new ArgumentOutOfRangeException(nameof(frame), $"Unsupported frame type: {frame.GetType().Name}")
    };

    private static byte[] EncodePointerDelta(PointerDeltaFrame p)
    {
        var buffer = new byte[ProtocolConstants.PointerDeltaFrameLength];
        buffer[0] = ProtocolConstants.OpcodePointerDelta;
        BinaryPrimitives.WriteUInt16LittleEndian(buffer.AsSpan(1, 2), p.Sequence);
        BinaryPrimitives.WriteInt16LittleEndian(buffer.AsSpan(3, 2), p.Dx);
        BinaryPrimitives.WriteInt16LittleEndian(buffer.AsSpan(5, 2), p.Dy);
        byte flags = 0;
        if (p.IsAirMouse) flags |= ProtocolConstants.PointerFlagAirMouse;
        if (p.Coalesced) flags |= ProtocolConstants.PointerFlagCoalesced;
        buffer[7] = flags;
        buffer[8] = 0x00;
        return buffer;
    }

    private static byte[] EncodeScrollDelta(ScrollDeltaFrame s)
    {
        var buffer = new byte[ProtocolConstants.ScrollDeltaFrameLength];
        buffer[0] = ProtocolConstants.OpcodeScrollDelta;
        BinaryPrimitives.WriteUInt16LittleEndian(buffer.AsSpan(1, 2), s.Sequence);
        BinaryPrimitives.WriteInt16LittleEndian(buffer.AsSpan(3, 2), s.ScrollX);
        BinaryPrimitives.WriteInt16LittleEndian(buffer.AsSpan(5, 2), s.ScrollY);
        buffer[7] = 0x00;
        return buffer;
    }

    private static byte[] EncodeButtonEvent(ButtonEventFrame b)
    {
        var buffer = new byte[ProtocolConstants.ButtonEventFrameLength];
        buffer[0] = ProtocolConstants.OpcodeButtonEvent;
        BinaryPrimitives.WriteUInt16LittleEndian(buffer.AsSpan(1, 2), b.Sequence);
        buffer[3] = (byte)b.Button;
        buffer[4] = (byte)b.Action;
        return buffer;
    }

    private static byte[] EncodeGamepadState(GamepadStateFrame g)
    {
        var buffer = new byte[ProtocolConstants.GamepadStateFrameLength];
        buffer[0] = ProtocolConstants.OpcodeGamepadState;
        BinaryPrimitives.WriteUInt16LittleEndian(buffer.AsSpan(1, 2), g.Sequence);
        BinaryPrimitives.WriteUInt16LittleEndian(buffer.AsSpan(3, 2), g.Buttons);
        BinaryPrimitives.WriteInt16LittleEndian(buffer.AsSpan(5, 2), g.LeftStickX);
        BinaryPrimitives.WriteInt16LittleEndian(buffer.AsSpan(7, 2), g.LeftStickY);
        BinaryPrimitives.WriteInt16LittleEndian(buffer.AsSpan(9, 2), g.RightStickX);
        BinaryPrimitives.WriteInt16LittleEndian(buffer.AsSpan(11, 2), g.RightStickY);
        buffer[13] = g.LeftTrigger;
        buffer[14] = g.RightTrigger;
        return buffer;
    }

    public static BinaryFrame Decode(ReadOnlySpan<byte> data)
    {
        if (data.Length == 0)
        {
            throw new FormatException("Binary frame is empty.");
        }

        byte opcode = data[0];
        return opcode switch
        {
            ProtocolConstants.OpcodePointerDelta => DecodePointerDelta(data),
            ProtocolConstants.OpcodeScrollDelta => DecodeScrollDelta(data),
            ProtocolConstants.OpcodeButtonEvent => DecodeButtonEvent(data),
            ProtocolConstants.OpcodeGamepadState => DecodeGamepadState(data),
            _ => throw new FormatException($"Unknown binary opcode: 0x{opcode:X2}.")
        };
    }

    private static PointerDeltaFrame DecodePointerDelta(ReadOnlySpan<byte> data)
    {
        if (data.Length != ProtocolConstants.PointerDeltaFrameLength)
        {
            throw new FormatException($"POINTER_DELTA frame must be exactly {ProtocolConstants.PointerDeltaFrameLength} bytes, got {data.Length}.");
        }

        byte flags = data[7];
        if ((flags & ~ProtocolConstants.PointerFlagsAllowedMask) != 0)
        {
            throw new FormatException($"POINTER_DELTA reserved flag bits must be zero, got 0x{flags:X2}.");
        }
        if (data[8] != 0x00)
        {
            throw new FormatException($"POINTER_DELTA reserved byte must be 0x00, got 0x{data[8]:X2}.");
        }

        return new PointerDeltaFrame(
            Sequence: BinaryPrimitives.ReadUInt16LittleEndian(data.Slice(1, 2)),
            Dx: BinaryPrimitives.ReadInt16LittleEndian(data.Slice(3, 2)),
            Dy: BinaryPrimitives.ReadInt16LittleEndian(data.Slice(5, 2)),
            IsAirMouse: (flags & ProtocolConstants.PointerFlagAirMouse) != 0,
            Coalesced: (flags & ProtocolConstants.PointerFlagCoalesced) != 0
        );
    }

    private static ScrollDeltaFrame DecodeScrollDelta(ReadOnlySpan<byte> data)
    {
        if (data.Length != ProtocolConstants.ScrollDeltaFrameLength)
        {
            throw new FormatException($"SCROLL_DELTA frame must be exactly {ProtocolConstants.ScrollDeltaFrameLength} bytes, got {data.Length}.");
        }
        if (data[7] != 0x00)
        {
            throw new FormatException($"SCROLL_DELTA reserved flags byte must be 0x00, got 0x{data[7]:X2}.");
        }

        return new ScrollDeltaFrame(
            Sequence: BinaryPrimitives.ReadUInt16LittleEndian(data.Slice(1, 2)),
            ScrollX: BinaryPrimitives.ReadInt16LittleEndian(data.Slice(3, 2)),
            ScrollY: BinaryPrimitives.ReadInt16LittleEndian(data.Slice(5, 2))
        );
    }

    private static ButtonEventFrame DecodeButtonEvent(ReadOnlySpan<byte> data)
    {
        if (data.Length != ProtocolConstants.ButtonEventFrameLength)
        {
            throw new FormatException($"BUTTON_EVENT frame must be exactly {ProtocolConstants.ButtonEventFrameLength} bytes, got {data.Length}.");
        }

        byte buttonByte = data[3];
        byte actionByte = data[4];
        if (buttonByte is < 1 or > 3)
        {
            throw new FormatException($"Invalid mouse button code: {buttonByte}.");
        }
        if (actionByte is > 2)
        {
            throw new FormatException($"Invalid mouse button action code: {actionByte}.");
        }

        return new ButtonEventFrame(
            Sequence: BinaryPrimitives.ReadUInt16LittleEndian(data.Slice(1, 2)),
            Button: (MouseButtonCode)buttonByte,
            Action: (MouseButtonAction)actionByte
        );
    }

    private static GamepadStateFrame DecodeGamepadState(ReadOnlySpan<byte> data)
    {
        if (data.Length != ProtocolConstants.GamepadStateFrameLength)
        {
            throw new FormatException($"GAMEPAD_STATE frame must be exactly {ProtocolConstants.GamepadStateFrameLength} bytes, got {data.Length}.");
        }

        return new GamepadStateFrame(
            Sequence: BinaryPrimitives.ReadUInt16LittleEndian(data.Slice(1, 2)),
            Buttons: BinaryPrimitives.ReadUInt16LittleEndian(data.Slice(3, 2)),
            LeftStickX: BinaryPrimitives.ReadInt16LittleEndian(data.Slice(5, 2)),
            LeftStickY: BinaryPrimitives.ReadInt16LittleEndian(data.Slice(7, 2)),
            RightStickX: BinaryPrimitives.ReadInt16LittleEndian(data.Slice(9, 2)),
            RightStickY: BinaryPrimitives.ReadInt16LittleEndian(data.Slice(11, 2)),
            LeftTrigger: data[13],
            RightTrigger: data[14]
        );
    }
}
