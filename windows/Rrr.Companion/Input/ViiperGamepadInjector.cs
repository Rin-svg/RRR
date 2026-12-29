using System.Buffers.Binary;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;

using Rrr.Companion.Protocol;

namespace Rrr.Companion.Input;

internal sealed record ViiperDeviceProfile(
    RrrDeviceType DeviceType,
    string ViiperType,
    string DisplayName,
    ushort VendorId,
    ushort ProductId,
    int PacketSize,
    bool SupportsNativeTouchpad,
    bool SupportsNativeMute,
    bool SupportsNativeShare);

internal sealed class ViiperGamepadInjector : IRrrGamepadInjector
{
    private const int DefaultApiPort = 3242;
    private const int MaximumApiResponseLength = 1024 * 1024;
    private static readonly IPAddress Loopback = IPAddress.Loopback;

    // ── Profil Xbox 360 (XInput, 20 octets LE) ─────────────────────────────
    private static readonly (ushort Source, ushort Target)[] XboxButtonMappings =
    [
        (RrrGamepadButtons.A, 0x1000),
        (RrrGamepadButtons.B, 0x2000),
        (RrrGamepadButtons.X, 0x4000),
        (RrrGamepadButtons.Y, 0x8000),
        (RrrGamepadButtons.LeftShoulder, 0x0100),
        (RrrGamepadButtons.RightShoulder, 0x0200),
        (RrrGamepadButtons.Back, 0x0020),
        (RrrGamepadButtons.Start, 0x0010),
        (RrrGamepadButtons.LeftThumb, 0x0040),
        (RrrGamepadButtons.RightThumb, 0x0080),
        (RrrGamepadButtons.Guide, 0x0400),
    ];
    private static readonly ushort[] XboxDpadMappings =
        [0, 0x0001, 0x0009, 0x0008, 0x000a, 0x0002, 0x0006, 0x0004, 0x0005];

    // ── Profil DualShock 4 (VIIPER dualshock4, 31 octets LE) ───────────────
    private static readonly (ushort Source, ushort Target)[] DualShock4ButtonMappings =
    [
        (RrrGamepadButtons.Guide, 0x0001),          // PS
        (RrrGamepadButtons.Touchpad, 0x0002),       // Touchpad click
        (RrrGamepadButtons.X, 0x0010),              // Square
        (RrrGamepadButtons.A, 0x0020),              // Cross
        (RrrGamepadButtons.B, 0x0040),              // Circle
        (RrrGamepadButtons.Y, 0x0080),              // Triangle
        (RrrGamepadButtons.LeftShoulder, 0x0100),   // L1
        (RrrGamepadButtons.RightShoulder, 0x0200),  // R1
        (RrrGamepadButtons.Back, 0x1000),           // Share
        (RrrGamepadButtons.Start, 0x2000),          // Options
        (RrrGamepadButtons.LeftThumb, 0x4000),      // L3
        (RrrGamepadButtons.RightThumb, 0x8000),     // R3
    ];

    // ── Profil DualSense (VIIPER dualsense, 33 octets LE) ──────────────────
    private static readonly (ushort Source, uint Target)[] DualSenseButtonMappings =
    [
        (RrrGamepadButtons.X, 0x00000010),              // Square
        (RrrGamepadButtons.A, 0x00000020),              // Cross
        (RrrGamepadButtons.B, 0x00000040),              // Circle
        (RrrGamepadButtons.Y, 0x00000080),              // Triangle
        (RrrGamepadButtons.LeftShoulder, 0x00000100),   // L1
        (RrrGamepadButtons.RightShoulder, 0x00000200),  // R1
        (RrrGamepadButtons.Back, 0x00001000),           // Create
        (RrrGamepadButtons.Start, 0x00002000),          // Options
        (RrrGamepadButtons.LeftThumb, 0x00004000),      // L3
        (RrrGamepadButtons.RightThumb, 0x00008000),     // R3
        (RrrGamepadButtons.Guide, 0x00010000),          // PS
        (RrrGamepadButtons.Touchpad, 0x00020000),       // Touchpad click
        (RrrGamepadButtons.Mute, 0x00040000),           // Mic mute
    ];

    // Masque D-Pad VIIPER DualShock 4 / DualSense : 0x01 Up, 0x02 Down, 0x04 Left, 0x08 Right.
    private static readonly byte[] SonyDpadMappings =
        [0x00, 0x01, 0x09, 0x08, 0x0a, 0x02, 0x06, 0x04, 0x05];

    private static readonly RrrGamepadState NeutralInput = new(0, 0, 0, 0, 0, 0, 0, 0);

    private readonly ViiperDeviceProfile _profile;
    private readonly byte[] _neutralState;
    private readonly byte[] _stateBuffer;
    private readonly TcpClient _client;
    private readonly NetworkStream _stream;
    private readonly object _filterLock = new();
    private readonly MinPressDurationFilter _minPressFilter;
    private readonly System.Threading.Timer _flushTimer;
    private long _sentReportCount;
    private bool _disposed;

    public ViiperGamepadInjector(
        RrrDeviceType deviceType = RrrDeviceType.Xbox,
        int apiPort = DefaultApiPort,
        Func<long>? clockMs = null)
    {
        _profile = ResolveProfile(deviceType);
        _neutralState = EncodeState(_profile.DeviceType, NeutralInput);
        _stateBuffer = new byte[_profile.PacketSize];
        _minPressFilter = new MinPressDurationFilter(MinPressDurationFilter.MinPressDurationMs, clockMs);
        _flushTimer = new System.Threading.Timer(_ => FlushPendingDue(), null, Timeout.Infinite, Timeout.Infinite);
        string busId = GetBusId(apiPort);
        string deviceId = GetDeviceId(apiPort, busId, _profile);
        ViiperTarget = $"bus/{busId}/{deviceId}";
        _client = new TcpClient { NoDelay = true, SendTimeout = 2_000 };
        try
        {
            _client.Connect(Loopback, apiPort);
            _stream = _client.GetStream();
            SendCommand(_stream, ViiperTarget);
        }
        catch (SocketException exception)
        {
            _client.Dispose();
            throw new GamepadBackendUnavailableException(
                $"VIIPER a refusé le flux {_profile.DisplayName} ('{_profile.ViiperType}').",
                exception);
        }
        catch (IOException exception)
        {
            _client.Dispose();
            throw new GamepadBackendUnavailableException(
                $"Impossible d'ouvrir le flux {_profile.DisplayName} ('{_profile.ViiperType}') sur VIIPER.",
                exception);
        }
    }

    public ViiperDeviceProfile Profile => _profile;

    public string ViiperTarget { get; }

    public long SentReportCount => Interlocked.Read(ref _sentReportCount);

    /// <summary>
    /// Tente uniquement le profil natif demandé (§6.7) : aucun repli silencieux vers Xbox 360.
    /// Si ce profil est absent ou rejeté par VIIPER, lève <see cref="GamepadBackendUnavailableException"/>
    /// (traduite en ERROR 0x0006 pour que l'application Android propose le repli Xbox).
    /// </summary>
    internal static ViiperGamepadInjector CreateWithFallback(
        RrrDeviceType requested,
        int apiPort = DefaultApiPort,
        Action<string>? onFallbackMessage = null)
    {
        _ = onFallbackMessage;
        return new ViiperGamepadInjector(requested, apiPort);
    }

    internal static ViiperDeviceProfile ResolveProfile(RrrDeviceType deviceType) => deviceType switch
    {
        RrrDeviceType.Xbox or RrrDeviceType.ArcadeXbox => new ViiperDeviceProfile(
            DeviceType: RrrDeviceType.Xbox,
            ViiperType: "xbox360",
            DisplayName: "Xbox 360 (XInput)",
            VendorId: 0x045E,
            ProductId: 0x028E,
            PacketSize: 20,
            SupportsNativeTouchpad: false,
            SupportsNativeMute: false,
            // Le profil USB Xbox 360 XInput n'expose pas de bouton Share natif.
            SupportsNativeShare: false),
        RrrDeviceType.Ps4 or RrrDeviceType.ArcadePs4 => new ViiperDeviceProfile(
            DeviceType: RrrDeviceType.Ps4,
            ViiperType: "dualshock4",
            DisplayName: "Sony DualShock 4",
            VendorId: 0x054C,
            ProductId: 0x09CC, // v2 (v1 : 0x05C4 selon la version de VIIPER)
            PacketSize: 31,
            SupportsNativeTouchpad: true,
            SupportsNativeMute: false,
            SupportsNativeShare: true),
        RrrDeviceType.Ps5 => new ViiperDeviceProfile(
            DeviceType: RrrDeviceType.Ps5,
            ViiperType: "dualsense",
            DisplayName: "Sony DualSense",
            VendorId: 0x054C,
            ProductId: 0x0CE6,
            PacketSize: 33,
            SupportsNativeTouchpad: true,
            SupportsNativeMute: true,
            SupportsNativeShare: true),
        _ => throw new RrrProtocolException($"unsupported gamepad profile: {deviceType}"),
    };

    public void Apply(RrrGamepadState state)
    {
        ObjectDisposedException.ThrowIf(_disposed, this);
        lock (_filterLock)
        {
            List<RrrGamepadState> toEmit = _minPressFilter.FilterGamepad(state);
            foreach (RrrGamepadState item in toEmit)
            {
                int written = EncodeStateInto(_profile.DeviceType, item, _stateBuffer);
                WriteState(_stateBuffer, written);
                Interlocked.Increment(ref _sentReportCount);
            }

            ScheduleFlushLocked();
        }
    }

    public void ReleaseAll()
    {
        ObjectDisposedException.ThrowIf(_disposed, this);
        lock (_filterLock)
        {
            _minPressFilter.ClearAll();
            _flushTimer.Change(Timeout.Infinite, Timeout.Infinite);
            WriteState(_neutralState, _neutralState.Length);
        }
    }

    private void FlushPendingDue()
    {
        lock (_filterLock)
        {
            if (_disposed)
            {
                return;
            }

            RrrGamepadState? due = _minPressFilter.FlushGamepadDue();
            if (due is not null)
            {
                try
                {
                    int written = EncodeStateInto(_profile.DeviceType, due, _stateBuffer);
                    WriteState(_stateBuffer, written);
                    Interlocked.Increment(ref _sentReportCount);
                }
                catch (GamepadBackendUnavailableException)
                {
                }
            }

            ScheduleFlushLocked();
        }
    }

    private void ScheduleFlushLocked()
    {
        int? delayMs = _minPressFilter.NextDueDelayMs();
        _flushTimer.Change(delayMs ?? Timeout.Infinite, Timeout.Infinite);
    }

    public void Dispose()
    {
        lock (_filterLock)
        {
            if (_disposed)
            {
                return;
            }

            _disposed = true;
            _minPressFilter.ClearAll();
        }

        _flushTimer.Dispose();
        try
        {
            WriteState(_neutralState, _neutralState.Length);
        }
        catch (GamepadBackendUnavailableException)
        {
        }
        finally
        {
            _stream.Dispose();
            _client.Dispose();
        }
    }

    internal static byte[] EncodeState(RrrGamepadState state) =>
        EncodeState(RrrDeviceType.Xbox, state);

    internal static byte[] EncodeState(RrrDeviceType deviceType, RrrGamepadState state)
    {
        int size = deviceType switch
        {
            RrrDeviceType.Xbox => 20,
            RrrDeviceType.Ps4 => 31,
            RrrDeviceType.Ps5 => 33,
            _ => throw new RrrProtocolException($"unsupported gamepad profile: {deviceType}"),
        };
        byte[] encoded = new byte[size];
        EncodeStateInto(deviceType, state, encoded);
        return encoded;
    }

    internal static int EncodeStateInto(RrrDeviceType deviceType, RrrGamepadState state, Span<byte> destination) =>
        deviceType switch
        {
            RrrDeviceType.Xbox => EncodeXbox360State(state, destination),
            RrrDeviceType.Ps4 => EncodeDualShock4State(state, destination),
            RrrDeviceType.Ps5 => EncodeDualSenseState(state, destination),
            _ => throw new RrrProtocolException($"unsupported gamepad profile: {deviceType}"),
        };

    private static int EncodeXbox360State(RrrGamepadState state, Span<byte> encoded)
    {
        encoded[..20].Clear();
        BinaryPrimitives.WriteUInt32LittleEndian(encoded, MapXboxButtons(state));
        encoded[4] = state.LeftTrigger;
        encoded[5] = state.RightTrigger;
        // Protocole RRR : +Y = bas ; XInput : +Y = haut (négation sûre sur short.MinValue).
        BinaryPrimitives.WriteInt16LittleEndian(encoded.Slice(6, 2), state.LeftX);
        BinaryPrimitives.WriteInt16LittleEndian(encoded.Slice(8, 2), InvertAxisY(state.LeftY));
        BinaryPrimitives.WriteInt16LittleEndian(encoded.Slice(10, 2), state.RightX);
        BinaryPrimitives.WriteInt16LittleEndian(encoded.Slice(12, 2), InvertAxisY(state.RightY));
        return 20;
    }

    private static int EncodeDualShock4State(RrrGamepadState state, Span<byte> encoded)
    {
        // Format VIIPER dualshock4 : 31 octets LE (sticks int8, buttons u16, dpad u8, triggers u8,
        // 2×touch (u16 X, u16 Y, u8 active), gyro XYZ i16, accel XYZ i16).
        encoded[..31].Clear();
        encoded[0] = unchecked((byte)ScaleAxisToInt8(state.LeftX));
        encoded[1] = unchecked((byte)ScaleAxisToInt8(state.LeftY));
        encoded[2] = unchecked((byte)ScaleAxisToInt8(state.RightX));
        encoded[3] = unchecked((byte)ScaleAxisToInt8(state.RightY));
        BinaryPrimitives.WriteUInt16LittleEndian(encoded.Slice(4, 2), MapDualShock4Buttons(state));
        encoded[6] = SonyDpadMappings[state.Dpad];
        encoded[7] = state.LeftTrigger;
        encoded[8] = state.RightTrigger;
        return 31;
    }

    private static int EncodeDualSenseState(RrrGamepadState state, Span<byte> encoded)
    {
        // Format VIIPER dualsense : 33 octets LE (sticks int8, buttons u32, dpad u8, triggers u8,
        // 2×touch (u16 X, u16 Y, u8 active), gyro XYZ i16, accel XYZ i16).
        encoded[..33].Clear();
        encoded[0] = unchecked((byte)ScaleAxisToInt8(state.LeftX));
        encoded[1] = unchecked((byte)ScaleAxisToInt8(state.LeftY));
        encoded[2] = unchecked((byte)ScaleAxisToInt8(state.RightX));
        encoded[3] = unchecked((byte)ScaleAxisToInt8(state.RightY));
        BinaryPrimitives.WriteUInt32LittleEndian(encoded.Slice(4, 4), MapDualSenseButtons(state));
        encoded[8] = SonyDpadMappings[state.Dpad];
        encoded[9] = state.LeftTrigger;
        encoded[10] = state.RightTrigger;
        return 33;
    }

    internal static short InvertAxisY(short value) =>
        value == short.MinValue ? short.MaxValue : (short)-value;

    internal static sbyte ScaleAxisToInt8(short value)
    {
        int scaled = value >= 0
            ? (int)Math.Round(value / 32767.0 * 127.0)
            : (int)Math.Round(value / 32768.0 * 128.0);
        return (sbyte)Math.Clamp(scaled, sbyte.MinValue, sbyte.MaxValue);
    }

    private static uint MapXboxButtons(RrrGamepadState state)
    {
        ushort buttons = XboxDpadMappings[state.Dpad];
        foreach ((ushort source, ushort target) in XboxButtonMappings)
        {
            if ((state.Buttons & source) != 0)
            {
                buttons |= target;
            }
        }

        return buttons;
    }

    private static ushort MapDualShock4Buttons(RrrGamepadState state)
    {
        ushort buttons = 0;
        foreach ((ushort source, ushort target) in DualShock4ButtonMappings)
        {
            if ((state.Buttons & source) != 0)
            {
                buttons |= target;
            }
        }

        if (state.LeftTrigger > 0) buttons |= 0x0400;  // L2 digital
        if (state.RightTrigger > 0) buttons |= 0x0800; // R2 digital
        return buttons;
    }

    private static uint MapDualSenseButtons(RrrGamepadState state)
    {
        uint buttons = 0;
        foreach ((ushort source, uint target) in DualSenseButtonMappings)
        {
            if ((state.Buttons & source) != 0)
            {
                buttons |= target;
            }
        }

        if (state.LeftTrigger > 0) buttons |= 0x00000400;  // L2 digital
        if (state.RightTrigger > 0) buttons |= 0x00000800; // R2 digital
        return buttons;
    }

    private static string GetBusId(int apiPort)
    {
        using JsonDocument response = SendApiCommand(apiPort, "bus/list");
        JsonElement buses = GetArray(response.RootElement, "buses");
        if (buses.GetArrayLength() > 0)
        {
            return GetId(buses[0]);
        }

        using JsonDocument created = SendApiCommand(apiPort, "bus/create");
        return GetId(created.RootElement, "busId");
    }

    private static string GetDeviceId(int apiPort, string busId, ViiperDeviceProfile profile)
    {
        using JsonDocument response = SendApiCommand(apiPort, $"bus/{busId}/list");
        JsonElement devices = GetArray(response.RootElement, "devices");
        foreach (JsonElement device in devices.EnumerateArray())
        {
            if (device.TryGetProperty("type", out JsonElement type) &&
                type.ValueKind == JsonValueKind.String &&
                string.Equals(type.GetString(), profile.ViiperType, StringComparison.OrdinalIgnoreCase))
            {
                return GetId(device, "devId");
            }
        }

        // Aucun repli silencieux vers Xbox 360 : on demande exactement le profil natif.
        JsonDocument created;
        try
        {
            created = SendApiCommand(apiPort, $"bus/{busId}/add {{\"type\":\"{profile.ViiperType}\"}}");
        }
        catch (GamepadBackendUnavailableException exception)
        {
            throw new GamepadBackendUnavailableException(
                $"Impossible de créer le périphérique natif {profile.DisplayName} " +
                $"(type VIIPER '{profile.ViiperType}', VID 0x{profile.VendorId:X4} / PID 0x{profile.ProductId:X4}) : " +
                "vérifiez que VIIPER et le pilote usbip-win2 sont installés et supportent ce profil.",
                exception);
        }

        using (created)
        {
            if (created.RootElement.ValueKind == JsonValueKind.Object)
            {
                if (created.RootElement.TryGetProperty("error", out JsonElement errorElement))
                {
                    throw new GamepadBackendUnavailableException(
                        $"VIIPER ne peut pas créer {profile.DisplayName} ('{profile.ViiperType}') : {errorElement}. " +
                        "Aucun repli vers Xbox 360 n'a été effectué.");
                }

                if (created.RootElement.TryGetProperty("detail", out JsonElement detailElement))
                {
                    throw new GamepadBackendUnavailableException(
                        $"VIIPER ne peut pas créer {profile.DisplayName} ('{profile.ViiperType}') : {detailElement}. " +
                        "Aucun repli vers Xbox 360 n'a été effectué.");
                }
            }

            return GetId(created.RootElement, "devId");
        }
    }

    private static JsonDocument SendApiCommand(int apiPort, string command)
    {
        // bus/{id}/add auto-attache le périphérique via usbip.exe et prend ~2 s à 5 s sur Windows.
        using TcpClient client = new() { NoDelay = true, ReceiveTimeout = 10_000, SendTimeout = 5_000 };
        try
        {
            client.Connect(Loopback, apiPort);
            NetworkStream stream = client.GetStream();
            SendCommand(stream, command);
            using MemoryStream response = new();
            byte[] buffer = new byte[4096];
            int read;
            while ((read = stream.Read(buffer, 0, buffer.Length)) != 0)
            {
                response.Write(buffer, 0, read);
                if (response.Length > MaximumApiResponseLength)
                {
                    throw new GamepadBackendUnavailableException("VIIPER API response exceeded its size limit");
                }
            }

            try
            {
                return JsonDocument.Parse(response.ToArray());
            }
            catch (JsonException exception)
            {
                throw new GamepadBackendUnavailableException("VIIPER returned an invalid API response", exception);
            }
        }
        catch (SocketException exception)
        {
            throw new GamepadBackendUnavailableException(
                "VIIPER n'est pas joignable sur 127.0.0.1:3242 (pilote usbip-win2 ou service viiper.exe manquant).",
                exception);
        }
        catch (IOException exception) when (exception is not GamepadBackendUnavailableException)
        {
            throw new GamepadBackendUnavailableException("VIIPER API request failed", exception);
        }
    }

    private static JsonElement GetArray(JsonElement root, string propertyName)
    {
        if (root.ValueKind != JsonValueKind.Object ||
            !root.TryGetProperty(propertyName, out JsonElement value) ||
            value.ValueKind != JsonValueKind.Array)
        {
            throw new GamepadBackendUnavailableException($"VIIPER response is missing '{propertyName}'");
        }

        return value;
    }

    private static string GetId(JsonElement element, string? propertyName = null)
    {
        JsonElement value = element;
        if (propertyName is not null &&
            (element.ValueKind != JsonValueKind.Object ||
             !element.TryGetProperty(propertyName, out value)))
        {
            throw new GamepadBackendUnavailableException($"VIIPER response is missing '{propertyName}'");
        }

        string id = value.ValueKind switch
        {
            JsonValueKind.String => value.GetString() ??
                throw new GamepadBackendUnavailableException("VIIPER returned an empty identifier"),
            JsonValueKind.Number => value.GetRawText(),
            _ => throw new GamepadBackendUnavailableException("VIIPER returned an invalid identifier"),
        };
        if (id.Length == 0 || id.Any(character =>
                !char.IsAsciiLetterOrDigit(character) && character is not ('-' or '_')))
        {
            throw new GamepadBackendUnavailableException("VIIPER returned an invalid identifier");
        }

        return id;
    }

    private static void SendCommand(NetworkStream stream, string command)
    {
        byte[] encoded = Encoding.UTF8.GetBytes(command + '\0');
        stream.Write(encoded, 0, encoded.Length);
    }

    private void WriteState(byte[] state, int length)
    {
        try
        {
            _stream.Write(state, 0, length);
        }
        catch (IOException exception)
        {
            throw new GamepadBackendUnavailableException("VIIPER gamepad stream was interrupted", exception);
        }
    }
}

internal sealed class GamepadBackendUnavailableException(string message, Exception? innerException = null)
    : IOException(message, innerException);
