using System.Buffers.Binary;
using System.Net;
using System.Net.Sockets;
using System.Text;
using System.Text.Json;

using Rrr.Companion.Protocol;

namespace Rrr.Companion.Input;

internal sealed class ViiperGamepadInjector : IRrrGamepadInjector
{
    private const int DefaultApiPort = 3242;
    private const int MaximumApiResponseLength = 1024 * 1024;
    private static readonly IPAddress Loopback = IPAddress.Loopback;
    private static readonly (ushort Source, ushort Target)[] ButtonMappings =
    [
        (1 << 0, 0x1000), // A
        (1 << 1, 0x2000), // B
        (1 << 2, 0x4000), // X
        (1 << 3, 0x8000), // Y
        (1 << 4, 0x0100), // Left shoulder
        (1 << 5, 0x0200), // Right shoulder
        (1 << 6, 0x0020), // Back
        (1 << 7, 0x0010), // Start
        (1 << 8, 0x0040), // Left thumb
        (1 << 9, 0x0080), // Right thumb
        (1 << 10, 0x0400), // Guide
    ];
    private static readonly ushort[] DpadMappings = [0, 0x0001, 0x0009, 0x0008, 0x000a, 0x0002, 0x0006, 0x0004, 0x0005];
    private static readonly byte[] NeutralState = EncodeState(new RrrGamepadState(0, 0, 0, 0, 0, 0, 0, 0));

    private readonly TcpClient _client;
    private readonly NetworkStream _stream;
    private bool _disposed;

    public ViiperGamepadInjector(int apiPort = DefaultApiPort)
    {
        string busId = GetBusId(apiPort);
        string deviceId = GetDeviceId(apiPort, busId);
        _client = new TcpClient { NoDelay = true, SendTimeout = 2_000 };
        try
        {
            _client.Connect(Loopback, apiPort);
            _stream = _client.GetStream();
            SendCommand(_stream, $"bus/{busId}/{deviceId}");
        }
        catch (SocketException exception)
        {
            _client.Dispose();
            throw new GamepadBackendUnavailableException("VIIPER rejected the gamepad stream connection", exception);
        }
        catch (IOException exception)
        {
            _client.Dispose();
            throw new GamepadBackendUnavailableException("VIIPER gamepad stream could not be opened", exception);
        }
    }

    public void Apply(RrrGamepadState state)
    {
        ObjectDisposedException.ThrowIf(_disposed, this);
        WriteState(EncodeState(state));
    }

    public void ReleaseAll()
    {
        ObjectDisposedException.ThrowIf(_disposed, this);
        WriteState(NeutralState);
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
            WriteState(NeutralState);
        }
        finally
        {
            _stream.Dispose();
            _client.Dispose();
        }
    }

    internal static byte[] EncodeState(RrrGamepadState state)
    {
        byte[] encoded = new byte[20];
        BinaryPrimitives.WriteUInt32LittleEndian(encoded, MapButtons(state));
        encoded[4] = state.LeftTrigger;
        encoded[5] = state.RightTrigger;
        // RRR : Y négatif = haut. XInput : Y positif = haut. On inverse Y pour VIIPER.
        BinaryPrimitives.WriteInt16LittleEndian(encoded.AsSpan(6, 2), state.LeftX);
        BinaryPrimitives.WriteInt16LittleEndian(encoded.AsSpan(8, 2), unchecked((short)-state.LeftY));
        BinaryPrimitives.WriteInt16LittleEndian(encoded.AsSpan(10, 2), state.RightX);
        BinaryPrimitives.WriteInt16LittleEndian(encoded.AsSpan(12, 2), unchecked((short)-state.RightY));
        return encoded;
    }

    private static uint MapButtons(RrrGamepadState state)
    {
        ushort buttons = DpadMappings[state.Dpad];
        foreach ((ushort source, ushort target) in ButtonMappings)
        {
            if ((state.Buttons & source) != 0)
            {
                buttons |= target;
            }
        }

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

    private static string GetDeviceId(int apiPort, string busId)
    {
        using JsonDocument response = SendApiCommand(apiPort, $"bus/{busId}/list");
        JsonElement devices = GetArray(response.RootElement, "devices");
        foreach (JsonElement device in devices.EnumerateArray())
        {
            if (device.TryGetProperty("type", out JsonElement type) &&
                type.ValueKind == JsonValueKind.String &&
                type.GetString() == "xbox360")
            {
                return GetId(device, "devId");
            }
        }

        using JsonDocument created = SendApiCommand(apiPort, $"bus/{busId}/add {{\"type\":\"xbox360\"}}");
        return GetId(created.RootElement, "devId");
    }

    private static JsonDocument SendApiCommand(int apiPort, string command)
    {
        using TcpClient client = new() { NoDelay = true, ReceiveTimeout = 2_000, SendTimeout = 2_000 };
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
            throw new GamepadBackendUnavailableException("VIIPER is not available on the local PC", exception);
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

    private void WriteState(byte[] state)
    {
        try
        {
            _stream.Write(state, 0, state.Length);
        }
        catch (IOException exception)
        {
            throw new GamepadBackendUnavailableException("VIIPER gamepad stream was interrupted", exception);
        }
    }
}

internal sealed class GamepadBackendUnavailableException(string message, Exception? innerException = null)
    : IOException(message, innerException);
