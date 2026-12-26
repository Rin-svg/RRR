using System.Collections.Concurrent;
using System.Runtime.Versioning;
using System.Security.Cryptography;
using System.Threading.Channels;

using Rrr.Companion.Protocol;

using Windows.Devices.Bluetooth.Rfcomm;
using Windows.Networking.Sockets;
using Windows.Storage.Streams;

namespace Rrr.Companion;

[SupportedOSPlatform("windows10.0.17763")]
internal sealed class RfcommCompanionServer(
    UdpCompanionServer sessions,
    Action<string>? statusReporter = null,
    Action? listeningStarted = null) : IAsyncDisposable
{
    private static readonly Guid ServiceUuid =
        Guid.Parse("29bfd374-9d37-44da-958b-1d2f9bd5b7ea");

    private readonly ConcurrentDictionary<Guid, StreamSocket> _sockets = new();
    private readonly ConcurrentDictionary<Guid, Task> _connections = new();
    private readonly ConcurrentDictionary<Guid, CancellationTokenSource> _connectionCancellations = new();
    private readonly CancellationTokenSource _connectionCancellation = new();
    private StreamSocketListener? _listener;
    private RfcommServiceProvider? _provider;

    /// <summary>Vrai dès que le service est publié (écoute active dès le lancement du compagnon).</summary>
    public bool IsListening { get; private set; }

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
            IsListening = true;
            Report($"RRR RFCOMM prêt (UUID {ServiceUuid}).");
            listeningStarted?.Invoke();
            await Task.Delay(Timeout.InfiniteTimeSpan, cancellationToken);
        }
        finally
        {
            IsListening = false;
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

        // Libération immédiate de la session précédente : quand le téléphone passe du
        // clavier/souris à la manette (ou se reconnecte), l'ancien canal peut encore être en
        // cours de fermeture ou inactif. On le ferme tout de suite, sans attendre sa fin de
        // fermeture, pour accepter la nouvelle connexion sans jamais bloquer l'écoute.
        int released = ReleasePreviousConnections();

        CancellationTokenSource connectionCancellation =
            CancellationTokenSource.CreateLinkedTokenSource(_connectionCancellation.Token);
        _sockets[connectionId] = socket;
        _connectionCancellations[connectionId] = connectionCancellation;
        Report(released > 0
            ? $"Client Bluetooth RFCOMM connecté ({released} ancienne(s) session(s) libérée(s))."
            : "Client Bluetooth RFCOMM connecté.");
        Task connection = Task.Run(
            () => HandleConnectionAsync(connectionId, socket, connectionCancellation));
        _connections[connectionId] = connection;
        _ = connection.ContinueWith(
            completed =>
            {
                _connections.TryRemove(connectionId, out _);
                _sockets.TryRemove(connectionId, out _);
                _connectionCancellations.TryRemove(connectionId, out _);
                connectionCancellation.Dispose();
                if (completed.IsFaulted)
                {
                    Exception error = completed.Exception?.GetBaseException() ?? new IOException("unknown");
                    Report($"Connexion Bluetooth RRR interrompue : {error.Message}");
                }
            },
            CancellationToken.None,
            TaskContinuationOptions.ExecuteSynchronously,
            TaskScheduler.Default);
    }

    /// <summary>
    /// Ferme immédiatement les connexions RFCOMM déjà ouvertes (sans les attendre) : la
    /// nouvelle connexion entrante les remplace et l'écoute reste disponible.
    /// </summary>
    private int ReleasePreviousConnections()
    {
        int released = 0;
        foreach (Guid previousId in _sockets.Keys.ToArray())
        {
            if (_connectionCancellations.TryRemove(previousId, out CancellationTokenSource? previousCancellation))
            {
                try
                {
                    previousCancellation.Cancel();
                }
                catch (ObjectDisposedException)
                {
                }
            }

            if (_sockets.TryRemove(previousId, out StreamSocket? previousSocket))
            {
                try
                {
                    previousSocket.Dispose();
                }
                catch (Exception)
                {
                }

                released++;
            }
        }

        return released;
    }

    private async Task HandleConnectionAsync(
        Guid connectionId,
        StreamSocket socket,
        CancellationTokenSource connectionCancellation)
    {
        CancellationToken cancellationToken = connectionCancellation.Token;
        using (socket)
        using (DataReader reader = new(socket.InputStream))
        using (DataWriter writer = new(socket.OutputStream))
        {
            reader.ByteOrder = ByteOrder.BigEndian;
            reader.InputStreamOptions = InputStreamOptions.Partial;
            CompanionPeer peer = new(
                connectionId,
                (frame, token) => SendRfcommFrameAsync(writer, frame, token),
                transportMode: "Bluetooth",
                displayName: "Téléphone Bluetooth");

            // La boucle de lecture reste dédiée au socket : le traitement des trames part sur
            // un worker séquentiel qui répond READY dès que le périphérique existe sur le bus
            // VIIPER (300 à 600 ms pour une manette) sans retarder la lecture RFCOMM.
            Channel<byte[]> frames = Channel.CreateUnbounded<byte[]>(
                new UnboundedChannelOptions { SingleReader = true, SingleWriter = true });
            Task processor = Task.Run(
                () => ProcessFramesAsync(frames.Reader, peer, socket, connectionCancellation));
            Exception? processorFailure = null;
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
                    RrrFrame.Decode(message);
                    if (!frames.Writer.TryWrite(message))
                    {
                        throw new IOException("Le traitement des trames RFCOMM s'est arrêté");
                    }
                }
            }
            catch (Exception) when (cancellationToken.IsCancellationRequested)
            {
                // Fermeture volontaire : nouvelle connexion entrante ou arrêt du compagnon.
            }
            finally
            {
                frames.Writer.TryComplete();
                try
                {
                    await processor;
                }
                catch (Exception exception)
                {
                    processorFailure = exception;
                }

                await sessions.ClosePeerAsync(peer, CancellationToken.None);
            }

            if (processorFailure is not null &&
                processorFailure is not OperationCanceledException)
            {
                System.Runtime.ExceptionServices.ExceptionDispatchInfo.Capture(processorFailure).Throw();
            }
        }
    }

    /// <summary>
    /// Traite les trames RFCOMM reçues, dans l'ordre, hors de la boucle de lecture : la
    /// création d'une manette VIIPER peut prendre plusieurs centaines de millisecondes sans
    /// jamais bloquer la lecture du socket. Les trames prêtes sont vidées en rafale, ce qui
    /// laisse <see cref="UdpCompanionServer.ProcessStreamFrameBurstAsync"/> fusionner les
    /// états analogiques accumulés pendant une micro-coupure radio. Une défaillance referme
    /// la connexion.
    /// </summary>
    private async Task ProcessFramesAsync(
        ChannelReader<byte[]> reader,
        CompanionPeer peer,
        StreamSocket socket,
        CancellationTokenSource connectionCancellation)
    {
        try
        {
            while (await reader.WaitToReadAsync(CancellationToken.None))
            {
                List<byte[]> burst = [];
                while (reader.TryRead(out byte[]? message))
                {
                    burst.Add(message);
                }

                await sessions.ProcessStreamFrameBurstAsync(
                    burst,
                    peer,
                    connectionCancellation.Token);
            }
        }
        catch
        {
            try
            {
                connectionCancellation.Cancel();
            }
            catch (ObjectDisposedException)
            {
            }

            try
            {
                socket.Dispose();
            }
            catch (Exception)
            {
            }

            throw;
        }
    }

    private void Report(string message)
    {
        Console.WriteLine(message);
        statusReporter?.Invoke(message);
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
