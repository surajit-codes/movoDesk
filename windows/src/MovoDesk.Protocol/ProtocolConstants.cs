namespace MovoDesk.Protocol;

/// <summary>
/// Shared constants for MovoDesk wire protocol v1.
/// </summary>
public static class ProtocolConstants
{
    public const int MajorVersion = 1;
    public const int MinorVersion = 0;
    public const int MaxJsonFrameBytes = 65_536;
    public const float DefaultPointerScale = 0.25f;

    public const byte OpcodePointerDelta = 0x01;
    public const byte OpcodeScrollDelta = 0x02;
    public const byte OpcodeButtonEvent = 0x03;
    public const byte OpcodeGamepadState = 0x04;

    public const int PointerDeltaFrameLength = 9;
    public const int ScrollDeltaFrameLength = 8;
    public const int ButtonEventFrameLength = 5;
    public const int GamepadStateFrameLength = 15;

    public const byte PointerFlagAirMouse = 0x01;
    public const byte PointerFlagCoalesced = 0x02;
    public const byte PointerFlagsAllowedMask = PointerFlagAirMouse | PointerFlagCoalesced;

    public const int EcdsaP256ScalarLength = 32;
    public const int EcdsaP1363SignatureLength = 64;
}
