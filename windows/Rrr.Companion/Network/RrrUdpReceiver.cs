using System.Net;
using System.Net.Sockets;
using Rrr.Companion.Protocol;

namespace Rrr.Companion.Network;

/// <summary>
/// Reçoit les datagrammes UDP RRR, refuse ceux qui dépassent 1 200 octets et transmet chaque message valide.
/// Le port proposé par le contrat est 45800.
/// </summary>
public sealed class RrrUdpReceiver : IDisposable
{
    public const int DefaultPort = 45800;
    private const int ReceiveBufferLength = RrrFrame.MaxMessageLength + 1;

    private readonly Socket _socket;
    private readonly Action<byte[], IPEndPoint> _onDatagram;
    private readonly CancellationTokenSource _cancellation = new();
    private Task? _loop;
    private bool _disposed;

    public RrrUdpReceiver(IPEndPoint bindEndPoint, Action<byte[], IPEndPoint> onDatagram)
    {
        _onDatagram = onDatagram ?? throw new ArgumentNullException(nameof(onDatagram));
        _socket = new Socket(AddressFamily.InterNetwork, SocketType.Dgram, ProtocolType.Udp);
        _socket.Bind(bindEndPoint);
        LocalEndPoint = (IPEndPoint)_socket.LocalEndPoint!;
    }

    public IPEndPoint LocalEndPoint { get; }

    public void Start()
    {
        ObjectDisposedException.ThrowIf(_disposed, this);
        _loop ??= Task.Run(ReceiveLoop);
    }

    public void Send(byte[] datagram, IPEndPoint remoteEndPoint)
    {
        if (datagram is null || remoteEndPoint is null)
        {
            throw new ArgumentNullException(datagram is null ? nameof(datagram) : nameof(remoteEndPoint));
        }

        try
        {
            _socket.SendTo(datagram, remoteEndPoint);
        }
        catch (ObjectDisposedException)
        {
        }
        catch (SocketException)
        {
        }
    }

    public void Dispose()
    {
        if (_disposed)
        {
            return;
        }

        _disposed = true;
        _cancellation.Cancel();
        _socket.Dispose();
        try
        {
            _loop?.Wait(TimeSpan.FromSeconds(2));
        }
        catch (AggregateException)
        {
        }

        _cancellation.Dispose();
    }

    private void ReceiveLoop()
    {
        byte[] buffer = new byte[ReceiveBufferLength];
        EndPoint any = new IPEndPoint(IPAddress.Any, 0);
        while (!_cancellation.IsCancellationRequested)
        {
            try
            {
                int received = _socket.ReceiveFrom(buffer, ref any);
                if (received <= 0 || received > RrrFrame.MaxMessageLength)
                {
                    continue;
                }

                byte[] datagram = buffer.AsSpan(0, received).ToArray();
                _onDatagram(datagram, (IPEndPoint)any);
            }
            catch (ObjectDisposedException)
            {
                return;
            }
            catch (SocketException)
            {
                if (_cancellation.IsCancellationRequested)
                {
                    return;
                }
            }
        }
    }
}
