using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Text;

namespace MovoDesk.Infrastructure;

/// <summary>
/// Minimal RFC 6762 mDNS multicast announcer for _movodesk._tcp.local.
/// Uses UDP 224.0.0.251:5353 with graceful fallback if the port is unavailable.
/// </summary>
public sealed class MdnsServiceAdvertiser : IDisposable
{
    public const string ServiceType = "_movodesk._tcp.local.";
    private static readonly IPAddress MulticastAddress = IPAddress.Parse("224.0.0.251");
    private const int MdnsPort = 5353;

    private UdpClient? _udpClient;
    private CancellationTokenSource? _cts;
    private Task? _announceLoop;

    public string? LastError { get; private set; }

    public void Start(string instanceName, int port, string hostId)
    {
        Stop();
        try
        {
            var client = new UdpClient();
            client.Client.SetSocketOption(SocketOptionLevel.Socket, SocketOptionName.ReuseAddress, true);
            client.Client.Bind(new IPEndPoint(IPAddress.Any, MdnsPort));
            client.JoinMulticastGroup(MulticastAddress);
            _udpClient = client;

            _cts = new CancellationTokenSource();
            var ct = _cts.Token;
            string safeInstance = instanceName.Replace('.', '-');
            string hostName = $"{Environment.MachineName}.local.";
            byte[] packet = BuildAnnouncementPacket(safeInstance, hostName, port, hostId, GetPrimaryLanIpv4());

            _announceLoop = Task.Run(async () =>
            {
                var endpoint = new IPEndPoint(MulticastAddress, MdnsPort);
                while (!ct.IsCancellationRequested)
                {
                    try
                    {
                        await client.SendAsync(packet, packet.Length, endpoint);
                        await Task.Delay(TimeSpan.FromSeconds(5), ct);
                    }
                    catch (OperationCanceledException)
                    {
                        break;
                    }
                    catch (Exception ex)
                    {
                        LastError = ex.Message;
                        break;
                    }
                }
            }, ct);
        }
        catch (Exception ex)
        {
            LastError = ex.Message;
            Stop();
        }
    }

    public void Stop()
    {
        _cts?.Cancel();
        _cts?.Dispose();
        _cts = null;
        _udpClient?.Dispose();
        _udpClient = null;
        _announceLoop = null;
    }

    public static IPAddress GetPrimaryLanIpv4()
    {
        static bool IsLinkLocal(IPAddress addr)
        {
            var bytes = addr.GetAddressBytes();
            return bytes.Length == 4 && bytes[0] == 169 && bytes[1] == 254;
        }

        static bool IsPrivateLan(IPAddress addr)
        {
            var bytes = addr.GetAddressBytes();
            if (bytes.Length != 4) return false;
            return bytes[0] == 192 && bytes[1] == 168 ||
                   bytes[0] == 10 ||
                   (bytes[0] == 172 && bytes[1] >= 16 && bytes[1] <= 31);
        }

        static bool IsVirtualAdapter(NetworkInterface ni)
        {
            string combined = $"{ni.Name} {ni.Description}".ToLowerInvariant();
            return combined.Contains("wsl") ||
                   combined.Contains("hyper-v") ||
                   combined.Contains("vethernet") ||
                   combined.Contains("virtualbox") ||
                   combined.Contains("vmware") ||
                   combined.Contains("vmnet") ||
                   combined.Contains("docker") ||
                   combined.Contains("tailscale") ||
                   combined.Contains("wireguard") ||
                   combined.Contains("zerotier") ||
                   combined.Contains("tap-") ||
                   combined.Contains("vpn") ||
                   combined.Contains("bluetooth") ||
                   combined.Contains("npcap");
        }

        var candidates = new List<(IPAddress Addr, int Score)>();
        foreach (var ni in NetworkInterface.GetAllNetworkInterfaces())
        {
            if (ni.OperationalStatus != OperationalStatus.Up ||
                ni.NetworkInterfaceType is NetworkInterfaceType.Loopback or NetworkInterfaceType.Tunnel)
            {
                continue;
            }

            bool isVirtual = IsVirtualAdapter(ni);
            var props = ni.GetIPProperties();
            bool hasGateway = props.GatewayAddresses.Any(g =>
                g.Address.AddressFamily == AddressFamily.InterNetwork &&
                !g.Address.Equals(IPAddress.Any));

            foreach (var ua in props.UnicastAddresses)
            {
                var addr = ua.Address;
                if (addr.AddressFamily != AddressFamily.InterNetwork ||
                    IPAddress.IsLoopback(addr) ||
                    IsLinkLocal(addr))
                {
                    continue;
                }

                int score = 0;
                if (!isVirtual) score += 100;
                if (hasGateway) score += 50;
                if (ni.NetworkInterfaceType is NetworkInterfaceType.Wireless80211 or NetworkInterfaceType.Ethernet) score += 20;
                if (IsPrivateLan(addr)) score += 10;
                candidates.Add((addr, score));
            }
        }

        if (candidates.Count > 0)
        {
            return candidates.OrderByDescending(c => c.Score).First().Addr;
        }

        // Fallback: ask Windows routing table for outbound local IP (sends zero packets).
        try
        {
            using var socket = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp);
            socket.Connect("8.8.8.8", 65530);
            if (socket.LocalEndPoint is IPEndPoint ep &&
                !IPAddress.IsLoopback(ep.Address) &&
                !IsLinkLocal(ep.Address))
            {
                return ep.Address;
            }
        }
        catch { }

        return IPAddress.Loopback;
    }

    private static byte[] BuildAnnouncementPacket(string instance, string hostName, int port, string hostId, IPAddress ipv4)
    {
        using var ms = new MemoryStream();
        using var bw = new BinaryWriter(ms, Encoding.ASCII, leaveOpen: true);

        // DNS Header: Response + Authoritative, 0 questions, 4 answers
        WriteUInt16BE(bw, 0x0000);
        WriteUInt16BE(bw, 0x8400);
        WriteUInt16BE(bw, 0x0000);
        WriteUInt16BE(bw, 0x0004);
        WriteUInt16BE(bw, 0x0000);
        WriteUInt16BE(bw, 0x0000);

        string serviceFqdn = $"{instance}.{ServiceType}";
        // PTR
        WriteDomainName(bw, ServiceType);
        WriteUInt16BE(bw, 12); // PTR
        WriteUInt16BE(bw, 0x0001); // IN
        WriteUInt32BE(bw, 120);
        byte[] ptrData = EncodeDomainName(serviceFqdn);
        WriteUInt16BE(bw, (ushort)ptrData.Length);
        bw.Write(ptrData);

        // SRV
        WriteDomainName(bw, serviceFqdn);
        WriteUInt16BE(bw, 33); // SRV
        WriteUInt16BE(bw, 0x8001); // IN cache-flush
        WriteUInt32BE(bw, 120);
        byte[] targetData = EncodeDomainName(hostName);
        WriteUInt16BE(bw, (ushort)(6 + targetData.Length));
        WriteUInt16BE(bw, 0); // priority
        WriteUInt16BE(bw, 0); // weight
        WriteUInt16BE(bw, (ushort)port);
        bw.Write(targetData);

        // TXT
        WriteDomainName(bw, serviceFqdn);
        WriteUInt16BE(bw, 16); // TXT
        WriteUInt16BE(bw, 0x8001);
        WriteUInt32BE(bw, 120);
        byte[] txt1 = Encoding.UTF8.GetBytes("v=1");
        byte[] txt2 = Encoding.UTF8.GetBytes($"host={hostId}");
        WriteUInt16BE(bw, (ushort)(txt1.Length + txt2.Length + 2));
        bw.Write((byte)txt1.Length);
        bw.Write(txt1);
        bw.Write((byte)txt2.Length);
        bw.Write(txt2);

        // A
        WriteDomainName(bw, hostName);
        WriteUInt16BE(bw, 1); // A
        WriteUInt16BE(bw, 0x8001);
        WriteUInt32BE(bw, 120);
        WriteUInt16BE(bw, 4);
        bw.Write(ipv4.GetAddressBytes());

        return ms.ToArray();
    }

    private static byte[] EncodeDomainName(string name)
    {
        using var ms = new MemoryStream();
        using var bw = new BinaryWriter(ms, Encoding.UTF8, leaveOpen: true);
        WriteDomainName(bw, name);
        return ms.ToArray();
    }

    private static void WriteDomainName(BinaryWriter bw, string name)
    {
        foreach (string label in name.TrimEnd('.').Split('.'))
        {
            byte[] bytes = Encoding.UTF8.GetBytes(label);
            bw.Write((byte)bytes.Length);
            bw.Write(bytes);
        }
        bw.Write((byte)0);
    }

    private static void WriteUInt16BE(BinaryWriter bw, ushort value)
    {
        bw.Write((byte)(value >> 8));
        bw.Write((byte)(value & 0xFF));
    }

    private static void WriteUInt32BE(BinaryWriter bw, uint value)
    {
        bw.Write((byte)(value >> 24));
        bw.Write((byte)((value >> 16) & 0xFF));
        bw.Write((byte)((value >> 8) & 0xFF));
        bw.Write((byte)(value & 0xFF));
    }

    public void Dispose() => Stop();
}
