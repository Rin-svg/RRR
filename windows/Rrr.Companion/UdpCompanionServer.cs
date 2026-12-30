using System.Buffers.Binary;
using System.Collections.Concurrent;
using System.ComponentModel;
using System.Diagnostics;
using System.Net;
using System.Net.NetworkInformation;
using System.Net.Sockets;
using System.Numerics;
using System.Runtime.Versioning;
using System.Security.Cryptography;
using System.Text.Json;

using Rrr.Companion.Input;
using Rrr.Companion.Protocol;
using Rrr.Companion.Security;

namespace Rrr.Companion;

internal sealed record DeviceConnectionInfo(
    string DeviceName,
    string TransportMode,
    string EndpointText,
    byte[] PairingId,
    RrrDeviceType DeviceType);

internal sealed record GamepadDiagnostics(
    bool Active,
    string ProfileName,
    string ViiperTarget,
    long StateReceivedCount,
    long ViiperReportsSent,
    ushort LastButtons,
    byte LastDpad,
    short LeftX,
    short LeftY,
    short RightX,
    short RightY,
    byte LeftTrigger,
    byte RightTrigger,
    long ButtonDownCount,
    long ButtonUpCount,
    long StaleFramesDropped,
    long CorruptedFramesDropped,
    long FramesMissed,
    long MalformedStatesRejected,
    long WatchdogReleaseCount,
    IReadOnlyList<string> RecentEvents,
    double? InjectLatencyP50Ms = null,
    double? InjectLatencyP95Ms = null);

[SupportedOSPlatform("windows")]
internal sealed class UdpCompanionServer : IAsyncDisposable
{
    private const int DefaultPort = 45800;
    // Au plus cinq appareils connectés en même temps ; chaque appareil a sa propre session.
    private const int MaximumSessions = 5;
    private const int AuthenticationFailureLimit = 3;
    // Limite documentée (docs/protocole.md) : 250 ms sans message valide au maximum.
    // Avec un sondage à 10 ms, 240 ms garantit un relâchement sous <= 250 ms.
    private static readonly TimeSpan WatchdogTimeout = TimeSpan.FromMilliseconds(240);
    private static readonly TimeSpan ExpirePollInterval = TimeSpan.FromMilliseconds(10);
    // §7.2 : en RFCOMM, libération après 1 s si une entrée est maintenue, 5 s au repos.
    internal static readonly TimeSpan BluetoothHeldWatchdogTimeout = TimeSpan.FromSeconds(1);
    internal static readonly TimeSpan BluetoothIdleWatchdogTimeout = TimeSpan.FromSeconds(5);
    // §10.3 : manette virtuelle conservée au neutre 30 s pendant une reconnexion.
    internal static readonly TimeSpan GamepadParkDuration = TimeSpan.FromSeconds(30);
    // Session non authentifiée : 15 s suffisent pour finir J-PAKE, et limitent le blocage par des HELLO sans suite.
    private static readonly TimeSpan HandshakeTimeout = TimeSpan.FromSeconds(15);
    private static readonly TimeSpan OpenHandshakeTimeout = TimeSpan.FromSeconds(10);
    private const long TransportModeCacheTtlMillis = 2000;
    private readonly record struct TransportModeEntry(string Mode, long ExpiresAtMillis);
    private static readonly ConcurrentDictionary<IPAddress, TransportModeEntry> TransportModeCache = new();

    static UdpCompanionServer()
    {
        try
        {
            NetworkChange.NetworkAddressChanged += (_, _) => TransportModeCache.Clear();
            NetworkChange.NetworkAvailabilityChanged += (_, _) => TransportModeCache.Clear();
        }
        catch
        {
        }
    }

    private static string ResolveTransportMode(IPAddress address)
    {
        long now = Environment.TickCount64;
        if (TransportModeCache.TryGetValue(address, out TransportModeEntry entry) &&
            entry.ExpiresAtMillis > now)
        {
            return entry.Mode;
        }

        string mode = NetworkEnvironment.DetectUdpTransportMode(address);
        TransportModeCache[address] = new TransportModeEntry(mode, now + TransportModeCacheTtlMillis);
        return mode;
    }

    private readonly UdpClient _udp;
    private readonly PairingStore _pairings;
    private readonly PairingCodeManager _pairingCodes;
    private readonly Func<IRrrInputInjector> _inputInjectorFactory;
    private readonly Func<RrrDeviceType, IRrrGamepadInjector> _gamepadInjectorFactory;
    private readonly Action _gameBarShortcutSender;
    private readonly byte[]? _companionId;
    private readonly ulong? _bluetoothAddress;
    private readonly Action<string>? _statusReporter;
    private readonly SemaphoreSlim _processing = new(1, 1);
    private readonly Dictionary<uint, Session> _sessions = [];
    private readonly Dictionary<(string PairingKey, RrrDeviceType DeviceType), ParkedGamepad> _parkedGamepads = [];
    private readonly LatencyStats _injectLatency = new();

    private sealed record ParkedGamepad(IRrrGamepadInjector Injector, long ExpiresAtTimestamp);

    // Option utilisateur (activée par défaut) : déclenche Win + G sur front montant du bouton Xbox / PS.
    private volatile bool _guideGameBarShortcutEnabled = true;
    private ushort _lastGamepadButtonsForGuide;

    // Compteurs de diagnostic atomiques (lus au maximum toutes les 250 ms par l'UI).
    private long _gamepadStatesReceived;
    private long _gamepadLastButtonsAndDpad;
    private long _gamepadLastSticks;
    private long _gamepadLastTriggers;
    private volatile string _gamepadProfileName = "aucun";
    private volatile string _gamepadViiperTarget = "—";
    private volatile bool _gamepadActive;
    private ViiperGamepadInjector? _activeViiperInjector;

    // Compteurs de diagnostic complémentaires (R9) : appuis, relâchements, pertes et rejets.
    private long _gamepadButtonDowns;
    private long _gamepadButtonUps;
    private long _staleFramesDropped;
    private long _corruptedFramesDropped;
    private long _framesMissed;
    private long _malformedStatesRejected;
    private long _watchdogReleases;
    private const int JournalCapacity = 64;
    private readonly object _journalLock = new();
    private readonly Queue<string> _journal = new();

    public bool HasActiveKeyboardOrMouseSession =>
        _sessions.Values.Any(s => s.Device is RrrDeviceType.Keyboard or RrrDeviceType.Mouse or RrrDeviceType.Desktop);

    public LatencySnapshot GetInjectLatencySnapshot() => _injectLatency.GetSnapshot();

    public UdpCompanionServer(
        int port = DefaultPort,
        PairingStore? pairings = null,
        PairingCodeManager? pairingCodes = null,
        Func<IRrrInputInjector>? inputInjectorFactory = null,
        Func<RrrDeviceType, IRrrGamepadInjector>? gamepadInjectorFactory = null,
        byte[]? companionId = null,
        ulong? bluetoothAddress = null,
        Action<string>? statusReporter = null,
        Action? gameBarShortcutSender = null)
    {
        _udp = new UdpClient(new IPEndPoint(IPAddress.Any, port));
        // Sur Windows, un ICMP Port Unreachable d'un client fermé provoque sinon
        // SocketException(10054) au ReceiveAsync suivant et tue le serveur UDP.
        try
        {
            const int SioUdpConnReset = -1744830452;
            _udp.Client.IOControl((IOControlCode)SioUdpConnReset, [0, 0, 0, 0], null);
        }
        catch (Exception exception) when (exception is SocketException or PlatformNotSupportedException)
        {
        }
        _pairings = pairings ?? new PairingStore();
        _pairingCodes = pairingCodes ?? new PairingCodeManager();
        _inputInjectorFactory = inputInjectorFactory ?? (() => new WindowsInputInjector());
        // §6.7 : aucun repli silencieux vers Xbox 360.
        _gamepadInjectorFactory = gamepadInjectorFactory ??
            (deviceType => new ViiperGamepadInjector(deviceType));
        _gameBarShortcutSender = gameBarShortcutSender ?? WindowsInputInjector.SendXboxGameBarShortcut;
        _statusReporter = statusReporter;
        if (companionId is not null && companionId.Length != 16)
        {
            throw new ArgumentException("Companion ID must be 16 bytes", nameof(companionId));
        }

        _companionId = companionId is null ? null : (byte[])companionId.Clone();
        _bluetoothAddress = bluetoothAddress;
    }

    public int LocalPort => ((IPEndPoint)_udp.Client.LocalEndPoint!).Port;

    public bool GuideGameBarShortcutEnabled
    {
        get => _guideGameBarShortcutEnabled;
        set => _guideGameBarShortcutEnabled = value;
    }

    public GamepadDiagnostics GetGamepadDiagnostics()
    {
        long buttonsAndDpad = Volatile.Read(ref _gamepadLastButtonsAndDpad);
        long sticks = Volatile.Read(ref _gamepadLastSticks);
        long triggers = Volatile.Read(ref _gamepadLastTriggers);
        ViiperGamepadInjector? viiper = Volatile.Read(ref _activeViiperInjector);
        return new GamepadDiagnostics(
            Active: _gamepadActive,
            ProfileName: _gamepadProfileName,
            ViiperTarget: _gamepadViiperTarget,
            StateReceivedCount: Interlocked.Read(ref _gamepadStatesReceived),
            ViiperReportsSent: viiper?.SentReportCount ?? 0,
            LastButtons: (ushort)(buttonsAndDpad & 0xffff),
            LastDpad: (byte)((buttonsAndDpad >> 16) & 0xff),
            LeftX: (short)(sticks & 0xffff),
            LeftY: (short)((sticks >> 16) & 0xffff),
            RightX: (short)((sticks >> 32) & 0xffff),
            RightY: (short)((sticks >> 48) & 0xffff),
            LeftTrigger: (byte)(triggers & 0xff),
            RightTrigger: (byte)((triggers >> 8) & 0xff),
            ButtonDownCount: Interlocked.Read(ref _gamepadButtonDowns),
            ButtonUpCount: Interlocked.Read(ref _gamepadButtonUps),
            StaleFramesDropped: Interlocked.Read(ref _staleFramesDropped),
            CorruptedFramesDropped: Interlocked.Read(ref _corruptedFramesDropped),
            FramesMissed: Interlocked.Read(ref _framesMissed),
            MalformedStatesRejected: Interlocked.Read(ref _malformedStatesRejected),
            WatchdogReleaseCount: Interlocked.Read(ref _watchdogReleases),
            RecentEvents: SnapshotJournal(),
            InjectLatencyP50Ms: _injectLatency.GetSnapshot().P50Ms,
            InjectLatencyP95Ms: _injectLatency.GetSnapshot().P95Ms);
    }

    private void LogEvent(string message)
    {
        string entry = $"{DateTime.Now:HH:mm:ss.fff} {message}";
        lock (_journalLock)
        {
            _journal.Enqueue(entry);
            while (_journal.Count > JournalCapacity)
            {
                _journal.Dequeue();
            }
        }
    }

    private string[] SnapshotJournal()
    {
        lock (_journalLock)
        {
            return [.. _journal];
        }
    }

    private static string FormatButtonMask(ushort mask)
    {
        if (mask == 0)
        {
            return "aucun";
        }

        List<string> names = [];
        void Add(ushort bit, string name)
        {
            if ((mask & bit) != 0)
            {
                names.Add(name);
            }
        }

        Add(RrrGamepadButtons.A, "A");
        Add(RrrGamepadButtons.B, "B");
        Add(RrrGamepadButtons.X, "X");
        Add(RrrGamepadButtons.Y, "Y");
        Add(RrrGamepadButtons.LeftShoulder, "LB");
        Add(RrrGamepadButtons.RightShoulder, "RB");
        Add(RrrGamepadButtons.Back, "Back");
        Add(RrrGamepadButtons.Start, "Start");
        Add(RrrGamepadButtons.LeftThumb, "L3");
        Add(RrrGamepadButtons.RightThumb, "R3");
        Add(RrrGamepadButtons.Guide, "Guide");
        Add(RrrGamepadButtons.Touchpad, "Touchpad");
        Add(RrrGamepadButtons.Mute, "Mute");
        Add(RrrGamepadButtons.Share, "Share");
        return string.Join("+", names);
    }

    /// <summary>Émis à l'ouverture d'un périphérique (OPEN) : "Appareil connecté : …".</summary>
    public event Action<string>? DeviceOpened;

    /// <summary>Émis à l'ouverture d'un périphérique (OPEN) avec les détails lisibles.</summary>
    public event Action<DeviceConnectionInfo>? DeviceConnected;

    /// <summary>Émis lorsqu'une session connectée se ferme.</summary>
    public event Action? DeviceDisconnected;

    /// <summary>Émis dès qu'un téléphone inconnu demande à s'appairer (HELLO).</summary>
    public event Action<string>? PairingRequested;

    /// <summary>Notifié quand une session authentifiée J-PAKE est prête à recevoir l'audio chiffré v2.</summary>
    public event Action<uint, byte[], IPAddress?>? AudioSessionActivated;

    /// <summary>Notifié quand une session authentifiée se ferme ou expire.</summary>
    public event Action<uint>? AudioSessionCleared;

    /// <summary>Notifié quand une session authentifiée est prête pour le micro signé (clé dédiée + IP).</summary>
    public event Action<uint, byte[], IPAddress?>? MicSessionActivated;

    /// <summary>Notifié quand la session micro authentifiée se ferme ou expire.</summary>
    public event Action<uint>? MicSessionCleared;

    public async Task RunAsync(CancellationToken cancellationToken)
    {
        Console.WriteLine($"RRR écoute sur UDP :{((IPEndPoint)_udp.Client.LocalEndPoint!).Port}");
        Task<UdpReceiveResult>? pendingReceive = null;
        Task expireTick = Task.Delay(ExpirePollInterval, cancellationToken);
        try
        {
            while (!cancellationToken.IsCancellationRequested)
            {
                pendingReceive ??= ReceiveDatagramSafeAsync(cancellationToken);
                Task completed = await Task.WhenAny(pendingReceive, expireTick);

                if (completed == expireTick)
                {
                    cancellationToken.ThrowIfCancellationRequested();
                    await ExpireSessionsAsync(cancellationToken);
                    expireTick = Task.Delay(ExpirePollInterval, cancellationToken);
                    continue;
                }

                Task<UdpReceiveResult> finishedReceive = pendingReceive;
                pendingReceive = null;

                UdpReceiveResult datagram;
                try
                {
                    datagram = await finishedReceive;
                }
                catch (SocketException exception) when (!cancellationToken.IsCancellationRequested)
                {
                    Report($"Erreur transitoire de réception UDP : {exception.Message}");
                    continue;
                }

                try
                {
                    IPEndPoint remote = datagram.RemoteEndPoint;
                    string transportMode = ResolveTransportMode(remote.Address);
                    CompanionPeer peer = new(
                        remote,
                        async (frame, token) => _ = await _udp.SendAsync(frame, remote, token),
                        transportMode: transportMode,
                        displayName: $"Téléphone ({remote.Address})");
                    await ProcessDatagramAsync(datagram.Buffer, peer, cancellationToken);
                }
                catch (SocketException exception)
                {
                    Report($"Erreur réseau UDP : {exception.Message}");
                }
                catch (RrrProtocolException)
                {
                    Report("Trame RRR rejetée.");
                }
                catch (CryptographicException)
                {
                    Report("Échec d'authentification RRR.");
                }
            }

            cancellationToken.ThrowIfCancellationRequested();
        }
        finally
        {
            await _processing.WaitAsync(CancellationToken.None);
            try
            {
                foreach (Session session in _sessions.Values)
                {
                    DisposeSession(session);
                }

                _sessions.Clear();
            }
            finally
            {
                _processing.Release();
            }
        }
    }

    private Task<UdpReceiveResult> ReceiveDatagramSafeAsync(CancellationToken cancellationToken) =>
        _udp.ReceiveAsync(cancellationToken).AsTask();

    public ValueTask DisposeAsync()
    {
        foreach (Session session in _sessions.Values.ToArray())
        {
            RemoveSession(session, preserveGamepad: false);
        }

        DisposeAllParkedGamepads();
        _udp.Dispose();
        return ValueTask.CompletedTask;
    }

    /// <summary>
    /// Traite une rafale de trames RFCOMM sous un seul verrou : les trames STATE analogiques
    /// consécutives d'une même session sont ouvertes puis réduites à leurs survivantes, si
    /// bien qu'une micro-coupure radio ayant fait s'accumuler d'anciens états applique
    /// directement le plus récent à l'injecteur au lieu de rejouer un vieux retard — chaque
    /// transition discrète de bouton ou de touche reste appliquée, dans l'ordre. Toute trame
    /// hors de ce périmètre suit le chemin normal, strictement inchangé.
    /// </summary>
    internal async Task ProcessStreamFrameBurstAsync(
        IReadOnlyList<byte[]> burst,
        CompanionPeer peer,
        CancellationToken cancellationToken)
    {
        if (burst.Count == 0)
        {
            return;
        }

        await _processing.WaitAsync(cancellationToken);
        try
        {
            ExpireSessions();
            int index = 0;
            while (index < burst.Count)
            {
                if (!TryClassifyStateFrame(burst[index], peer, out Session? classified))
                {
                    await ProcessDatagramLockedAsync(burst[index], peer, cancellationToken);
                    index++;
                    continue;
                }

                Session session = classified!;
                List<byte[]> opened = [];
                int runEnd = index;
                while (runEnd < burst.Count &&
                    TryClassifyStateFrame(burst[runEnd], peer, out Session? runSession) &&
                    ReferenceEquals(runSession, session))
                {
                    byte[]? plaintext;
                    try
                    {
                        if (!session.Cipher!.TryOpen(burst[runEnd], out _, out plaintext))
                        {
                            // Trame non fraîche (rejeu ou répétition) : déjà appliquée ailleurs.
                            Interlocked.Increment(ref _staleFramesDropped);
                            LogEvent("STATE rejoué/hors ordre ignoré (rafale)");
                            runEnd++;
                            continue;
                        }
                        if (session.Cipher.LastAcceptedGap > 0)
                        {
                            Interlocked.Add(ref _framesMissed, (long)session.Cipher.LastAcceptedGap);
                            LogEvent($"Numéros manquants : {session.Cipher.LastAcceptedGap}");
                        }
                    }
                    catch (CryptographicException)
                    {
                        // Étiquette invalide (radio corrompue) : trame perdue, jamais rejouée.
                        Interlocked.Increment(ref _corruptedFramesDropped);
                        LogEvent("STATE corrompu rejeté (rafale)");
                        runEnd++;
                        continue;
                    }
                    catch (ObjectDisposedException)
                    {
                        // Session refermée : rien de plus à ouvrir dans cette rafale.
                        break;
                    }
                    catch (RrrProtocolException)
                    {
                        // Ouvrable par le chemin normal, qui refera échouer au bon endroit.
                        break;
                    }

                    opened.Add(plaintext!);
                    runEnd++;
                }

                if (runEnd == index)
                {
                    // Aucune progression : le chemin normal se charge de l'erreur.
                    await ProcessDatagramLockedAsync(burst[index], peer, cancellationToken);
                    index++;
                    continue;
                }

                await ApplyStateRunAsync(session, opened, cancellationToken);
                index = runEnd;
            }
        }
        finally
        {
            _processing.Release();
        }
    }

    /// <summary>
    /// Vrai si la trame est une trame STATE ouverte d'une session du pair déjà apparée et
    /// dotée à la fois de son chiffrement et de son périphérique — exactement le périmètre où
    /// la conflation s'applique. La classification lit seulement l'en-tête en clair : le déchiffrement
    /// (TryOpen, qui consomme la séquence) n'a lieu qu'une fois, dans la boucle de rafale.
    /// </summary>
    private bool TryClassifyStateFrame(byte[] frame, CompanionPeer peer, out Session? session)
    {
        session = null;
        RrrPacket packet;
        try
        {
            packet = RrrFrame.Decode(frame);
        }
        catch (RrrProtocolException)
        {
            // Trame illisible : le chemin normal la refera échouer au bon endroit.
            return false;
        }

        if (packet.Type != RrrMessageType.State ||
            !_sessions.TryGetValue(packet.SessionId, out Session? candidate) ||
            !candidate.Peer.IsSamePeer(peer) ||
            candidate.Cipher is null ||
            candidate.Device is null)
        {
            return false;
        }

        session = candidate;
        return true;
    }

    /// <summary>
    /// Applique les états survivants d'une rafale STATE : réduction par
    /// <see cref="RrrStateCoalescer"/>, puis application miroir du chemin normal — rejet des
    /// états malformés sans couper la rafale, erreurs d'injection vers 0x0007/0x0006 avec
    /// libération de la session, dernière validation horodatée. Les clairs sont mis à zéro
    /// quoi qu'il arrive.
    /// </summary>
    private async Task ApplyStateRunAsync(
        Session session,
        List<byte[]> opened,
        CancellationToken cancellationToken)
    {
        if (opened.Count == 0)
        {
            return;
        }

        try
        {
            List<RrrInputState> states = new(opened.Count);
            for (int position = 0; position < opened.Count; position++)
            {
                try
                {
                    states.Add(RrrStateCodec.Decode(session.Device!.Value, opened[position]));
                }
                catch (RrrProtocolException)
                {
                    Interlocked.Increment(ref _malformedStatesRejected);
                    LogEvent("STATE malformé rejeté");
                    Console.WriteLine("Message de session rejeté.");
                }
            }

            List<int> survivors = RrrStateCoalescer.SelectSurvivors(states);
            foreach (int survivor in survivors)
            {
                if (!_sessions.ContainsKey(session.SessionId))
                {
                    // Une erreur d'injection a refermé la session : rien de plus à appliquer.
                    break;
                }

                await ApplyDecodedStateAsync(
                    session,
                    states[survivor],
                    smoothLargeMoves: true,
                    cancellationToken);
            }
        }
        finally
        {
            foreach (byte[] plaintext in opened)
            {
                CryptographicOperations.ZeroMemory(plaintext);
            }
        }
    }

    /// <summary>
    /// Application d'un état STATE déjà déchiffré, miroir exact des catches de
    /// <see cref="HandleProtectedAsync"/> pour le même type de message.
    /// </summary>
    /// <param name="smoothLargeMoves">
    /// Vrai sur le chemin des rafales RFCOMM : les grands bonds souris accumulés sont
    /// découpés en 2 à 4 sous-pas égaux. Le chemin UDP (Wi-Fi/USB) reste faux et strictement
    /// inchangé.
    /// </param>
    private async Task ApplyDecodedStateAsync(
        Session session,
        RrrInputState state,
        bool smoothLargeMoves,
        CancellationToken cancellationToken)
    {
        try
        {
            ApplyDecodedState(session, state, smoothLargeMoves);
            session.LastValidAt = Stopwatch.GetTimestamp();
        }
        catch (RrrProtocolException)
        {
            Console.WriteLine("Message de session rejeté.");
        }
        catch (Win32Exception exception)
        {
            Report($"Échec d'injection Windows : {exception.Message}");
            await SendErrorAsync(session, 0x0007, cancellationToken);
            RemoveSession(session);
        }
        catch (GamepadBackendUnavailableException exception)
        {
            Report($"Manette virtuelle indisponible : {exception.Message}");
            await SendErrorAsync(session, 0x0006, cancellationToken);
            RemoveSession(session);
        }
    }

    internal async Task ClosePeerAsync(CompanionPeer peer, CancellationToken cancellationToken)
    {
        await _processing.WaitAsync(cancellationToken);
        try
        {
            foreach (Session session in _sessions.Values.Where(session => session.Peer.IsSamePeer(peer)).ToArray())
            {
                RemoveSession(session);
            }
        }
        finally
        {
            _processing.Release();
        }
    }

    private async Task ProcessDatagramAsync(
        byte[] datagram,
        CompanionPeer peer,
        CancellationToken cancellationToken)
    {
        await _processing.WaitAsync(cancellationToken);
        try
        {
            await ProcessDatagramLockedAsync(datagram, peer, cancellationToken);
        }
        finally
        {
            _processing.Release();
        }
    }

    /// <summary>
    /// Corps de traitement sous le verrou [_processing] tenu par l'appelant : la rafale
    /// RFCOMM ne prend le verrou qu'une fois pour tout le lot, le chemin UDP le prend par
    /// datagramme comme avant.
    /// </summary>
    private async Task ProcessDatagramLockedAsync(
        byte[] datagram,
        CompanionPeer peer,
        CancellationToken cancellationToken)
    {
        ExpireSessions();
        RrrPacket packet = RrrFrame.Decode(datagram);
        if (RrrDiscoveryCodec.IsRequest(packet))
        {
            // Vérifie que la réponse de découverte repartira par l'interface qui a reçu la
            // requête (deux interfaces sur le même sous-réseau feraient sortir l'IP Wi-Fi).
            if (peer.Identity is IPEndPoint discoverySource)
            {
                NetworkEnvironment.CheckDiscoveryReplyPath(discoverySource.Address);
            }

            if (_companionId is not null)
            {
                byte[] response = RrrDiscoveryCodec.CreateResponse(
                    _companionId,
                    Environment.MachineName,
                    _bluetoothAddress);
                await peer.SendAsync(response, cancellationToken);
            }

            return;
        }

        if (packet.Type == RrrMessageType.Hello)
        {
            await HandleHelloAsync(datagram, packet, peer, cancellationToken);
            return;
        }

        if (!_sessions.TryGetValue(packet.SessionId, out Session? session) ||
            !session.Peer.IsSamePeer(peer))
        {
            return;
        }

        if (packet.Type == RrrMessageType.Pair)
        {
            await HandlePairAsync(datagram, packet, session, cancellationToken);
            return;
        }

        if (session.Cipher is not null)
        {
            await HandleProtectedAsync(datagram, session, cancellationToken);
        }
    }

    private async Task HandleHelloAsync(
        byte[] encodedHello,
        RrrPacket packet,
        CompanionPeer peer,
        CancellationToken cancellationToken)
    {
        if (packet.SessionId != 0 ||
            packet.Sequence != 0 ||
            packet.Payload.Length != 34 ||
            packet.Payload[0] != 1 ||
            packet.Payload[1] != 1)
        {
            throw new RrrProtocolException("invalid HELLO");
        }

        Session? retransmission = _sessions.Values.FirstOrDefault(session =>
            session.Peer.IsSamePeer(peer) &&
            session.HelloFrame.AsSpan().SequenceEqual(encodedHello));
        if (retransmission is not null)
        {
            await SendAsync(retransmission.HelloAckFrame, peer, cancellationToken);
            return;
        }

        byte[] pairingId = packet.Payload.AsSpan(2, 16).ToArray();

        // Un même appareil ne garde qu'une session : un nouvel HELLO de cet appareil
        // (reconnexion, changement de transport) remplace son ancienne session sans
        // prendre une place de plus parmi les cinq.
        foreach (Session previous in _sessions.Values
            .Where(session => session.PairingId.AsSpan().SequenceEqual(pairingId))
            .ToArray())
        {
            RemoveSession(previous);
        }

        if (_sessions.Count >= MaximumSessions)
        {
            // Une session non authentifiée (HELLO sans suite) ne doit jamais bloquer un vrai appareil :
            // on libère la plus ancienne place non chiffrée avant de refuser.
            Session? stale = _sessions.Values
                .Where(session => session.Cipher is null)
                .OrderBy(session => session.CreatedAt)
                .FirstOrDefault();
            if (stale is not null)
            {
                Report($"Limite de {MaximumSessions} appareils connectés atteinte : session non authentifiée libérée.");
                RemoveSession(stale, preserveGamepad: false);
            }
            else
            {
                Report($"Limite de {MaximumSessions} appareils connectés atteinte : nouvel appareil refusé.");
                await SendAsync(
                    RrrFrame.Create(RrrMessageType.Error, 0, 0, [0x00, 0x04]),
                    peer,
                    cancellationToken);
                return;
            }
        }
        byte[]? storedSecret = null;
        try
        {
            storedSecret = _pairings.Load(pairingId);
        }
        catch (Exception exception) when (
            exception is CryptographicException or InvalidDataException or JsonException or FormatException)
        {
            Report($"Impossible de lire l'appairage enregistré ({exception.Message}) — nouvel appairage demandé.");
        }

        bool pairingKnown = storedSecret is not null;
        string? pairingCode = null;
        string password;
        if (storedSecret is not null)
        {
            password = Convert.ToHexString(storedSecret).ToLowerInvariant();
            CryptographicOperations.ZeroMemory(storedSecret);
        }
        else
        {
            pairingCode = _pairingCodes.GetActiveCode();
            password = pairingCode;
            PairingRequested?.Invoke(peer.DisplayName);
            Report($"Demande d'appairage reçue via {peer.TransportMode} ({peer.DisplayName}). Code actif prêt.");
        }

        uint sessionId = CreateSessionId();
        byte[] ackPayload = new byte[18];
        ackPayload[0] = 1;
        ackPayload[1] = pairingKnown ? (byte)1 : (byte)0;
        RandomNumberGenerator.Fill(ackPayload.AsSpan(2));
        byte[] helloAck = RrrFrame.Create(RrrMessageType.HelloAck, sessionId, 0, ackPayload);
        JpakeParticipant participant = new(
            JpakeRole.Pc,
            sessionId,
            encodedHello,
            helloAck,
            password);
        Session session = new(
            sessionId,
            peer,
            pairingId,
            encodedHello,
            helloAck,
            participant,
            pairingCode);
        _sessions.Add(sessionId, session);
        await SendAsync(helloAck, peer, cancellationToken);
    }

    public async Task DisconnectActiveSessionsAsync()
    {
        await _processing.WaitAsync(CancellationToken.None);
        try
        {
            foreach (Session session in _sessions.Values.Where(s => s.HasActiveInput || s.Cipher is not null).ToArray())
            {
                if (session.Cipher is not null)
                {
                    try
                    {
                        await SendProtectedAsync(session, RrrMessageType.Close, [0x00], CancellationToken.None);
                    }
                    catch
                    {
                    }
                }

                RemoveSession(session);
            }
        }
        finally
        {
            _processing.Release();
        }
    }

    public async Task ForgetDeviceAsync(byte[] pairingId)
    {
        try
        {
            _pairings.Remove(pairingId);
            Report("Appareil oublié : un nouveau code sera demandé à la prochaine connexion.");
        }
        catch (Exception exception)
        {
            Report($"Impossible de supprimer l'appairage : {exception.Message}");
        }

        await DisconnectActiveSessionsAsync();
    }

    private async Task HandlePairAsync(
        byte[] encodedPair,
        RrrPacket packet,
        Session session,
        CancellationToken cancellationToken)
    {
        if (session.LastPairFrame is not null &&
            session.LastPairFrame.AsSpan().SequenceEqual(encodedPair))
        {
            if (session.LastPairResponse is not null)
            {
                await SendAsync(session.LastPairResponse, session.Peer, cancellationToken);
            }

            return;
        }

        if (session.Cipher is not null)
        {
            return;
        }

        try
        {
            byte stage = packet.Payload.FirstOrDefault();
            switch (stage)
            {
                case 0x01:
                    session.LastPairResponse =
                        session.Participant!.ProcessStage01AndCreateStage02(encodedPair);
                    session.LastPairFrame = (byte[])encodedPair.Clone();
                    await SendAsync(session.LastPairResponse, session.Peer, cancellationToken);
                    break;

                case 0x03:
                    session.Participant!.ProcessStage03(encodedPair);
                    session.LastPairFrame = (byte[])encodedPair.Clone();
                    session.LastPairResponse = null;
                    break;

                case 0x04:
                    byte[] stage05 = session.Participant!.VerifyStage04AndCreateStage05(encodedPair);
                    JpakeSessionKeys keys = session.Participant.SessionKeys;
                    byte[] prk = (byte[])keys.Prk.Clone();
                    try
                    {
                        if (session.PairingCode is not null)
                        {
                            _pairings.Save(session.PairingId, keys.PairingMaster);
                            _pairingCodes.Consume(session.PairingCode);
                            session.PairingCode = null;
                        }

                        session.Cipher = RrrSessionCipher.FromPrk(
                            session.SessionId,
                            RrrSessionRole.Pc,
                            prk);
                    }
                    finally
                    {
                        CryptographicOperations.ZeroMemory(prk);
                        session.Participant!.Dispose();
                        session.Participant = null;
                    }

                    session.LastPairFrame = (byte[])encodedPair.Clone();
                    session.LastPairResponse = stage05;
                    session.LastValidAt = Stopwatch.GetTimestamp();
                    await SendAsync(stage05, session.Peer, cancellationToken);
                    break;

                default:
                    throw new RrrProtocolException("unexpected PAIR stage");
            }
        }
        catch (RrrProtocolException)
        {
            _pairingCodes.RecordFailure(session.PairingCode);
            await RejectHandshakeAsync(session, cancellationToken);
        }
    }

    private async Task HandleProtectedAsync(
        byte[] datagram,
        Session session,
        CancellationToken cancellationToken)
    {
        RrrPacket packet;
        byte[]? plaintext;
        try
        {
            bool isFresh = session.Cipher!.TryOpen(datagram, out RrrPacket? decoded, out plaintext);
            packet = decoded!;
            if (!isFresh)
            {
                if (packet.Type == RrrMessageType.State)
                {
                    Interlocked.Increment(ref _staleFramesDropped);
                    LogEvent("STATE rejoué/hors ordre ignoré");
                }

                if (packet.Type == RrrMessageType.Open &&
                    session.LastOpenFrame is not null &&
                    session.LastOpenFrame.AsSpan().SequenceEqual(datagram) &&
                    session.LastOpenResponse is not null)
                {
                    await SendAsync(session.LastOpenResponse, session.Peer, cancellationToken);
                }

                return;
            }

        }
        catch (CryptographicException)
        {
            Interlocked.Increment(ref _corruptedFramesDropped);
            LogEvent("Trame corrompue rejetée");
            session.AuthenticationFailures++;
            if (session.AuthenticationFailures >= AuthenticationFailureLimit)
            {
                RemoveSession(session, preserveGamepad: false);
            }

            return;
        }

        if (packet.Type == RrrMessageType.State && session.Cipher!.LastAcceptedGap > 0)
        {
            Interlocked.Add(ref _framesMissed, (long)session.Cipher.LastAcceptedGap);
            LogEvent($"Numéros manquants : {session.Cipher.LastAcceptedGap}");
        }

        try
        {
            switch (packet.Type)
            {
                case RrrMessageType.Open:
                    byte[]? openResponse = await OpenDeviceAsync(session, plaintext!, cancellationToken);
                    if (openResponse is not null)
                    {
                        session.LastOpenFrame = (byte[])datagram.Clone();
                        session.LastOpenResponse = openResponse;
                    }

                    break;

                case RrrMessageType.State:
                    ApplyState(session, plaintext!);
                    break;

                case RrrMessageType.Ping:
                    if (plaintext!.Length != 8)
                    {
                        throw new RrrProtocolException("invalid PING");
                    }

                    await SendProtectedAsync(session, RrrMessageType.Pong, plaintext, cancellationToken);
                    break;

                case RrrMessageType.Close:
                    if (plaintext!.Length != 1)
                    {
                        throw new RrrProtocolException("invalid CLOSE");
                    }

                    // §10.3 : conserver la manette virtuelle uniquement sur CLOSE 0x03 (abandon).
                    // CLOSE 0x00 (utilisateur), 0x01 (fermeture app), 0x02 (changement) détruisent.
                    byte closeReason = plaintext[0];
                    RemoveSession(session, preserveGamepad: closeReason == 0x03);
                    return;

                default:
                    throw new RrrProtocolException("unexpected protected message");
            }

            session.LastValidAt = Stopwatch.GetTimestamp();
        }
        catch (RrrProtocolException)
        {
            Console.WriteLine("Message de session rejeté.");
        }
        catch (Win32Exception exception)
        {
            Report($"Échec d'injection Windows : {exception.Message}");
            await SendErrorAsync(session, 0x0007, cancellationToken);
            RemoveSession(session);
        }
        catch (GamepadBackendUnavailableException exception)
        {
            Report($"Manette virtuelle indisponible : {exception.Message}");
            await SendErrorAsync(session, 0x0006, cancellationToken);
            RemoveSession(session);
        }
        finally
        {
            if (plaintext is not null)
            {
                CryptographicOperations.ZeroMemory(plaintext);
            }
        }
    }

    private async Task<byte[]?> OpenDeviceAsync(
        Session session,
        byte[] payload,
        CancellationToken cancellationToken)
    {
        if (payload.Length != 1)
        {
            throw new RrrProtocolException("invalid OPEN");
        }

        RrrDeviceType requested = (RrrDeviceType)payload[0];
        bool isGamepad = requested is RrrDeviceType.Xbox or RrrDeviceType.Ps4 or RrrDeviceType.Ps5 or
            RrrDeviceType.ArcadeXbox or RrrDeviceType.ArcadePs4;
        if (requested is not (RrrDeviceType.Keyboard or RrrDeviceType.Mouse or RrrDeviceType.Desktop) && !isGamepad)
        {
            await SendErrorAsync(session, 0x0003, cancellationToken);
            return null;
        }

        // §10.1 : retirer une éventuelle session du même PairingId en conservant sa
        // manette virtuelle si le profil demandé est le même (reconnexion en jeu).
        foreach (Session samePhone in _sessions.Values.Where(other =>
            other != session &&
            other.PairingId.Length == session.PairingId.Length &&
            CryptographicOperations.FixedTimeEquals(other.PairingId, session.PairingId)).ToArray())
        {
            bool sameProfile = samePhone.Device == requested;
            RemoveSession(samePhone, preserveGamepad: sameProfile);
        }

        // Plusieurs téléphones peuvent être connectés et ouverts en même temps : aucun
        // autre appareil n'est refusé ni déconnecté à l'ouverture de celui-ci.
        string pairingKey = Convert.ToHexString(session.PairingId);

        session.Injector?.ReleaseAll();
        session.Injector = null;
        session.GamepadInjector?.Dispose();
        session.GamepadInjector = null;
        ResetGamepadDiagnostics();
        if (isGamepad)
        {
            try
            {
                IRrrGamepadInjector injector = TakeOrCreateGamepadInjector(pairingKey, requested);
                session.GamepadInjector = injector;
                if (injector is ViiperGamepadInjector viiper)
                {
                    _gamepadProfileName = viiper.Profile.DisplayName;
                    _gamepadViiperTarget = viiper.ViiperTarget;
                    Volatile.Write(ref _activeViiperInjector, viiper);
                }
                else
                {
                    _gamepadProfileName = requested.ToString();
                    _gamepadViiperTarget = "mock";
                }
                _gamepadActive = true;
                LogEvent($"OPEN {DescribeDevice(requested)} ({_gamepadProfileName})");
            }
            catch (GamepadBackendUnavailableException exception)
            {
                Report($"Manette virtuelle {DescribeDevice(requested)} indisponible : {exception.Message}");
                await SendErrorAsync(session, 0x0006, cancellationToken);
                return null;
            }
        }
        else
        {
            session.Injector = _inputInjectorFactory();
        }

        session.Device = requested;
        session.ApplicationActive = false;
        // READY envoyé dès que le périphérique existe sur le bus VIIPER : c'est lui qui
        // libère l'attente d'ouverture côté téléphone, les notifications d'interface
        // suivantes ne doivent jamais retarder ce chemin.
        byte[] readyFrame = await SendProtectedAsync(session, RrrMessageType.Ready, [], cancellationToken);
        string endpointText = session.Peer.Identity is IPEndPoint endpoint
            ? endpoint.Address.ToString()
            : session.Peer.DisplayName;
        string peerDescription = session.Peer.Identity is IPEndPoint ep
            ? $" ({ep})"
            : string.Empty;
        string deviceLabel = DescribeDevice(requested);
        Report($"Périphérique ouvert : {deviceLabel} via {session.Peer.TransportMode}{peerDescription}");
        DeviceOpened?.Invoke($"Appareil connecté : {deviceLabel}{peerDescription}");
        DeviceConnected?.Invoke(new DeviceConnectionInfo(
            DeviceName: session.Peer.DisplayName,
            TransportMode: session.Peer.TransportMode,
            EndpointText: endpointText,
            PairingId: (byte[])session.PairingId.Clone(),
            DeviceType: requested));
        if (session.Cipher is not null)
        {
            IPAddress? peerAddress = (session.Peer.Identity as IPEndPoint)?.Address;
            AudioSessionActivated?.Invoke(session.SessionId, session.Cipher.CopyAudioKey(), peerAddress);
            MicSessionActivated?.Invoke(session.SessionId, session.Cipher.CopyMicKey(), peerAddress);
        }
        return readyFrame;
    }

    /// <summary>Nom lisible d'un périphérique OPEN : la manette arcade n'est jamais annoncée comme une Xbox ou une PS4.</summary>
    internal static string DescribeDevice(RrrDeviceType device) => device is RrrDeviceType.ArcadeXbox or RrrDeviceType.ArcadePs4
        ? "Manette arcade"
        : device.ToString();

    private void ApplyState(Session session, byte[] payload)
    {
        if (session.Device is null)
        {
            throw new RrrProtocolException("STATE received before OPEN");
        }

        RrrInputState state;
        try
        {
            state = RrrStateCodec.Decode(session.Device.Value, payload);
        }
        catch (RrrProtocolException)
        {
            Interlocked.Increment(ref _malformedStatesRejected);
            LogEvent("STATE malformé rejeté");
            throw;
        }

        ApplyDecodedState(session, state);
    }

    /// <summary>
    /// Applique un état STATE déjà décodé : commun au chemin normal et aux rafales RFCOMM
    /// confluées, afin que les deux voies injectent exactement les mêmes transitions.
    /// </summary>
    /// <param name="smoothLargeMoves">
    /// Vrai uniquement depuis le chemin rafale RFCOMM : découpe les grands bonds souris en
    /// sous-pas égaux (le chemin UDP garde la valeur par défaut false, inchangé).
    /// </param>
    private void ApplyDecodedState(Session session, RrrInputState state, bool smoothLargeMoves = false)
    {
        long injectStart = Stopwatch.GetTimestamp();
        switch (state)
        {
            case RrrKeyboardState keyboard:
                if (session.Injector is null)
                {
                    throw new RrrProtocolException("keyboard STATE received without an injector");
                }

                session.Injector.Apply(keyboard);
                session.HasHeldInput = keyboard.Modifiers != 0 || keyboard.Usages.Length > 0;
                session.ApplicationActive = true;
                _injectLatency.Record(Stopwatch.GetElapsedTime(injectStart).TotalMilliseconds);
                break;
            case RrrUnicodeState unicode:
                if (session.Injector is null)
                {
                    throw new RrrProtocolException("unicode STATE received without an injector");
                }

                session.Injector.Apply(unicode);
                session.ApplicationActive = true;
                _injectLatency.Record(Stopwatch.GetElapsedTime(injectStart).TotalMilliseconds);
                break;
            case RrrMouseState mouse:
                if (session.Injector is null)
                {
                    throw new RrrProtocolException("mouse STATE received without an injector");
                }

                session.Injector.Apply(mouse, smoothLargeMoves);
                session.HasHeldInput = mouse.Buttons != 0;
                session.ApplicationActive = true;
                _injectLatency.Record(Stopwatch.GetElapsedTime(injectStart).TotalMilliseconds);
                break;
            case RrrGamepadState gamepad:
                if (session.GamepadInjector is null)
                {
                    throw new RrrProtocolException("gamepad STATE received without an injector");
                }

                session.GamepadInjector.Apply(gamepad);
                session.HasHeldInput =
                    gamepad.Buttons != 0 ||
                    gamepad.Dpad != 0 ||
                    gamepad.LeftX != 0 ||
                    gamepad.LeftY != 0 ||
                    gamepad.RightX != 0 ||
                    gamepad.RightY != 0 ||
                    gamepad.LeftTrigger != 0 ||
                    gamepad.RightTrigger != 0;
                _injectLatency.Record(Stopwatch.GetElapsedTime(injectStart).TotalMilliseconds);
                ushort previousButtons = _lastGamepadButtonsForGuide;
                long previousPacked = Volatile.Read(ref _gamepadLastButtonsAndDpad);
                byte previousDpad = (byte)((previousPacked >> 16) & 0xff);
                bool guideNow = (gamepad.Buttons & RrrGamepadButtons.Guide) != 0;
                bool guidePrev = (previousButtons & RrrGamepadButtons.Guide) != 0;
                _lastGamepadButtonsForGuide = gamepad.Buttons;
                if (guideNow && !guidePrev && _guideGameBarShortcutEnabled)
                {
                    try
                    {
                        _gameBarShortcutSender();
                    }
                    catch
                    {
                    }
                }

                ushort pressedButtons = (ushort)(gamepad.Buttons & ~previousButtons);
                ushort releasedButtons = (ushort)(previousButtons & ~gamepad.Buttons);
                if (pressedButtons != 0)
                {
                    Interlocked.Add(ref _gamepadButtonDowns, BitOperations.PopCount((uint)pressedButtons));
                    LogEvent($"Appui {FormatButtonMask(pressedButtons)}");
                }

                if (releasedButtons != 0)
                {
                    Interlocked.Add(ref _gamepadButtonUps, BitOperations.PopCount((uint)releasedButtons));
                    LogEvent($"Relâchement {FormatButtonMask(releasedButtons)}");
                }

                if (gamepad.Dpad != previousDpad)
                {
                    LogEvent($"D-pad {previousDpad}->{gamepad.Dpad}");
                }

                Interlocked.Increment(ref _gamepadStatesReceived);
                Volatile.Write(
                    ref _gamepadLastButtonsAndDpad,
                    (long)gamepad.Buttons | ((long)gamepad.Dpad << 16));
                Volatile.Write(
                    ref _gamepadLastSticks,
                    ((long)(ushort)gamepad.LeftX) |
                    ((long)(ushort)gamepad.LeftY << 16) |
                    ((long)(ushort)gamepad.RightX << 32) |
                    ((long)(ushort)gamepad.RightY << 48));
                Volatile.Write(
                    ref _gamepadLastTriggers,
                    (long)gamepad.LeftTrigger | ((long)gamepad.RightTrigger << 8));
                session.ApplicationActive = true;
                break;
            default:
                throw new RrrProtocolException("unsupported input state");
        }
    }

    private void ResetGamepadDiagnostics()
    {
        _gamepadActive = false;
        _gamepadProfileName = "aucun";
        _gamepadViiperTarget = "—";
        _lastGamepadButtonsForGuide = 0;
        Volatile.Write(ref _activeViiperInjector, null);
        Interlocked.Exchange(ref _gamepadStatesReceived, 0);
        Volatile.Write(ref _gamepadLastButtonsAndDpad, 0);
        Volatile.Write(ref _gamepadLastSticks, 0);
        Volatile.Write(ref _gamepadLastTriggers, 0);
        Interlocked.Exchange(ref _gamepadButtonDowns, 0);
        Interlocked.Exchange(ref _gamepadButtonUps, 0);
        Interlocked.Exchange(ref _staleFramesDropped, 0);
        Interlocked.Exchange(ref _corruptedFramesDropped, 0);
        Interlocked.Exchange(ref _framesMissed, 0);
        Interlocked.Exchange(ref _malformedStatesRejected, 0);
        Interlocked.Exchange(ref _watchdogReleases, 0);
        lock (_journalLock)
        {
            _journal.Clear();
        }
    }

    private async Task SendErrorAsync(Session session, ushort code, CancellationToken cancellationToken)
    {
        byte[] payload = new byte[2];
        BinaryPrimitives.WriteUInt16BigEndian(payload, code);
        await SendProtectedAsync(session, RrrMessageType.Error, payload, cancellationToken);
    }

    private async Task<byte[]> SendProtectedAsync(
        Session session,
        RrrMessageType type,
        byte[] plaintext,
        CancellationToken cancellationToken)
    {
        byte[] frame = session.Cipher!.Seal(type, plaintext);
        await SendAsync(frame, session.Peer, cancellationToken);
        return frame;
    }

    private async Task RejectHandshakeAsync(Session session, CancellationToken cancellationToken)
    {
        await SendAsync(RrrFrame.Create(RrrMessageType.Error, 0, 0, [0x00, 0x05]), session.Peer, cancellationToken);
        RemoveSession(session, preserveGamepad: false);
    }

    private void Report(string message)
    {
        Console.WriteLine(message);
        _statusReporter?.Invoke(message);
    }

    private static Task SendAsync(byte[] frame, CompanionPeer peer, CancellationToken cancellationToken) =>
        peer.SendAsync(frame, cancellationToken);

    private async Task ExpireSessionsAsync(CancellationToken cancellationToken)
    {
        await _processing.WaitAsync(cancellationToken);
        try
        {
            ExpireSessions();
        }
        finally
        {
            _processing.Release();
        }
    }

    private void ExpireSessions()
    {
        long now = Stopwatch.GetTimestamp();
        ExpireParkedGamepads(now);
        foreach (Session session in _sessions.Values.ToArray())
        {
            TimeSpan age = Stopwatch.GetElapsedTime(session.LastValidAt == 0 ? session.CreatedAt : session.LastValidAt, now);
            TimeSpan timeout = session.Cipher is null ? HandshakeTimeout : OpenHandshakeTimeout;
            TimeSpan watchdog = session.Peer.TransportMode == "Bluetooth"
                ? (session.HasHeldInput ? BluetoothHeldWatchdogTimeout : BluetoothIdleWatchdogTimeout)
                : WatchdogTimeout;
            if (age >= timeout)
            {
                RemoveSession(session, preserveGamepad: true);
            }
            else if (session.ApplicationActive && age >= watchdog)
            {
                try
                {
                    session.Injector?.ReleaseAll();
                    // §10.3 : oublier la référence souris après un relâchement du veilleur.
                    session.Injector?.ResetMouseReference();
                    session.GamepadInjector?.ReleaseAll();
                    session.HasHeldInput = false;
                    session.ApplicationActive = false;
                    Interlocked.Increment(ref _watchdogReleases);
                    LogEvent("Veilleur : entrées relâchées (timeout)");
                }
                catch (Exception exception) when (exception is Win32Exception or IOException)
                {
                    Console.WriteLine("Windows n'a pas confirmé la libération des entrées.");
                    RemoveSession(session, preserveGamepad: true);
                }
            }
        }
    }

    private void RemoveSession(Session session, bool preserveGamepad = true)
    {
        bool hadDevice = session.Device is not null;
        if (_sessions.Remove(session.SessionId))
        {
            AudioSessionCleared?.Invoke(session.SessionId);
            MicSessionCleared?.Invoke(session.SessionId);
            if (session.GamepadInjector is not null &&
                ReferenceEquals(session.GamepadInjector, Volatile.Read(ref _activeViiperInjector)))
            {
                _gamepadActive = false;
                Volatile.Write(ref _activeViiperInjector, null);
            }

            if (preserveGamepad && session.GamepadInjector is not null && session.Device is RrrDeviceType dev)
            {
                try
                {
                    session.GamepadInjector.ReleaseAll();
                    string key = Convert.ToHexString(session.PairingId);
                    long expiresAt = Stopwatch.GetTimestamp() +
                        (long)(GamepadParkDuration.TotalSeconds * Stopwatch.Frequency);
                    if (_parkedGamepads.Remove((key, dev), out ParkedGamepad? old))
                    {
                        old.Injector.Dispose();
                    }

                    _parkedGamepads[(key, dev)] = new ParkedGamepad(session.GamepadInjector, expiresAt);
                    session.GamepadInjector = null;
                }
                catch (Exception exception) when (exception is Win32Exception or IOException)
                {
                    Console.WriteLine("Impossible de conserver la manette virtuelle.");
                }
            }

            DisposeSession(session);
            if (hadDevice && !_sessions.Values.Any(s => s.Device is not null))
            {
                DeviceDisconnected?.Invoke();
            }
        }
    }

    private IRrrGamepadInjector TakeOrCreateGamepadInjector(string pairingKey, RrrDeviceType deviceType)
    {
        if (_parkedGamepads.Remove((pairingKey, deviceType), out ParkedGamepad? parked))
        {
            if (Stopwatch.GetTimestamp() < parked.ExpiresAtTimestamp)
            {
                LogEvent($"Manette conservée reprise ({DescribeDevice(deviceType)})");
                return parked.Injector;
            }

            parked.Injector.Dispose();
        }

        return _gamepadInjectorFactory(deviceType);
    }

    private void ExpireParkedGamepads(long now)
    {
        foreach (KeyValuePair<(string, RrrDeviceType), ParkedGamepad> entry in _parkedGamepads.ToArray())
        {
            if (now >= entry.Value.ExpiresAtTimestamp && _parkedGamepads.Remove(entry.Key))
            {
                entry.Value.Injector.Dispose();
            }
        }
    }

    private void DisposeAllParkedGamepads()
    {
        foreach (ParkedGamepad parked in _parkedGamepads.Values)
        {
            parked.Injector.Dispose();
        }

        _parkedGamepads.Clear();
    }

    private static void DisposeSession(Session session)
    {
        try
        {
            session.Dispose();
        }
        catch (Exception exception) when (exception is Win32Exception or IOException)
        {
            Console.WriteLine("Windows n'a pas confirmé la libération de toutes les entrées.");
        }
    }

    private uint CreateSessionId()
    {
        Span<byte> bytes = stackalloc byte[sizeof(uint)];
        uint sessionId;
        do
        {
            RandomNumberGenerator.Fill(bytes);
            sessionId = BinaryPrimitives.ReadUInt32BigEndian(bytes);
        } while (sessionId == 0 || _sessions.ContainsKey(sessionId));

        return sessionId;
    }

    private sealed class Session(
        uint sessionId,
        CompanionPeer peer,
        byte[] pairingId,
        byte[] helloFrame,
        byte[] helloAckFrame,
        JpakeParticipant participant,
        string? pairingCode) : IDisposable
    {
        public uint SessionId { get; } = sessionId;
        public CompanionPeer Peer { get; } = peer;
        public byte[] PairingId { get; } = pairingId;
        public byte[] HelloFrame { get; } = helloFrame;
        public byte[] HelloAckFrame { get; } = helloAckFrame;
        public JpakeParticipant? Participant { get; set; } = participant;
        public string? PairingCode { get; set; } = pairingCode;
        public byte[]? LastPairFrame { get; set; }
        public byte[]? LastPairResponse { get; set; }
        public byte[]? LastOpenFrame { get; set; }
        public byte[]? LastOpenResponse { get; set; }
        public RrrSessionCipher? Cipher { get; set; }
        public IRrrInputInjector? Injector { get; set; }
        public IRrrGamepadInjector? GamepadInjector { get; set; }
        public RrrDeviceType? Device { get; set; }
        public bool HasActiveInput => Injector is not null || GamepadInjector is not null;
        public bool HasHeldInput { get; set; }
        public bool ApplicationActive { get; set; }
        public int AuthenticationFailures { get; set; }
        public long CreatedAt { get; } = Stopwatch.GetTimestamp();
        public long LastValidAt { get; set; }

        public void Dispose()
        {
            try
            {
                Injector?.ReleaseAll();
                (Injector as IDisposable)?.Dispose();
            }
            finally
            {
                try
                {
                    GamepadInjector?.Dispose();
                }
                finally
                {
                    Cipher?.Dispose();
                    Participant?.Dispose();
                    CryptographicOperations.ZeroMemory(PairingId);
                }
            }
        }
    }
}

internal sealed class CompanionPeer(
    object identity,
    Func<byte[], CancellationToken, Task> sendAsync,
    string transportMode = "Wi-Fi",
    string displayName = "Téléphone Android")
{
    private readonly object _identity = identity;
    private readonly Func<byte[], CancellationToken, Task> _sendAsync = sendAsync;

    public bool IsSamePeer(CompanionPeer other) => Equals(_identity, other._identity);

    /// <summary>Identité du pair (adresse UDP, socket RFCOMM, …).</summary>
    public object Identity => _identity;

    public string TransportMode { get; } = transportMode;

    public string DisplayName { get; } = displayName;

    public Task SendAsync(byte[] frame, CancellationToken cancellationToken) =>
        _sendAsync(frame, cancellationToken);
}
