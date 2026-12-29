using System.Diagnostics;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Runtime.Versioning;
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
    bool Startup = false);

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
    bool Startup = false);

/// <summary>
/// Capture le son système Windows (jeu / PC) en loopback WASAPI et l'envoie en UDP
/// (port 45802) vers le téléphone Android en PCM 16 bits mono 48 kHz par trames de 10 ms.
///
/// Chaque datagramme = 4 octets de numéro de séquence (uint32 little-endian) + 960 octets PCM
/// (480 échantillons). Le format mixte WASAPI est converti en mono avec moyenne des canaux,
/// saturation stricte [-1, 1] puis rééchantillonnage linéaire vers 48 kHz. L'émission de chaque
/// trame est cadencée toutes les 10 ms (Stopwatch + SpinWait court) et le socket d'envoi
/// utilise un tampon de 256 Ko.
///
/// Anti-larsen :
/// - Ne diffuse rien tant qu'un téléphone n'a pas envoyé « RRR_AUD1 » sur ce port (et coupe sur « RRR_AUD0 » ou timeout).
/// - Ne capture jamais un périphérique CABLE Output / micro téléphone, et suspend la capture
///   si la sortie Windows par défaut est VB-CABLE (« CABLE Input »).
/// </summary>
[SupportedOSPlatform("windows")]
internal sealed class GameAudioLoopbackSender : IDisposable
{
    public const int DefaultPort = 45802;
    public const int OutputSampleRate = 48_000;
    public const int FrameDurationMs = 10;
    public const int FrameSamples = OutputSampleRate * FrameDurationMs / 1000; // 480 échantillons
    public const int FrameBytes = FrameSamples * 2; // PCM 16 bits mono = 960 octets
    public const int HeaderBytes = 4; // numéro de séquence uint32 little-endian
    public const int PacketBytes = HeaderBytes + FrameBytes; // 964 octets
    public const int SocketSendBufferBytes = 256 * 1024;
    private const int SubscriptionTimeoutMs = 5_000;
    private const string DiagnosticPrefix = "RRR_DIAG";
    private static readonly byte[] DiagnosticPrefixBytes = Encoding.ASCII.GetBytes(DiagnosticPrefix);

    private static readonly byte[] SubscribeToken = Encoding.ASCII.GetBytes("RRR_AUD1");
    private static readonly byte[] UnsubscribeToken = Encoding.ASCII.GetBytes("RRR_AUD0");

    private readonly UdpClient _udp;
    private readonly Action<string>? _statusReporter;
    private readonly object _targetLock = new();
    private IPEndPoint? _targetEndpoint;
    private long _lastSubscribeTick;
    private long _packetsSent;
    private uint _sequence;
    private long _clientReceived;
    private long _clientLost;
    private long _clientUnderruns;
    private long _clientOverflows;
    private long _clientElapsedMs;
    private long _clientMinBufferMs;
    private long _clientMaxBufferMs;
    private long _clientStartup;
    private volatile bool _capturing;
    private volatile string _outputDeviceName = "En attente d'abonnement audio";
    private volatile string _statusMessage = "Son jeu PC → téléphone en veille";
    private bool _disposed;

    public GameAudioLoopbackSender(int port = DefaultPort, Action<string>? statusReporter = null)
    {
        _statusReporter = statusReporter;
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

        // Résolution du timer Windows à 1 ms : sans cela, WaitOne du FramePacer
        // est quantifié à ~15 ms et l'envoi devient irrégulier (saccades).
        try
        {
            TimeBeginPeriod(1);
        }
        catch
        {
        }
    }

    public int LocalPort => ((IPEndPoint)_udp.Client.LocalEndPoint!).Port;

    public GameAudioLoopbackStatus GetStatus()
    {
        bool subscribed = GetActiveTarget() is not null;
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
            Startup: Interlocked.Read(ref _clientStartup) != 0);
    }

    internal static bool IsVirtualCableDeviceName(string? name) =>
        !string.IsNullOrEmpty(name) &&
        (name.Contains("CABLE Input", StringComparison.OrdinalIgnoreCase) ||
         name.Contains("VB-Audio", StringComparison.OrdinalIgnoreCase) ||
         name.Contains("VB-Cable", StringComparison.OrdinalIgnoreCase));

    internal static bool IsSubscribePacket(ReadOnlySpan<byte> data) =>
        data.SequenceEqual(SubscribeToken);

    internal static bool IsUnsubscribePacket(ReadOnlySpan<byte> data) =>
        data.SequenceEqual(UnsubscribeToken);

    /// <summary>
    /// Écrit le numéro de séquence (uint32 little-endian) en tête de trame.
    /// </summary>
    internal static void WriteSequenceHeader(Span<byte> packet, uint sequence)
    {
        packet[0] = (byte)(sequence & 0xff);
        packet[1] = (byte)((sequence >> 8) & 0xff);
        packet[2] = (byte)((sequence >> 16) & 0xff);
        packet[3] = (byte)((sequence >> 24) & 0xff);
    }

    internal static bool IsDiagnosticPacket(ReadOnlySpan<byte> data) =>
        data.StartsWith(DiagnosticPrefixBytes);

    /// <summary>
    /// Lit le rapport de diagnostic envoyé par le téléphone (une fois toutes les 500 ms) :
            /// « RRR_DIAG rx=… lost=… under=… over=… ms=… min=… max=… start=… ».
    /// </summary>
    internal static bool TryParseDiagnostics(ReadOnlySpan<byte> data, out GameAudioDiagnostics diagnostics)
    {
        diagnostics = new GameAudioDiagnostics(0, 0, 0, 0);
        long elapsedMs = 0;
        long minBufferMs = 0;
        long maxBufferMs = 0;
        long startup = 0;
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
            if (TryReadField(token, "rx=", out long value))
            {
                received = value;
            }
            else if (TryReadField(token, "lost=", out value))
            {
                lost = value;
            }
            else if (TryReadField(token, "under=", out value))
            {
                underruns = value;
            }
            else if (TryReadField(token, "over=", out value))
            {
                overflows = value;
            }
            else if (TryReadField(token, "ms=", out value))
            {
                elapsedMs = value;
            }
            else if (TryReadField(token, "min=", out value))
            {
                minBufferMs = value;
            }
            else if (TryReadField(token, "max=", out value))
            {
                maxBufferMs = value;
            }
            else if (TryReadField(token, "start=", out value))
            {
                startup = value;
            }
        }

        diagnostics = new GameAudioDiagnostics(
            received,
            lost,
            underruns,
            overflows,
            elapsedMs,
            (int)minBufferMs,
            (int)maxBufferMs,
            startup != 0);
        return true;
    }

    private static bool TryReadField(string token, string prefix, out long value)
    {
        value = 0;
        if (!token.StartsWith(prefix, StringComparison.Ordinal))
        {
            return false;
        }

        return long.TryParse(token.AsSpan(prefix.Length), out value);
    }

    public async Task RunAsync(CancellationToken cancellationToken)
    {
        using CancellationTokenSource linked = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        Task controlTask = ReceiveControlLoopAsync(linked.Token);
        Task captureTask = Task.Factory.StartNew(
            () => CaptureLoop(linked.Token),
            linked.Token,
            TaskCreationOptions.LongRunning,
            TaskScheduler.Default);

        try
        {
            await Task.WhenAll(controlTask, captureTask);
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
        byte[] buffer = new byte[256];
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

            ReadOnlySpan<byte> payload = buffer.AsSpan(0, result.ReceivedBytes);
            if (IsSubscribePacket(payload))
            {
                lock (_targetLock)
                {
                    bool changed = _targetEndpoint is null || !_targetEndpoint.Equals(remote);
                    _targetEndpoint = remote;
                    _lastSubscribeTick = Environment.TickCount64;
                    if (changed)
                    {
                        _statusReporter?.Invoke($"Son jeu PC → téléphone activé ({remote}).");
                    }
                }
            }
            else if (IsUnsubscribePacket(payload))
            {
                lock (_targetLock)
                {
                    if (_targetEndpoint is not null && _targetEndpoint.Address.Equals(remote.Address))
                    {
                        _targetEndpoint = null;
                        Interlocked.Exchange(ref _clientReceived, 0);
                        Interlocked.Exchange(ref _clientLost, 0);
                        Interlocked.Exchange(ref _clientUnderruns, 0);
                        Interlocked.Exchange(ref _clientOverflows, 0);
                        Interlocked.Exchange(ref _clientElapsedMs, 0);
                        Interlocked.Exchange(ref _clientMinBufferMs, 0);
                        Interlocked.Exchange(ref _clientMaxBufferMs, 0);
                        Interlocked.Exchange(ref _clientStartup, 0);
                        _statusReporter?.Invoke("Son jeu PC → téléphone coupé.");
                    }
                }
            }
            else if (IsDiagnosticPacket(payload) && TryParseDiagnostics(payload, out GameAudioDiagnostics diagnostics))
            {
                lock (_targetLock)
                {
                    if (_targetEndpoint is null || !_targetEndpoint.Address.Equals(remote.Address))
                    {
                        continue;
                    }
                }

                Interlocked.Exchange(ref _clientReceived, diagnostics.Received);
                Interlocked.Exchange(ref _clientLost, diagnostics.Lost);
                Interlocked.Exchange(ref _clientUnderruns, diagnostics.Underruns);
                Interlocked.Exchange(ref _clientOverflows, diagnostics.Overflows);
                Interlocked.Exchange(ref _clientElapsedMs, diagnostics.ElapsedMs);
                Interlocked.Exchange(ref _clientMinBufferMs, diagnostics.MinBufferMs);
                Interlocked.Exchange(ref _clientMaxBufferMs, diagnostics.MaxBufferMs);
                Interlocked.Exchange(ref _clientStartup, diagnostics.Startup ? 1 : 0);
            }
        }
    }

    private IPEndPoint? GetActiveTarget()
    {
        lock (_targetLock)
        {
            if (_targetEndpoint is null)
            {
                return null;
            }

            if (Environment.TickCount64 - _lastSubscribeTick > SubscriptionTimeoutMs)
            {
                _targetEndpoint = null;
                return null;
            }

            return _targetEndpoint;
        }
    }

    private void CaptureLoop(CancellationToken cancellationToken)
    {
        int comHr = CoInitializeEx(IntPtr.Zero, COINIT_MULTITHREADED);
        bool shouldUninit = comHr >= 0;
        try
        {
            byte[] sendFrame = new byte[PacketBytes];
            int sendSamples = 0;

            while (!cancellationToken.IsCancellationRequested)
            {
                if (GetActiveTarget() is null)
                {
                    _capturing = false;
                    _statusMessage = "Son jeu PC → téléphone en veille";
                    sendSamples = 0;
                    cancellationToken.WaitHandle.WaitOne(100);
                    continue;
                }

                try
                {
                    RunWasapiSession(cancellationToken, sendFrame, ref sendSamples);
                }
                catch (Exception exception) when (!cancellationToken.IsCancellationRequested)
                {
                    _capturing = false;
                    sendSamples = 0;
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
        }
    }

    private unsafe void RunWasapiSession(
        CancellationToken cancellationToken,
        byte[] sendFrame,
        ref int sendSamples)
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
            _outputDeviceName = endpointName;

            // Anti-larsen : ne jamais recapturer le câble virtuel utilisé par le micro téléphone.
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

            // Tampon loopback : 100 ms pour absorber la gigue de planification WASAPI.
            long bufferDuration = 1_000_000; // 100 ms en unités de 100 ns
            hr = audioClient.Initialize(
                AUDCLNT_SHAREMODE_SHARED,
                AUDCLNT_STREAMFLAGS_LOOPBACK,
                bufferDuration,
                0,
                mixFormatPtr,
                IntPtr.Zero);
            if (hr != 0)
            {
                _statusMessage = $"Initialisation WASAPI refusée (0x{hr:X8}).";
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
            _statusMessage = $"Diffusion active → {endpointName} ({srcRate} Hz → 48 kHz mono)";

            double resamplePos = 0.0;
            double resampleStep = (double)srcRate / OutputSampleRate;
            float previousSourceSample = 0f;
            float[] monoScratch = new float[4096];
            short[] resampledScratch = new short[8192];
            FramePacer pacer = new(FrameDurationMs);

            while (!cancellationToken.IsCancellationRequested)
            {
                IPEndPoint? target = GetActiveTarget();
                if (target is null)
                {
                    break;
                }

                hr = captureClient.GetNextPacketSize(out uint packetFrames);
                if (hr != 0)
                {
                    break;
                }

                if (packetFrames == 0)
                {
                    cancellationToken.WaitHandle.WaitOne(4);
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
                    break;
                }

                if (numFrames == 0)
                {
                    captureClient.ReleaseBuffer(numFrames);
                    continue;
                }

                int frames = (int)numFrames;
                int produced;
                bool silent = (flags & AUDCLNT_BUFFERFLAGS_SILENT) != 0 || dataPtr == IntPtr.Zero;
                try
                {
                    if (monoScratch.Length < frames + 1)
                    {
                        monoScratch = new float[frames + 16];
                    }

                    int maxOutputSamples = (int)Math.Ceiling(frames / Math.Min(1.0, resampleStep)) + 8;
                    if (resampledScratch.Length < maxOutputSamples)
                    {
                        resampledScratch = new short[maxOutputSamples + 16];
                    }

                    if (silent)
                    {
                        Array.Clear(monoScratch, 0, frames);
                    }
                    else
                    {
                        for (int i = 0; i < frames; i++)
                        {
                            monoScratch[i] = ReadMonoFrameFloat(dataPtr, i, blockAlign, srcChannels, srcBits, isFloat);
                        }
                    }

                    produced = ResampleLinear(
                        monoScratch.AsSpan(0, frames),
                        resampleStep,
                        ref resamplePos,
                        ref previousSourceSample,
                        resampledScratch.AsSpan(0, maxOutputSamples));
                }
                finally
                {
                    captureClient.ReleaseBuffer(numFrames);
                }

                for (int i = 0; i < produced; i++)
                {
                    short sample = resampledScratch[i];
                    int offset = HeaderBytes + (sendSamples * 2);
                    sendFrame[offset] = (byte)(sample & 0xff);
                    sendFrame[offset + 1] = (byte)((sample >> 8) & 0xff);
                    sendSamples++;

                    if (sendSamples == FrameSamples)
                    {
                        sendSamples = 0;
                        WriteSequenceHeader(sendFrame, _sequence);
                        _sequence++;
                        // Cadence régulière : une trame toutes les 10 ms, sans rafale.
                        pacer.WaitForNextFrame(cancellationToken);
                        if (cancellationToken.IsCancellationRequested)
                        {
                            break;
                        }

                        try
                        {
                            _udp.Send(sendFrame, sendFrame.Length, target);
                            Interlocked.Increment(ref _packetsSent);
                        }
                        catch (SocketException)
                        {
                        }
                    }
                }
            }

            audioClient.Stop();
        }
        finally
        {
            _capturing = false;
            if (mixFormatPtr != IntPtr.Zero)
            {
                Marshal.FreeCoTaskMem(mixFormatPtr);
            }
            if (captureClient is not null)
            {
                Marshal.ReleaseComObject(captureClient);
            }
            if (audioClient is not null)
            {
                Marshal.ReleaseComObject(audioClient);
            }
            if (device is not null)
            {
                Marshal.ReleaseComObject(device);
            }
            Marshal.ReleaseComObject(enumeratorObj);
        }
    }

    /// <summary>
    /// Cadenceur de trames : espace chaque envoi de 10 ms.
    /// Attend avec Stopwatch : attente bloquante jusqu'à 1 ms de l'échéance, puis SpinWait court.
    /// En cas de retard important (plus de [MaxCatchUpFrames] trames), l'échéance est réalignée
    /// sur l'instant présent pour ne jamais envoyer de rafale.
    /// </summary>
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

        public void WaitForNextFrame(CancellationToken cancellationToken)
        {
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
                    _nextDeadlineTicks = now;
                }
            }

            while (!cancellationToken.IsCancellationRequested)
            {
                long remainingTicks = _nextDeadlineTicks - Stopwatch.GetTimestamp();
                if (remainingTicks <= 0)
                {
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

    /// <summary>
    /// Conversion stricte flottant → PCM 16 bits : saturation [-1, 1] avant × 32767, sans wrap.
    /// </summary>
    internal static short FloatToPcm16(float sample)
    {
        if (!float.IsFinite(sample))
        {
            return 0;
        }

        float clamped = Math.Clamp(sample, -1f, 1f);
        int scaled = (int)MathF.Round(clamped * 32767f, MidpointRounding.AwayFromZero);
        return (short)Math.Clamp(scaled, short.MinValue, short.MaxValue);
    }

    /// <summary>
    /// Rééchantillonnage linéaire à état (position fractionnaire et dernier échantillon source
    /// conservés entre deux tampons WASAPI). Retourne le nombre d'échantillons produits.
    /// </summary>
    internal static int ResampleLinear(
        ReadOnlySpan<float> source,
        double step,
        ref double position,
        ref float previousSourceSample,
        Span<short> destination)
    {
        if (step <= 0 || double.IsNaN(step) || double.IsInfinity(step))
        {
            step = 1.0;
        }

        int count = source.Length;
        int outCount = 0;
        double pos = position;

        while (outCount < destination.Length)
        {
            int i0 = (int)Math.Floor(pos);
            if (i0 + 1 >= count)
            {
                break;
            }

            double frac = pos - i0;
            float s0 = i0 < 0 ? previousSourceSample : source[i0];
            float s1 = source[i0 + 1];
            float value = (float)(s0 + ((s1 - s0) * frac));
            destination[outCount++] = FloatToPcm16(value);
            pos += step;
        }

        if (count > 0)
        {
            previousSourceSample = source[count - 1];
        }

        position = pos - count;
        return outCount;
    }

    private static unsafe float ReadMonoFrameFloat(
        IntPtr dataPtr,
        int frameIndex,
        int blockAlign,
        int channels,
        int bitsPerSample,
        bool isFloat)
    {
        byte* framePtr = (byte*)dataPtr + (frameIndex * blockAlign);
        int chCount = Math.Max(1, Math.Min(channels, 8));

        if (isFloat && bitsPerSample == 32)
        {
            float* samples = (float*)framePtr;
            if (chCount == 2)
            {
                return ClampFinite((samples[0] + samples[1]) * 0.5f);
            }

            float sum = 0f;
            for (int c = 0; c < chCount; c++)
            {
                sum += samples[c];
            }

            return ClampFinite(sum / chCount);
        }

        if (!isFloat && bitsPerSample == 16)
        {
            short* samples = (short*)framePtr;
            if (chCount == 2)
            {
                return ClampFinite(((float)samples[0] + samples[1]) * 0.5f / 32768f);
            }

            float sum = 0f;
            for (int c = 0; c < chCount; c++)
            {
                sum += samples[c] / 32768f;
            }

            return ClampFinite(sum / chCount);
        }

        if (!isFloat && bitsPerSample == 24)
        {
            float sum = 0f;
            for (int c = 0; c < chCount; c++)
            {
                byte* p = framePtr + (c * 3);
                int raw = p[0] | (p[1] << 8) | (p[2] << 16);
                if ((raw & 0x800000) != 0)
                {
                    raw |= unchecked((int)0xFF000000);
                }

                sum += raw / 8388608f;
            }

            return ClampFinite(sum / chCount);
        }

        if (!isFloat && bitsPerSample == 32)
        {
            int* samples = (int*)framePtr;
            if (chCount == 2)
            {
                return ClampFinite(((float)samples[0] + samples[1]) * 0.5f / 2147483648f);
            }

            float sum = 0f;
            for (int c = 0; c < chCount; c++)
            {
                sum += samples[c] / 2147483648f;
            }

            return ClampFinite(sum / chCount);
        }

        if (!isFloat && bitsPerSample == 8)
        {
            float sum = 0f;
            for (int c = 0; c < chCount; c++)
            {
                sum += (framePtr[c] - 128) / 128f;
            }

            return ClampFinite(sum / chCount);
        }

        return 0f;
    }

    private static float ClampFinite(float value)
    {
        if (!float.IsFinite(value))
        {
            return 0f;
        }

        return Math.Clamp(value, -1f, 1f);
    }

    private static string ReadFriendlyName(IMMDevice device)
    {
        IPropertyStore? store = null;
        try
        {
            if (device.OpenPropertyStore(STGM_READ, out store) != 0 || store is null)
            {
                return "Sortie audio par défaut";
            }

            PROPERTYKEY key = PKEY_Device_FriendlyName;
            if (store.GetValue(ref key, out PROPVARIANT value) != 0)
            {
                return "Sortie audio par défaut";
            }

            try
            {
                if (value.vt == VT_LPWSTR && value.pwszVal != IntPtr.Zero)
                {
                    return Marshal.PtrToStringUni(value.pwszVal) ?? "Sortie audio par défaut";
                }
            }
            finally
            {
                PropVariantClear(ref value);
            }
        }
        catch
        {
        }
        finally
        {
            if (store is not null)
            {
                Marshal.ReleaseComObject(store);
            }
        }

        return "Sortie audio par défaut";
    }

    public void Dispose()
    {
        if (_disposed)
        {
            return;
        }

        _disposed = true;
        try
        {
            TimeEndPeriod(1);
        }
        catch
        {
        }
        _udp.Dispose();
    }

    // ── Constantes et interfaces COM WASAPI (aucun package NuGet requis) ────
    private const int COINIT_MULTITHREADED = 0x0;
    private const uint CLSCTX_ALL = 23;
    private const int STGM_READ = 0;
    private const int AUDCLNT_SHAREMODE_SHARED = 0;
    private const uint AUDCLNT_STREAMFLAGS_LOOPBACK = 0x00020000;
    private const uint AUDCLNT_BUFFERFLAGS_SILENT = 0x2;
    private const ushort WAVE_FORMAT_IEEE_FLOAT = 3;
    private const ushort WAVE_FORMAT_EXTENSIBLE = 0xFFFE;
    private const ushort VT_LPWSTR = 31;

    private static readonly Guid KSDATAFORMAT_SUBTYPE_IEEE_FLOAT =
        new("00000003-0000-0010-8000-00aa00389b71");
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
        public ushort wFormatTag;
        public ushort nChannels;
        public uint nSamplesPerSec;
        public uint nAvgBytesPerSec;
        public ushort nBlockAlign;
        public ushort wBitsPerSample;
        public ushort cbSize;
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
    private struct PROPERTYKEY
    {
        public Guid fmtid;
        public uint pid;
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct PROPVARIANT
    {
        public ushort vt;
        public ushort wReserved1;
        public ushort wReserved2;
        public ushort wReserved3;
        public IntPtr pwszVal;
        public IntPtr extra;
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

    [DllImport("ole32.dll")]
    private static extern int CoInitializeEx(IntPtr pvReserved, int dwCoInit);

    [DllImport("ole32.dll")]
    private static extern void CoUninitialize();

    [DllImport("ole32.dll")]
    private static extern int PropVariantClear(ref PROPVARIANT pvar);

    [DllImport("winmm.dll", EntryPoint = "timeBeginPeriod")]
    private static extern uint TimeBeginPeriod(uint uPeriod);

    [DllImport("winmm.dll", EntryPoint = "timeEndPeriod")]
    private static extern uint TimeEndPeriod(uint uPeriod);
}
