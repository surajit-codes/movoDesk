using MovoDesk.Protocol;

namespace MovoDesk.Core;

/// <summary>
/// Tracks currently held mouse buttons and keys per session so every teardown path
/// (bye, disconnect, timeout, auth failure, revocation, shutdown) releases them reliably.
/// </summary>
public sealed class InputStateTracker
{
    private readonly object _lock = new();
    private readonly IInputInjector _injector;
    private readonly Dictionary<string, SessionInputState> _bySession = [];

    public InputStateTracker(IInputInjector injector)
    {
        _injector = injector;
    }

    public InputResult MovePointerRelative(string sessionId, int dx, int dy) =>
        _injector.MovePointerRelative(dx, dy);

    public InputResult Scroll(string sessionId, int scrollX, int scrollY) =>
        _injector.Scroll(scrollX, scrollY);

    public InputResult TypeUnicodeText(string sessionId, string text) =>
        _injector.TypeUnicodeText(text);

    public InputResult Media(string sessionId, MediaAction action) =>
        _injector.Media(action);

    public InputResult System(string sessionId, SystemAction action) =>
        _injector.System(action);

    public InputResult MouseButton(string sessionId, MouseButtonCode button, MouseButtonAction action)
    {
        var result = _injector.MouseButton(button, action);
        if (result.Succeeded)
        {
            lock (_lock)
            {
                var state = GetOrCreate_Locked(sessionId);
                if (action == MouseButtonAction.Down)
                {
                    state.HeldButtons.Add(button);
                }
                else if (action == MouseButtonAction.Up)
                {
                    state.HeldButtons.Remove(button);
                }
            }
        }
        return result;
    }

    public InputResult KeyEvent(string sessionId, CanonicalKey key, KeyAction action, ModifierMask modifiers = ModifierMask.None)
    {
        var result = _injector.KeyEvent(key, action, modifiers);
        if (result.Succeeded)
        {
            lock (_lock)
            {
                var state = GetOrCreate_Locked(sessionId);
                if (action == KeyAction.Down)
                {
                    state.HeldKeys.Add(key);
                }
                else if (action == KeyAction.Up)
                {
                    state.HeldKeys.Remove(key);
                }
            }
        }
        return result;
    }

    public void ReleaseAll(string sessionId)
    {
        List<MouseButtonCode> buttonsToRelease = [];
        List<CanonicalKey> keysToRelease = [];

        lock (_lock)
        {
            if (_bySession.Remove(sessionId, out var state))
            {
                buttonsToRelease.AddRange(state.HeldButtons);
                keysToRelease.AddRange(state.HeldKeys);
            }
        }

        foreach (var button in buttonsToRelease)
        {
            _injector.MouseButton(button, MouseButtonAction.Up);
        }
        foreach (var key in keysToRelease)
        {
            _injector.KeyEvent(key, KeyAction.Up, ModifierMask.None);
        }

        _injector.ReleaseAllActiveInputs();
    }

    public (int HeldButtons, int HeldKeys) GetHeldCounts(string sessionId)
    {
        lock (_lock)
        {
            return _bySession.TryGetValue(sessionId, out var state)
                ? (state.HeldButtons.Count, state.HeldKeys.Count)
                : (0, 0);
        }
    }

    private SessionInputState GetOrCreate_Locked(string sessionId)
    {
        if (!_bySession.TryGetValue(sessionId, out var state))
        {
            state = new SessionInputState();
            _bySession[sessionId] = state;
        }
        return state;
    }

    private sealed class SessionInputState
    {
        public HashSet<MouseButtonCode> HeldButtons { get; } = [];
        public HashSet<CanonicalKey> HeldKeys { get; } = [];
    }
}
