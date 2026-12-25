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
        ViiperGamepadInjector injector = new(port);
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

        using (ViiperGamepadInjector injector = new(port))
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
