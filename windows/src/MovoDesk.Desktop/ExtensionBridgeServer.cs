using System.Collections.Concurrent;
using System.IO;
using System.Net;
using System.Net.Http;
using System.Text;
using System.Text.Json;
using MovoDesk.Core;
using QRCoder;

namespace MovoDesk.Desktop;

/// <summary>
/// Loopback-only (127.0.0.1:47651) HTTP bridge for the MovoDesk Companion browser extension.
/// Never binds to LAN interfaces — only reachable from browsers running on this exact PC.
/// </summary>
public sealed class ExtensionBridgeServer : IDisposable
{
    public const string Prefix = "http://127.0.0.1:47651/";
    private static readonly HttpClient SharedHttp = new() { Timeout = TimeSpan.FromSeconds(45) };

    private readonly SessionManager _sessionManager;
    private readonly Action<string>? _onClipSent;
    private readonly Func<string, Task>? _onSendFileToPhone;
    private readonly ConcurrentQueue<string> _mediaCommands = new();
    private HttpListener? _listener;
    private CancellationTokenSource? _cts;

    public ExtensionBridgeServer(
        SessionManager sessionManager,
        Action<string>? onClipSent = null,
        Func<string, Task>? onSendFileToPhone = null)
    {
        _sessionManager = sessionManager;
        _onClipSent = onClipSent;
        _onSendFileToPhone = onSendFileToPhone;
    }

    public void QueueMediaCommand(string cmd)
    {
        if (!string.IsNullOrWhiteSpace(cmd))
            _mediaCommands.Enqueue(cmd);
    }

    public void Start()
    {
        if (_listener is not null) return;
        try
        {
            var listener = new HttpListener();
            listener.Prefixes.Add(Prefix);
            listener.Start();
            _listener = listener;
            _cts = new CancellationTokenSource();
            _ = Task.Run(() => AcceptLoopAsync(listener, _cts.Token));
        }
        catch
        {
            // Port busy or listener unavailable — non-fatal, desktop host continues normally.
        }
    }

    public void Stop()
    {
        try { _cts?.Cancel(); } catch { }
        try { _listener?.Stop(); } catch { }
        try { _listener?.Close(); } catch { }
        _listener = null;
        _cts?.Dispose();
        _cts = null;
    }

    private async Task AcceptLoopAsync(HttpListener listener, CancellationToken ct)
    {
        while (!ct.IsCancellationRequested && listener.IsListening)
        {
            HttpListenerContext ctx;
            try
            {
                ctx = await listener.GetContextAsync();
            }
            catch
            {
                break;
            }
            _ = Task.Run(() => HandleRequestAsync(ctx), ct);
        }
    }

    private async Task HandleRequestAsync(HttpListenerContext ctx)
    {
        var req = ctx.Request;
        var res = ctx.Response;
        res.Headers["Access-Control-Allow-Origin"] = "*";
        res.Headers["Access-Control-Allow-Methods"] = "GET, POST, OPTIONS";
        res.Headers["Access-Control-Allow-Headers"] = "Content-Type";

        try
        {
            if (req.HttpMethod == "OPTIONS")
            {
                res.StatusCode = 204;
                res.Close();
                return;
            }

            string path = req.Url?.AbsolutePath ?? "/";
            if (req.HttpMethod == "GET" && path == "/api/ext/status")
            {
                var snap = _sessionManager.GetSnapshot();
                bool connected = snap.State == SessionState.Authenticated;
                await WriteJsonAsync(res, 200, new
                {
                    ok = true,
                    connected,
                    device = connected ? (snap.ActiveDeviceName ?? "Android Phone") : null
                });
                return;
            }

            if (req.HttpMethod == "POST" && path == "/api/ext/send-clip")
            {
                using var sr = new StreamReader(req.InputStream, Encoding.UTF8);
                string body = await sr.ReadToEndAsync();
                using var doc = JsonDocument.Parse(body);
                string text = doc.RootElement.TryGetProperty("text", out var tEl) ? (tEl.GetString() ?? "") : "";
                if (string.IsNullOrWhiteSpace(text))
                {
                    await WriteJsonAsync(res, 400, new { ok = false, error = "Empty text" });
                    return;
                }
                if (text.Length > 32_000)
                {
                    text = text[..32_000];
                }

                var snap = _sessionManager.GetSnapshot();
                if (snap.State != SessionState.Authenticated)
                {
                    await WriteJsonAsync(res, 409, new { ok = false, error = "No phone connected" });
                    return;
                }

                await _sessionManager.SendCommandToActiveSessionAsync("clipboard.text", new { text });
                _onClipSent?.Invoke(text);
                await WriteJsonAsync(res, 200, new { ok = true, length = text.Length });
                return;
            }

            if (req.HttpMethod == "GET" && path == "/api/ext/poll-cmd")
            {
                string? cmd = _mediaCommands.TryDequeue(out var next) ? next : null;
                await WriteJsonAsync(res, 200, new { ok = true, cmd });
                return;
            }

            if (req.HttpMethod == "POST" && path == "/api/ext/media-cmd")
            {
                using var sr = new StreamReader(req.InputStream, Encoding.UTF8);
                string body = await sr.ReadToEndAsync();
                using var doc = JsonDocument.Parse(body);
                string cmd = doc.RootElement.TryGetProperty("cmd", out var cEl) ? (cEl.GetString() ?? "") : "";
                if (!string.IsNullOrWhiteSpace(cmd)) QueueMediaCommand(cmd);
                await WriteJsonAsync(res, 200, new { ok = true });
                return;
            }

            if (req.HttpMethod == "POST" && path == "/api/ext/send-file-url")
            {
                if (_onSendFileToPhone is null)
                {
                    await WriteJsonAsync(res, 501, new { ok = false, error = "File transfer unavailable" });
                    return;
                }
                var snap = _sessionManager.GetSnapshot();
                if (snap.State != SessionState.Authenticated)
                {
                    await WriteJsonAsync(res, 409, new { ok = false, error = "No phone connected" });
                    return;
                }
                using var sr = new StreamReader(req.InputStream, Encoding.UTF8);
                string body = await sr.ReadToEndAsync();
                using var doc = JsonDocument.Parse(body);
                string url = doc.RootElement.TryGetProperty("url", out var uEl) ? (uEl.GetString() ?? "") : "";
                if (!Uri.TryCreate(url, UriKind.Absolute, out var uri) || (uri.Scheme != "http" && uri.Scheme != "https"))
                {
                    await WriteJsonAsync(res, 400, new { ok = false, error = "Invalid URL" });
                    return;
                }

                string tempDir = Path.Combine(Path.GetTempPath(), "MovoDeskExt");
                Directory.CreateDirectory(tempDir);
                string rawName = Path.GetFileName(uri.LocalPath);
                if (string.IsNullOrWhiteSpace(rawName) || rawName.Length > 80) rawName = $"download_{DateTime.Now:HHmmss}.bin";
                foreach (char bad in Path.GetInvalidFileNameChars()) rawName = rawName.Replace(bad, '_');
                string tempPath = Path.Combine(tempDir, rawName);

                using var dlRes = await SharedHttp.GetAsync(uri, HttpCompletionOption.ResponseHeadersRead);
                dlRes.EnsureSuccessStatusCode();
                if (dlRes.Content.Headers.ContentLength is > 100L * 1024 * 1024)
                {
                    await WriteJsonAsync(res, 413, new { ok = false, error = "File exceeds 100 MB limit" });
                    return;
                }
                await using (var src = await dlRes.Content.ReadAsStreamAsync())
                await using (var dst = File.Create(tempPath))
                {
                    await src.CopyToAsync(dst);
                }

                await _onSendFileToPhone(tempPath);
                await WriteJsonAsync(res, 200, new { ok = true, fileName = rawName });
                return;
            }

            if (req.HttpMethod == "GET" && path == "/api/ext/qr")
            {
                string text = req.QueryString["text"] ?? "";
                if (string.IsNullOrWhiteSpace(text))
                {
                    await WriteJsonAsync(res, 400, new { ok = false, error = "Missing text" });
                    return;
                }
                using var gen = new QRCodeGenerator();
                using var data = gen.CreateQrCode(text, QRCodeGenerator.ECCLevel.M);
                var pngQr = new PngByteQRCode(data);
                byte[] pngBytes = pngQr.GetGraphic(8);
                res.StatusCode = 200;
                res.ContentType = "image/png";
                res.ContentLength64 = pngBytes.Length;
                await res.OutputStream.WriteAsync(pngBytes);
                res.Close();
                return;
            }

            await WriteJsonAsync(res, 404, new { ok = false, error = "Not found" });
        }
        catch (Exception ex)
        {
            try { await WriteJsonAsync(res, 500, new { ok = false, error = ex.Message }); }
            catch { try { res.Close(); } catch { } }
        }
    }

    private static async Task WriteJsonAsync(HttpListenerResponse res, int statusCode, object payload)
    {
        byte[] bytes = Encoding.UTF8.GetBytes(JsonSerializer.Serialize(payload));
        res.StatusCode = statusCode;
        res.ContentType = "application/json; charset=utf-8";
        res.ContentLength64 = bytes.Length;
        await res.OutputStream.WriteAsync(bytes);
        res.Close();
    }

    public void Dispose() => Stop();
}
