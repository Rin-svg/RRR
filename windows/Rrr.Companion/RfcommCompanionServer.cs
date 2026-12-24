using System.Collections.Concurrent;
using System.Runtime.Versioning;
using System.Security.Cryptography;

using Rrr.Companion.Protocol;

using Windows.Devices.Bluetooth.Rfcomm;
using Windows.Networking.Sockets;
using Windows.Storage.Streams;

namespace Rrr.Companion;

[SupportedOSPlatform("windows10.0.17763")]
internal sealed class RfcommCompanionServer(UdpCompanionServer sessions) : IAsyncDisposable
{
    private static readonly Guid ServiceUuid =
        Guid.Parse("29bfd374-9d37-44da-958b-1d2f9bd5b7ea");

    private readonly ConcurrentDictionary<Guid, StreamSocket> _sockets = new();
    private readonly ConcurrentDictionary<Guid, Task> _connections = new();
    private readonly CancellationTokenSource _connectionCancellation = new();
    private StreamSocketListener? _listener;
    private RfcommServiceProvider? _provider;

    public async Task RunAsync(CancellationToken cancellationToken)
    {
        RfcommServiceProvider provider = await RfcommServiceProvider.CreateAsync(
            RfcommServiceId.FromUuid(ServiceUuid));
        StreamSocketListener listener = new();
        _provider = provider;
        _listener = listener;

        try
        {
            listener.ConnectionReceived += OnConnectionReceived;
            await listener.BindServiceNameAsync(
                provider.ServiceId.AsString(),
                SocketProtectionLevel.BluetoothEncryptionWithAuthentication);
            provider.StartAdvertising(listener);
            Console.WriteLine($"RRR RFCOMM prêt (UUID {ServiceUuid}).");
            await Task.Delay(Timeout.InfiniteTimeSpan, cancellationToken);
        }
        finally
        {
            listener.ConnectionReceived -= OnConnectionReceived;
            provider.StopAdvertising();
            listener.Dispose();
            _connectionCancellation.Cancel();
            foreach (StreamSocket socket in _sockets.Values)
            {
                socket.Dispose();
            }

            Task[] pendingConnections = _connections.Values.ToArray();
            try
            {
                await Task.WhenAll(pendingConnections);
            }
            catch (Exception exception) when (
                exception is OperationCanceledException or IOException or ObjectDisposedException or
                CryptographicException or RrrProtocolException)
            {
            }

            _listener = null;
            _provider = null;
        }
    }

    public async ValueTask DisposeAsync()
    {
        _connectionCancellation.Cancel();
        _listener?.Dispose();
        _provider?.StopAdvertising();
        foreach (StreamSocket socket in _sockets.Values)
        {
            socket.Dispose();
        }

        Task[] pendingConnections = _connections.Values.ToArray();
        if (pendingConnections.Length != 0)
        {
            await Task.WhenAll(pendingConnections);
        }

        _connectionCancellation.Dispose();
    }

    private void OnConnectionReceived(StreamSocketListener sender, StreamSocketListenerConnectionReceivedEventArgs args)
    {
        Guid connectionId = Guid.NewGuid();
        StreamSocket socket = args.Socket;
        _sockets[connectionId] = socket;
        Console.WriteLine("RRR RFCOMM client connected.");
        Task connection = Task.Run(() => HandleConnectionAsync(connectionId, socket, _connectionCancellation.Token));
        _connections[connectionId] = connection;
        _ = connection.ContinueWith(
            completed =>
            {
                _connections.TryRemove(connectionId, out _);
                _sockets.TryRemove(connectionId, out _);
                if (completed.IsFaulted)
                {
                    string errorType = completed.Exception?.GetBaseException().GetType().Name ?? "unknown";
                    Console.WriteLine($"Connexion Bluetooth RRR interrompue ({errorType}).");
                }
            },
            CancellationToken.None,
            TaskContinuationOptions.ExecuteSynchronously,
            TaskScheduler.Default);
    }

    private async Task HandleConnectionAsync(
        Guid connectionId,
        StreamSocket socket,
        CancellationToken cancellationToken)
    {
        using (socket)
        using (DataReader reader = new(socket.InputStream))
        using (DataWriter writer = new(socket.OutputStream))
        {
            reader.ByteOrder = ByteOrder.BigEndian;
            reader.InputStreamOptions = InputStreamOptions.Partial;
            CompanionPeer peer = new(
                connectionId,
                (frame, token) => SendRfcommFrameAsync(writer, frame, token));
            try
            {
                while (!cancellationToken.IsCancellationRequested)
                {
                    if (!await LoadExactAsync(reader, sizeof(ushort), allowEndOfStream: true))
                    {
                        break;
                    }

                    ushort messageLength = reader.ReadUInt16();
                    if (messageLength is < RrrFrame.HeaderLength or > RrrFrame.MaxMessageLength)
                    {
                        throw new RrrProtocolException("invalid RFCOMM message length");
                    }

                    await LoadExactAsync(reader, messageLength);

                    byte[] message = new byte[messageLength];
                    reader.ReadBytes(message);
                    RrrPacket packet = RrrFrame.Decode(message);
                    if (packet.Type is RrrMessageType.Hello or RrrMessageType.Pair or RrrMessageType.Open)
                    {
                        string frameName = packet.Type == RrrMessageType.Pair && packet.Payload.Length > 0
                            ? $"PAIR stage {packet.Payload[0]:X2}"
                            : packet.Type.ToString().ToUpperInvariant();
                        Console.WriteLine($"RRR RFCOMM reçoit {frameName}.");
                    }

                    await sessions.ProcessStreamFrameAsync(message, peer, cancellationToken);
                }
            }
            finally
            {
                await sessions.ClosePeerAsync(peer, CancellationToken.None);
            }
        }
    }

    private static async Task<bool> LoadExactAsync(
        DataReader reader,
        uint byteCount,
        bool allowEndOfStream = false)
    {
        while (reader.UnconsumedBufferLength < byteCount)
        {
            uint available = reader.UnconsumedBufferLength;
            uint loaded = await reader.LoadAsync(byteCount - available);
            if (loaded == 0)
            {
                if (available == 0 && allowEndOfStream)
                {
                    return false;
                }

                throw new RrrProtocolException("truncated RFCOMM frame");
            }
        }

        return true;
    }

    private static async Task SendRfcommFrameAsync(
        DataWriter writer,
        byte[] encodedFrame,
        CancellationToken cancellationToken)
    {
        cancellationToken.ThrowIfCancellationRequested();
        RrrPacket packet = RrrFrame.Decode(encodedFrame);
        byte[] framed = RrrFrame.CreateRfcomm(
            packet.Type,
            packet.SessionId,
            packet.Sequence,
            packet.Payload);
        writer.WriteBytes(framed);
        uint stored = await writer.StoreAsync();
        if (stored != framed.Length || !await writer.FlushAsync())
        {
            throw new IOException("RFCOMM stream did not flush the complete RRR frame");
        }
    }
}
