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
/// Explicit host-side consent flags (all default to false — opt-in on Windows desktop UI).
/// </summary>
public sealed class CaptureConsentPolicy
{
    public bool AllowScreenshotCapture { get; set; }
    public bool AllowScreenRecording { get; set; }
    public bool AllowScreenPreview { get; set; }
    public bool AllowClipboardSync { get; set; }
    public bool AllowAutoOpenLinks { get; set; }
    public bool AllowFileBrowsing { get; set; } = true;
}

/// <summary>
/// Platform-agnostic contract for local screenshot capture, frame-based screen recording,
/// and opt-in resized JPEG live preview.
/// </summary>
public interface IScreenCaptureService
{
    bool IsRecording { get; }
    string? ActiveRecordingPath { get; }
    int RecordedFrameCount { get; }

    ScreenshotResult CaptureScreenshot();
    RecordingStateResult StartRecording();
    RecordingStateResult StopRecording();
    byte[]? CapturePreviewJpeg(int maxWidth = 960, long quality = 65) => null;
}
