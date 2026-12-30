using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Runtime.Versioning;
using System.Security.Cryptography;
using System.Text;

namespace Rrr.Companion;

internal sealed record GameAudioDiagnostics(
    long Received,
    long Lost,
    long Underruns,
    long Overflows,
    long ElapsedMs = 0,
    int MinBufferMs = 0,
    int MaxBufferMs = 0,
    bool Startup = false,
    long OutOfOrder = 0,
    long AudioTrackUnderruns = 0,
    long Repeats = 0,
    long ConcealedFrames = 0,
    int BufferMs = 0,
    int TargetBufferMs = 0,
    int TrackBufferMs = 0,
    int DriftPpm = 0,
    string OutputRoute = "",
    string Profile = "");

internal sealed record GameAudioLoopbackStatus(
    bool Capturing,
    bool ClientSubscribed,
    string OutputDeviceName,
    int Port,
    long PacketsSent,
    string StatusMessage,
    long PacketsReceived = 0,
    long PacketsLost = 0,
    long Underruns = 0,
    long Overflows = 0,
    long ElapsedMs = 0,
    int MinBufferMs = 0,
    int MaxBufferMs = 0,
    bool Startup = false,
    long OutOfOrderPackets = 0,
    long AudioTrackUnderruns = 0,
    long Repeats = 0,
    long ConcealedFrames = 0,
    int BufferMs = 0,
    int TargetBufferMs = 0,
    int TrackBufferMs = 0,
    int DriftPpm = 0,
    string OutputRoute = "",
    string SourceFormat = "",
    long SilenceFramesSent = 0,
    long Discontinuities = 0,
    int QueueDepthMs = 0,
    long QueueOverflows = 0,
    long SendErrors = 0,
    long ClippedSamples = 0,
    double MaxPacerLagMs = 0,
    bool TestToneEnabled = false,
    long RejectedPackets = 0,
    long VersionMismatchPackets = 0,
    long RedundancyPacketsSent = 0,
    string Profile = "",
    bool SecuredV2 = true);

/// <summary>
/// Capture le son système Windows (jeu / PC) en loopback WASAPI et l'envoie en UDP (port 45802)
/// vers le téléphone Android en **stéréo PCM 16 bits 48 kHz, paquets de 5 ms (994 octets)**
/// chiffrés et authentifiés en **AES-256-GCM** (protocole audio v2, cahier §5).
///
/// Points clés :
/// - Sécurité (D8) : seule la session J-PAKE appairée et active (clé HKDF dédiée) peut s'abonner
///   et recevoir le flux. Tout paquet forgé, rejoué ou d'une autre session est rejeté en silence.
/// - Capture découplée (D11) : thread WASAPI dédié (MMCSS « Pro Audio ») → file circulaire bornée
///   → thread d'envoi cadencé à 5 ms sur horloge monotone.
/// - Silence continu (D1) : marqueur authentifié de 34 octets quand rien ne joue sur le PC.
/// - Discontinuités & changement de sortie (D10) : reconstruction automatique de la capture.
/// - Traitement (D14/D15) : mixage ITU-R BS.775 5.1/7.1 → stéréo, filtre Butterworth ordre 2
///   anti-repliement par canal (L/R) au-dessus de 48 kHz, passthrough bit-exact à 48 kHz, limiteur doux.
/// - Redondance Wi-Fi adaptative : envoie une copie redondante (flag REDUNDANCY, &lt; 1 400 o) si pertes &gt; 1 %.
/// </summary>
[SupportedOSPlatform("windows")]
internal sealed class GameAudioLoopbackSender : IDisposable
{
    public const int DefaultPort = 45802;
    public const int OutputSampleRate = GameAudioProtocol.SampleRateHz; // 48 000 Hz
    public const int OutputChannels = GameAudioProtocol.ChannelsStereo; // 2
    public const int FrameDurationMs = GameAudioProtocol.FrameDurationMs; // 5 ms
    public const int FrameSamplesPerChannel = GameAudioProtocol.FrameSamplesPerChannel; // 240
    public const int FrameSamples = GameAudioProtocol.FrameSamplesInterleaved; // 480 échantillons entrelacés (L/R)
    public const int FrameBytes = GameAudioProtocol.FramePcmBytes; // 960 octets PCM 16 bits stéréo
    public const int HeaderBytes = GameAudioProtocol.HeaderBytes; // 18 octets
    public const int PacketBytes = GameAudioProtocol.AudioPacketBytes; // 994 octets
    public const int SocketSendBufferBytes = 256 * 1024;
    public const int RingBufferCapacitySamples = FrameSamples * 80; // 400 ms borné (stéréo entrelacé)
    public const int RingBufferTrimHighSamples = FrameSamples * 44; // 220 ms : au-delà, rattrapage doux
    public const int RingBufferTrimTargetSamples = FrameSamples * 16; // 80 ms cible
    private const int PrebufferSamples = FrameSamples * 5; // 25 ms de réserve avant de sortir du silence
    private const int FadeSamplesPerChannel = 120; // 2,5 ms de fondu entrée/sortie Windows
    public const double TestToneFrequencyHz = 1_000.0;
    public const short TestToneAmplitude = 8_200; // ~ -12 dBFS

    private const int SubscriptionTimeoutMs = 5_000;
    private const int DeviceCheckIntervalMs = 500;
    private const string DiagnosticPrefix = "RRR_DIAG";
    private const string SubscribePrefix = "SUB";
    private const string UnsubscribeTokenText = "UNSUB";
    private static readonly byte[] DiagnosticPrefixBytes = Encoding.ASCII.GetBytes(DiagnosticPrefix);
    private static readonly byte[] LegacySubscribeToken = Encoding.ASCII.GetBytes("RRR_AUD1");
    private static readonly byte[] LegacyUnsubscribeToken = Encoding.ASCII.GetBytes("RRR_AUD0");

    private readonly UdpClient _udp;
    private readonly Action<string>? _statusReporter;
    private readonly object _sessionLock = new();
    private readonly PcmRingBuffer _pcmRing = new(RingBufferCapacitySamples, RingBufferTrimHighSamples, RingBufferTrimTargetSamples);

    // Session authentifiée J-PAKE (D8).
    private uint _authorizedSessionId;
    private byte[]? _authorizedKey;
    private IPAddress? _authorizedPeerAddress;
    private IPEndPoint? _targetEndpoint;
    private long _lastSubscribeTick;
    private bool _startFlagPending = true;
    private bool _discontinuityFlagPending;
    private volatile string _clientProfile = "wifi";
    private bool _redundancyActive;
    private long _lastLossCheckLost;
    private long _lastLossCheckReceived;
    private long _stableLossWindows;

    private long _packetsSent;
    private long _silenceFramesSent;
    private long _redundancyPacketsSent;
    private long _rejectedPackets;
    private long _versionMismatchPackets;
    private long _discontinuities;
    private long _sendErrors;
    private long _clippedSamples;
    private long _maxPacerLagMicros;
    private uint _sequence;
    private uint _timestampSamples;

    private long _clientReceived;
    private long _clientLost;
    private long _clientOutOfOrder;
    private long _clientUnderruns;
    private long _clientAudioTrackUnderruns;
    private long _clientOverflows;
    private long _clientRepeats;
    private long _clientConcealedFrames;
    private long _clientElapsedMs;
    private long _clientMinBufferMs;
    private long _clientMaxBufferMs;
    private long _clientBufferMs;
    private long _clientTargetBufferMs;
    private long _clientTrackBufferMs;
    private long _clientDriftPpm;
    private long _clientStartup;
    private volatile string _clientOutputRoute = "";
    private volatile string _sourceFormat = "";
    private volatile bool _testToneEnabled;
    private volatile bool _mutePcWhileStreaming;
    private volatile bool _capturing;
    private volatile string _outputDeviceName = "En attente d'abonnement audio";
    private volatile string _statusMessage = "Son jeu PC → téléphone en veille (v2 chiffré)";
    private bool _disposed;

    public GameAudioLoopbackSender(int port = DefaultPort, Action<string>? statusReporter = null)
    {
        _statusReporter = statusReporter;
        _testToneEnabled = string.Equals(
            Environment.GetEnvironmentVariable("RRR_AUDIO_TEST_TONE"),
            "1",
            StringComparison.Ordinal);
        _udp = new UdpClient(new IPEndPoint(IPAddress.Any, port));
        try
        {
            const int SioUdpConnReset = -1744830452;
            _udp.Client.IOControl((IOControlCode)SioUdpConnReset, [0, 0, 0, 0], null);
        }
        catch (Exception exception) when (exception is SocketException or PlatformNotSupportedException)
        {
        }

        _udp.Client.SendBufferSize = SocketSendBufferBytes;

        try
        {
            TimeBeginPeriod(1);
        }
        catch
        {
        }
    }

    public int LocalPort => ((IPEndPoint)_udp.Client.LocalEndPoint!).Port;

    /// <summary>Mode diagnostic : sinusoïde stéréo pure 1 kHz (-12 dBFS) à phase continue.</summary>
    public bool TestToneEnabled
    {
        get => _testToneEnabled;
        set => _testToneEnabled = value;
    }

    /// <summary>Option confort (§6.3) : couper le haut-parleur PC pendant la diffusion (désactivé par défaut).</summary>
    public bool MutePcAudioWhileStreaming
    {
        get => _mutePcWhileStreaming;
        set => _mutePcWhileStreaming = value;
    }

    /// <summary>
    /// Autorise la session J-PAKE authentifiée à s'abonner au flux audio v2.
    /// La clé audio est copiée puis effacée à la révocation.
    /// </summary>
    public void AuthorizeSession(uint sessionId, byte[] audioKey, IPAddress? peerAddress)
    {
        if (sessionId == 0 || audioKey.Length != GameAudioProtocol.KeyBytes)
        {
            return;
        }

        lock (_sessionLock)
        {
            if (_authorizedKey is not null)
            {
                CryptographicOperations.ZeroMemory(_authorizedKey);
            }
            _authorizedSessionId = sessionId;
            _authorizedKey = (byte[])audioKey.Clone();
            _authorizedPeerAddress = peerAddress;
            _targetEndpoint = null;
            _startFlagPending = true;
            _discontinuityFlagPending = false;
            _sequence = 0;
            _timestampSamples = 0;
            _redundancyActive = false;
            _lastLossCheckLost = 0;
            _lastLossCheckReceived = 0;
            _stableLossWindows = 0;
            _pcmRing.Clear();
            ResetClientDiagnostics();
        }
    }

    /// <summary>Révoque une session audio et efface immédiatement sa clé AES-256-GCM.</summary>
    public void RevokeSession(uint sessionId)
    {
        lock (_sessionLock)
        {
            if (_authorizedSessionId != sessionId)
            {
                return;
            }
            if (_authorizedKey is not null)
            {
                CryptographicOperations.ZeroMemory(_authorizedKey);
                _authorizedKey = null;
            }
            _authorizedSessionId = 0;
            _authorizedPeerAddress = null;
            _targetEndpoint = null;
            _pcmRing.Clear();
            ResetClientDiagnostics();
        }
    }

    public GameAudioLoopbackStatus GetStatus()
    {
        bool subscribed = TryGetActiveTarget(out _, out _, out _);
        return new GameAudioLoopbackStatus(
            Capturing: _capturing,
            ClientSubscribed: subscribed,
            OutputDeviceName: _outputDeviceName,
            Port: LocalPort,
            PacketsSent: Interlocked.Read(ref _packetsSent),
            StatusMessage: _statusMessage,
            PacketsReceived: Interlocked.Read(ref _clientReceived),
            PacketsLost: Interlocked.Read(ref _clientLost),
            Underruns: Interlocked.Read(ref _clientUnderruns),
            Overflows: Interlocked.Read(ref _clientOverflows),
            ElapsedMs: Interlocked.Read(ref _clientElapsedMs),
            MinBufferMs: (int)Interlocked.Read(ref _clientMinBufferMs),
            MaxBufferMs: (int)Interlocked.Read(ref _clientMaxBufferMs),
            Startup: Interlocked.Read(ref _clientStartup) != 0,
            OutOfOrderPackets: Interlocked.Read(ref _clientOutOfOrder),
            AudioTrackUnderruns: Interlocked.Read(ref _clientAudioTrackUnderruns),
            Repeats: Interlocked.Read(ref _clientRepeats),
            ConcealedFrames: Interlocked.Read(ref _clientConcealedFrames),
            BufferMs: (int)Interlocked.Read(ref _clientBufferMs),
            TargetBufferMs: (int)Interlocked.Read(ref _clientTargetBufferMs),
            TrackBufferMs: (int)Interlocked.Read(ref _clientTrackBufferMs),
            DriftPpm: (int)Interlocked.Read(ref _clientDriftPpm),
            OutputRoute: _clientOutputRoute,
            SourceFormat: _sourceFormat,
            SilenceFramesSent: Interlocked.Read(ref _silenceFramesSent),
            Discontinuities: Interlocked.Read(ref _discontinuities),
            QueueDepthMs: _pcmRing.AvailableSamples * 1000 / (OutputSampleRate * OutputChannels),
            QueueOverflows: _pcmRing.Overflows,
            SendErrors: Interlocked.Read(ref _sendErrors),
            ClippedSamples: Interlocked.Read(ref _clippedSamples),
            MaxPacerLagMs: Interlocked.Read(ref _maxPacerLagMicros) / 1000.0,
            TestToneEnabled: _testToneEnabled,
            RejectedPackets: Interlocked.Read(ref _rejectedPackets),
            VersionMismatchPackets: Interlocked.Read(ref _versionMismatchPackets),
            RedundancyPacketsSent: Interlocked.Read(ref _redundancyPacketsSent),
            Profile: _clientProfile,
            SecuredV2: true);
    }

    internal static bool IsVirtualCableDeviceName(string? name) =>
        !string.IsNullOrEmpty(name) &&
        (name.Contains("CABLE Input", StringComparison.OrdinalIgnoreCase) ||
         name.Contains("VB-Audio", StringComparison.OrdinalIgnoreCase) ||
         name.Contains("VB-Cable", StringComparison.OrdinalIgnoreCase));

    internal static bool IsSubscribePacket(ReadOnlySpan<byte> data) =>
        data.SequenceEqual(LegacySubscribeToken) ||
        Encoding.ASCII.GetString(data).StartsWith(SubscribePrefix, StringComparison.Ordinal);

    internal static bool IsUnsubscribePacket(ReadOnlySpan<byte> data) =>
        data.SequenceEqual(LegacyUnsubscribeToken) ||
        Encoding.ASCII.GetString(data).Equals(UnsubscribeTokenText, StringComparison.Ordinal);

    internal static void WriteSequenceHeader(Span<byte> packet, uint sequence)
    {
        packet[0] = (byte)(sequence & 0xff);
        packet[1] = (byte)((sequence >> 8) & 0xff);
        packet[2] = (byte)((sequence >> 16) & 0xff);
        packet[3] = (byte)((sequence >> 24) & 0xff);
    }

    internal static bool IsDiagnosticPacket(ReadOnlySpan<byte> data) =>
        data.StartsWith(DiagnosticPrefixBytes);

    internal static bool TryParseDiagnostics(ReadOnlySpan<byte> data, out GameAudioDiagnostics diagnostics)
    {
        diagnostics = new GameAudioDiagnostics(0, 0, 0, 0);
        long elapsedMs = 0;
        long minBufferMs = 0;
        long maxBufferMs = 0;
        long startup = 0;
        long outOfOrder = 0;
        long audioTrackUnderruns = 0;
        long repeats = 0;
        long concealed = 0;
        long bufferMs = 0;
        long targetBufferMs = 0;
        long trackBufferMs = 0;
        long driftPpm = 0;
        string outputRoute = "";
        string profile = "";
        if (!IsDiagnosticPacket(data))
        {
            return false;
        }

        long received = 0;
        long lost = 0;
        long underruns = 0;
        long overflows = 0;
        string text = Encoding.ASCII.GetString(data);
        foreach (string token in text.Split(' ', StringSplitOptions.RemoveEmptyEntries))
        {
            if (TryReadField(token, "rx=", out long value)) received = value;
            else if (TryReadField(token, "lost=", out value)) lost = value;
            else if (TryReadField(token, "ooo=", out value)) outOfOrder = value;
            else if (TryReadField(token, "under=", out value)) underruns = value;
            else if (TryReadField(token, "audunder=", out value)) audioTrackUnderruns = value;
            else if (TryReadField(token, "over=", out value)) overflows = value;
            else if (TryReadField(token, "rep=", out value)) repeats = value;
            else if (TryReadField(token, "plc=", out value)) concealed = value;
            else if (TryReadField(token, "ms=", out value)) elapsedMs = value;
            else if (TryReadField(token, "min=", out value)) minBufferMs = value;
            else if (TryReadField(token, "max=", out value)) maxBufferMs = value;
            else if (TryReadField(token, "buf=", out value)) bufferMs = value;
            else if (TryReadField(token, "tgt=", out value)) targetBufferMs = value;
            else if (TryReadField(token, "tbuf=", out value)) trackBufferMs = value;
            else if (TryReadField(token, "ratio=", out value)) driftPpm = value;
            else if (TryReadField(token, "start=", out value)) startup = value;
            else if (token.StartsWith("route=", StringComparison.Ordinal)) outputRoute = token["route=".Length..];
            else if (token.StartsWith("prof=", StringComparison.Ordinal)) profile = token["prof=".Length..];
        }

        diagnostics = new GameAudioDiagnostics(
            received, lost, underruns, overflows, elapsedMs,
            (int)minBufferMs, (int)maxBufferMs, startup != 0,
            outOfOrder, audioTrackUnderruns, repeats, concealed,
            (int)bufferMs, (int)targetBufferMs, (int)trackBufferMs, (int)driftPpm,
            outputRoute, profile);
        return true;
    }

    private static bool TryReadField(string token, string prefix, out long value)
    {
        value = 0;
        return token.StartsWith(prefix, StringComparison.Ordinal) &&
               long.TryParse(token.AsSpan(prefix.Length), out value);
    }

    public async Task RunAsync(CancellationToken cancellationToken)
    {
        using CancellationTokenSource linked = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        Task controlTask = ReceiveControlLoopAsync(linked.Token);
        Task sendTask = Task.Factory.StartNew(
            () => SendLoop(linked.Token),
            linked.Token,
            TaskCreationOptions.LongRunning,
            TaskScheduler.Default);
        Task captureTask = Task.Factory.StartNew(
            () => CaptureLoop(linked.Token),
            linked.Token,
            TaskCreationOptions.LongRunning,
            TaskScheduler.Default);

        try
        {
            await Task.WhenAll(controlTask, sendTask, captureTask);
        }
        catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
        {
        }
        finally
        {
            linked.Cancel();
        }
    }

    private async Task ReceiveControlLoopAsync(CancellationToken cancellationToken)
    {
        byte[] buffer = new byte[512];
        byte[] plaintext = new byte[512];
        EndPoint any = new IPEndPoint(IPAddress.Any, 0);
        Socket socket = _udp.Client;

        while (!cancellationToken.IsCancellationRequested)
        {
            SocketReceiveFromResult result;
            try
            {
                result = await socket.ReceiveFromAsync(buffer, SocketFlags.None, any, cancellationToken);
            }
            catch (OperationCanceledException) when (cancellationToken.IsCancellationRequested)
            {
                break;
            }
            catch (ObjectDisposedException)
            {
                break;
            }
            catch (SocketException) when (!cancellationToken.IsCancellationRequested)
            {
                continue;
            }

            if (result.RemoteEndPoint is not IPEndPoint remote)
            {
                continue;
            }

            ReadOnlySpan<byte> datagram = buffer.AsSpan(0, result.ReceivedBytes);
            if (GameAudioProtocol.HasKnownMagicButWrongVersion(datagram))
            {
                Interlocked.Increment(ref _versionMismatchPackets);
                _statusMessage = "Version audio incompatible — mettez à jour l'APK Android et le compagnon.";
                continue;
            }

            uint authSessionId;
            byte[]? authKey;
            IPAddress? authPeer;
            lock (_sessionLock)
            {
                authSessionId = _authorizedSessionId;
                authKey = _authorizedKey;
                authPeer = _authorizedPeerAddress;
            }

            // D8 : rejeter silencieusement tout paquet sans session authentifiée valide.
            if (authSessionId == 0 || authKey is null)
            {
                Interlocked.Increment(ref _rejectedPackets);
                continue;
            }
            if (authPeer is not null && !EqualsNormalizedAddress(authPeer, remote.Address))
            {
                Interlocked.Increment(ref _rejectedPackets);
                continue;
            }

            if (!GameAudioProtocol.TryOpenPacket(
                    authKey,
                    authSessionId,
                    datagram,
                    plaintext,
                    out AudioPacketHeader header,
                    out int plaintextLen,
                    fromPhone: true) ||
                header.Type != GameAudioProtocol.TypeControl)
            {
                Interlocked.Increment(ref _rejectedPackets);
                continue;
            }

            ReadOnlySpan<byte> control = plaintext.AsSpan(0, plaintextLen);
            string controlText = Encoding.ASCII.GetString(control);
            if (controlText.StartsWith(SubscribePrefix, StringComparison.Ordinal))
            {
                string prof = controlText.Contains("mode=usb", StringComparison.OrdinalIgnoreCase) ? "usb" : "wifi";
                lock (_sessionLock)
                {
                    bool changed = _targetEndpoint is null || !_targetEndpoint.Equals(remote);
                    _targetEndpoint = remote;
                    _lastSubscribeTick = Environment.TickCount64;
                    _clientProfile = prof;
                    if (changed)
                    {
                        _startFlagPending = true;
                        _statusReporter?.Invoke($"Son jeu PC → téléphone activé en stéréo 5 ms chiffré ({prof.ToUpperInvariant()}, {remote}).");
                    }
                }
            }
            else if (controlText.Equals(UnsubscribeTokenText, StringComparison.Ordinal))
            {
                lock (_sessionLock)
                {
                    if (_targetEndpoint is not null && EqualsNormalizedAddress(_targetEndpoint.Address, remote.Address))
                    {
                        _targetEndpoint = null;
                        _pcmRing.Clear();
                        ResetClientDiagnostics();
                        _statusReporter?.Invoke("Son jeu PC → téléphone coupé.");
                    }
                }
            }
            else if (IsDiagnosticPacket(control) && TryParseDiagnostics(control, out GameAudioDiagnostics diagnostics))
            {
                lock (_sessionLock)
                {
                    if (_targetEndpoint is null || !EqualsNormalizedAddress(_targetEndpoint.Address, remote.Address))
                    {
                        continue;
                    }
                }

                UpdateClientDiagnostics(diagnostics);
            }
        }
    }

    private void UpdateClientDiagnostics(GameAudioDiagnostics diagnostics)
    {
        Interlocked.Exchange(ref _clientReceived, diagnostics.Received);
        Interlocked.Exchange(ref _clientLost, diagnostics.Lost);
        Interlocked.Exchange(ref _clientOutOfOrder, diagnostics.OutOfOrder);
        Interlocked.Exchange(ref _clientUnderruns, diagnostics.Underruns);
        Interlocked.Exchange(ref _clientAudioTrackUnderruns, diagnostics.AudioTrackUnderruns);
        Interlocked.Exchange(ref _clientOverflows, diagnostics.Overflows);
        Interlocked.Exchange(ref _clientRepeats, diagnostics.Repeats);
        Interlocked.Exchange(ref _clientConcealedFrames, diagnostics.ConcealedFrames);
        Interlocked.Exchange(ref _clientElapsedMs, diagnostics.ElapsedMs);
        Interlocked.Exchange(ref _clientMinBufferMs, diagnostics.MinBufferMs);
        Interlocked.Exchange(ref _clientMaxBufferMs, diagnostics.MaxBufferMs);
        Interlocked.Exchange(ref _clientBufferMs, diagnostics.BufferMs);
        Interlocked.Exchange(ref _clientTargetBufferMs, diagnostics.TargetBufferMs);
        Interlocked.Exchange(ref _clientTrackBufferMs, diagnostics.TrackBufferMs);
        Interlocked.Exchange(ref _clientDriftPpm, diagnostics.DriftPpm);
        Interlocked.Exchange(ref _clientStartup, diagnostics.Startup ? 1 : 0);
        _clientOutputRoute = diagnostics.OutputRoute;
        if (!string.IsNullOrEmpty(diagnostics.Profile))
        {
            _clientProfile = diagnostics.Profile;
        }

        // Phase 6 : redondance Wi-Fi adaptative (> 3 % perte réelle sur ≥ 40 paquets -> ON ; 30 s stables -> OFF).
        if (string.Equals(_clientProfile, "wifi", StringComparison.OrdinalIgnoreCase))
        {
            long dRx = diagnostics.Received - _lastLossCheckReceived;
            long dLost = diagnostics.Lost - _lastLossCheckLost;
            if (dRx + dLost >= 40)
            {
                _lastLossCheckReceived = diagnostics.Received;
                _lastLossCheckLost = diagnostics.Lost;
                double lossRate = dLost > 0 ? (double)dLost / Math.Max(1, dRx + dLost) : 0.0;
                if (lossRate > 0.03)
                {
                    _redundancyActive = true;
                    _stableLossWindows = 0;
                }
                else
                {
                    _stableLossWindows++;
                    if (_stableLossWindows >= 60) // ~30 s à 500 ms/rapport
                    {
                        _redundancyActive = false;
                    }
                }
            }
        }
        else
        {
            _redundancyActive = false;
        }
    }

    private void ResetClientDiagnostics()
    {
        Interlocked.Exchange(ref _clientReceived, 0);
        Interlocked.Exchange(ref _clientLost, 0);
        Interlocked.Exchange(ref _clientOutOfOrder, 0);
        Interlocked.Exchange(ref _clientUnderruns, 0);
        Interlocked.Exchange(ref _clientAudioTrackUnderruns, 0);
        Interlocked.Exchange(ref _clientOverflows, 0);
        Interlocked.Exchange(ref _clientRepeats, 0);
        Interlocked.Exchange(ref _clientConcealedFrames, 0);
        Interlocked.Exchange(ref _clientElapsedMs, 0);
        Interlocked.Exchange(ref _clientMinBufferMs, 0);
        Interlocked.Exchange(ref _clientMaxBufferMs, 0);
        Interlocked.Exchange(ref _clientBufferMs, 0);
        Interlocked.Exchange(ref _clientTargetBufferMs, 0);
        Interlocked.Exchange(ref _clientTrackBufferMs, 0);
        Interlocked.Exchange(ref _clientDriftPpm, 0);
        Interlocked.Exchange(ref _clientStartup, 0);
        _clientOutputRoute = "";
    }

    private bool TryGetActiveTarget(out IPEndPoint? target, out uint sessionId, out byte[]? key)
    {
        lock (_sessionLock)
        {
            if (_targetEndpoint is null || _authorizedSessionId == 0 || _authorizedKey is null)
            {
                target = null;
                sessionId = 0;
                key = null;
                return false;
            }

            if (Environment.TickCount64 - _lastSubscribeTick > SubscriptionTimeoutMs)
            {
                _targetEndpoint = null;
                target = null;
                sessionId = 0;
                key = null;
                return false;
            }

            target = _targetEndpoint;
            sessionId = _authorizedSessionId;
            key = _authorizedKey;
            return true;
        }
    }

    private static bool EqualsNormalizedAddress(IPAddress a, IPAddress b)
    {
        IPAddress na = a.IsIPv4MappedToIPv6 ? a.MapToIPv4() : a;
        IPAddress nb = b.IsIPv4MappedToIPv6 ? b.MapToIPv4() : b;
        return na.Equals(nb);
    }

    private void SendLoop(CancellationToken cancellationToken)
    {
        TryBoostAudioThread(out IntPtr mmcssHandle);
        try
        {
            byte[] sendPacket = new byte[PacketBytes];
            byte[] prevPacket = new byte[PacketBytes];
            byte[] pcmBytes = new byte[FrameBytes];
            short[] pcmSamples = new short[FrameSamples];
            int prevPacketLen = 0;
            bool hasPrevAudio = false;
            bool streamingAudio = false;
            short lastSentL = 0;
            short lastSentR = 0;
            int emptyGraceMisses = 0;
            uint cachedSessionId = 0;
            AesGcm? cachedAes = null;
            FramePacer pacer = new(FrameDurationMs);
            double testTonePhase = 0.0;
            bool wasSubscribed = false;

            while (!cancellationToken.IsCancellationRequested)
            {
                if (!TryGetActiveTarget(out IPEndPoint? target, out uint sessionId, out byte[]? key) ||
                    target is null || key is null)
                {
                    if (wasSubscribed)
                    {
                        wasSubscribed = false;
                        hasPrevAudio = false;
                        streamingAudio = false;
                        emptyGraceMisses = 0;
                        lastSentL = 0;
                        lastSentR = 0;
                        _pcmRing.Clear();
                    }
                    cancellationToken.WaitHandle.WaitOne(15);
                    continue;
                }

                if (!wasSubscribed)
                {
                    wasSubscribed = true;
                    hasPrevAudio = false;
                    streamingAudio = false;
                    emptyGraceMisses = 0;
                    pacer = new FramePacer(FrameDurationMs);
                }

                if (cachedAes is null || cachedSessionId != sessionId)
                {
                    cachedAes?.Dispose();
                    cachedAes = new AesGcm(key, GameAudioProtocol.TagBytes);
                    cachedSessionId = sessionId;
                }

                pacer.WaitForNextFrame(cancellationToken, out double lagMs);
                if (cancellationToken.IsCancellationRequested)
                {
                    break;
                }

                long lagMicros = (long)(Math.Max(0.0, lagMs) * 1000.0);
                long prevMax = Interlocked.Read(ref _maxPacerLagMicros);
                if (lagMicros > prevMax)
                {
                    Interlocked.CompareExchange(ref _maxPacerLagMicros, lagMicros, prevMax);
                }

                byte flags = 0;
                lock (_sessionLock)
                {
                    if (_startFlagPending)
                    {
                        flags |= GameAudioProtocol.FlagStart;
                        _startFlagPending = false;
                    }
                    if (_discontinuityFlagPending)
                    {
                        flags |= GameAudioProtocol.FlagDiscontinuity;
                        _discontinuityFlagPending = false;
                    }
                }

                uint seq;
                uint ts;
                lock (_sessionLock)
                {
                    seq = _sequence++;
                    ts = _timestampSamples;
                    _timestampSamples += FrameSamplesPerChannel;
                }

                bool isSilence;
                if (_testToneEnabled)
                {
                    GenerateTestToneFrame(pcmSamples, ref testTonePhase);
                    isSilence = false;
                    streamingAudio = true;
                }
                else if (!streamingAudio)
                {
                    // Attend 25 ms (5 trames) dans la file avant de reprendre l'audio :
                    // évite le hachage 100 Hz AUDIO -> SILENCE -> AUDIO entre deux rafales WASAPI de 10 ms.
                    if (_pcmRing.AvailableSamples >= PrebufferSamples)
                    {
                        _pcmRing.Read(pcmSamples);
                        ApplyFadeInStereo(pcmSamples, FadeSamplesPerChannel);
                        streamingAudio = true;
                        emptyGraceMisses = 0;
                        isSilence = false;
                    }
                    else
                    {
                        isSilence = true;
                    }
                }
                else
                {
                    if (_pcmRing.AvailableSamples >= FrameSamples)
                    {
                        _pcmRing.Read(pcmSamples);
                        emptyGraceMisses = 0;
                        isSilence = false;
                    }
                    else
                    {
                        // Attend brièvement (1,5 ms) une rafale WASAPI imminente avant de fondre vers le silence.
                        emptyGraceMisses++;
                        if (emptyGraceMisses <= 2)
                        {
                            cancellationToken.WaitHandle.WaitOne(1);
                        }
                        if (_pcmRing.AvailableSamples >= FrameSamples)
                        {
                            _pcmRing.Read(pcmSamples);
                            emptyGraceMisses = 0;
                            isSilence = false;
                        }
                        else
                        {
                            // Vrai arrêt / silence PC : fondu sortant doux de 2,5 ms vers zéro (pas de clic sec).
                            WriteFadeOutStereo(pcmSamples, lastSentL, lastSentR, FadeSamplesPerChannel);
                            streamingAudio = false;
                            emptyGraceMisses = 0;
                            isSilence = false;
                        }
                    }
                }

                int packetLen;
                if (isSilence)
                {
                    lastSentL = 0;
                    lastSentR = 0;
                    packetLen = SealPacketWithAes(
                        cachedAes, sessionId, GameAudioProtocol.TypeSilence, flags, seq, ts,
                        ReadOnlySpan<byte>.Empty, sendPacket);
                    Interlocked.Increment(ref _silenceFramesSent);
                }
                else
                {
                    lastSentL = pcmSamples[FrameSamples - 2];
                    lastSentR = pcmSamples[FrameSamples - 1];
                    for (int i = 0; i < FrameSamples; i++)
                    {
                        short s = pcmSamples[i];
                        pcmBytes[i * 2] = (byte)(s & 0xff);
                        pcmBytes[(i * 2) + 1] = (byte)((s >> 8) & 0xff);
                    }

                    packetLen = SealPacketWithAes(
                        cachedAes, sessionId, GameAudioProtocol.TypeAudio, flags, seq, ts,
                        pcmBytes, sendPacket);
                }

                try
                {
                    if (_redundancyActive && hasPrevAudio && prevPacketLen == PacketBytes)
                    {
                        _udp.Send(prevPacket, prevPacketLen, target);
                        Interlocked.Increment(ref _redundancyPacketsSent);
                    }

                    _udp.Send(sendPacket, packetLen, target);
                    Interlocked.Increment(ref _packetsSent);

                    if (!isSilence && _redundancyActive)
                    {
                        prevPacketLen = SealPacketWithAes(
                            cachedAes, sessionId, GameAudioProtocol.TypeAudio,
                            (byte)(flags | GameAudioProtocol.FlagRedundancy),
                            seq, ts, pcmBytes, prevPacket);
                        hasPrevAudio = true;
                    }
                    else if (isSilence)
                    {
                        hasPrevAudio = false;
                    }
                }
                catch (SocketException)
                {
                    Interlocked.Increment(ref _sendErrors);
                }
            }
            cachedAes?.Dispose();
        }
        finally
        {
            ReleaseMmcssHandle(mmcssHandle);
        }
    }

    private void CaptureLoop(CancellationToken cancellationToken)
    {
        TryBoostAudioThread(out IntPtr mmcssHandle);
        int comHr = CoInitializeEx(IntPtr.Zero, COINIT_MULTITHREADED);
        bool shouldUninit = comHr >= 0;
        try
        {
            while (!cancellationToken.IsCancellationRequested)
            {
                if (!TryGetActiveTarget(out _, out _, out _))
                {
                    _capturing = false;
                    _statusMessage = _testToneEnabled
                        ? "Mode test 1 kHz stéréo prêt (en attente d'abonnement v2)"
                        : "Son jeu PC → téléphone en veille (v2 chiffré)";
                    cancellationToken.WaitHandle.WaitOne(100);
                    continue;
                }

                try
                {
                    RunWasapiSession(cancellationToken);
                }
                catch (Exception exception) when (!cancellationToken.IsCancellationRequested)
                {
                    _capturing = false;
                    _statusMessage = $"Capture audio PC interrompue ({exception.Message})";
                    cancellationToken.WaitHandle.WaitOne(500);
                }
            }
        }
        finally
        {
            _capturing = false;
            if (shouldUninit)
            {
                CoUninitialize();
            }
            ReleaseMmcssHandle(mmcssHandle);
        }
    }

    private unsafe void RunWasapiSession(CancellationToken cancellationToken)
    {
        object enumeratorObj = new MMDeviceEnumeratorComObject();
        IMMDeviceEnumerator enumerator = (IMMDeviceEnumerator)enumeratorObj;
        IMMDevice? device = null;
        IAudioClient? audioClient = null;
        IAudioCaptureClient? captureClient = null;
        IntPtr mixFormatPtr = IntPtr.Zero;

        try
        {
            int hr = enumerator.GetDefaultAudioEndpoint(EDataFlow.eRender, ERole.eConsole, out device);
            if (hr != 0 || device is null)
            {
                _statusMessage = "Aucune sortie audio Windows détectée.";
                cancellationToken.WaitHandle.WaitOne(500);
                return;
            }

            string endpointName = ReadFriendlyName(device);
            string endpointId = ReadDeviceId(device);
            _outputDeviceName = endpointName;

            if (IsVirtualCableDeviceName(endpointName))
            {
                _capturing = false;
                _statusMessage = "Anti-larsen : la sortie Windows par défaut est VB-CABLE (son jeu suspendu).";
                cancellationToken.WaitHandle.WaitOne(500);
                return;
            }

            Guid audioClientIid = typeof(IAudioClient).GUID;
            hr = device.Activate(ref audioClientIid, CLSCTX_ALL, IntPtr.Zero, out object clientObj);
            if (hr != 0 || clientObj is null)
            {
                _statusMessage = "Impossible d'activer WASAPI sur la sortie audio.";
                cancellationToken.WaitHandle.WaitOne(500);
                return;
            }

            audioClient = (IAudioClient)clientObj;
            hr = audioClient.GetMixFormat(out mixFormatPtr);
            if (hr != 0 || mixFormatPtr == IntPtr.Zero)
            {
                _statusMessage = "Format audio Windows indisponible.";
                cancellationToken.WaitHandle.WaitOne(500);
                return;
            }

            WAVEFORMATEX* mix = (WAVEFORMATEX*)mixFormatPtr;
            int srcRate = (int)mix->nSamplesPerSec;
            int srcChannels = mix->nChannels;
            int srcBits = mix->wBitsPerSample;
            int blockAlign = mix->nBlockAlign;
            bool isFloat = mix->wFormatTag == WAVE_FORMAT_IEEE_FLOAT;
            if (mix->wFormatTag == WAVE_FORMAT_EXTENSIBLE && mix->cbSize >= 22)
            {
                WAVEFORMATEXTENSIBLE* ext = (WAVEFORMATEXTENSIBLE*)mixFormatPtr;
                isFloat = ext->SubFormat == KSDATAFORMAT_SUBTYPE_IEEE_FLOAT;
            }

            if (srcRate <= 0 || blockAlign <= 0)
            {
                _statusMessage = "Format audio Windows non pris en charge.";
                cancellationToken.WaitHandle.WaitOne(500);
                return;
            }

            _sourceFormat = $"{srcRate} Hz {srcChannels}ch {srcBits}{(isFloat ? "f" : "i")}";

            long bufferDuration = 1_000_000; // 100 ms
            hr = audioClient.Initialize(
                AUDCLNT_SHAREMODE_SHARED,
                AUDCLNT_STREAMFLAGS_LOOPBACK,
                bufferDuration,
                0,
                mixFormatPtr,
                IntPtr.Zero);
            if (hr != 0)
            {
                _statusMessage = hr == unchecked((int)0x8889000E)
                    ? "Un jeu utilise le mode audio exclusif : le loopback Windows ne peut pas le capter."
                    : $"Initialisation WASAPI refusée (0x{hr:X8}).";
                cancellationToken.WaitHandle.WaitOne(500);
                return;
            }

            Guid captureIid = typeof(IAudioCaptureClient).GUID;
            hr = audioClient.GetService(ref captureIid, out object captureObj);
            if (hr != 0 || captureObj is null)
            {
                _statusMessage = "Service de capture WASAPI indisponible.";
                cancellationToken.WaitHandle.WaitOne(500);
                return;
            }

            captureClient = (IAudioCaptureClient)captureObj;
            hr = audioClient.Start();
            if (hr != 0)
            {
                _statusMessage = "Démarrage capture WASAPI échoué.";
                cancellationToken.WaitHandle.WaitOne(500);
                return;
            }

            _capturing = true;
            _pcmRing.Clear();
            _statusMessage = _testToneEnabled
                ? $"Mode test 1 kHz stéréo actif ({endpointName})"
                : $"Diffusion v2 stéréo chiffrée → {endpointName} ({_sourceFormat} → 48 kHz 2ch, tout l'audio PC)";

            bool passthrough48k = srcRate == OutputSampleRate;
            bool needAntiAlias = srcRate > OutputSampleRate;
            double cutoff = Math.Min(20_000.0, OutputSampleRate * 0.42);
            BiquadLowPass? filterL = needAntiAlias ? new BiquadLowPass(srcRate, cutoff) : null;
            BiquadLowPass? filterR = needAntiAlias ? new BiquadLowPass(srcRate, cutoff) : null;
            double resamplePos = 0.0;
            double resampleStep = (double)srcRate / OutputSampleRate;
            float prevL = 0f;
            float prevR = 0f;
            float[] stereoFloatScratch = new float[8192];
            short[] resampledScratch = new short[16384];
            long nextDeviceCheckTick = Environment.TickCount64 + DeviceCheckIntervalMs;

            while (!cancellationToken.IsCancellationRequested)
            {
                if (!TryGetActiveTarget(out _, out _, out _))
                {
                    break;
                }

                long nowTick = Environment.TickCount64;
                if (nowTick >= nextDeviceCheckTick)
                {
                    nextDeviceCheckTick = nowTick + DeviceCheckIntervalMs;
                    if (!string.IsNullOrEmpty(endpointId) && HasDefaultEndpointChanged(enumerator, endpointId))
                    {
                        lock (_sessionLock) { _discontinuityFlagPending = true; }
                        _statusMessage = "Changement de sortie audio détecté — reconstruction...";
                        break;
                    }
                }

                hr = captureClient.GetNextPacketSize(out uint packetFrames);
                if (hr != 0)
                {
                    lock (_sessionLock) { _discontinuityFlagPending = true; }
                    break;
                }

                if (packetFrames == 0)
                {
                    cancellationToken.WaitHandle.WaitOne(2);
                    continue;
                }

                hr = captureClient.GetBuffer(
                    out IntPtr dataPtr,
                    out uint numFrames,
                    out uint flags,
                    out _,
                    out _);
                if (hr != 0)
                {
                    lock (_sessionLock) { _discontinuityFlagPending = true; }
                    break;
                }

                if (numFrames == 0)
                {
                    captureClient.ReleaseBuffer(numFrames);
                    continue;
                }

                if ((flags & AUDCLNT_BUFFERFLAGS_DATA_DISCONTINUITY) != 0)
                {
                    Interlocked.Increment(ref _discontinuities);
                    lock (_sessionLock) { _discontinuityFlagPending = true; }
                }

                int frames = (int)numFrames;
                int producedSamples;
                bool silent = (flags & AUDCLNT_BUFFERFLAGS_SILENT) != 0 || dataPtr == IntPtr.Zero;
                long localClipped = 0;
                try
                {
                    int neededFloat = frames * OutputChannels;
                    if (stereoFloatScratch.Length < neededFloat + 2)
                    {
                        stereoFloatScratch = new float[neededFloat + 32];
                    }

                    int maxOutputFrames = passthrough48k
                        ? frames
                        : (int)Math.Ceiling(frames / Math.Min(1.0, resampleStep)) + 8;
                    int maxOutputSamples = maxOutputFrames * OutputChannels;
                    if (resampledScratch.Length < maxOutputSamples)
                    {
                        resampledScratch = new short[maxOutputSamples + 32];
                    }

                    if (silent)
                    {
                        Array.Clear(stereoFloatScratch, 0, neededFloat);
                    }
                    else
                    {
                        for (int i = 0; i < frames; i++)
                        {
                            ReadStereoFrameFloat(dataPtr, i, blockAlign, srcChannels, srcBits, isFloat, out float l, out float r);
                            l = SoftLimit(l, ref localClipped);
                            r = SoftLimit(r, ref localClipped);
                            stereoFloatScratch[i * 2] = filterL is not null ? filterL.Process(l) : l;
                            stereoFloatScratch[(i * 2) + 1] = filterR is not null ? filterR.Process(r) : r;
                        }
                    }

                    if (passthrough48k)
                    {
                        for (int i = 0; i < neededFloat; i++)
                        {
                            resampledScratch[i] = FloatToPcm16(stereoFloatScratch[i]);
                        }
                        producedSamples = neededFloat;
                    }
                    else
                    {
                        producedSamples = ResampleStereoLinear(
                            stereoFloatScratch.AsSpan(0, neededFloat),
                            resampleStep,
                            ref resamplePos,
                            ref prevL,
                            ref prevR,
                            resampledScratch.AsSpan(0, maxOutputSamples));
                    }
                }
                finally
                {
                    captureClient.ReleaseBuffer(numFrames);
                }

                if (localClipped > 0)
                {
                    Interlocked.Add(ref _clippedSamples, localClipped);
                }

                if (producedSamples > 0)
                {
                    _pcmRing.Write(resampledScratch.AsSpan(0, producedSamples));
                }
            }

            audioClient.Stop();
        }
        finally
        {
            _capturing = false;
            if (mixFormatPtr != IntPtr.Zero) Marshal.FreeCoTaskMem(mixFormatPtr);
            if (captureClient is not null) Marshal.ReleaseComObject(captureClient);
            if (audioClient is not null) Marshal.ReleaseComObject(audioClient);
            if (device is not null) Marshal.ReleaseComObject(device);
            Marshal.ReleaseComObject(enumeratorObj);
        }
    }

    private static int SealPacketWithAes(
        AesGcm aes,
        uint sessionId,
        byte type,
        byte flags,
        uint sequence,
        uint timestampSamples,
        ReadOnlySpan<byte> plaintext,
        Span<byte> output)
    {
        int totalLength = GameAudioProtocol.HeaderBytes + plaintext.Length + GameAudioProtocol.TagBytes;
        Span<byte> aad = output[..GameAudioProtocol.HeaderBytes];
        GameAudioProtocol.WriteHeader(aad, type, flags, sessionId, sequence, timestampSamples);
        Span<byte> nonce = stackalloc byte[GameAudioProtocol.NonceBytes];
        GameAudioProtocol.BuildNonce(nonce, sessionId, sequence, type, flags, fromPhone: false);
        Span<byte> ciphertext = output.Slice(GameAudioProtocol.HeaderBytes, plaintext.Length);
        Span<byte> tag = output.Slice(GameAudioProtocol.HeaderBytes + plaintext.Length, GameAudioProtocol.TagBytes);
        aes.Encrypt(nonce, plaintext, ciphertext, tag, aad);
        return totalLength;
    }

    private static void ApplyFadeInStereo(Span<short> samples, int fadeFrames)
    {
        int n = Math.Min(fadeFrames, samples.Length / 2);
        for (int f = 0; f < n; f++)
        {
            float g = (float)(f + 1) / n;
            samples[f * 2] = (short)Math.Round(samples[f * 2] * g);
            samples[(f * 2) + 1] = (short)Math.Round(samples[(f * 2) + 1] * g);
        }
    }

    private static void WriteFadeOutStereo(Span<short> samples, short startL, short startR, int fadeFrames)
    {
        samples.Clear();
        int n = Math.Min(fadeFrames, samples.Length / 2);
        for (int f = 0; f < n; f++)
        {
            float g = 1f - ((float)f / n);
            samples[f * 2] = (short)Math.Round(startL * g);
            samples[(f * 2) + 1] = (short)Math.Round(startR * g);
        }
    }

    internal sealed class PcmRingBuffer
    {
        private readonly short[] _buffer;
        private readonly int _trimHighSamples;
        private readonly int _trimTargetSamples;
        private readonly object _lock = new();
        private int _readPos;
        private int _writePos;
        private int _available;
        private long _overflows;

        public PcmRingBuffer(int capacitySamples, int trimHighSamples = 0, int trimTargetSamples = 0)
        {
            _buffer = new short[Math.Max(2, capacitySamples)];
            _trimHighSamples = trimHighSamples > 0 ? Math.Min(trimHighSamples, _buffer.Length) : _buffer.Length;
            _trimTargetSamples = Math.Clamp(trimTargetSamples > 0 ? trimTargetSamples : _trimHighSamples / 2, 0, _trimHighSamples);
        }

        public int AvailableSamples { get { lock (_lock) { return _available; } } }
        public long Overflows => Interlocked.Read(ref _overflows);

        public void Clear()
        {
            lock (_lock)
            {
                _readPos = 0;
                _writePos = 0;
                _available = 0;
            }
        }

        public void Write(ReadOnlySpan<short> samples)
        {
            if (samples.IsEmpty) return;

            lock (_lock)
            {
                int capacity = _buffer.Length;
                int offset = 0;
                int count = samples.Length;
                if (count > capacity)
                {
                    offset = count - capacity;
                    count = capacity;
                    Interlocked.Increment(ref _overflows);
                }

                if (_available + count > capacity)
                {
                    int drop = (_available + count - capacity + 1) & ~1; // garde l'alignement L/R
                    drop = Math.Min(drop, _available);
                    _readPos = (_readPos + drop) % capacity;
                    _available -= drop;
                    Interlocked.Increment(ref _overflows);
                }

                int first = Math.Min(count, capacity - _writePos);
                samples.Slice(offset, first).CopyTo(_buffer.AsSpan(_writePos, first));
                int rest = count - first;
                if (rest > 0)
                {
                    samples.Slice(offset + first, rest).CopyTo(_buffer.AsSpan(0, rest));
                }

                _writePos = (_writePos + count) % capacity;
                _available += count;

                if (_available > _trimHighSamples)
                {
                    int drop = (_available - _trimTargetSamples) & ~1; // garde l'alignement L/R
                    drop = Math.Min(drop, _available);
                    _readPos = (_readPos + drop) % capacity;
                    _available -= drop;
                    Interlocked.Increment(ref _overflows);
                }
            }
        }

        public int Read(Span<short> destination)
        {
            if (destination.IsEmpty) return 0;

            lock (_lock)
            {
                int toRead = Math.Min(destination.Length, _available) & ~1; // paires L/R complètes
                if (toRead <= 0) return 0;

                int capacity = _buffer.Length;
                int first = Math.Min(toRead, capacity - _readPos);
                _buffer.AsSpan(_readPos, first).CopyTo(destination[..first]);
                int rest = toRead - first;
                if (rest > 0)
                {
                    _buffer.AsSpan(0, rest).CopyTo(destination.Slice(first, rest));
                }

                _readPos = (_readPos + toRead) % capacity;
                _available -= toRead;
                return toRead;
            }
        }
    }

    internal sealed class BiquadLowPass
    {
        private readonly double _b0, _b1, _b2, _a1, _a2;
        private double _z1, _z2;

        public BiquadLowPass(double sampleRateHz, double cutoffHz)
        {
            double clampedCutoff = Math.Clamp(cutoffHz, 20.0, sampleRateHz * 0.49);
            double omega = 2.0 * Math.PI * clampedCutoff / sampleRateHz;
            double sin = Math.Sin(omega);
            double cos = Math.Cos(omega);
            const double q = 0.7071067811865475;
            double alpha = sin / (2.0 * q);
            double a0 = 1.0 + alpha;
            _b0 = ((1.0 - cos) * 0.5) / a0;
            _b1 = (1.0 - cos) / a0;
            _b2 = _b0;
            _a1 = (-2.0 * cos) / a0;
            _a2 = (1.0 - alpha) / a0;
        }

        public float Process(float input)
        {
            double x = float.IsFinite(input) ? input : 0.0;
            double y = (_b0 * x) + _z1;
            _z1 = (_b1 * x) - (_a1 * y) + _z2;
            _z2 = (_b2 * x) - (_a2 * y);
            return (float)y;
        }
    }

    /// <summary>Génère une trame stéréo 1 kHz à phase continue (-12 dBFS).</summary>
    internal static void GenerateTestToneFrame(
        Span<short> destination,
        ref double phaseRadians,
        double frequencyHz = TestToneFrequencyHz,
        short amplitude = TestToneAmplitude)
    {
        double phaseStep = 2.0 * Math.PI * frequencyHz / OutputSampleRate;
        const double twoPi = 2.0 * Math.PI;
        double phase = phaseRadians;
        int pairs = destination.Length / 2;
        for (int i = 0; i < pairs; i++)
        {
            short v = (short)Math.Clamp((int)Math.Round(Math.Sin(phase) * amplitude), short.MinValue, short.MaxValue);
            destination[i * 2] = v;
            destination[(i * 2) + 1] = v;
            phase += phaseStep;
            if (phase >= twoPi) phase -= twoPi;
        }
        phaseRadians = phase;
    }

    internal static float SoftLimit(float sample, ref long clippedCount)
    {
        if (!float.IsFinite(sample)) return 0f;
        float abs = MathF.Abs(sample);
        if (abs > 1f) clippedCount++;

        const float knee = 0.90f;
        if (abs <= knee) return sample;

        const float headroom = 1f - knee;
        float limited = knee + (headroom * MathF.Tanh((abs - knee) / headroom));
        return MathF.CopySign(Math.Clamp(limited, 0f, 1f), sample);
    }

    internal sealed class FramePacer
    {
        private const int MaxCatchUpFrames = 5;
        private readonly long _frameTicks;
        private long _nextDeadlineTicks;
        private bool _started;

        public FramePacer(int frameDurationMs)
        {
            _frameTicks = Math.Max(1, Stopwatch.Frequency * frameDurationMs / 1000);
        }

        public void WaitForNextFrame(CancellationToken cancellationToken) =>
            WaitForNextFrame(cancellationToken, out _);

        public void WaitForNextFrame(CancellationToken cancellationToken, out double lagMs)
        {
            lagMs = 0.0;
            long now = Stopwatch.GetTimestamp();
            if (!_started)
            {
                _started = true;
                _nextDeadlineTicks = now;
            }
            else
            {
                _nextDeadlineTicks += _frameTicks;
                if (_nextDeadlineTicks < now - (_frameTicks * MaxCatchUpFrames))
                {
                    lagMs = (now - _nextDeadlineTicks) * 1000.0 / Stopwatch.Frequency;
                    _nextDeadlineTicks = now;
                }
            }

            while (!cancellationToken.IsCancellationRequested)
            {
                long remainingTicks = _nextDeadlineTicks - Stopwatch.GetTimestamp();
                if (remainingTicks <= 0)
                {
                    double lateMs = -remainingTicks * 1000.0 / Stopwatch.Frequency;
                    if (lateMs > lagMs) lagMs = lateMs;
                    return;
                }

                double remainingMs = remainingTicks * 1000.0 / Stopwatch.Frequency;
                if (remainingMs > 1.5)
                {
                    cancellationToken.WaitHandle.WaitOne(Math.Max(1, (int)(remainingMs - 1.0)));
                }
                else
                {
                    Thread.SpinWait(64);
                }
            }
        }
    }

    internal static short FloatToPcm16(float sample)
    {
        if (!float.IsFinite(sample)) return 0;
        float clamped = Math.Clamp(sample, -1f, 1f);
        int scaled = (int)MathF.Round(clamped * 32767f, MidpointRounding.AwayFromZero);
        return (short)Math.Clamp(scaled, short.MinValue, short.MaxValue);
    }

    internal static int ResampleLinear(
        ReadOnlySpan<float> source,
        double step,
        ref double position,
        ref float previousSourceSample,
        Span<short> destination)
    {
        if (step <= 0 || double.IsNaN(step) || double.IsInfinity(step)) step = 1.0;

        int count = source.Length;
        int outCount = 0;
        double pos = position;
        while (outCount < destination.Length)
        {
            int i0 = (int)Math.Floor(pos);
            if (i0 + 1 >= count) break;

            double frac = pos - i0;
            float s0 = i0 < 0 ? previousSourceSample : source[i0];
            float s1 = source[i0 + 1];
            destination[outCount++] = FloatToPcm16((float)(s0 + ((s1 - s0) * frac)));
            pos += step;
        }

        if (count > 0) previousSourceSample = source[count - 1];
        position = pos - count;
        return outCount;
    }

    /// <summary>Rééchantillonnage linéaire stéréo à état (retourne le nombre d'échantillons entrelacés produits).</summary>
    internal static int ResampleStereoLinear(
        ReadOnlySpan<float> sourceInterleaved,
        double step,
        ref double position,
        ref float prevL,
        ref float prevR,
        Span<short> destinationInterleaved)
    {
        if (step <= 0 || double.IsNaN(step) || double.IsInfinity(step)) step = 1.0;

        int frameCount = sourceInterleaved.Length / 2;
        int maxOutFrames = destinationInterleaved.Length / 2;
        int outFrames = 0;
        double pos = position;

        while (outFrames < maxOutFrames)
        {
            int i0 = (int)Math.Floor(pos);
            if (i0 + 1 >= frameCount) break;

            double frac = pos - i0;
            float l0 = i0 < 0 ? prevL : sourceInterleaved[i0 * 2];
            float r0 = i0 < 0 ? prevR : sourceInterleaved[(i0 * 2) + 1];
            float l1 = sourceInterleaved[(i0 + 1) * 2];
            float r1 = sourceInterleaved[((i0 + 1) * 2) + 1];
            destinationInterleaved[outFrames * 2] = FloatToPcm16((float)(l0 + ((l1 - l0) * frac)));
            destinationInterleaved[(outFrames * 2) + 1] = FloatToPcm16((float)(r0 + ((r1 - r0) * frac)));
            outFrames++;
            pos += step;
        }

        if (frameCount > 0)
        {
            prevL = sourceInterleaved[(frameCount - 1) * 2];
            prevR = sourceInterleaved[((frameCount - 1) * 2) + 1];
        }
        position = pos - frameCount;
        return outFrames * 2;
    }

    /// <summary>Mixage multicanal → stéréo conforme ITU-R BS.775 (5.1 et 7.1, LFE ignoré, gain unitaire).</summary>
    internal static void DownmixToStereo(ReadOnlySpan<float> channels, out float left, out float right)
    {
        switch (channels.Length)
        {
            case 0:
                left = 0f; right = 0f;
                return;
            case 1:
                left = channels[0]; right = channels[0];
                return;
            case 2:
                left = channels[0]; right = channels[1];
                return;
            case 6: // 5.1 : FL, FR, FC, LFE, RL, RR
            {
                const float wC = 0.70710678f;
                const float wR = 0.70710678f;
                const float norm = 1f / (1f + wC + wR);
                left = (channels[0] + (channels[2] * wC) + (channels[4] * wR)) * norm;
                right = (channels[1] + (channels[2] * wC) + (channels[5] * wR)) * norm;
                return;
            }
            case 8: // 7.1 : FL, FR, FC, LFE, RL, RR, SL, SR
            {
                const float wC = 0.70710678f;
                const float wS = 0.5f;
                const float norm = 1f / (1f + wC + wS + wS);
                left = (channels[0] + (channels[2] * wC) + (channels[4] * wS) + (channels[6] * wS)) * norm;
                right = (channels[1] + (channels[2] * wC) + (channels[5] * wS) + (channels[7] * wS)) * norm;
                return;
            }
            default:
            {
                float mono = DownmixToMono(channels);
                left = mono; right = mono;
                return;
            }
        }
    }

    internal static float DownmixToMono(ReadOnlySpan<float> channels)
    {
        switch (channels.Length)
        {
            case 0: return 0f;
            case 1: return channels[0];
            case 2: return (channels[0] + channels[1]) * 0.5f;
            case 6:
            {
                const float wF = 0.5f;
                const float wC = 0.70710678f;
                const float wR = 0.35355339f;
                const float norm = 1f / ((2f * wF) + wC + (2f * wR));
                return ((channels[0] * wF) + (channels[1] * wF) + (channels[2] * wC) +
                        (channels[4] * wR) + (channels[5] * wR)) * norm;
            }
            case 8:
            {
                const float wF = 0.5f;
                const float wC = 0.70710678f;
                const float wS = 0.25f;
                const float norm = 1f / ((2f * wF) + wC + (4f * wS));
                return ((channels[0] * wF) + (channels[1] * wF) + (channels[2] * wC) +
                        (channels[4] * wS) + (channels[5] * wS) + (channels[6] * wS) + (channels[7] * wS)) * norm;
            }
            default:
            {
                float sum = 0f;
                for (int c = 0; c < channels.Length; c++) sum += channels[c];
                return sum / channels.Length;
            }
        }
    }

    private static unsafe void ReadStereoFrameFloat(
        IntPtr dataPtr,
        int frameIndex,
        int blockAlign,
        int channels,
        int bitsPerSample,
        bool isFloat,
        out float left,
        out float right)
    {
        byte* framePtr = (byte*)dataPtr + (frameIndex * blockAlign);
        int chCount = Math.Max(1, Math.Min(channels, 8));
        Span<float> channelValues = stackalloc float[chCount];

        if (isFloat && bitsPerSample == 32)
        {
            float* samples = (float*)framePtr;
            for (int c = 0; c < chCount; c++) channelValues[c] = float.IsFinite(samples[c]) ? samples[c] : 0f;
        }
        else if (!isFloat && bitsPerSample == 16)
        {
            short* samples = (short*)framePtr;
            for (int c = 0; c < chCount; c++) channelValues[c] = samples[c] / 32768f;
        }
        else if (!isFloat && bitsPerSample == 24)
        {
            for (int c = 0; c < chCount; c++)
            {
                byte* p = framePtr + (c * 3);
                int raw = p[0] | (p[1] << 8) | (p[2] << 16);
                if ((raw & 0x800000) != 0) raw |= unchecked((int)0xFF000000);
                channelValues[c] = raw / 8388608f;
            }
        }
        else if (!isFloat && bitsPerSample == 32)
        {
            int* samples = (int*)framePtr;
            for (int c = 0; c < chCount; c++) channelValues[c] = samples[c] / 2147483648f;
        }
        else if (!isFloat && bitsPerSample == 8)
        {
            for (int c = 0; c < chCount; c++) channelValues[c] = (framePtr[c] - 128) / 128f;
        }

        DownmixToStereo(channelValues, out left, out right);
    }

    private static string ReadDeviceId(IMMDevice device)
    {
        try
        {
            if (device.GetId(out string id) == 0 && !string.IsNullOrEmpty(id)) return id;
        }
        catch { }
        return "";
    }

    private static bool HasDefaultEndpointChanged(IMMDeviceEnumerator enumerator, string currentId)
    {
        IMMDevice? latest = null;
        try
        {
            if (enumerator.GetDefaultAudioEndpoint(EDataFlow.eRender, ERole.eConsole, out latest) != 0 || latest is null)
                return false;
            string latestId = ReadDeviceId(latest);
            return !string.IsNullOrEmpty(latestId) && !string.Equals(currentId, latestId, StringComparison.Ordinal);
        }
        catch { return false; }
        finally { if (latest is not null) Marshal.ReleaseComObject(latest); }
    }

    private static void TryBoostAudioThread(out IntPtr mmcssHandle)
    {
        mmcssHandle = IntPtr.Zero;
        try { uint taskIndex = 0; mmcssHandle = AvSetMmThreadCharacteristicsW("Pro Audio", ref taskIndex); } catch { }
        try { Thread.CurrentThread.Priority = ThreadPriority.AboveNormal; } catch { }
    }

    private static void ReleaseMmcssHandle(IntPtr mmcssHandle)
    {
        if (mmcssHandle == IntPtr.Zero) return;
        try { AvRevertMmThreadCharacteristics(mmcssHandle); } catch { }
    }

    private static string ReadFriendlyName(IMMDevice device)
    {
        IPropertyStore? store = null;
        try
        {
            if (device.OpenPropertyStore(STGM_READ, out store) != 0 || store is null)
                return "Sortie audio par défaut";
            PROPERTYKEY key = PKEY_Device_FriendlyName;
            if (store.GetValue(ref key, out PROPVARIANT value) != 0)
                return "Sortie audio par défaut";
            try
            {
                if (value.vt == VT_LPWSTR && value.pwszVal != IntPtr.Zero)
                    return Marshal.PtrToStringUni(value.pwszVal) ?? "Sortie audio par défaut";
            }
            finally { PropVariantClear(ref value); }
        }
        catch { }
        finally { if (store is not null) Marshal.ReleaseComObject(store); }
        return "Sortie audio par défaut";
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        lock (_sessionLock)
        {
            if (_authorizedKey is not null)
            {
                CryptographicOperations.ZeroMemory(_authorizedKey);
                _authorizedKey = null;
            }
        }
        try { TimeEndPeriod(1); } catch { }
        _udp.Dispose();
    }

    private const int COINIT_MULTITHREADED = 0x0;
    private const uint CLSCTX_ALL = 23;
    private const int STGM_READ = 0;
    private const int AUDCLNT_SHAREMODE_SHARED = 0;
    private const uint AUDCLNT_STREAMFLAGS_LOOPBACK = 0x00020000;
    private const uint AUDCLNT_BUFFERFLAGS_DATA_DISCONTINUITY = 0x1;
    private const uint AUDCLNT_BUFFERFLAGS_SILENT = 0x2;
    private const ushort WAVE_FORMAT_IEEE_FLOAT = 3;
    private const ushort WAVE_FORMAT_EXTENSIBLE = 0xFFFE;
    private const ushort VT_LPWSTR = 31;

    private static readonly Guid KSDATAFORMAT_SUBTYPE_IEEE_FLOAT = new("00000003-0000-0010-8000-00aa00389b71");
    private static readonly PROPERTYKEY PKEY_Device_FriendlyName = new()
    {
        fmtid = new Guid("a45c254e-df1c-4efd-8020-67d146a850e0"),
        pid = 14,
    };

    private enum EDataFlow { eRender = 0, eCapture = 1, eAll = 2 }
    private enum ERole { eConsole = 0, eMultimedia = 1, eCommunications = 2 }

    [StructLayout(LayoutKind.Sequential)]
    private struct WAVEFORMATEX
    {
        public ushort wFormatTag, nChannels;
        public uint nSamplesPerSec, nAvgBytesPerSec;
        public ushort nBlockAlign, wBitsPerSample, cbSize;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct WAVEFORMATEXTENSIBLE
    {
        public WAVEFORMATEX Format;
        public ushort wValidBitsPerSample;
        public uint dwChannelMask;
        public Guid SubFormat;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct PROPERTYKEY { public Guid fmtid; public uint pid; }

    [StructLayout(LayoutKind.Sequential)]
    private struct PROPVARIANT
    {
        public ushort vt, wReserved1, wReserved2, wReserved3;
        public IntPtr pwszVal, extra;
    }

    [ComImport, Guid("BCDE0395-E52F-467C-8E3D-C4579291692E")]
    private class MMDeviceEnumeratorComObject { }

    [ComImport, Guid("A95664D2-9614-4F35-A746-DE8DB63617E6"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IMMDeviceEnumerator
    {
        int EnumAudioEndpoints(EDataFlow dataFlow, uint dwStateMask, out IntPtr ppDevices);
        int GetDefaultAudioEndpoint(EDataFlow dataFlow, ERole role, out IMMDevice ppEndpoint);
    }

    [ComImport, Guid("D666063F-1587-4E43-81F1-B948E807363F"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IMMDevice
    {
        int Activate(ref Guid iid, uint dwClsCtx, IntPtr pActivationParams, [MarshalAs(UnmanagedType.IUnknown)] out object ppInterface);
        int OpenPropertyStore(int stgmAccess, out IPropertyStore ppProperties);
        int GetId([MarshalAs(UnmanagedType.LPWStr)] out string ppstrId);
    }

    [ComImport, Guid("886d8eeb-8cf2-4446-8d02-cdba1dbdcf99"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IPropertyStore
    {
        int GetCount(out uint cProps);
        int GetAt(uint iProp, out PROPERTYKEY pkey);
        int GetValue(ref PROPERTYKEY key, out PROPVARIANT pv);
    }

    [ComImport, Guid("1CB9AD4C-DBFA-4c32-B178-C2F568A703B2"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IAudioClient
    {
        int Initialize(int shareMode, uint streamFlags, long hnsBufferDuration, long hnsPeriodicity, IntPtr pFormat, IntPtr audioSessionGuid);
        int GetBufferSize(out uint pNumBufferFrames);
        int GetStreamLatency(out long phnsLatency);
        int GetCurrentPadding(out uint pNumPaddingFrames);
        int IsFormatSupported(int shareMode, IntPtr pFormat, out IntPtr ppClosestMatch);
        int GetMixFormat(out IntPtr ppDeviceFormat);
        int GetDevicePeriod(out long phnsDefaultDevicePeriod, out long phnsMinimumDevicePeriod);
        int Start();
        int Stop();
        int Reset();
        int SetEventHandle(IntPtr eventHandle);
        int GetService(ref Guid riid, [MarshalAs(UnmanagedType.IUnknown)] out object ppv);
    }

    [ComImport, Guid("C8ADBD64-E71E-48a0-A4DE-185C395CD317"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IAudioCaptureClient
    {
        int GetBuffer(out IntPtr ppData, out uint pNumFramesToRead, out uint pdwFlags, out ulong pu64DevicePosition, out ulong pu64QPCPosition);
        int ReleaseBuffer(uint numFramesRead);
        int GetNextPacketSize(out uint pNumFramesInNextPacket);
    }

    [DllImport("ole32.dll")] private static extern int CoInitializeEx(IntPtr pvReserved, int dwCoInit);
    [DllImport("ole32.dll")] private static extern void CoUninitialize();
    [DllImport("ole32.dll")] private static extern int PropVariantClear(ref PROPVARIANT pvar);
    [DllImport("winmm.dll", EntryPoint = "timeBeginPeriod")] private static extern uint TimeBeginPeriod(uint uPeriod);
    [DllImport("winmm.dll", EntryPoint = "timeEndPeriod")] private static extern uint TimeEndPeriod(uint uPeriod);
    [DllImport("avrt.dll", CharSet = CharSet.Unicode)] private static extern IntPtr AvSetMmThreadCharacteristicsW(string taskName, ref uint taskIndex);
    [DllImport("avrt.dll")] private static extern bool AvRevertMmThreadCharacteristics(IntPtr avrtHandle);
}
