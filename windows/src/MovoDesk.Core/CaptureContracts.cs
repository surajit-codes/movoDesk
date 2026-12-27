namespace MovoDesk.Core;

public sealed record ScreenshotResult(
    bool Succeeded,
    string? FileName = null,
    string? Directory = null,
    long Bytes = 0,
    string? ErrorCode = null,
    string? Message = null
);

public sealed record RecordingStateResult(
    bool Succeeded,
    bool IsRecording,
    int FrameCount = 0,
    string? OutputPath = null,
    string? ErrorCode = null,
    string? Message = null
);

/// <summary>
/// Explicit host-side consent flags (both default to false — opt-in on Windows desktop UI).
/// </summary>
public sealed class CaptureConsentPolicy
{
    public bool AllowScreenshotCapture { get; set; }
    public bool AllowScreenRecording { get; set; }
}

/// <summary>
/// Platform-agnostic contract for local screenshot capture and frame-based screen recording.
/// Implemented by WindowsScreenCaptureService on Windows (v1.x).
/// </summary>
public interface IScreenCaptureService
{
    bool IsRecording { get; }
    string? ActiveRecordingPath { get; }
    int RecordedFrameCount { get; }

    ScreenshotResult CaptureScreenshot();
    RecordingStateResult StartRecording();
    RecordingStateResult StopRecording();
}
