using Rrr.Companion.Protocol;
using System.Net.Sockets;

namespace Rrr.Companion.Injection;

public sealed class ViiperGamepadInjector : IDisposable
{
    private readonly ViiperClient _client;
    private int _busId;
    private string? _deviceId;
    private TcpClient? _tcpClient;
    private NetworkStream? _stream;
    private DeviceKind _device;
    private bool _opened;

    public ViiperGamepadInjector(ViiperClient? client = null)
    {
        _client = client ?? new ViiperClient();
    }

    public void Open(DeviceKind device)
    {
        if (!DeviceKinds.IsGamepad(device))
        {
            throw new RrrProtocolException("unsupported gamepad device");
        }

        Close();

        (_busId, string deviceId) = _client.CreateDevice(device);
        _deviceId = deviceId;
        _device = device;
        _tcpClient = new TcpClient();
        _tcpClient.Connect("127.0.0.1", 3242);
        _stream = _tcpClient.GetStream();
        byte[] handshake = System.Text.Encoding.UTF8.GetBytes($"bus/{_busId}/{deviceId}\0");
        _stream.Write(handshake, 0, handshake.Length);
        _opened = true;
    }

    public void Apply(GamepadState state)
    {
        if (!_opened || _stream is null)
        {
            throw new RrrProtocolException("gamepad is not open");
        }

        byte[] packet = ViiperPacketBuilder.Build(_device, state);
        _stream.Write(packet, 0, packet.Length);
    }

    public void ReleaseAll()
    {
        if (_opened)
        {
            try
            {
                Apply(new GamepadState(0, 0, 0, 0, 0, 0, 0, 0));
            }
            catch
            {
            }
        }
    }

    public void Close()
    {
        try
        {
            ReleaseAll();
        }
        catch
        {
        }

        try
        {
            _stream?.Dispose();
        }
        catch
        {
        }

        try
        {
            _tcpClient?.Dispose();
        }
        catch
        {
        }

        if (_deviceId is not null)
        {
            _client.RemoveDevice(_busId, _deviceId);
        }

        _stream = null;
        _tcpClient = null;
        _deviceId = null;
        _opened = false;
    }

    public void Dispose() => Close();
}
