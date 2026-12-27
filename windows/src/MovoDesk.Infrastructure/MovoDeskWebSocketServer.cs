using System.Net;
using System.Net.WebSockets;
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
    private WebApplication? _app;

    public int Port { get; private set; } = DefaultPort;
    public bool IsRunning => _app is not null;

    public MovoDeskWebSocketServer(DpapiHostIdentityProvider hostIdentity, SessionManager sessionManager)
    {
        _hostIdentity = hostIdentity;
        _sessionManager = sessionManager;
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
            options.Limits.MaxRequestBodySize = ProtocolConstants.MaxJsonFrameBytes;
        });

        var app = builder.Build();
        app.UseWebSockets(new WebSocketOptions
        {
            KeepAliveInterval = TimeSpan.FromSeconds(15)
        });

        app.Map("/ws/v1", HandleWebSocketRequestAsync);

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
