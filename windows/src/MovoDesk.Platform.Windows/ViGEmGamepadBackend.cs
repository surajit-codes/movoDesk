using System.Runtime.InteropServices;
using MovoDesk.Core;
using MovoDesk.Protocol;
using Nefarius.ViGEm.Client;
using Nefarius.ViGEm.Client.Exceptions;
using Nefarius.ViGEm.Client.Targets;
using Nefarius.ViGEm.Client.Targets.Xbox360;

namespace MovoDesk.Platform.Windows;

/// <summary>
/// Optional analog Xbox 360 controller backend powered by Nefarius.ViGEm.Client (ViGEmBus 1.22.0).
/// Never bundles or silently installs the kernel driver. If ViGEmBus is absent, SubmitState
/// returns an actionable non-fatal error.
/// </summary>
public sealed class ViGEmGamepadBackend : IVirtualGamepadBackend
{
    public const string ViGEmBusDownloadUrl = "https://github.com/nefarius/ViGEmBus/releases/tag/v1.22.0";

    private readonly object _lock = new();
    private ViGEmClient? _client;
    private IXbox360Controller? _controller;
    private string? _ownerSessionId;
    private bool _driverChecked;
    private bool _driverInstalled;

    public string BackendName => "ViGEmBus (Xbox 360 XInput)";

    public bool IsDriverInstalled
    {
        get
        {
            lock (_lock)
            {
                if (_driverChecked) return _driverInstalled;
                _driverInstalled = ProbeDriverInstalled();
                _driverChecked = true;
                return _driverInstalled;
            }
        }
    }

    public bool IsConnected
    {
        get
        {
            lock (_lock)
            {
                return _controller is not null;
            }
        }
    }

    public void RefreshDriverStatus()
    {
        lock (_lock)
        {
            _driverInstalled = ProbeDriverInstalled();
            _driverChecked = true;
        }
    }

    public InputResult SubmitState(string sessionId, GamepadStateFrame frame)
    {
        lock (_lock)
        {
            if (!EnsureConnectedLocked(sessionId, out string? error))
            {
                return InputResult.Failed("VIGEM_UNAVAILABLE", error ?? "ViGEmBus 1.22.0 is not installed.");
            }

            if (_controller is null)
            {
                return InputResult.Failed("VIGEM_UNAVAILABLE", "Virtual Xbox 360 controller could not be connected.");
            }

            try
            {
                _controller.SetButtonsFull(frame.Buttons);
                _controller.SetAxisValue(Xbox360Axis.LeftThumbX, frame.LeftStickX);
                _controller.SetAxisValue(Xbox360Axis.LeftThumbY, frame.LeftStickY);
                _controller.SetAxisValue(Xbox360Axis.RightThumbX, frame.RightStickX);
                _controller.SetAxisValue(Xbox360Axis.RightThumbY, frame.RightStickY);
                _controller.SetSliderValue(Xbox360Slider.LeftTrigger, frame.LeftTrigger);
                _controller.SetSliderValue(Xbox360Slider.RightTrigger, frame.RightTrigger);
                _controller.SubmitReport();
                return InputResult.Ok;
            }
            catch (Exception ex)
            {
                DisconnectLocked();
                return InputResult.Failed("VIGEM_ERROR", $"Virtual gamepad error: {ex.Message}");
            }
        }
    }

    public void ReleaseSession(string sessionId)
    {
        lock (_lock)
        {
            if (_ownerSessionId is not null && !string.Equals(_ownerSessionId, sessionId, StringComparison.Ordinal))
            {
                return;
            }
            DisconnectLocked();
        }
    }

    private bool EnsureConnectedLocked(string sessionId, out string? error)
    {
        error = null;
        if (_controller is not null)
        {
            _ownerSessionId = sessionId;
            return true;
        }

        if (!RuntimeInformation.IsOSPlatform(OSPlatform.Windows))
        {
            error = "ViGEmBus is only supported on Windows.";
            return false;
        }

        try
        {
            _client ??= new ViGEmClient();
            _driverInstalled = true;
            _driverChecked = true;

            var pad = _client.CreateXbox360Controller();
            pad.AutoSubmitReport = false;
            pad.Connect();
            _controller = pad;
            _ownerSessionId = sessionId;
            return true;
        }
        catch (VigemBusNotFoundException)
        {
            _driverInstalled = false;
            _driverChecked = true;
            error = "ViGEmBus 1.22.0 is not installed on this PC. Install it from Settings to enable analog Xbox 360 mode.";
            return false;
        }
        catch (Exception ex)
        {
            error = $"Failed to initialize virtual Xbox 360 controller: {ex.Message}";
            DisconnectLocked();
            return false;
        }
    }

    private void DisconnectLocked()
    {
        if (_controller is not null)
        {
            try
            {
                _controller.SetButtonsFull(0);
                _controller.SetAxisValue(Xbox360Axis.LeftThumbX, 0);
                _controller.SetAxisValue(Xbox360Axis.LeftThumbY, 0);
                _controller.SetAxisValue(Xbox360Axis.RightThumbX, 0);
                _controller.SetAxisValue(Xbox360Axis.RightThumbY, 0);
                _controller.SetSliderValue(Xbox360Slider.LeftTrigger, 0);
                _controller.SetSliderValue(Xbox360Slider.RightTrigger, 0);
                _controller.SubmitReport();
                _controller.Disconnect();
            }
            catch { }
            _controller = null;
        }
        _ownerSessionId = null;
    }

    private static bool ProbeDriverInstalled()
    {
        if (!RuntimeInformation.IsOSPlatform(OSPlatform.Windows)) return false;
        try
        {
            using var testClient = new ViGEmClient();
            return true;
        }
        catch
        {
            return false;
        }
    }

    public void Dispose()
    {
        lock (_lock)
        {
            DisconnectLocked();
            try { _client?.Dispose(); } catch { }
            _client = null;
        }
    }
}
