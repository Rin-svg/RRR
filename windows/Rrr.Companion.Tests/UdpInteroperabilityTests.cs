using System.Buffers.Binary;
using System.Net;
using System.Net.Sockets;
using System.Runtime.Versioning;
using Rrr.Companion;
using Rrr.Companion.Input;
using Rrr.Companion.Protocol;
using Rrr.Companion.Security;
using Xunit;

namespace Rrr.Companion.Tests;

[SupportedOSPlatform("windows")]
public sealed class UdpInteroperabilityTests
{
    [Fact]
    public async Task DiscoveryRequestAdvertisesCompanionIdentity()
    {
        string temporaryDirectory = Path.Combine(Path.GetTempPath(), $"rrr-test-{Guid.NewGuid():N}");
        Directory.CreateDirectory(temporaryDirectory);
        using CancellationTokenSource cancellation = new(TimeSpan.FromSeconds(5));
        byte[] companionId = Enumerable.Range(0, 16).Select(value => (byte)value).ToArray();
        const ulong bluetoothAddress = 0x001a7dda7113;
        UdpCompanionServer server = new(
            0,
            new PairingStore(Path.Combine(temporaryDirectory, "pairings.json")),
            new PairingCodeManager(() => "482913"),
            companionId: companionId,
            bluetoothAddress: bluetoothAddress);
        Task serverTask = server.RunAsync(cancellation.Token);

        try
        {
            using UdpClient phone = new(new IPEndPoint(IPAddress.Loopback, 0));
            IPEndPoint companion = new(IPAddress.Loopback, server.LocalPort);
            byte[] request = RrrFrame.Create(RrrMessageType.Discover, 0, 0, [0x01]);
            await phone.SendAsync(request, companion, cancellation.Token);

            byte[] response = (await phone.ReceiveAsync(cancellation.Token)).Buffer;
            RrrDiscoveredCompanion discovered =
                RrrDiscoveryCodec.DecodeResponse(RrrFrame.Decode(response));

            Assert.Equal(companionId, discovered.CompanionId);
            Assert.Equal(Environment.MachineName, discovered.Name);
            Assert.Equal(bluetoothAddress, discovered.BluetoothAddress);
        }
        finally
        {
            cancellation.Cancel();
            try
            {
                await serverTask;
            }
            catch (OperationCanceledException)
            {
            }

            await server.DisposeAsync();
            Directory.Delete(temporaryDirectory, recursive: true);
        }
    }

    [Fact]
    public async Task PhoneHandshake_OpensEncryptedSession_AndGamepadReady()
    {
        string temporaryDirectory = Path.Combine(Path.GetTempPath(), $"rrr-test-{Guid.NewGuid():N}");
        Directory.CreateDirectory(temporaryDirectory);
        string storePath = Path.Combine(temporaryDirectory, "pairings.json");
        using CancellationTokenSource cancellation = new(TimeSpan.FromSeconds(15));
        UdpCompanionServer? server = null;
        Task? serverTask = null;
        TestInputInjector inputInjector = new();
        TestGamepadInjector gamepadInjector = new();

        try
        {
            server = new UdpCompanionServer(
                0,
                new PairingStore(storePath),
                new PairingCodeManager(() => "482913"),
                () => inputInjector,
                _ => gamepadInjector);
            serverTask = server.RunAsync(cancellation.Token);
            using UdpClient phone = new(new IPEndPoint(IPAddress.Loopback, 0));
            IPEndPoint companion = new(IPAddress.Loopback, server.LocalPort);

            byte[] helloPayload = new byte[34];
            helloPayload[0] = 1;
            helloPayload[1] = 1;
            Random.Shared.NextBytes(helloPayload.AsSpan(2));
            byte[] hello = RrrFrame.Create(RrrMessageType.Hello, 0, 0, helloPayload);
            await phone.SendAsync(hello, companion, cancellation.Token);

            byte[] helloAck = (await phone.ReceiveAsync(cancellation.Token)).Buffer;
            RrrPacket ackPacket = RrrFrame.Decode(helloAck);
            using JpakeParticipant participant = new(
                JpakeRole.Phone,
                ackPacket.SessionId,
                hello,
                helloAck,
                "482913");

            await phone.SendAsync(participant.CreateStage01(), companion, cancellation.Token);
            byte[] stage02 = (await phone.ReceiveAsync(cancellation.Token)).Buffer;
            byte[] stage03 = participant.ProcessStage02(stage02);
            await phone.SendAsync(stage03, companion, cancellation.Token);
            byte[] stage04 = participant.CreateStage04();
            await phone.SendAsync(stage04, companion, cancellation.Token);
            _ = await phone.ReceiveAsync(cancellation.Token);
            await Task.Delay(350, cancellation.Token);
            await phone.SendAsync(stage03, companion, cancellation.Token);
            await phone.SendAsync(stage04, companion, cancellation.Token);
            byte[] stage05 = (await phone.ReceiveAsync(cancellation.Token)).Buffer;
            JpakeSessionKeys keys = participant.VerifyStage05(stage05);

            using RrrSessionCipher cipher = RrrSessionCipher.FromPrk(
                ackPacket.SessionId,
                RrrSessionRole.Phone,
                keys.Prk);
            byte[] openFrame = cipher.Seal(RrrMessageType.Open, [(byte)RrrDeviceType.Desktop]);
            await phone.SendAsync(openFrame, companion, cancellation.Token);
            byte[] readyFrame = (await phone.ReceiveAsync(cancellation.Token)).Buffer;
            Assert.Equal(RrrMessageType.Ready, RrrFrame.Decode(readyFrame).Type);

            await Task.Delay(350, cancellation.Token);
            await phone.SendAsync(openFrame, companion, cancellation.Token);
            byte[] retransmittedReady = (await phone.ReceiveAsync(cancellation.Token)).Buffer;
            Assert.Equal(readyFrame, retransmittedReady);
            Assert.True(cipher.TryOpen(retransmittedReady, out RrrPacket? readyPacket, out byte[]? readyPayload));
            Assert.Equal(RrrMessageType.Ready, readyPacket!.Type);
            Assert.Empty(readyPayload!);

            await phone.SendAsync(
                cipher.Seal(RrrMessageType.State, [0x01, 0x01, 0x00, 0x01, 0x04]),
                companion,
                cancellation.Token);
            await phone.SendAsync(
                cipher.Seal(RrrMessageType.State, [
                    0x01, 0x02, 0x01,
                    0x00, 0x00, 0x00, 0x64,
                    0x00, 0x00, 0x00, 0xc8,
                    0x00, 0x00, 0x00, 0x03,
                    0x00, 0x00, 0x00, 0x00,
                ]),
                companion,
                cancellation.Token);
            byte[] pingToken = [0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08];
            await phone.SendAsync(cipher.Seal(RrrMessageType.Ping, pingToken), companion, cancellation.Token);
            byte[] pongFrame = (await phone.ReceiveAsync(cancellation.Token)).Buffer;
            Assert.True(cipher.TryOpen(pongFrame, out RrrPacket? pongPacket, out byte[]? pongPayload));
            Assert.Equal(RrrMessageType.Pong, pongPacket!.Type);
            Assert.Equal(pingToken, pongPayload);
            Assert.Single(inputInjector.KeyboardStates);
            Assert.Equal([0x04], inputInjector.KeyboardStates[0].Usages);
            Assert.Single(inputInjector.MouseStates);
            Assert.Equal(0x01, inputInjector.MouseStates[0].Buttons);
            Assert.Equal(100, inputInjector.MouseStates[0].X);
            Assert.Equal(200, inputInjector.MouseStates[0].Y);
            Assert.Equal(0, inputInjector.ReleaseAllCount);

            await Task.Delay(350, cancellation.Token);
            Assert.Equal(1, inputInjector.ReleaseAllCount);
            await phone.SendAsync(
                cipher.Seal(RrrMessageType.Ping, pingToken),
                companion,
                cancellation.Token);
            byte[] recoveredPong = (await phone.ReceiveAsync(cancellation.Token)).Buffer;
            Assert.True(cipher.TryOpen(recoveredPong, out RrrPacket? recoveredPongPacket, out _));
            Assert.Equal(RrrMessageType.Pong, recoveredPongPacket!.Type);
            await phone.SendAsync(
                cipher.Seal(RrrMessageType.State, [0x01, 0x01, 0x00, 0x01, 0x05]),
                companion,
                cancellation.Token);
            await phone.SendAsync(
                cipher.Seal(RrrMessageType.Ping, pingToken),
                companion,
                cancellation.Token);
            _ = await phone.ReceiveAsync(cancellation.Token);
            Assert.Equal(2, inputInjector.KeyboardStates.Count);
            Assert.Equal(1, inputInjector.ReleaseAllCount);

            await phone.SendAsync(
                cipher.Seal(RrrMessageType.Open, [(byte)RrrDeviceType.Xbox]),
                companion,
                cancellation.Token);
            byte[] encodedReady = (await phone.ReceiveAsync(cancellation.Token)).Buffer;

            Assert.True(cipher.TryOpen(encodedReady, out RrrPacket? xboxReadyPacket, out byte[]? xboxReadyPayload));
            Assert.Equal(RrrMessageType.Ready, xboxReadyPacket!.Type);
            Assert.Empty(xboxReadyPayload!);
            Assert.True(File.Exists(storePath));
            await Task.Delay(350, cancellation.Token);
            Assert.Equal(0, gamepadInjector.ReleaseAllCount);

            byte[] reconnectPayload = (byte[])helloPayload.Clone();
            Random.Shared.NextBytes(reconnectPayload.AsSpan(18));
            byte[] reconnectHello = RrrFrame.Create(RrrMessageType.Hello, 0, 0, reconnectPayload);
            await phone.SendAsync(reconnectHello, companion, cancellation.Token);
            byte[] reconnectAck = (await phone.ReceiveAsync(cancellation.Token)).Buffer;
            RrrPacket reconnectAckPacket = RrrFrame.Decode(reconnectAck);
            Assert.Equal(1, reconnectAckPacket.Payload[1]);

            using JpakeParticipant reconnectParticipant = new(
                JpakeRole.Phone,
                reconnectAckPacket.SessionId,
                reconnectHello,
                reconnectAck,
                JpakeParticipant.FormatPairingPassword(keys.PairingMaster));
            await phone.SendAsync(reconnectParticipant.CreateStage01(), companion, cancellation.Token);
            byte[] reconnectStage02 = (await phone.ReceiveAsync(cancellation.Token)).Buffer;
            byte[] reconnectStage03 = reconnectParticipant.ProcessStage02(reconnectStage02);
            await phone.SendAsync(reconnectStage03, companion, cancellation.Token);
            await phone.SendAsync(reconnectParticipant.CreateStage04(), companion, cancellation.Token);
            byte[] reconnectStage05 = (await phone.ReceiveAsync(cancellation.Token)).Buffer;
            _ = reconnectParticipant.VerifyStage05(reconnectStage05);

            cancellation.Cancel();
            await Assert.ThrowsAnyAsync<OperationCanceledException>(() => serverTask);
        }
        finally
        {
            cancellation.Cancel();
            if (serverTask is not null)
            {
                try
                {
                    await serverTask;
                }
                catch (OperationCanceledException)
                {
                }
            }

            if (server is not null)
            {
                await server.DisposeAsync();
            }

            Directory.Delete(temporaryDirectory, recursive: true);
        }
    }

    [Fact]
    public async Task IdleOldSessionDoesNotBlockNewPhoneOpen()
    {
        string temporaryDirectory = Path.Combine(Path.GetTempPath(), $"rrr-test-{Guid.NewGuid():N}");
        Directory.CreateDirectory(temporaryDirectory);
        string storePath = Path.Combine(temporaryDirectory, "pairings.json");
        using CancellationTokenSource cancellation = new(TimeSpan.FromSeconds(20));
        UdpCompanionServer? server = null;
        Task? serverTask = null;
        TestInputInjector inputInjector = new();
        TestGamepadInjector gamepadInjector = new();

        try
        {
            server = new UdpCompanionServer(
                0,
                new PairingStore(storePath),
                new PairingCodeManager(() => "482913"),
                () => inputInjector,
                _ => gamepadInjector);
            serverTask = server.RunAsync(cancellation.Token);
            IPEndPoint companion = new(IPAddress.Loopback, server.LocalPort);

            using UdpClient firstPhone = new(new IPEndPoint(IPAddress.Loopback, 0));
            using RrrSessionCipher firstCipher = await HandshakeAsync(firstPhone, companion, "482913", cancellation.Token);
            using UdpClient secondPhone = new(new IPEndPoint(IPAddress.Loopback, 0));
            using RrrSessionCipher secondCipher = await HandshakeAsync(secondPhone, companion, "482913", cancellation.Token);

            await firstPhone.SendAsync(
                firstCipher.Seal(RrrMessageType.Open, [(byte)RrrDeviceType.Desktop]),
                companion,
                cancellation.Token);
            Assert.Equal(RrrMessageType.Ready, RrrFrame.Decode((await firstPhone.ReceiveAsync(cancellation.Token)).Buffer).Type);
            await firstPhone.SendAsync(
                firstCipher.Seal(RrrMessageType.State, [0x01, 0x01, 0x00, 0x01, 0x04]),
                companion,
                cancellation.Token);
            await Task.Delay(50, cancellation.Token);

            // While the first phone is actively sending input, a second OPEN is rejected as busy.
            await secondPhone.SendAsync(
                secondCipher.Seal(RrrMessageType.Open, [(byte)RrrDeviceType.Desktop]),
                companion,
                cancellation.Token);
            byte[] busyError = (await secondPhone.ReceiveAsync(cancellation.Token)).Buffer;
            Assert.True(secondCipher.TryOpen(busyError, out RrrPacket? busyPacket, out byte[]? busyPayload));
            Assert.Equal(RrrMessageType.Error, busyPacket!.Type);
            Assert.Equal(new byte[] { 0x00, 0x08 }, busyPayload);

            // After the watchdog releases the idle first session, the reconnecting phone opens.
            await Task.Delay(400, cancellation.Token);
            await secondPhone.SendAsync(
                secondCipher.Seal(RrrMessageType.Open, [(byte)RrrDeviceType.Desktop]),
                companion,
                cancellation.Token);
            byte[] ready = (await secondPhone.ReceiveAsync(cancellation.Token)).Buffer;
            Assert.True(secondCipher.TryOpen(ready, out RrrPacket? readyPacket, out _));
            Assert.Equal(RrrMessageType.Ready, readyPacket!.Type);

            cancellation.Cancel();
            await Assert.ThrowsAnyAsync<OperationCanceledException>(() => serverTask);
        }
        finally
        {
            cancellation.Cancel();
            if (serverTask is not null)
            {
                try
                {
                    await serverTask;
                }
                catch (OperationCanceledException)
                {
                }
            }

            if (server is not null)
            {
                await server.DisposeAsync();
            }

            Directory.Delete(temporaryDirectory, recursive: true);
        }
    }

    private static async Task<RrrSessionCipher> HandshakeAsync(
        UdpClient phone,
        IPEndPoint companion,
        string pairingCode,
        CancellationToken cancellationToken)
    {
        byte[] helloPayload = new byte[34];
        helloPayload[0] = 1;
        helloPayload[1] = 1;
        Random.Shared.NextBytes(helloPayload.AsSpan(2));
        byte[] hello = RrrFrame.Create(RrrMessageType.Hello, 0, 0, helloPayload);
        await phone.SendAsync(hello, companion, cancellationToken);

        byte[] helloAck = (await phone.ReceiveAsync(cancellationToken)).Buffer;
        RrrPacket ackPacket = RrrFrame.Decode(helloAck);
        using JpakeParticipant participant = new(
            JpakeRole.Phone,
            ackPacket.SessionId,
            hello,
            helloAck,
            pairingCode);

        await phone.SendAsync(participant.CreateStage01(), companion, cancellationToken);
        byte[] stage02 = (await phone.ReceiveAsync(cancellationToken)).Buffer;
        byte[] stage03 = participant.ProcessStage02(stage02);
        await phone.SendAsync(stage03, companion, cancellationToken);
        byte[] stage04 = participant.CreateStage04();
        await phone.SendAsync(stage04, companion, cancellationToken);
        _ = await phone.ReceiveAsync(cancellationToken);
        await Task.Delay(350, cancellationToken);
        await phone.SendAsync(stage03, companion, cancellationToken);
        await phone.SendAsync(stage04, companion, cancellationToken);
        byte[] stage05 = (await phone.ReceiveAsync(cancellationToken)).Buffer;
        JpakeSessionKeys keys = participant.VerifyStage05(stage05);

        return RrrSessionCipher.FromPrk(
            ackPacket.SessionId,
            RrrSessionRole.Phone,
            keys.Prk);
    }

    private sealed class TestGamepadInjector : IRrrGamepadInjector
    {
        public int ReleaseAllCount { get; private set; }
        public List<RrrGamepadState> States { get; } = [];

        public void Apply(RrrGamepadState state)
        {
            States.Add(state);
        }

        public void ReleaseAll()
        {
            ReleaseAllCount++;
        }

        public void Dispose()
        {
        }
    }

    [Fact]
    public async Task OpenPs5_FallsBackToXboxWithFrenchStatusMessage_AndAcceptsShareNeutrally()
    {
        string temporaryDirectory = Path.Combine(Path.GetTempPath(), $"rrr-test-{Guid.NewGuid():N}");
        Directory.CreateDirectory(temporaryDirectory);
        string storePath = Path.Combine(temporaryDirectory, "pairings.json");
        using CancellationTokenSource cancellation = new(TimeSpan.FromSeconds(15));
        List<string> statusMessages = [];
        List<RrrDeviceType> requestedDevices = [];
        TestGamepadInjector fallbackXboxInjector = new();

        UdpCompanionServer server = new(
            0,
            new PairingStore(storePath),
            new PairingCodeManager(() => "482913"),
            gamepadInjectorFactory: requested =>
            {
                requestedDevices.Add(requested);
                if (requested == RrrDeviceType.Ps5)
                {
                    statusMessages.Add("Manette PS5 non disponible sur ce PC : mode Xbox 360 activé automatiquement pour que vous puissiez jouer tout de suite.");
                }

                return fallbackXboxInjector;
            },
            statusReporter: statusMessages.Add);
        Task serverTask = server.RunAsync(cancellation.Token);

        try
        {
            using UdpClient phone = new(new IPEndPoint(IPAddress.Loopback, 0));
            IPEndPoint companion = new(IPAddress.Loopback, server.LocalPort);

            byte[] helloPayload = new byte[34];
            helloPayload[0] = 1;
            helloPayload[1] = 1;
            Random.Shared.NextBytes(helloPayload.AsSpan(2));
            byte[] hello = RrrFrame.Create(RrrMessageType.Hello, 0, 0, helloPayload);
            await phone.SendAsync(hello, companion, cancellation.Token);
            byte[] helloAck = (await phone.ReceiveAsync(cancellation.Token)).Buffer;
            RrrPacket ackPacket = RrrFrame.Decode(helloAck);

            using JpakeParticipant participant = new(JpakeRole.Phone, ackPacket.SessionId, hello, helloAck, "482913");
            await phone.SendAsync(participant.CreateStage01(), companion, cancellation.Token);
            byte[] stage02 = (await phone.ReceiveAsync(cancellation.Token)).Buffer;
            byte[] stage03 = participant.ProcessStage02(stage02);
            await phone.SendAsync(stage03, companion, cancellation.Token);
            await phone.SendAsync(participant.CreateStage04(), companion, cancellation.Token);
            byte[] stage05 = (await phone.ReceiveAsync(cancellation.Token)).Buffer;
            JpakeSessionKeys keys = participant.VerifyStage05(stage05);

            using RrrSessionCipher cipher = RrrSessionCipher.FromPrk(ackPacket.SessionId, RrrSessionRole.Phone, keys.Prk);
            await phone.SendAsync(cipher.Seal(RrrMessageType.Open, [(byte)RrrDeviceType.Ps5]), companion, cancellation.Token);
            byte[] readyFrame = (await phone.ReceiveAsync(cancellation.Token)).Buffer;
            Assert.True(cipher.TryOpen(readyFrame, out RrrPacket? readyPacket, out _));
            Assert.Equal(RrrMessageType.Ready, readyPacket!.Type);

            // Envoyer SHARE (0x2000) : accepté proprement sans erreur.
            await phone.SendAsync(
                cipher.Seal(RrrMessageType.State, [0x01, 0x20, 0x00, 0x00, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0]),
                companion,
                cancellation.Token);
            byte[] pingToken = [1, 2, 3, 4, 5, 6, 7, 8];
            await phone.SendAsync(cipher.Seal(RrrMessageType.Ping, pingToken), companion, cancellation.Token);
            byte[] pongFrame = (await phone.ReceiveAsync(cancellation.Token)).Buffer;
            Assert.True(cipher.TryOpen(pongFrame, out RrrPacket? pongPacket, out _));
            Assert.Equal(RrrMessageType.Pong, pongPacket!.Type);

            Assert.Equal([RrrDeviceType.Ps5], requestedDevices);
            Assert.Contains(
                statusMessages,
                m => m.Contains("Manette PS5 non disponible sur ce PC : mode Xbox 360 activé automatiquement", StringComparison.Ordinal));
            Assert.Single(fallbackXboxInjector.States);
            Assert.Equal(RrrGamepadButtons.Share, fallbackXboxInjector.States[0].Buttons);
        }
        finally
        {
            cancellation.Cancel();
            try { await serverTask; } catch (OperationCanceledException) { }
            await server.DisposeAsync();
            Directory.Delete(temporaryDirectory, recursive: true);
        }
    }

    private sealed class TestInputInjector : IRrrInputInjector
    {
        public List<RrrKeyboardState> KeyboardStates { get; } = [];
        public List<RrrUnicodeState> UnicodeStates { get; } = [];
        public List<RrrMouseState> MouseStates { get; } = [];
        public int SmoothedMouseApplyCount { get; private set; }
        public int ReleaseAllCount { get; private set; }

        public void Apply(RrrKeyboardState state) => KeyboardStates.Add(state);

        public void Apply(RrrUnicodeState state) => UnicodeStates.Add(state);

        public void Apply(RrrMouseState state) => Apply(state, smoothLargeMoves: false);

        public void Apply(RrrMouseState state, bool smoothLargeMoves)
        {
            if (smoothLargeMoves)
            {
                SmoothedMouseApplyCount++;
            }

            MouseStates.Add(state);
        }

        public void ResetMouseReference()
        {
        }

        public void ReleaseAll()
        {
            ReleaseAllCount++;
        }
    }
}
