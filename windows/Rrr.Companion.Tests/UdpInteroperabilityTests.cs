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
                () => gamepadInjector);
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
            byte[] openFrame = cipher.Seal(RrrMessageType.Open, [(byte)RrrDeviceType.Keyboard]);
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
                cipher.Seal(RrrMessageType.State, [0x01, 0x00, 0x01, 0x04]),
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
            Assert.Equal(0, inputInjector.ReleaseAllCount);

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

    private sealed class TestGamepadInjector : IRrrGamepadInjector
    {
        public int ReleaseAllCount { get; private set; }

        public void Apply(RrrGamepadState state)
        {
        }

        public void ReleaseAll()
        {
            ReleaseAllCount++;
        }

        public void Dispose()
        {
        }
    }

    private sealed class TestInputInjector : IRrrInputInjector
    {
        public List<RrrKeyboardState> KeyboardStates { get; } = [];
        public int ReleaseAllCount { get; private set; }

        public void Apply(RrrKeyboardState state) => KeyboardStates.Add(state);

        public void Apply(RrrMouseState state) => throw new Xunit.Sdk.XunitException("Unexpected mouse state");

        public void ReleaseAll()
        {
            ReleaseAllCount++;
        }
    }
}
