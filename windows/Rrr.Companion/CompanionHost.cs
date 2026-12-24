using Rrr.Companion.Injection;
using Rrr.Companion.Protocol;
using Rrr.Companion.Security;
using System.Net;
using Rrr.Companion.Network;
using Rrr.Companion.Session;

namespace Rrr.Companion;

public sealed class CompanionHost : IDisposable
{
    private readonly RrrUdpReceiver _receiver;
    private readonly CompanionServer _server;
    private readonly CancellationTokenSource _cts = new();
    private Task? _tickLoop;
    private bool _disposed;

    public CompanionHost(
        PairingStore pairingStore,
        IInputInjector injector,
        IPAddress bindAddress,
        int port)
    {
        _server = new CompanionServer(pairingStore, injector, SendDatagram);
        _receiver = new RrrUdpReceiver(new IPEndPoint(bindAddress, port), (datagram, remote) =>
        {
            _server.ProcessDatagram(datagram, remote);
        });
        _receiver.Start();
    }

    public CompanionServer Server => _server;

    public IPEndPoint LocalEndPoint => _receiver.LocalEndPoint;

    public void Start()
    {
        _tickLoop ??= Task.Run(async () =>
        {
            while (!_cts.IsCancellationRequested)
            {
                try
                {
                    _server.Tick();
                }
                catch
                {
                }

                await Task.Delay(25, _cts.Token);
            }
        });
    }

    private void SendDatagram(byte[] datagram, IPEndPoint remote) => _receiver.Send(datagram, remote);

    public void Dispose()
    {
        if (_disposed)
        {
            return;
        }

        _disposed = true;
        _cts.Cancel();
        try
        {
            _tickLoop?.Wait(TimeSpan.FromSeconds(2));
        }
        catch
        {
        }

        _server.Dispose();
        _receiver.Dispose();
        _cts.Dispose();
    }
}
