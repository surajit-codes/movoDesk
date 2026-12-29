using MovoDesk.Protocol;

namespace MovoDesk.Core;

/// <summary>
/// Abstraction for analog virtual gamepad emulation backends on Windows.
/// Allows swapping ViGEmBus for a future backend (e.g., VIIPER / usbip-win2)
/// without rewriting protocol or UI layers.
/// </summary>
public interface IVirtualGamepadBackend : IDisposable
{
    string BackendName { get; }
    bool IsDriverInstalled { get; }
    bool IsConnected { get; }

    /// <summary>
    /// Applies a full analog Xbox 360 gamepad state snapshot.
    /// Returns a failed result gracefully when the optional kernel driver is unavailable.
    /// </summary>
    InputResult SubmitState(string sessionId, GamepadStateFrame frame);

    /// <summary>
    /// Zeroes all sticks/triggers, releases every button, and disconnects the virtual pad
    /// for the given session (called on disconnect, timeout, quit, or Back press).
    /// </summary>
    void ReleaseSession(string sessionId);
}
