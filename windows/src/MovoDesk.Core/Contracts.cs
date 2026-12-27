using MovoDesk.Protocol;

namespace MovoDesk.Core;

public enum SessionState
{
    Connecting,
    HelloExchanged,
    PairingPending,
    AuthChallenge,
    Authenticated,
    Closing,
    Closed
}

[Flags]
public enum ModifierMask
{
    None = 0,
    Ctrl = 1 << 0,
    Alt = 1 << 1,
    Shift = 1 << 2,
    Win = 1 << 3
}

public enum KeyAction
{
    Up,
    Down,
    Press
}

public enum CanonicalKey
{
    A, B, C, D, E, F, G, H, I, J, K, L, M,
    N, O, P, Q, R, S, T, U, V, W, X, Y, Z,
    D0, D1, D2, D3, D4, D5, D6, D7, D8, D9,
    Enter, Escape, Backspace, Tab, Space,
    Left, Right, Up, Down,
    Home, End, PageUp, PageDown, Insert, Delete,
    F1, F2, F3, F4, F5, F6, F7, F8, F9, F10, F11, F12,
    LeftCtrl, RightCtrl, LeftAlt, RightAlt, LeftShift, RightShift, LeftWin, RightWin
}

public enum MediaAction
{
    PlayPause,
    Next,
    Prev,
    Stop,
    VolUp,
    VolDown,
    Mute,
    MicMute,
    BrightnessUp,
    BrightnessDown
}

public enum SystemAction
{
    LockScreen,
    SleepPc
}

public sealed record InputResult(bool Succeeded, string? ErrorCode = null, string? Message = null)
{
    public static readonly InputResult Ok = new(true);
    public static InputResult UipiBlocked(string detail = "Active foreground window is elevated; MovoDesk runs unelevated.") =>
        new(false, "UIPI_BLOCKED", detail);
    public static InputResult Failed(string code, string message) => new(false, code, message);
}

/// <summary>
/// Platform-agnostic contract implemented by OS-specific input injectors (Windows SendInput in M3).
/// </summary>
public interface IInputInjector
{
    InputResult MovePointerRelative(int dx, int dy);
    InputResult MouseButton(MouseButtonCode button, MouseButtonAction action);
    InputResult Scroll(int scrollX, int scrollY);
    InputResult TypeUnicodeText(string text);
    InputResult KeyEvent(CanonicalKey key, KeyAction action, ModifierMask modifiers = ModifierMask.None);
    InputResult Media(MediaAction action);
    InputResult System(SystemAction action);
    void ReleaseAllActiveInputs();
}

/// <summary>
/// Platform-agnostic contract for OS-protected key/credential storage.
/// </summary>
public interface ISecureStore
{
    bool HasDevice(string deviceId);
}
