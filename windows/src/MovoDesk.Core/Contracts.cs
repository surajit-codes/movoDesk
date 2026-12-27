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

/// <summary>
/// Platform-agnostic contract implemented by OS-specific input injectors (implemented in M3).
/// </summary>
public interface IInputInjector
{
    void ReleaseAllActiveInputs();
}

/// <summary>
/// Platform-agnostic contract for OS-protected key/credential storage (implemented in M2).
/// </summary>
public interface ISecureStore
{
    bool HasDevice(string deviceId);
}
