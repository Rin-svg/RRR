using System.Net;
using System.Net.Sockets;
using System.Runtime.InteropServices;
using System.Runtime.Versioning;

namespace Rrr.Companion;

internal sealed record MicAudioStatus(
    bool VirtualCableDetected,
    string OutputDeviceName,
    int Port,
    long PacketsReceived,
    string UserMessage);

/// <summary>
/// Reçoit le flux audio micro du téléphone en PCM 16 bits mono (16 kHz) sur UDP 45801
/// et l'écrit vers la sortie audio virtuelle VB-CABLE (« CABLE Input ») via WinMM,
/// afin que Discord et les jeux puissent utiliser le téléphone comme microphone.
/// </summary>
[SupportedOSPlatform("windows")]
internal sealed class MicAudioReceiver : IDisposable
{
    public const int DefaultPort = 45801;
    public const int SampleRate = 16_000;
    public const ushort Channels = 1;
    public const ushort BitsPerSample = 16;
    public const int FrameBytes = 640; // 20 ms à 16 kHz mono 16 bits (320 échantillons)
    private const int BufferCount = 4; // 80 ms max en vol pour rester à faible latence
    private const int MaxDatagramBytes = 4096;

    public const string MissingCableUserMessage =
        "Micro téléphone : installez VB-CABLE pour l'utiliser dans Discord et les jeux.";

    private readonly UdpClient _udp;
    private readonly Action<string>? _statusReporter;
    private readonly object _audioLock = new();

    private IntPtr _waveOut = IntPtr.Zero;
    private readonly AudioSlot?[] _slots = new AudioSlot?[BufferCount];
    private int _nextSlot;
    private string _deviceName = "Aucun câble audio virtuel";
    private bool _virtualCableDetected;
    private long _packetsReceived;
    private bool _disposed;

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
            UserMessage: message);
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
            if (length <= 0 || (length & 1) != 0)
            {
                continue;
            }

            Interlocked.Increment(ref _packetsReceived);
            if (_virtualCableDetected)
            {
                WritePcm(receiveBuffer.AsSpan(0, length));
            }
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
                _slots[i] = new AudioSlot(MaxDatagramBytes);
            }

            return true;
        }
    }

    private unsafe void WritePcm(ReadOnlySpan<byte> pcm)
    {
        if (pcm.Length > MaxDatagramBytes)
        {
            pcm = pcm[..MaxDatagramBytes];
        }

        lock (_audioLock)
        {
            if (_disposed || _waveOut == IntPtr.Zero)
            {
                return;
            }

            AudioSlot? slot = _slots[_nextSlot];
            if (slot is null)
            {
                return;
            }

            int headerSize = sizeof(WAVEHDR);
            WAVEHDR* header = (WAVEHDR*)slot.HeaderPtr;
            if (slot.Prepared)
            {
                if ((header->dwFlags & WHDR_DONE) == 0)
                {
                    // Tous les tampons sont occupés : on ignore cette trame pour éviter tout retard cumulé.
                    return;
                }

                waveOutUnprepareHeader(_waveOut, slot.HeaderPtr, headerSize);
                slot.Prepared = false;
            }

            Span<byte> target = new((void*)slot.DataPtr, MaxDatagramBytes);
            pcm.CopyTo(target);
            *header = new WAVEHDR
            {
                lpData = slot.DataPtr,
                dwBufferLength = (uint)pcm.Length,
                dwFlags = 0,
            };

            if (waveOutPrepareHeader(_waveOut, slot.HeaderPtr, headerSize) == 0)
            {
                slot.Prepared = true;
                if (waveOutWrite(_waveOut, slot.HeaderPtr, headerSize) != 0)
                {
                    waveOutUnprepareHeader(_waveOut, slot.HeaderPtr, headerSize);
                    slot.Prepared = false;
                }
                else
                {
                    _nextSlot = (_nextSlot + 1) % _slots.Length;
                }
            }
        }
    }

    public unsafe void Dispose()
    {
        lock (_audioLock)
        {
            if (_disposed)
            {
                return;
            }

            _disposed = true;
            _udp.Dispose();

            if (_waveOut != IntPtr.Zero)
            {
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
                }
            }
        }
    }

    private static string[] EnumerateWaveOutDevices()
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
