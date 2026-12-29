using System.Runtime.InteropServices;
using MovoDesk.Core;
using MovoDesk.Protocol;

namespace MovoDesk.Platform.Windows;

/// <summary>
/// Real Win32 SendInput implementation of IInputInjector.
/// Runs unelevated by default; reports UIPI_BLOCKED cleanly when the foreground window is elevated.
/// </summary>
public sealed class WindowsInputInjector : IInputInjector
{
    private static readonly int InputStructSize = Marshal.SizeOf<Win32Native.INPUT>();

    public InputResult MovePointerRelative(int dx, int dy)
    {
        if (dx == 0 && dy == 0)
        {
            return InputResult.Ok;
        }
        if (UipiDetector.IsForegroundWindowBlockedByUipi())
        {
            return InputResult.UipiBlocked();
        }
        return Send([MouseMoveInput(dx, dy)]);
    }

    public InputResult MouseButton(MouseButtonCode button, MouseButtonAction action)
    {
        if (UipiDetector.IsForegroundWindowBlockedByUipi())
        {
            return InputResult.UipiBlocked();
        }

        uint downFlag = button switch
        {
            MouseButtonCode.Left => Win32Native.MOUSEEVENTF_LEFTDOWN,
            MouseButtonCode.Right => Win32Native.MOUSEEVENTF_RIGHTDOWN,
            MouseButtonCode.Middle => Win32Native.MOUSEEVENTF_MIDDLEDOWN,
            _ => throw new ArgumentOutOfRangeException(nameof(button))
        };
        uint upFlag = button switch
        {
            MouseButtonCode.Left => Win32Native.MOUSEEVENTF_LEFTUP,
            MouseButtonCode.Right => Win32Native.MOUSEEVENTF_RIGHTUP,
            MouseButtonCode.Middle => Win32Native.MOUSEEVENTF_MIDDLEUP,
            _ => throw new ArgumentOutOfRangeException(nameof(button))
        };

        return action switch
        {
            MouseButtonAction.Down => Send([MouseFlagInput(downFlag)]),
            MouseButtonAction.Up => Send([MouseFlagInput(upFlag)]),
            MouseButtonAction.Click => Send([MouseFlagInput(downFlag), MouseFlagInput(upFlag)]),
            _ => throw new ArgumentOutOfRangeException(nameof(action))
        };
    }

    public InputResult Scroll(int scrollX, int scrollY)
    {
        if (scrollX == 0 && scrollY == 0)
        {
            return InputResult.Ok;
        }
        if (UipiDetector.IsForegroundWindowBlockedByUipi())
        {
            return InputResult.UipiBlocked();
        }

        var inputs = new List<Win32Native.INPUT>(2);
        if (scrollY != 0)
        {
            int clampedY = Math.Clamp(scrollY, -120, 120);
            inputs.Add(MouseWheelInput(Win32Native.MOUSEEVENTF_WHEEL, clampedY));
        }
        if (scrollX != 0)
        {
            int clampedX = Math.Clamp(scrollX, -120, 120);
            inputs.Add(MouseWheelInput(Win32Native.MOUSEEVENTF_HWHEEL, clampedX));
        }
        return Send([.. inputs]);
    }

    public InputResult TypeUnicodeText(string text)
    {
        if (string.IsNullOrEmpty(text))
        {
            return InputResult.Ok;
        }
        if (UipiDetector.IsForegroundWindowBlockedByUipi())
        {
            return InputResult.UipiBlocked();
        }

        var inputs = new List<Win32Native.INPUT>(text.Length * 2);
        foreach (char ch in text)
        {
            inputs.Add(UnicodeKeyInput(ch, keyUp: false));
            inputs.Add(UnicodeKeyInput(ch, keyUp: true));
        }
        return Send([.. inputs]);
    }

    public InputResult KeyEvent(CanonicalKey key, KeyAction action, ModifierMask modifiers = ModifierMask.None)
    {
        if (UipiDetector.IsForegroundWindowBlockedByUipi())
        {
            return InputResult.UipiBlocked();
        }

        ushort vk = MapToVirtualKey(key);
        bool extended = IsExtendedKey(key);
        var inputs = new List<Win32Native.INPUT>();

        if (action == KeyAction.Press && modifiers != ModifierMask.None)
        {
            foreach (ushort modVk in GetModifierVirtualKeys(modifiers))
            {
                inputs.Add(VirtualKeyInput(modVk, keyUp: false, extended: modVk == 0x5B));
            }
        }

        if (action == KeyAction.Down)
        {
            inputs.Add(VirtualKeyInput(vk, keyUp: false, extended));
        }
        else if (action == KeyAction.Up)
        {
            inputs.Add(VirtualKeyInput(vk, keyUp: true, extended));
        }
        else
        {
            inputs.Add(VirtualKeyInput(vk, keyUp: false, extended));
            inputs.Add(VirtualKeyInput(vk, keyUp: true, extended));
        }

        if (action == KeyAction.Press && modifiers != ModifierMask.None)
        {
            foreach (ushort modVk in GetModifierVirtualKeys(modifiers).Reverse())
            {
                inputs.Add(VirtualKeyInput(modVk, keyUp: true, extended: modVk == 0x5B));
            }
        }

        return Send([.. inputs]);
    }

    public InputResult Media(MediaAction action)
    {
        if (action == MediaAction.MicMute)
        {
            return WindowsSystemControls.ToggleMicMute();
        }
        if (action == MediaAction.BrightnessUp)
        {
            return WindowsSystemControls.AdjustBrightness(+10);
        }
        if (action == MediaAction.BrightnessDown)
        {
            return WindowsSystemControls.AdjustBrightness(-10);
        }

        ushort vk = action switch
        {
            MediaAction.PlayPause => 0xB3, // VK_MEDIA_PLAY_PAUSE
            MediaAction.Next => 0xB0,      // VK_MEDIA_NEXT_TRACK
            MediaAction.Prev => 0xB1,      // VK_MEDIA_PREV_TRACK
            MediaAction.Stop => 0xB2,      // VK_MEDIA_STOP
            MediaAction.VolUp => 0xAF,     // VK_VOLUME_UP
            MediaAction.VolDown => 0xAE,   // VK_VOLUME_DOWN
            MediaAction.Mute => 0xAD,      // VK_VOLUME_MUTE
            _ => throw new ArgumentOutOfRangeException(nameof(action))
        };
        return Send([
            VirtualKeyInput(vk, keyUp: false, extended: true),
            VirtualKeyInput(vk, keyUp: true, extended: true)
        ]);
    }

    public InputResult System(SystemAction action) => action switch
    {
        SystemAction.LockScreen => Win32Native.LockWorkStation()
            ? InputResult.Ok
            : InputResult.Failed("SYSTEM_ERROR", $"LockWorkStation failed (error {Marshal.GetLastWin32Error()})."),
        SystemAction.SleepPc => Win32Native.SetSuspendState(false, false, false)
            ? InputResult.Ok
            : InputResult.Failed("SYSTEM_ERROR", $"SetSuspendState failed (error {Marshal.GetLastWin32Error()})."),
        _ => InputResult.Failed("CAPABILITY_UNSUPPORTED", $"Unsupported system action: {action}.")
    };

    public void ReleaseAllActiveInputs()
    {
        // Defensive sweep: InputStateTracker already sends exact Up events for every held key/button.
    }

    private static InputResult Send(Win32Native.INPUT[] inputs)
    {
        uint sent = Win32Native.SendInput((uint)inputs.Length, inputs, InputStructSize);
        if (sent == inputs.Length)
        {
            return InputResult.Ok;
        }
        int err = Marshal.GetLastWin32Error();
        if (err == Win32Native.ERROR_ACCESS_DENIED)
        {
            return InputResult.UipiBlocked();
        }
        return InputResult.Failed("SENDINPUT_FAILED", $"SendInput sent {sent}/{inputs.Length} (Win32 error {err}).");
    }

    private static Win32Native.INPUT MouseMoveInput(int dx, int dy) => new()
    {
        type = Win32Native.INPUT_MOUSE,
        u = new Win32Native.InputUnion
        {
            mi = new Win32Native.MOUSEINPUT { dx = dx, dy = dy, dwFlags = Win32Native.MOUSEEVENTF_MOVE }
        }
    };

    private static Win32Native.INPUT MouseFlagInput(uint flags) => new()
    {
        type = Win32Native.INPUT_MOUSE,
        u = new Win32Native.InputUnion
        {
            mi = new Win32Native.MOUSEINPUT { dwFlags = flags }
        }
    };

    private static Win32Native.INPUT MouseWheelInput(uint flags, int delta) => new()
    {
        type = Win32Native.INPUT_MOUSE,
        u = new Win32Native.InputUnion
        {
            mi = new Win32Native.MOUSEINPUT { mouseData = unchecked((uint)delta), dwFlags = flags }
        }
    };

    private static Win32Native.INPUT UnicodeKeyInput(char ch, bool keyUp) => new()
    {
        type = Win32Native.INPUT_KEYBOARD,
        u = new Win32Native.InputUnion
        {
            ki = new Win32Native.KEYBDINPUT
            {
                wVk = 0,
                wScan = ch,
                dwFlags = Win32Native.KEYEVENTF_UNICODE | (keyUp ? Win32Native.KEYEVENTF_KEYUP : 0)
            }
        }
    };

    private static Win32Native.INPUT VirtualKeyInput(ushort vk, bool keyUp, bool extended)
    {
        // Include hardware scan code alongside wVk + KEYEVENTF_EXTENDEDKEY so VK_LWIN (0x5B)
        // and Win chords register reliably across the shell and full-screen apps.
        ushort scan = (ushort)Win32Native.MapVirtualKey(vk, Win32Native.MAPVK_VK_TO_VSC);
        bool isExtended = extended || vk is 0x5B or 0x5C;
        return new()
        {
            type = Win32Native.INPUT_KEYBOARD,
            u = new Win32Native.InputUnion
            {
                ki = new Win32Native.KEYBDINPUT
                {
                    wVk = vk,
                    wScan = scan,
                    dwFlags = (isExtended ? Win32Native.KEYEVENTF_EXTENDEDKEY : 0) | (keyUp ? Win32Native.KEYEVENTF_KEYUP : 0)
                }
            }
        };
    }

    private static IEnumerable<ushort> GetModifierVirtualKeys(ModifierMask modifiers)
    {
        if (modifiers.HasFlag(ModifierMask.Ctrl)) yield return 0xA2;  // VK_LCONTROL
        if (modifiers.HasFlag(ModifierMask.Alt)) yield return 0xA4;   // VK_LMENU
        if (modifiers.HasFlag(ModifierMask.Shift)) yield return 0xA0; // VK_LSHIFT
        if (modifiers.HasFlag(ModifierMask.Win)) yield return 0x5B;   // VK_LWIN
    }

    private static bool IsExtendedKey(CanonicalKey key) => key is
        CanonicalKey.Left or CanonicalKey.Right or CanonicalKey.Up or CanonicalKey.Down or
        CanonicalKey.Home or CanonicalKey.End or CanonicalKey.PageUp or CanonicalKey.PageDown or
        CanonicalKey.Insert or CanonicalKey.Delete or CanonicalKey.RightCtrl or CanonicalKey.RightAlt or
        CanonicalKey.LeftWin or CanonicalKey.RightWin;

    private static ushort MapToVirtualKey(CanonicalKey key) => key switch
    {
        >= CanonicalKey.A and <= CanonicalKey.Z => (ushort)('A' + (key - CanonicalKey.A)),
        >= CanonicalKey.D0 and <= CanonicalKey.D9 => (ushort)('0' + (key - CanonicalKey.D0)),
        >= CanonicalKey.F1 and <= CanonicalKey.F12 => (ushort)(0x70 + (key - CanonicalKey.F1)),
        CanonicalKey.Enter => 0x0D,
        CanonicalKey.Escape => 0x1B,
        CanonicalKey.Backspace => 0x08,
        CanonicalKey.Tab => 0x09,
        CanonicalKey.Space => 0x20,
        CanonicalKey.Left => 0x25,
        CanonicalKey.Up => 0x26,
        CanonicalKey.Right => 0x27,
        CanonicalKey.Down => 0x28,
        CanonicalKey.Home => 0x24,
        CanonicalKey.End => 0x23,
        CanonicalKey.PageUp => 0x21,
        CanonicalKey.PageDown => 0x22,
        CanonicalKey.Insert => 0x2D,
        CanonicalKey.Delete => 0x2E,
        CanonicalKey.LeftCtrl => 0xA2,
        CanonicalKey.RightCtrl => 0xA3,
        CanonicalKey.LeftAlt => 0xA4,
        CanonicalKey.RightAlt => 0xA5,
        CanonicalKey.LeftShift => 0xA0,
        CanonicalKey.RightShift => 0xA1,
        CanonicalKey.LeftWin => 0x5B,
        CanonicalKey.RightWin => 0x5C,
        _ => throw new ArgumentOutOfRangeException(nameof(key))
    };
}
