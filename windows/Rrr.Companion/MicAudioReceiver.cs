using System.Buffers.Binary;
using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Runtime.Versioning;
using System.Security.Cryptography;

using Rrr.Companion.Security;

namespace Rrr.Companion;

internal sealed record MicAudioStatus(
    bool VirtualCableDetected,
    string OutputDeviceName,
    int Port,
    long PacketsReceived,
    string UserMessage,
    long PacketsLost = 0,
    long OutOfOrderPackets = 0,
    long Underruns = 0,
    long Overflows = 0);

/// <summary>
/// Reçoit le flux audio micro du téléphone en PCM 16 bits mono (48 kHz) sur UDP 45801
/// et l'écrit vers la sortie audio virtuelle VB-CABLE (« CABLE Input ») via WinMM,
/// afin que Discord et les jeux puissent utiliser le téléphone comme microphone.
///
/// Chaque datagramme (v2) = 4 octets d'identifiant de session (uint32 little-endian) + 4 octets de
/// numéro de séquence (uint32 little-endian) + 960 octets PCM (10 ms) + 16 octets HMAC-SHA256
/// tronqué (984 octets). Seuls les paquets d'une session chiffrée active, venant de l'IP du
/// téléphone appairé et portant un HMAC valide (clé micro dérivée de la session) sont acceptés.
/// Les trames sont mises en file dans un anneau pré-alloué puis écrites vers 6 en-têtes
/// WAVEHDR en rotation continue, avec 40 ms maintenus dans winmm.dll. Un paquet retardé ou
/// perdu est ignoré/compté et une trame manquante est comblée par un fondu sortant court ;
/// en cas de tampon vide, la sortie est remise à zéro en douceur (fondu sortant puis fondu entrant).
/// </summary>
[SupportedOSPlatform("windows")]
internal sealed class MicAudioReceiver : IDisposable
{
    public const int DefaultPort = 45801;
    public const int SampleRate = 48_000;
    public const ushort Channels = 1;
    public const ushort BitsPerSample = 16;
    public const int FrameBytes = 960; // 10 ms à 48 kHz mono 16 bits (480 échantillons)
    public const int SessionIdBytes = 4; // identifiant de session uint32 little-endian
    public const int SequenceBytes = 4; // numéro de séquence uint32 little-endian
    public const int HeaderBytes = SessionIdBytes + SequenceBytes; // 8 octets
    public const int TagBytes = 16; // HMAC-SHA256 tronqué
    public const int PacketBytes = HeaderBytes + FrameBytes + TagBytes; // 984 octets
    public const int BufferCount = 6; // 6 en-têtes WAVEHDR en rotation continue
    private const int PrefillFrames = 4; // 40 ms avant le premier envoi winmm
    private const int TargetInFlight = 4; // 40 ms maintenus dans winmm.dll
    private const int MaxQueuedFrames = 10; // 100 ms max (file + en vol)
    private const int QueueCapacityFrames = 16;
    private const int FadeSamples = 120; // 2,5 ms à 48 kHz
    private const int SequenceResetTimeoutMs = 500;
    private const int MaxDatagramBytes = 4096;

    public const string MissingCableUserMessage =
        "Micro téléphone : installez VB-CABLE pour l'utiliser dans Discord et les jeux.";

    private readonly UdpClient _udp;
    private readonly Action<string>? _statusReporter;
    private readonly object _audioLock = new();
    private readonly Dictionary<uint, MicAuthorization> _authorized = new();
    private readonly byte[] _queue = new byte[QueueCapacityFrames * FrameBytes];

    private IntPtr _waveOut = IntPtr.Zero;
    private readonly AudioSlot?[] _slots = new AudioSlot?[BufferCount];
    private int _queueRead;
    private int _queueWrite;
    private int _queueCount;
    private int _inFlight;
    private bool _playbackStarted;
    private bool _needsFadeIn;
    private short _lastSentSample;
    private short _lastReceivedSample;
    private bool _hasSequence;
    private uint _lastSequence;
    private long _lastPacketTick;
    private Thread? _writerThread;
    private volatile bool _writerStop;

    private string _deviceName = "Aucun câble audio virtuel";
    private bool _virtualCableDetected;
    private long _packetsReceived;
    private long _packetsLost;
    private long _outOfOrderPackets;
    private long _underruns;
    private long _overflows;
    private bool _disposed;

    private sealed record MicAuthorization(byte[] Key, IPAddress? PeerAddress);

    public void AuthorizeSession(uint sessionId, byte[] micKey, IPAddress? peerAddress)
    {
        if (sessionId == 0 || micKey.Length != 32)
        {
            return;
        }

        lock (_audioLock)
        {
            if (_disposed)
            {
                return;
            }

            if (_authorized.Remove(sessionId, out MicAuthorization? previous))
            {
                CryptographicOperations.ZeroMemory(previous.Key);
            }

            _authorized[sessionId] = new MicAuthorization((byte[])micKey.Clone(), peerAddress);
        }
    }

    public void RevokeSession(uint sessionId)
    {
        lock (_audioLock)
        {
            if (_authorized.Remove(sessionId, out MicAuthorization? previous))
            {
                CryptographicOperations.ZeroMemory(previous.Key);
            }
        }
    }

    public MicAudioReceiver(int port = DefaultPort, Action<string>? statusReporter = null)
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

        _udp.Client.ReceiveBufferSize = 32 * 1024;
        DetectAndOpenOutputDevice();
    }

    public int LocalPort => ((IPEndPoint)_udp.Client.LocalEndPoint!).Port;

    public MicAudioStatus GetStatus()
    {
        string message = _virtualCableDetected
            ? $"Micro téléphone prêt → {_deviceName}"
            : MissingCableUserMessage;
        return new MicAudioStatus(
            VirtualCableDetected: _virtualCableDetected,
            OutputDeviceName: _deviceName,
            Port: LocalPort,
            PacketsReceived: Interlocked.Read(ref _packetsReceived),
            UserMessage: message,
            PacketsLost: Interlocked.Read(ref _packetsLost),
            OutOfOrderPackets: Interlocked.Read(ref _outOfOrderPackets),
            Underruns: Interlocked.Read(ref _underruns),
            Overflows: Interlocked.Read(ref _overflows));
    }

    /// <summary>
    /// Sélectionne l'index de la sortie audio virtuelle VB-CABLE si présente.
    /// Retourne -1 lorsqu'aucun câble virtuel n'est installé (évite tout larsen sur les haut-parleurs).
    /// </summary>
    internal static int SelectVirtualCableDeviceIndex(IReadOnlyList<string> deviceNames)
    {
        for (int i = 0; i < deviceNames.Count; i++)
        {
            string name = deviceNames[i];
            if (name.Contains("CABLE Input", StringComparison.OrdinalIgnoreCase) ||
                name.Contains("VB-Audio", StringComparison.OrdinalIgnoreCase) ||
                name.Contains("VB-Cable", StringComparison.OrdinalIgnoreCase))
            {
                return i;
            }
        }

        return -1;
    }

    internal static uint ReadSequence(ReadOnlySpan<byte> datagram) =>
        (uint)(datagram[0] | (datagram[1] << 8) | (datagram[2] << 16) | (datagram[3] << 24));

    /// <summary>
    /// Construit une trame de fondu sortant : décroissance linéaire douce depuis [startSample]
    /// sur 2,5 ms (120 échantillons à 48 kHz), puis silence.
    /// </summary>
    internal static void WriteFadeOutFrame(Span<byte> destination, short startSample)
    {
        destination.Clear();
        int totalSamples = destination.Length / 2;
        int fadeCount = Math.Min(FadeSamples, totalSamples);
        for (int i = 0; i < fadeCount; i++)
        {
            float gain = 1f - ((float)i / fadeCount);
            short value = (short)Math.Clamp(
                (int)MathF.Round(startSample * gain, MidpointRounding.AwayFromZero),
                short.MinValue,
                short.MaxValue);
            destination[i * 2] = (byte)(value & 0xff);
            destination[i * 2 + 1] = (byte)((value >> 8) & 0xff);
        }
    }

    public async Task RunAsync(CancellationToken cancellationToken)
    {
        byte[] receiveBuffer = new byte[MaxDatagramBytes];
        EndPoint remoteAny = new IPEndPoint(IPAddress.Any, 0);
        Socket socket = _udp.Client;

        while (!cancellationToken.IsCancellationRequested)
        {
            SocketReceiveFromResult result;
            try
            {
                result = await socket.ReceiveFromAsync(receiveBuffer, SocketFlags.None, remoteAny, cancellationToken);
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

            int length = result.ReceivedBytes;
            if (length != PacketBytes || result.RemoteEndPoint is not IPEndPoint remote)
            {
                continue;
            }

            if (!TryAuthenticate(receiveBuffer.AsSpan(0, length), remote.Address, out uint sequence))
            {
                // Paquet non signé, mauvaise clé, mauvaise IP ou session inconnue : ignoré.
                continue;
            }

            Interlocked.Increment(ref _packetsReceived);
            if (_virtualCableDetected)
            {
                HandleSequencedPacket(sequence, receiveBuffer.AsSpan(HeaderBytes, FrameBytes));
            }
        }
    }

    private bool TryAuthenticate(ReadOnlySpan<byte> datagram, IPAddress source, out uint sequence)
    {
        sequence = 0;
        if (datagram.Length != PacketBytes)
        {
            return false;
        }

        uint sessionId = BinaryPrimitives.ReadUInt32LittleEndian(datagram[..SessionIdBytes]);
        lock (_audioLock)
        {
            if (!_authorized.TryGetValue(sessionId, out MicAuthorization? auth))
            {
                return false;
            }

            return VerifyDatagram(datagram, auth.Key, auth.PeerAddress, source, out sequence);
        }
    }

    /// <summary>
    /// Vérifie l'IP source (celle du téléphone de la session) puis le HMAC-SHA256 tronqué.
    /// Retourne false au moindre écart ; comparaison du tag en temps constant.
    /// </summary>
    internal static bool VerifyDatagram(
        ReadOnlySpan<byte> datagram,
        ReadOnlySpan<byte> key,
        IPAddress? expectedPeer,
        IPAddress? source,
        out uint sequence)
    {
        sequence = 0;
        if (datagram.Length != PacketBytes || key.Length != 32 || expectedPeer is null || source is null)
        {
            return false;
        }

        if (!NormalizeAddress(expectedPeer).Equals(NormalizeAddress(source)))
        {
            return false;
        }

        sequence = BinaryPrimitives.ReadUInt32LittleEndian(datagram.Slice(SessionIdBytes, SequenceBytes));
        Span<byte> expected = stackalloc byte[32];
        using (IncrementalHash hmac = IncrementalHash.CreateHMAC(HashAlgorithmName.SHA256, key))
        {
            hmac.AppendData(datagram[..(PacketBytes - TagBytes)]);
            hmac.GetHashAndReset(expected);
        }

        return CryptographicOperations.FixedTimeEquals(
            expected[..TagBytes],
            datagram.Slice(PacketBytes - TagBytes, TagBytes));
    }

    private static IPAddress NormalizeAddress(IPAddress address) =>
        address.IsIPv4MappedToIPv6 ? address.MapToIPv4() : address;

    private static short ReadLastSample(ReadOnlySpan<byte> pcm)
    {
        if (pcm.Length < 2)
        {
            return 0;
        }

        int index = pcm.Length - 2;
        return (short)(pcm[index] | (pcm[index + 1] << 8));
    }

    private void HandleSequencedPacket(uint sequence, ReadOnlySpan<byte> payload)
    {
        lock (_audioLock)
        {
            if (_disposed || _waveOut == IntPtr.Zero)
            {
                return;
            }

            long now = Environment.TickCount64;
            if (!_hasSequence || now - _lastPacketTick > SequenceResetTimeoutMs)
            {
                _hasSequence = true;
                _lastSequence = sequence;
            }
            else
            {
                int diff = unchecked((int)(sequence - _lastSequence));
                if (diff <= 0)
                {
                    // Paquet retardé, dupliqué ou désordonné : ignoré pour ne pas casser l'onde.
                    Interlocked.Increment(ref _outOfOrderPackets);
                    return;
                }

                if (diff > 1)
                {
                    int missing = Math.Min(diff - 1, 1000);
                    Interlocked.Add(ref _packetsLost, missing);
                    if (missing <= 2)
                    {
                        Span<byte> fade = stackalloc byte[FrameBytes];
                        for (int m = 0; m < missing; m++)
                        {
                            WriteFadeOutFrame(fade, _lastReceivedSample);
                            EnqueuePayloadLocked(fade);
                        }
                    }
                }

                _lastSequence = sequence;
            }

            _lastPacketTick = now;
            _lastReceivedSample = ReadLastSample(payload);
            EnqueuePayloadLocked(payload);
        }
    }

    private void DetectAndOpenOutputDevice()
    {
        string[] devices = EnumerateWaveOutDevices();
        int selected = SelectVirtualCableDeviceIndex(devices);
        if (selected < 0)
        {
            _virtualCableDetected = false;
            _deviceName = "Aucun câble audio virtuel";
            _statusReporter?.Invoke($"Audio micro (UDP {LocalPort}) : aucun câble virtuel VB-CABLE détecté.");
            return;
        }

        _deviceName = devices[selected];
        if (TryOpenWaveOut(selected))
        {
            _virtualCableDetected = true;
            _statusReporter?.Invoke($"Audio micro (UDP {LocalPort}) : sortie {_deviceName} prête.");
        }
        else
        {
            _virtualCableDetected = false;
            _statusReporter?.Invoke($"Audio micro (UDP {LocalPort}) : impossible d'ouvrir {_deviceName}.");
        }
    }

    private bool TryOpenWaveOut(int deviceIndex)
    {
        lock (_audioLock)
        {
            ushort blockAlign = Channels * (BitsPerSample / 8);
            WAVEFORMATEX format = new()
            {
                wFormatTag = 1, // WAVE_FORMAT_PCM
                nChannels = Channels,
                nSamplesPerSec = SampleRate,
                nAvgBytesPerSec = SampleRate * (uint)blockAlign,
                nBlockAlign = blockAlign,
                wBitsPerSample = BitsPerSample,
                cbSize = 0,
            };

            int result = waveOutOpen(out IntPtr handle, (uint)deviceIndex, ref format, IntPtr.Zero, IntPtr.Zero, 0);
            if (result != 0 || handle == IntPtr.Zero)
            {
                return false;
            }

            _waveOut = handle;
            for (int i = 0; i < _slots.Length; i++)
            {
                _slots[i] = new AudioSlot(FrameBytes);
            }

            _queueRead = 0;
            _queueWrite = 0;
            _queueCount = 0;
            _inFlight = 0;
            _playbackStarted = false;
            _needsFadeIn = false;
            _lastSentSample = 0;
            _lastReceivedSample = 0;
            _hasSequence = false;
            _lastPacketTick = 0;
            _writerStop = false;
            _writerThread = new Thread(WriterLoop)
            {
                IsBackground = true,
                Name = "rrr-mic-winmm",
            };
            _writerThread.Start();
            return true;
        }
    }

    private void WriterLoop()
    {
        while (!_writerStop)
        {
            Thread.Sleep(4);
            lock (_audioLock)
            {
                if (_writerStop || _disposed || _waveOut == IntPtr.Zero)
                {
                    break;
                }

                try
                {
                    PumpLocked();
                }
                catch
                {
                }
            }
        }
    }

    /// <summary>
    /// Recharge en continu les en-têtes WAVEHDR (40 ms = 4 trames maintenues dans winmm.dll).
    /// Appelé sous [_audioLock].
    /// </summary>
    private void PumpLocked()
    {
        ReapDoneSlotsLocked();

        if (!_playbackStarted)
        {
            // Pré-remplissage de 40 ms pour absorber la gigue réseau avant de démarrer.
            if (_queueCount < PrefillFrames)
            {
                return;
            }

            _playbackStarted = true;
        }

        if (_inFlight == 0 && _queueCount == 0)
        {
            // Tampon vide : underrun -> fondu sortant doux puis remise à zéro progressive.
            Interlocked.Increment(ref _underruns);
            _playbackStarted = false;
            _needsFadeIn = true;
            WriteFadeOutToDeviceLocked();
            return;
        }

        while (_inFlight < TargetInFlight && _queueCount > 0)
        {
            if (!DequeueAndWriteLocked())
            {
                break;
            }
        }
    }

    private unsafe void ReapDoneSlotsLocked()
    {
        int headerSize = sizeof(WAVEHDR);
        for (int i = 0; i < _slots.Length; i++)
        {
            AudioSlot? slot = _slots[i];
            if (slot is null || !slot.Prepared)
            {
                continue;
            }

            WAVEHDR* header = (WAVEHDR*)slot.HeaderPtr;
            if ((header->dwFlags & WHDR_DONE) != 0)
            {
                waveOutUnprepareHeader(_waveOut, slot.HeaderPtr, headerSize);
                slot.Prepared = false;
                if (_inFlight > 0)
                {
                    _inFlight--;
                }
            }
        }
    }

    private unsafe bool DequeueAndWriteLocked()
    {
        AudioSlot? slot = FindFreeSlotLocked();
        if (slot is null)
        {
            return false;
        }

        int offset = _queueRead * FrameBytes;
        Span<byte> target = new((void*)slot.DataPtr, FrameBytes);
        _queue.AsSpan(offset, FrameBytes).CopyTo(target);
        _queueRead = (_queueRead + 1) % QueueCapacityFrames;
        _queueCount--;

        if (_needsFadeIn)
        {
            ApplyFadeIn((short*)slot.DataPtr);
            _needsFadeIn = false;
        }

        if (!WriteSlotLocked(slot))
        {
            return false;
        }

        _inFlight++;
        _lastSentSample = ReadLastSample(target);
        return true;
    }

    private unsafe void WriteFadeOutToDeviceLocked()
    {
        AudioSlot? slot = FindFreeSlotLocked();
        if (slot is null)
        {
            return;
        }

        Span<byte> target = new((void*)slot.DataPtr, FrameBytes);
        WriteFadeOutFrame(target, _lastSentSample);
        _lastSentSample = 0;
        if (WriteSlotLocked(slot))
        {
            _inFlight++;
        }
    }

    private static unsafe void ApplyFadeIn(short* samples)
    {
        for (int i = 0; i < FadeSamples; i++)
        {
            float gain = (float)i / FadeSamples;
            samples[i] = (short)(samples[i] * gain);
        }
    }

    private AudioSlot? FindFreeSlotLocked()
    {
        for (int i = 0; i < _slots.Length; i++)
        {
            AudioSlot? slot = _slots[i];
            if (slot is not null && !slot.Prepared)
            {
                return slot;
            }
        }

        return null;
    }

    private bool WriteSlotLocked(AudioSlot slot)
    {
        int headerSize = Marshal.SizeOf<WAVEHDR>();
        unsafe
        {
            WAVEHDR* header = (WAVEHDR*)slot.HeaderPtr;
            *header = new WAVEHDR
            {
                lpData = slot.DataPtr,
                dwBufferLength = FrameBytes,
                dwFlags = 0,
            };

            if (waveOutPrepareHeader(_waveOut, slot.HeaderPtr, headerSize) != 0)
            {
                return false;
            }

            slot.Prepared = true;
            if (waveOutWrite(_waveOut, slot.HeaderPtr, headerSize) != 0)
            {
                waveOutUnprepareHeader(_waveOut, slot.HeaderPtr, headerSize);
                slot.Prepared = false;
                return false;
            }
        }

        return true;
    }

    private void EnqueuePayloadLocked(ReadOnlySpan<byte> payload)
    {
        if (payload.Length != FrameBytes)
        {
            return;
        }

        if (_queueCount + _inFlight >= MaxQueuedFrames && _queueCount > 0)
        {
            // Retard réseau trop élevé : on sacrifie la trame la plus ancienne (rattrapage).
            _queueRead = (_queueRead + 1) % QueueCapacityFrames;
            _queueCount--;
            Interlocked.Increment(ref _overflows);
        }

        if (_queueCount >= QueueCapacityFrames)
        {
            return;
        }

        int offset = _queueWrite * FrameBytes;
        payload.CopyTo(_queue.AsSpan(offset, FrameBytes));
        _queueWrite = (_queueWrite + 1) % QueueCapacityFrames;
        _queueCount++;
    }

    public unsafe void Dispose()
    {
        Thread? writer;
        lock (_audioLock)
        {
            if (_disposed)
            {
                return;
            }

            _disposed = true;
            _udp.Dispose();
            foreach (MicAuthorization authorization in _authorized.Values)
            {
                CryptographicOperations.ZeroMemory(authorization.Key);
            }

            _authorized.Clear();
            writer = StopWriterLocked();
            CloseWaveOutLocked();
        }

        writer?.Join(250);
    }

    private Thread? StopWriterLocked()
    {
        _writerStop = true;
        Thread? writer = _writerThread;
        _writerThread = null;
        return writer;
    }

    private unsafe void CloseWaveOutLocked()
    {
        if (_waveOut == IntPtr.Zero)
        {
            return;
        }

        try
        {
            waveOutReset(_waveOut);
            int headerSize = sizeof(WAVEHDR);
            for (int i = 0; i < _slots.Length; i++)
            {
                AudioSlot? slot = _slots[i];
                if (slot is null)
                {
                    continue;
                }

                if (slot.Prepared)
                {
                    waveOutUnprepareHeader(_waveOut, slot.HeaderPtr, headerSize);
                    slot.Prepared = false;
                }

                slot.Dispose();
                _slots[i] = null;
            }

            waveOutClose(_waveOut);
        }
        catch
        {
        }
        finally
        {
            _waveOut = IntPtr.Zero;
            _queueCount = 0;
            _queueRead = 0;
            _queueWrite = 0;
            _inFlight = 0;
            _playbackStarted = false;
            _needsFadeIn = false;
        }
    }

    /// <summary>
    /// Vrai si un câble audio virtuel VB-CABLE (« CABLE Input ») est déjà installé sur Windows.
    /// </summary>
    internal static bool IsVirtualCablePresent() =>
        SelectVirtualCableDeviceIndex(EnumerateWaveOutDevices()) >= 0;

    /// <summary>
    /// Relance la détection du câble virtuel et rouvre la sortie audio si le pilote vient d'être installé.
    /// </summary>
    public bool RefreshOutputDevice()
    {
        Thread? writer;
        lock (_audioLock)
        {
            if (_disposed)
            {
                return _virtualCableDetected;
            }

            writer = StopWriterLocked();
            CloseWaveOutLocked();
            _virtualCableDetected = false;
            _deviceName = "Aucun câble audio virtuel";
        }

        writer?.Join(250);
        DetectAndOpenOutputDevice();
        return _virtualCableDetected;
    }

    internal static string[] EnumerateWaveOutDevices()
    {
        try
        {
            uint count = waveOutGetNumDevs();
            if (count == 0)
            {
                return [];
            }

            List<string> names = new((int)count);
            int size = Marshal.SizeOf<WAVEOUTCAPSW>();
            for (uint i = 0; i < count; i++)
            {
                if (waveOutGetDevCapsW(i, out WAVEOUTCAPSW caps, (uint)size) == 0)
                {
                    names.Add(caps.szPname ?? string.Empty);
                }
            }

            return names.ToArray();
        }
        catch
        {
            return [];
        }
    }

    private sealed class AudioSlot : IDisposable
    {
        public IntPtr DataPtr { get; private set; }
        public IntPtr HeaderPtr { get; private set; }
        public bool Prepared { get; set; }

        public AudioSlot(int capacity)
        {
            DataPtr = Marshal.AllocHGlobal(capacity);
            HeaderPtr = Marshal.AllocHGlobal(Marshal.SizeOf<WAVEHDR>());
        }

        public void Dispose()
        {
            if (DataPtr != IntPtr.Zero)
            {
                Marshal.FreeHGlobal(DataPtr);
                DataPtr = IntPtr.Zero;
            }

            if (HeaderPtr != IntPtr.Zero)
            {
                Marshal.FreeHGlobal(HeaderPtr);
                HeaderPtr = IntPtr.Zero;
            }
        }
    }

    private const uint WHDR_DONE = 0x00000001;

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
    private struct WAVEHDR
    {
        public IntPtr lpData;
        public uint dwBufferLength;
        public uint dwBytesRecorded;
        public IntPtr dwUser;
        public uint dwFlags;
        public uint dwLoops;
        public IntPtr lpNext;
        public IntPtr reserved;
    }

    [StructLayout(LayoutKind.Sequential, CharSet = CharSet.Unicode)]
    private struct WAVEOUTCAPSW
    {
        public ushort wMid;
        public ushort wPid;
        public uint vDriverVersion;
        [MarshalAs(UnmanagedType.ByValTStr, SizeConst = 32)]
        public string szPname;
        public uint dwFormats;
        public ushort wChannels;
        public ushort wReserved1;
        public uint dwSupport;
    }

    [DllImport("winmm.dll")]
    private static extern uint waveOutGetNumDevs();

    [DllImport("winmm.dll", CharSet = CharSet.Unicode)]
    private static extern int waveOutGetDevCapsW(uint uDeviceID, out WAVEOUTCAPSW pwoc, uint cbwoc);

    [DllImport("winmm.dll")]
    private static extern int waveOutOpen(
        out IntPtr phwo,
        uint uDeviceID,
        ref WAVEFORMATEX pwfx,
        IntPtr dwCallback,
        IntPtr dwInstance,
        uint fdwOpen);

    [DllImport("winmm.dll")]
    private static extern int waveOutPrepareHeader(IntPtr hwo, IntPtr pwh, int cbwh);

    [DllImport("winmm.dll")]
    private static extern int waveOutUnprepareHeader(IntPtr hwo, IntPtr pwh, int cbwh);

    [DllImport("winmm.dll")]
    private static extern int waveOutWrite(IntPtr hwo, IntPtr pwh, int cbwh);

    [DllImport("winmm.dll")]
    private static extern int waveOutReset(IntPtr hwo);

    [DllImport("winmm.dll")]
    private static extern int waveOutClose(IntPtr hwo);
}
