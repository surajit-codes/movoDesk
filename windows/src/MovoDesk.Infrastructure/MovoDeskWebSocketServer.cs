using System.Collections.Concurrent;
using System.Net;
using System.Net.WebSockets;
using System.Security.Cryptography;
using System.Text;
using Microsoft.AspNetCore.Builder;
using Microsoft.AspNetCore.Hosting;
using Microsoft.AspNetCore.Http;
using MovoDesk.Core;
using MovoDesk.Protocol;

namespace MovoDesk.Infrastructure;

/// <summary>
/// Kestrel-hosted local TLS WebSocket server at wss://0.0.0.0:{port}/ws/v1.
/// Enforces max JSON frame size (65,536 bytes) and delegates all protocol/auth logic to SessionManager.
/// </summary>
public sealed class MovoDeskWebSocketServer : IAsyncDisposable
{
    public const int DefaultPort = 47650;

    private readonly DpapiHostIdentityProvider _hostIdentity;
    private readonly SessionManager _sessionManager;
    private readonly Func<string, int, byte[]?>? _thumbnailProvider;
    private WebApplication? _app;

    public int Port { get; private set; } = DefaultPort;
    public bool IsRunning => _app is not null;

    public MovoDeskWebSocketServer(
        DpapiHostIdentityProvider hostIdentity,
        SessionManager sessionManager,
        Func<string, int, byte[]?>? thumbnailProvider = null)
    {
        _hostIdentity = hostIdentity;
        _sessionManager = sessionManager;
        _thumbnailProvider = thumbnailProvider;
    }

    public async Task StartAsync(int port = DefaultPort, CancellationToken ct = default)
    {
        if (_app is not null)
        {
            return;
        }

        Port = port;
        var builder = WebApplication.CreateSlimBuilder();
        builder.WebHost.ConfigureKestrel(options =>
        {
            options.Listen(IPAddress.Any, port, listen =>
            {
                listen.UseHttps(_hostIdentity.TlsCertificate);
            });
            options.Limits.MaxRequestBodySize = SessionManager.DefaultMaxUploadBytes;
        });

        var app = builder.Build();
        app.UseWebSockets(new WebSocketOptions
        {
            KeepAliveInterval = TimeSpan.FromSeconds(15)
        });

        app.Map("/ws/v1", HandleWebSocketRequestAsync);
        app.MapPut("/api/v1/files", HandleFileUploadAsync);
        app.MapPut("/api/v1/clipboard", HandleClipboardUploadAsync);
        app.MapGet("/api/v1/files/list", HandleListPcFilesAsync);
        app.MapGet("/api/v1/files/stream", HandleStreamPcFileAsync);
        app.MapGet("/api/v1/files/thumb", HandleFileThumbnailAsync);
        app.MapPut("/api/v1/mirror", HandlePhoneMirrorFrameAsync);
        app.MapPut("/api/v1/camera/frame", HandlePhoneCameraFrameAsync);
        app.MapPut("/api/v1/camera/audio", HandlePhoneCameraAudioAsync);
        app.MapGet("/api/v1/host/push/{token}", HandleHostPushDownloadAsync);

        await app.StartAsync(ct);
        _app = app;
    }

    public async Task StopAsync(CancellationToken ct = default)
    {
        var app = _app;
        _app = null;
        if (app is not null)
        {
            await app.StopAsync(ct);
            await app.DisposeAsync();
        }
    }

    private sealed record HostPushEntry(string FullPath, string FileName, long SizeBytes, DateTimeOffset ExpiresAtUtc);
    private readonly ConcurrentDictionary<string, HostPushEntry> _hostPushFiles = new();

    public string RegisterHostPushFile(string fullPath, TimeSpan? ttl = null)
    {
        var fi = new FileInfo(fullPath);
        if (!fi.Exists) throw new FileNotFoundException("File not found.", fullPath);
        byte[] raw = RandomNumberGenerator.GetBytes(24);
        string token = Convert.ToBase64String(raw).Replace('+', '-').Replace('/', '_').TrimEnd('=');
        _hostPushFiles[token] = new HostPushEntry(
            fi.FullName,
            fi.Name,
            fi.Length,
            DateTimeOffset.UtcNow + (ttl ?? TimeSpan.FromMinutes(10)));
        return token;
    }

    private async Task HandleHostPushDownloadAsync(HttpContext context)
    {
        string token = context.Request.RouteValues["token"]?.ToString() ?? "";
        if (!_hostPushFiles.TryGetValue(token, out var entry) || entry.ExpiresAtUtc < DateTimeOffset.UtcNow || !File.Exists(entry.FullPath))
        {
            _hostPushFiles.TryRemove(token, out _);
            context.Response.StatusCode = StatusCodes.Status404NotFound;
            await context.Response.WriteAsync("File offer expired or missing.");
            return;
        }
        context.Response.ContentType = "application/octet-stream";
        context.Response.ContentLength = entry.SizeBytes;
        context.Response.Headers["Content-Disposition"] = $"attachment; filename=\"{Uri.EscapeDataString(entry.FileName)}\"";
        await using var fs = new FileStream(entry.FullPath, FileMode.Open, FileAccess.Read, FileShare.Read, 65536, useAsync: true);
        await fs.CopyToAsync(context.Response.Body, context.RequestAborted);
    }

    private async Task HandleClipboardUploadAsync(HttpContext context)
    {
        string token = context.Request.Headers["X-MovoDesk-Upload-Token"].ToString();
        if (string.IsNullOrWhiteSpace(token) ||
            !_sessionManager.ConsumeUploadToken(token, out _, out long maxBytes))
        {
            context.Response.StatusCode = StatusCodes.Status401Unauthorized;
            await context.Response.WriteAsync("Invalid or expired clipboard upload token.");
            return;
        }

        long cap = Math.Min(maxBytes, ClipboardValidator.MaxClipboardImageBytes);
        using var ms = new MemoryStream();
        byte[] buf = new byte[64 * 1024];
        int read;
        while ((read = await context.Request.Body.ReadAsync(buf, context.RequestAborted)) > 0)
        {
            if (ms.Length + read > cap)
            {
                context.Response.StatusCode = StatusCodes.Status413PayloadTooLarge;
                await context.Response.WriteAsync("Clipboard image exceeds 10 MB limit.");
                return;
            }
            ms.Write(buf, 0, read);
        }

        byte[] pngBytes = ms.ToArray();
        if (!ClipboardValidator.IsValidPng(pngBytes))
        {
            context.Response.StatusCode = StatusCodes.Status400BadRequest;
            await context.Response.WriteAsync("Expected valid PNG image payload.");
            return;
        }

        _sessionManager.NotifyClipboardImageReceived(pngBytes);
        context.Response.StatusCode = StatusCodes.Status200OK;
        await context.Response.WriteAsJsonAsync(new { synced = true, bytes = pngBytes.Length });
    }

    private async Task HandleFileUploadAsync(HttpContext context)
    {
        string token = context.Request.Headers["X-MovoDesk-Upload-Token"].ToString();
        if (string.IsNullOrWhiteSpace(token) ||
            !_sessionManager.ConsumeUploadToken(token, out string sanitizedFileName, out long maxBytes))
        {
            context.Response.StatusCode = StatusCodes.Status401Unauthorized;
            await context.Response.WriteAsync("Invalid or expired upload token.");
            return;
        }

        if (context.Request.ContentLength is long cl && cl > maxBytes)
        {
            context.Response.StatusCode = StatusCodes.Status413PayloadTooLarge;
            await context.Response.WriteAsync("File exceeds declared upload size limit.");
            return;
        }

        string dir = FileOrganizer.GetCategoryFolder(sanitizedFileName);

        // Validate free disk space before writing.
        string? root = Path.GetPathRoot(dir);
        if (!string.IsNullOrEmpty(root))
        {
            long freeBytes = new DriveInfo(root).AvailableFreeSpace;
            long required = context.Request.ContentLength ?? maxBytes;
            if (required > freeBytes)
            {
                context.Response.StatusCode = StatusCodes.Status507InsufficientStorage;
                await context.Response.WriteAsync("Insufficient disk space on Windows PC.");
                return;
            }
        }

        string targetPath = GetUniqueFilePath(dir, sanitizedFileName);
        string partPath = targetPath + ".part";
        long written = 0;
        byte[] buffer = new byte[256 * 1024]; // 256 KiB streaming chunk (no full-file RAM buffer)

        try
        {
            await using (var fs = new FileStream(partPath, FileMode.CreateNew, FileAccess.Write, FileShare.None, 256 * 1024, useAsync: true))
            {
                int read;
                while ((read = await context.Request.Body.ReadAsync(buffer, context.RequestAborted)) > 0)
                {
                    written += read;
                    if (written > maxBytes)
                    {
                        fs.Close();
                        File.Delete(partPath);
                        context.Response.StatusCode = StatusCodes.Status413PayloadTooLarge;
                        await context.Response.WriteAsync("File exceeded allowed size limit.");
                        return;
                    }
                    await fs.WriteAsync(buffer.AsMemory(0, read), context.RequestAborted);
                }
            }
            File.Move(partPath, targetPath);
        }
        catch
        {
            try { if (File.Exists(partPath)) File.Delete(partPath); } catch { }
            context.Response.StatusCode = StatusCodes.Status500InternalServerError;
            await context.Response.WriteAsync("Upload cancelled or failed; partial file cleaned up.");
            return;
        }

        string finalName = Path.GetFileName(targetPath);
        _sessionManager.NotifyFileReceived(finalName, targetPath, written);

        context.Response.StatusCode = StatusCodes.Status200OK;
        await context.Response.WriteAsJsonAsync(new { saved = true, fileName = finalName, bytes = written });
    }

    private async Task HandleListPcFilesAsync(HttpContext context)
    {
        string token = context.Request.Query["token"].ToString();
        if (string.IsNullOrWhiteSpace(token))
        {
            token = context.Request.Headers["X-MovoDesk-Browse-Token"].ToString();
        }
        if (!_sessionManager.ValidateBrowseToken(token) || !_sessionManager.CaptureConsent.AllowFileBrowsing)
        {
            context.Response.StatusCode = StatusCodes.Status401Unauthorized;
            await context.Response.WriteAsync("Invalid or expired browse token.");
            return;
        }
        string root = context.Request.Query["root"].ToString();
        if (string.IsNullOrWhiteSpace(root)) root = "Downloads";
        string path = context.Request.Query["path"].ToString();
        var entries = FileOrganizer.ListDirectory(root, path);
        context.Response.StatusCode = StatusCodes.Status200OK;
        await context.Response.WriteAsJsonAsync(new { root, path, entries });
    }

    private async Task HandleStreamPcFileAsync(HttpContext context)
    {
        string token = context.Request.Query["token"].ToString();
        if (!_sessionManager.ValidateBrowseToken(token) || !_sessionManager.CaptureConsent.AllowFileBrowsing)
        {
            context.Response.StatusCode = StatusCodes.Status401Unauthorized;
            await context.Response.WriteAsync("Invalid or expired stream token.");
            return;
        }
        string rootKey = context.Request.Query["root"].ToString();
        string relPath = context.Request.Query["path"].ToString();
        if (!FileOrganizer.GetAllowedRoots().TryGetValue(rootKey, out string? rootPath) ||
            !FileOrganizer.TryResolveSafePath(rootPath, relPath, out string fullPath) ||
            !File.Exists(fullPath))
        {
            context.Response.StatusCode = StatusCodes.Status404NotFound;
            await context.Response.WriteAsync("File not found.");
            return;
        }

        string mime = FileOrganizer.GetMimeType(fullPath);
        string fileName = Path.GetFileName(fullPath);
        // Built-in HTTP Range (206 Partial Content) streaming for instant video/audio seek & playback.
        await Results.File(fullPath, contentType: mime, fileDownloadName: null, enableRangeProcessing: true)
            .ExecuteAsync(context);
        _ = fileName;
    }

    private async Task HandleFileThumbnailAsync(HttpContext context)
    {
        string token = context.Request.Query["token"].ToString();
        if (!_sessionManager.ValidateBrowseToken(token) || !_sessionManager.CaptureConsent.AllowFileBrowsing)
        {
            context.Response.StatusCode = StatusCodes.Status401Unauthorized;
            await context.Response.WriteAsync("Invalid or expired thumbnail token.");
            return;
        }
        string rootKey = context.Request.Query["root"].ToString();
        string relPath = context.Request.Query["path"].ToString();
        int size = int.TryParse(context.Request.Query["size"], out int s) ? Math.Clamp(s, 64, 640) : 320;
        if (_thumbnailProvider is null ||
            !FileOrganizer.GetAllowedRoots().TryGetValue(rootKey, out string? rootPath) ||
            !FileOrganizer.TryResolveSafePath(rootPath, relPath, out string fullPath) ||
            !File.Exists(fullPath))
        {
            context.Response.StatusCode = StatusCodes.Status404NotFound;
            return;
        }
        byte[]? thumb = _thumbnailProvider(fullPath, size);
        if (thumb is null || thumb.Length == 0)
        {
            context.Response.StatusCode = StatusCodes.Status404NotFound;
            return;
        }
        context.Response.ContentType = "image/jpeg";
        context.Response.Headers.CacheControl = "private, max-age=300";
        await context.Response.Body.WriteAsync(thumb, context.RequestAborted);
    }

    private async Task HandlePhoneMirrorFrameAsync(HttpContext context)
    {
        string token = context.Request.Query["token"].ToString();
        if (string.IsNullOrWhiteSpace(token))
        {
            token = context.Request.Headers["X-MovoDesk-Browse-Token"].ToString();
        }
        if (!_sessionManager.ValidateBrowseToken(token))
        {
            context.Response.StatusCode = StatusCodes.Status401Unauthorized;
            await context.Response.WriteAsync("Invalid or expired mirror token.");
            return;
        }
        using var ms = new MemoryStream();
        byte[] buf = new byte[64 * 1024];
        int read;
        while ((read = await context.Request.Body.ReadAsync(buf, context.RequestAborted)) > 0)
        {
            if (ms.Length + read > 4 * 1024 * 1024)
            {
                context.Response.StatusCode = StatusCodes.Status413PayloadTooLarge;
                return;
            }
            ms.Write(buf, 0, read);
        }
        if (ms.Length > 0)
        {
            _sessionManager.NotifyMirrorFrame(ms.ToArray());
        }
        context.Response.StatusCode = StatusCodes.Status200OK;
    }

    private async Task HandlePhoneCameraFrameAsync(HttpContext context)
    {
        string token = context.Request.Query["token"].ToString();
        if (string.IsNullOrWhiteSpace(token))
        {
            token = context.Request.Headers["X-MovoDesk-Browse-Token"].ToString();
        }
        if (!_sessionManager.ValidateBrowseToken(token))
        {
            context.Response.StatusCode = StatusCodes.Status401Unauthorized;
            await context.Response.WriteAsync("Invalid or expired camera token.");
            return;
        }
        using var ms = new MemoryStream();
        byte[] buf = new byte[64 * 1024];
        int read;
        while ((read = await context.Request.Body.ReadAsync(buf, context.RequestAborted)) > 0)
        {
            if (ms.Length + read > 4 * 1024 * 1024)
            {
                context.Response.StatusCode = StatusCodes.Status413PayloadTooLarge;
                return;
            }
            ms.Write(buf, 0, read);
        }
        if (ms.Length > 0)
        {
            _sessionManager.NotifyCameraFrame(ms.ToArray());
        }
        context.Response.StatusCode = StatusCodes.Status200OK;
    }

    private async Task HandlePhoneCameraAudioAsync(HttpContext context)
    {
        string token = context.Request.Query["token"].ToString();
        if (string.IsNullOrWhiteSpace(token))
        {
            token = context.Request.Headers["X-MovoDesk-Browse-Token"].ToString();
        }
        if (!_sessionManager.ValidateBrowseToken(token))
        {
            context.Response.StatusCode = StatusCodes.Status401Unauthorized;
            return;
        }
        using var ms = new MemoryStream();
        byte[] buf = new byte[16 * 1024];
        int read;
        while ((read = await context.Request.Body.ReadAsync(buf, context.RequestAborted)) > 0)
        {
            if (ms.Length + read > 256 * 1024)
            {
                context.Response.StatusCode = StatusCodes.Status413PayloadTooLarge;
                return;
            }
            ms.Write(buf, 0, read);
        }
        if (ms.Length > 0)
        {
            _sessionManager.NotifyCameraAudio(ms.ToArray());
        }
        context.Response.StatusCode = StatusCodes.Status200OK;
    }

    private static string GetUniqueFilePath(string dir, string fileName)
    {
        string candidate = Path.Combine(dir, fileName);
        if (!File.Exists(candidate)) return candidate;

        string baseName = Path.GetFileNameWithoutExtension(fileName);
        string ext = Path.GetExtension(fileName);
        for (int i = 1; i < 10_000; i++)
        {
            string next = Path.Combine(dir, $"{baseName} ({i}){ext}");
            if (!File.Exists(next)) return next;
        }
        return Path.Combine(dir, $"{baseName}-{Guid.NewGuid():N}{ext}");
    }

    private async Task HandleWebSocketRequestAsync(HttpContext context)
    {
        if (!context.WebSockets.IsWebSocketRequest)
        {
            context.Response.StatusCode = StatusCodes.Status400BadRequest;
            await context.Response.WriteAsync("Expected WebSocket upgrade request.");
            return;
        }

        string remoteIp = context.Connection.RemoteIpAddress?.ToString() ?? "unknown";
        using var socket = await context.WebSockets.AcceptWebSocketAsync();
        var sender = new WebSocketConnectionSender(socket);
        string sessionId = _sessionManager.RegisterSession(remoteIp, sender);

        try
        {
            await ReceiveLoopAsync(sessionId, socket, context.RequestAborted);
        }
        finally
        {
            await _sessionManager.CleanupSessionAsync(sessionId, "SOCKET_CLOSED", CancellationToken.None);
        }
    }

    private async Task ReceiveLoopAsync(string sessionId, WebSocket socket, CancellationToken ct)
    {
        byte[] buffer = new byte[4096];
        using var messageStream = new MemoryStream();

        while (socket.State == WebSocketState.Open && !ct.IsCancellationRequested)
        {
            ValueWebSocketReceiveResult result;
            try
            {
                result = await socket.ReceiveAsync(buffer.AsMemory(), ct);
            }
            catch (OperationCanceledException)
            {
                break;
            }
            catch (WebSocketException)
            {
                break;
            }

            if (result.MessageType == WebSocketMessageType.Close)
            {
                break;
            }

            if (result.MessageType == WebSocketMessageType.Binary)
            {
                if (messageStream.Length + result.Count > 64)
                {
                    await _sessionManager.CleanupSessionAsync(sessionId, "BINARY_FRAME_TOO_LARGE", CancellationToken.None);
                    break;
                }
                messageStream.Write(buffer, 0, result.Count);
                if (result.EndOfMessage)
                {
                    byte[] frameBytes = messageStream.ToArray();
                    messageStream.SetLength(0);
                    await _sessionManager.HandleBinaryFrameAsync(sessionId, frameBytes, ct);
                }
                continue;
            }

            if (messageStream.Length + result.Count > ProtocolConstants.MaxJsonFrameBytes)
            {
                await _sessionManager.CleanupSessionAsync(sessionId, "FRAME_TOO_LARGE", CancellationToken.None);
                break;
            }

            messageStream.Write(buffer, 0, result.Count);
            if (result.EndOfMessage)
            {
                string json = Encoding.UTF8.GetString(messageStream.GetBuffer(), 0, (int)messageStream.Length);
                messageStream.SetLength(0);
                await _sessionManager.HandleTextMessageAsync(sessionId, json, ct);
            }
        }
    }

    public ValueTask DisposeAsync() => new(StopAsync());

    private sealed class WebSocketConnectionSender(WebSocket socket) : IConnectionSender
    {
        private readonly SemaphoreSlim _sendLock = new(1, 1);

        public async Task SendTextAsync(string json, CancellationToken cancellationToken)
        {
            if (socket.State != WebSocketState.Open) return;
            byte[] bytes = Encoding.UTF8.GetBytes(json);
            await _sendLock.WaitAsync(cancellationToken);
            try
            {
                if (socket.State == WebSocketState.Open)
                {
                    await socket.SendAsync(bytes, WebSocketMessageType.Text, endOfMessage: true, cancellationToken);
                }
            }
            finally
            {
                _sendLock.Release();
            }
        }

        public async Task SendBinaryAsync(ReadOnlyMemory<byte> frame, CancellationToken cancellationToken)
        {
            if (socket.State != WebSocketState.Open) return;
            await _sendLock.WaitAsync(cancellationToken);
            try
            {
                if (socket.State == WebSocketState.Open)
                {
                    await socket.SendAsync(frame, WebSocketMessageType.Binary, endOfMessage: true, cancellationToken);
                }
            }
            finally
            {
                _sendLock.Release();
            }
        }

        public async Task CloseAsync(string reason, CancellationToken cancellationToken)
        {
            if (socket.State == WebSocketState.Open || socket.State == WebSocketState.CloseReceived)
            {
                await _sendLock.WaitAsync(cancellationToken);
                try
                {
                    await socket.CloseOutputAsync(WebSocketCloseStatus.NormalClosure, reason, cancellationToken);
                }
                catch
                {
                    // Ignore close errors.
                }
                finally
                {
                    _sendLock.Release();
                }
            }
        }
    }
}
