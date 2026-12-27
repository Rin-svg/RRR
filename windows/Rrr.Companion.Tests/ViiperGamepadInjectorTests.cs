using System.Collections.Concurrent;
using System.Net;
using System.Net.Sockets;
using System.Text;
using Rrr.Companion.Input;
using Rrr.Companion.Protocol;
using Xunit;

namespace Rrr.Companion.Tests;

public sealed class ViiperGamepadInjectorTests
{
    [Fact]
    public async Task CreatesVirtualXboxDevice_SendsMappedState_AndReleasesItOnDispose()
    {
        using TcpListener listener = new(IPAddress.Loopback, 0);
        listener.Start();
        int port = ((IPEndPoint)listener.LocalEndpoint).Port;
        using CancellationTokenSource timeout = new(TimeSpan.FromSeconds(10));
        ConcurrentQueue<string> commands = new();
        Task<byte[][]> server = ServeViiperAsync(listener, commands, timeout.Token);

        RrrGamepadState state = new(
            0x07ff,
            2,
            short.MinValue,
            short.MaxValue,
            -1,
            1,
            0x40,
            0xc0);
        ViiperGamepadInjector injector = new(RrrDeviceType.Xbox, port);
        injector.Apply(state);
        injector.Dispose();

        byte[][] packets = await server.WaitAsync(timeout.Token);
        Assert.Equal(
            ["bus/list", "bus/create", "bus/test-bus/list", "bus/test-bus/add {\"type\":\"xbox360\"}", "bus/test-bus/test-pad"],
            commands);
        Assert.Equal(
            [0xf9, 0xf7, 0x00, 0x00, 0x40, 0xc0, 0x00, 0x80, 0x01, 0x80, 0xff, 0xff, 0xff, 0xff, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00],
            packets[0]);
        Assert.Equal(20, packets[1].Length);
        Assert.All(packets[1], value => Assert.Equal(0, value));
    }

    [Fact]
    public async Task ReusesExistingVirtualXboxDevice()
    {
        using TcpListener listener = new(IPAddress.Loopback, 0);
        listener.Start();
        int port = ((IPEndPoint)listener.LocalEndpoint).Port;
        using CancellationTokenSource timeout = new(TimeSpan.FromSeconds(10));
        ConcurrentQueue<string> commands = new();
        Task<byte[]> server = ServeExistingDeviceAsync(listener, commands, timeout.Token);

        using (ViiperGamepadInjector injector = new(RrrDeviceType.Xbox, port))
        {
        }

        byte[] releasedState = await server.WaitAsync(timeout.Token);
        Assert.Equal(
            ["bus/list", "bus/existing-bus/list", "bus/existing-bus/existing-pad"],
            commands);
        Assert.Equal(20, releasedState.Length);
        Assert.All(releasedState, value => Assert.Equal(0, value));
    }

    [Theory]
    [InlineData(0, 0x0000)]
    [InlineData(1, 0x0001)]
    [InlineData(2, 0x0009)]
    [InlineData(3, 0x0008)]
    [InlineData(4, 0x000a)]
    [InlineData(5, 0x0002)]
    [InlineData(6, 0x0006)]
    [InlineData(7, 0x0004)]
    [InlineData(8, 0x0005)]
    public void MapsRrrDpadDirectionsToXInput(int direction, int expected)
    {
        RrrGamepadState state = new(0, (byte)direction, 0, 0, 0, 0, 0, 0);

        byte[] encoded = ViiperGamepadInjector.EncodeState(state);

        Assert.Equal((byte)expected, encoded[0]);
        Assert.Equal((byte)(expected >> 8), encoded[1]);
    }

    [Theory]
    [InlineData(0, 0)]
    [InlineData(32767, -32767)]
    [InlineData(-32767, 32767)]
    [InlineData(short.MinValue, short.MaxValue)]
    [InlineData(-1000, 1000)]
    public void InvertsStickYAxesFromRrrToXInput(short rrrY, short expectedXInputY)
    {
        RrrGamepadState state = new(0, 0, 1234, rrrY, -5678, rrrY, 0, 0);

        byte[] encoded = ViiperGamepadInjector.EncodeState(state);

        Assert.Equal(1234, BitConverter.ToInt16(encoded, 6));
        Assert.Equal(expectedXInputY, BitConverter.ToInt16(encoded, 8));
        Assert.Equal(-5678, BitConverter.ToInt16(encoded, 10));
        Assert.Equal(expectedXInputY, BitConverter.ToInt16(encoded, 12));
    }

    [Theory]
    [InlineData(RrrDeviceType.ArcadeXbox, "xbox360", 20)]
    [InlineData(RrrDeviceType.ArcadePs4, "dualshock4", 31)]
    public void ArcadeStickUsesTheChosenCompatibleProfile(
        RrrDeviceType requested,
        string expectedViiperType,
        int expectedPacketSize)
    {
        ViiperDeviceProfile profile = ViiperGamepadInjector.ResolveProfile(requested);
        Assert.Equal(expectedViiperType, profile.ViiperType);
        Assert.Equal(expectedPacketSize, profile.PacketSize);
    }

    [Fact]
    public void EncodesDualShock4ProfileWithNativeTouchpadShareAndDpad()
    {
        ViiperDeviceProfile profile = ViiperGamepadInjector.ResolveProfile(RrrDeviceType.Ps4);
        Assert.Equal("dualshock4", profile.ViiperType);
        Assert.Equal((ushort)0x054C, profile.VendorId);
        Assert.Equal((ushort)0x09CC, profile.ProductId);
        Assert.Equal(31, profile.PacketSize);
        Assert.True(profile.SupportsNativeTouchpad);
        Assert.False(profile.SupportsNativeMute);

        RrrGamepadState state = new(
            Buttons: (ushort)(
                RrrGamepadButtons.Guide |
                RrrGamepadButtons.Touchpad |
                RrrGamepadButtons.A |
                RrrGamepadButtons.Back |
                RrrGamepadButtons.Start |
                RrrGamepadButtons.LeftThumb |
                RrrGamepadButtons.RightThumb),
            Dpad: 2, // Haut-droite => 0x01 | 0x08 = 0x09
            LeftX: short.MinValue,
            LeftY: short.MaxValue,
            RightX: 0,
            RightY: 0,
            LeftTrigger: 128,
            RightTrigger: 0);

        byte[] encoded = ViiperGamepadInjector.EncodeState(RrrDeviceType.Ps4, state);
        Assert.Equal(31, encoded.Length);
        Assert.Equal(unchecked((byte)(sbyte)-128), encoded[0]);
        Assert.Equal((byte)127, encoded[1]);
        ushort buttons = BitConverter.ToUInt16(encoded, 4);
        Assert.Equal(
            (ushort)(0x0001 | 0x0002 | 0x0020 | 0x1000 | 0x2000 | 0x4000 | 0x8000 | 0x0400),
            buttons);
        Assert.Equal((byte)0x09, encoded[6]);
        Assert.Equal((byte)128, encoded[7]);
        Assert.Equal((byte)0, encoded[8]);
    }

    [Fact]
    public void EncodesDualSenseProfileWithNativeTouchpadMuteCreateAndDpad()
    {
        ViiperDeviceProfile profile = ViiperGamepadInjector.ResolveProfile(RrrDeviceType.Ps5);
        Assert.Equal("dualsense", profile.ViiperType);
        Assert.Equal((ushort)0x054C, profile.VendorId);
        Assert.Equal((ushort)0x0CE6, profile.ProductId);
        Assert.Equal(33, profile.PacketSize);
        Assert.True(profile.SupportsNativeTouchpad);
        Assert.True(profile.SupportsNativeMute);

        RrrGamepadState state = new(
            Buttons: (ushort)(
                RrrGamepadButtons.Guide |
                RrrGamepadButtons.Touchpad |
                RrrGamepadButtons.Mute |
                RrrGamepadButtons.Back |
                RrrGamepadButtons.Start |
                RrrGamepadButtons.B),
            Dpad: 6, // Bas-gauche => 0x02 | 0x04 = 0x06
            LeftX: 0,
            LeftY: short.MinValue,
            RightX: short.MaxValue,
            RightY: 0,
            LeftTrigger: 0,
            RightTrigger: 255);

        byte[] encoded = ViiperGamepadInjector.EncodeState(RrrDeviceType.Ps5, state);
        Assert.Equal(33, encoded.Length);
        Assert.Equal((byte)0, encoded[0]);
        Assert.Equal(unchecked((byte)(sbyte)-128), encoded[1]);
        Assert.Equal((byte)127, encoded[2]);
        uint buttons = BitConverter.ToUInt32(encoded, 4);
        Assert.Equal(
            0x00010000u | 0x00020000u | 0x00040000u | 0x00001000u | 0x00002000u | 0x00000040u | 0x00000800u,
            buttons);
        Assert.Equal((byte)0x06, encoded[8]);
        Assert.Equal((byte)0, encoded[9]);
        Assert.Equal((byte)255, encoded[10]);
    }

    [Fact]
    public async Task RejectsDualSenseWhenViiperReturnsErrorWithoutFallingBackToXbox()
    {
        using TcpListener listener = new(IPAddress.Loopback, 0);
        listener.Start();
        int port = ((IPEndPoint)listener.LocalEndpoint).Port;
        using CancellationTokenSource timeout = new(TimeSpan.FromSeconds(10));
        ConcurrentQueue<string> commands = new();

        Task server = Task.Run(async () =>
        {
            string[] responses =
            [
                "{\"buses\":[\"bus1\"]}",
                "{\"devices\":[]}",
                "{\"error\":\"unsupported device type: dualsense\"}",
            ];
            foreach (string responseText in responses)
            {
                using TcpClient client = await listener.AcceptTcpClientAsync(timeout.Token);
                NetworkStream stream = client.GetStream();
                commands.Enqueue(await ReadCommandAsync(stream, timeout.Token));
                await stream.WriteAsync(Encoding.UTF8.GetBytes(responseText), timeout.Token);
            }
        }, timeout.Token);

        GamepadBackendUnavailableException ex = Assert.Throws<GamepadBackendUnavailableException>(
            () => new ViiperGamepadInjector(RrrDeviceType.Ps5, port));
        await server.WaitAsync(timeout.Token);
        Assert.Contains("DualSense", ex.Message);
        Assert.Contains("Aucun repli", ex.Message);
        Assert.Equal(
            ["bus/list", "bus/bus1/list", "bus/bus1/add {\"type\":\"dualsense\"}"],
            commands);
    }

    [Theory]
    [InlineData(RrrDeviceType.Ps4, "dualshock4", "Manette PS4 non disponible sur ce PC : mode Xbox 360 activé automatiquement pour que vous puissiez jouer tout de suite.")]
    [InlineData(RrrDeviceType.Ps5, "dualsense", "Manette PS5 non disponible sur ce PC : mode Xbox 360 activé automatiquement pour que vous puissiez jouer tout de suite.")]
    public async Task CreateWithFallback_SwitchesToXbox360WithClearFrenchMessage(
        RrrDeviceType requested,
        string nativeViiperType,
        string expectedFrenchMessage)
    {
        using TcpListener listener = new(IPAddress.Loopback, 0);
        listener.Start();
        int port = ((IPEndPoint)listener.LocalEndpoint).Port;
        using CancellationTokenSource timeout = new(TimeSpan.FromSeconds(10));
        ConcurrentQueue<string> commands = new();
        List<string> messages = [];

        Task server = Task.Run(async () =>
        {
            string[] responses =
            [
                "{\"buses\":[\"bus1\"]}",
                "{\"devices\":[]}",
                $"{{\"error\":\"unsupported device type: {nativeViiperType}\"}}",
                "{\"buses\":[\"bus1\"]}",
                "{\"devices\":[]}",
                "{\"devId\":\"xbox-pad\"}",
            ];
            foreach (string responseText in responses)
            {
                using TcpClient client = await listener.AcceptTcpClientAsync(timeout.Token);
                NetworkStream stream = client.GetStream();
                commands.Enqueue(await ReadCommandAsync(stream, timeout.Token));
                await stream.WriteAsync(Encoding.UTF8.GetBytes(responseText), timeout.Token);
            }

            using TcpClient gamepad = await listener.AcceptTcpClientAsync(timeout.Token);
            NetworkStream gamepadStream = gamepad.GetStream();
            commands.Enqueue(await ReadCommandAsync(gamepadStream, timeout.Token));
            byte[] released = new byte[20];
            await ReadExactlyAsync(gamepadStream, released, timeout.Token);
        }, timeout.Token);

        using (ViiperGamepadInjector injector = ViiperGamepadInjector.CreateWithFallback(
            requested,
            port,
            messages.Add))
        {
            Assert.Equal(RrrDeviceType.Xbox, injector.Profile.DeviceType);
            Assert.Equal("xbox360", injector.Profile.ViiperType);
        }

        await server.WaitAsync(timeout.Token);
        Assert.Single(messages);
        Assert.Equal(expectedFrenchMessage, messages[0]);
        Assert.Contains($"bus/bus1/add {{\"type\":\"{nativeViiperType}\"}}", commands);
        Assert.Contains("bus/bus1/add {\"type\":\"xbox360\"}", commands);
    }

    [Fact]
    public void ShareButtonIsNeutralInXbox360XInputEncoding()
    {
        RrrGamepadState baseline = new(0, 0, 0, 0, 0, 0, 0, 0);
        RrrGamepadState withShare = new(RrrGamepadButtons.Share, 0, 0, 0, 0, 0, 0, 0);

        byte[] expected = ViiperGamepadInjector.EncodeState(RrrDeviceType.Xbox, baseline);
        byte[] actual = ViiperGamepadInjector.EncodeState(RrrDeviceType.Xbox, withShare);

        Assert.Equal(expected, actual);
        Assert.All(actual, b => Assert.Equal(0, b));
    }

    [Theory]
    [InlineData(RrrDeviceType.Xbox, 20)]
    [InlineData(RrrDeviceType.Ps4, 31)]
    [InlineData(RrrDeviceType.Ps5, 33)]
    public void EncodeStateInto_MatchesEncodeState_WithoutExtraBytes(RrrDeviceType type, int expectedSize)
    {
        RrrGamepadState state = new(
            Buttons: (ushort)(
                RrrGamepadButtons.A |
                RrrGamepadButtons.B |
                RrrGamepadButtons.Guide |
                RrrGamepadButtons.Touchpad |
                RrrGamepadButtons.Mute),
            Dpad: 3,
            LeftX: 12345,
            LeftY: -23456,
            RightX: -32768,
            RightY: 32767,
            LeftTrigger: 180,
            RightTrigger: 90);

        byte[] expected = ViiperGamepadInjector.EncodeState(type, state);
        byte[] reusable = new byte[expectedSize];
        Array.Fill(reusable, (byte)0xff);

        int written = ViiperGamepadInjector.EncodeStateInto(type, state, reusable);

        Assert.Equal(expectedSize, written);
        Assert.Equal(expected, reusable);
    }

    [Fact]
    public async Task TracksSentReportCountAndViiperTarget()
    {
        using TcpListener listener = new(IPAddress.Loopback, 0);
        listener.Start();
        int port = ((IPEndPoint)listener.LocalEndpoint).Port;
        using CancellationTokenSource timeout = new(TimeSpan.FromSeconds(10));
        ConcurrentQueue<string> commands = new();
        Task<byte[][]> server = ServeViiperAsync(listener, commands, timeout.Token);

        RrrGamepadState state = new(RrrGamepadButtons.A, 0, 0, 0, 0, 0, 0, 0);
        using (ViiperGamepadInjector injector = new(RrrDeviceType.Xbox, port))
        {
            Assert.Equal("bus/test-bus/test-pad", injector.ViiperTarget);
            Assert.Equal(0, injector.SentReportCount);
            injector.Apply(state);
            Assert.Equal(1, injector.SentReportCount);
        }

        await server.WaitAsync(timeout.Token);
    }

    [Fact]
    public void MapsRrrSticksToXInputConvention()
    {
        RrrGamepadState state = new(0, 0, 1000, -2000, -3000, 4000, 0, 0);

        byte[] encoded = ViiperGamepadInjector.EncodeState(state);

        Assert.Equal(1000, BitConverter.ToInt16(encoded, 6));
        Assert.Equal(2000, BitConverter.ToInt16(encoded, 8));
        Assert.Equal(-3000, BitConverter.ToInt16(encoded, 10));
        Assert.Equal(-4000, BitConverter.ToInt16(encoded, 12));
    }

    private static async Task<byte[][]> ServeViiperAsync(
        TcpListener listener,
        ConcurrentQueue<string> commands,
        CancellationToken cancellationToken)
    {
        string[] responses =
        [
            "{\"buses\":[]}",
            "{\"busId\":\"test-bus\"}",
            "{\"devices\":[]}",
            "{\"devId\":\"test-pad\"}",
        ];
        for (int index = 0; index < responses.Length; index++)
        {
            using TcpClient client = await listener.AcceptTcpClientAsync(cancellationToken);
            NetworkStream stream = client.GetStream();
            commands.Enqueue(await ReadCommandAsync(stream, cancellationToken));
            byte[] response = Encoding.UTF8.GetBytes(responses[index]);
            await stream.WriteAsync(response, cancellationToken);
        }

        using TcpClient gamepad = await listener.AcceptTcpClientAsync(cancellationToken);
        NetworkStream gamepadStream = gamepad.GetStream();
        commands.Enqueue(await ReadCommandAsync(gamepadStream, cancellationToken));
        byte[][] packets = new byte[2][];
        for (int index = 0; index < packets.Length; index++)
        {
            packets[index] = new byte[20];
            await ReadExactlyAsync(gamepadStream, packets[index], cancellationToken);
        }

        return packets;
    }

    private static async Task<byte[]> ServeExistingDeviceAsync(
        TcpListener listener,
        ConcurrentQueue<string> commands,
        CancellationToken cancellationToken)
    {
        string[] requests = ["bus/list", "bus/existing-bus/list"];
        string[] responses =
        [
            "{\"buses\":[\"existing-bus\"]}",
            "{\"devices\":[{\"type\":\"xbox360\",\"devId\":\"existing-pad\"}]}",
        ];
        for (int index = 0; index < requests.Length; index++)
        {
            using TcpClient client = await listener.AcceptTcpClientAsync(cancellationToken);
            NetworkStream stream = client.GetStream();
            commands.Enqueue(await ReadCommandAsync(stream, cancellationToken));
            await stream.WriteAsync(Encoding.UTF8.GetBytes(responses[index]), cancellationToken);
        }

        using TcpClient gamepad = await listener.AcceptTcpClientAsync(cancellationToken);
        NetworkStream gamepadStream = gamepad.GetStream();
        commands.Enqueue(await ReadCommandAsync(gamepadStream, cancellationToken));
        byte[] releasedState = new byte[20];
        await ReadExactlyAsync(gamepadStream, releasedState, cancellationToken);
        return releasedState;
    }

    private static async Task<string> ReadCommandAsync(
        NetworkStream stream,
        CancellationToken cancellationToken)
    {
        using MemoryStream command = new();
        byte[] buffer = new byte[1];
        while (true)
        {
            int read = await stream.ReadAsync(buffer, cancellationToken);
            if (read == 0 || buffer[0] == 0)
            {
                return Encoding.UTF8.GetString(command.ToArray());
            }

            command.WriteByte(buffer[0]);
        }
    }

    private static async Task ReadExactlyAsync(
        NetworkStream stream,
        byte[] destination,
        CancellationToken cancellationToken)
    {
        int offset = 0;
        while (offset < destination.Length)
        {
            int read = await stream.ReadAsync(destination.AsMemory(offset), cancellationToken);
            if (read == 0)
            {
                throw new EndOfStreamException("VIIPER stream closed before the complete state was read");
            }

            offset += read;
        }
    }
}
