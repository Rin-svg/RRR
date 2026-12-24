using System.Net;
using System.Net.Sockets;
using Rrr.Companion.Injection;
using Rrr.Companion.Network;
using Rrr.Companion.Protocol;
using Rrr.Companion.Security;
using Rrr.Companion.Session;
using Xunit;

namespace Rrr.Companion.Tests;

public sealed class CompanionServerTests
{
    private static string TempDir() => Path.Combine(Path.GetTempPath(), "rrr-companion-" + Guid.NewGuid());

    [Fact]
    public void FullPairingOpenStatePingWatchdogAndReconnectWork()
    {
        string dir = TempDir();
        try
        {
            PairingStore store = new(dir);
            FakeInjector injector = new();
            long now = 0;
            RrrUdpReceiver? receiver = null;
            List<byte[]> sends = new();
            CompanionServer server = new(store, injector, (d, r) => { sends.Add(d.ToArray()); receiver!.Send(d, r); }, () => now);
            receiver = new RrrUdpReceiver(new IPEndPoint(IPAddress.Loopback, 0), (d, r) => server.ProcessDatagram(d, r));
            receiver.Start();
            server.BeginPairing("123456");

            IPEndPoint remote = receiver.LocalEndPoint;
            using UdpClient phone = new(new IPEndPoint(IPAddress.Loopback, 0));

            byte[] handle = new byte[16];
            handle[0] = 0x11;
            byte[] clientNonce = new byte[16];
            clientNonce[0] = 0x22;

            byte[] helloPayload = new byte[34];
            helloPayload[0] = 0x01;
            helloPayload[1] = 0x01;
            Buffer.BlockCopy(handle, 0, helloPayload, 2, 16);
            Buffer.BlockCopy(clientNonce, 0, helloPayload, 18, 16);
            byte[] helloFrame = RrrFrame.Create(RrrMessageType.Hello, 0, 0, helloPayload);

            byte[] helloReply = SendAndReceive(phone, remote, helloFrame, 2000)!;
            Assert.True(sends.Count > 0, $"sends={sends.Count}");
            Assert.NotNull(helloReply);
            (RrrMessageType helloType, uint sessionId, ulong helloSeq, byte[] helloAckPayload) = RrrFrame.Parse(helloReply);
            Assert.Equal(RrrMessageType.HelloAck, helloType);
            Assert.NotEqual(0u, sessionId);
            Assert.Equal((byte)0x00, helloAckPayload[1]);

            JpakeParticipant phoneParticipant = new(
                JpakeRole.Phone,
                sessionId,
                helloFrame,
                helloReply,
                "123456");

            byte[] stage01 = phoneParticipant.CreateStage01();
            byte[] stage02 = SendAndReceive(phone, remote, stage01, 2000)!;
            Assert.NotNull(stage02);
            (RrrMessageType pairType2, uint pairSession2, ulong pairSeq2, byte[] pairPayload2) = RrrFrame.Parse(stage02);
            Assert.Equal(RrrMessageType.Pair, pairType2);
            Assert.Equal(0x02, pairPayload2[0]);

            byte[] stage03 = phoneParticipant.ProcessStage02(stage02);
            Send(phone, remote, stage03);
            Thread.Sleep(100);

            byte[] stage04 = phoneParticipant.CreateStage04();
            byte[] stage05 = SendAndReceive(phone, remote, stage04, 2000)!;
            Assert.NotNull(stage05);
            (RrrMessageType pairType5, uint pairSession5, ulong pairSeq5, byte[] pairPayload5) = RrrFrame.Parse(stage05);
            Assert.Equal(RrrMessageType.Pair, pairType5);
            Assert.Equal(0x05, pairPayload5[0]);

            (RrrMessageType stage05Type, uint stage05Session, ulong stage05Seq, byte[] stage05Payload) = RrrFrame.Parse(stage05);
            Assert.True(stage05Type == RrrMessageType.Pair, $"stage05Type={stage05Type}, payload={Convert.ToHexString(stage05Payload)}");
            JpakeSessionKeys keys = phoneParticipant.VerifyStage05(stage05);
            RrrSessionCipher phoneCipher = RrrSessionCipher.FromPrk(keys.Prk, sessionId, SessionRole.Phone);

            // OPEN keyboard.
            byte[] openFrame = phoneCipher.Seal(RrrMessageType.Open, new byte[] { 0x01 });
            byte[] readyFrame = SendAndReceive(phone, remote, openFrame, 2000)!;
            Assert.NotNull(readyFrame);
            byte[] readyPlain = phoneCipher.Open(readyFrame);
            Assert.Empty(readyPlain);
            Assert.Equal(1, injector.OpenCount);

            // STATE with one key.
            byte[] statePayload = new byte[] { 0x01, 0x00, 0x01, 0x04 };
            byte[] stateFrame = phoneCipher.Seal(RrrMessageType.State, statePayload);
            Send(phone, remote, stateFrame);
            Thread.Sleep(100);
            Assert.Equal(1, injector.ApplyCount);
            Assert.IsType<KeyboardState>(injector.LastState);

            // PING.
            byte[] token = new byte[] { 1, 2, 3, 4, 5, 6, 7, 8 };
            byte[] pingFrame = phoneCipher.Seal(RrrMessageType.Ping, token);
            byte[] pongFrame = SendAndReceive(phone, remote, pingFrame, 2000)!;
            byte[] pongPlain = phoneCipher.Open(pongFrame);
            Assert.Equal(token, pongPlain);

            // Duplicate OPEN must resend the same READY bytes.
            byte[] duplicateReady = SendAndReceive(phone, remote, openFrame, 2000)!;
            Assert.Equal(readyFrame, duplicateReady);

            // Watchdog release after 250 ms.
            now = 300;
            server.Tick();
            Thread.Sleep(50);
            Assert.True(injector.CloseCount >= 1);

            // Reconnect with known pairing.
            byte[] handle2 = (byte[])handle.Clone();
            byte[] helloPayload2 = new byte[34];
            helloPayload2[0] = 0x01;
            helloPayload2[1] = 0x01;
            Buffer.BlockCopy(handle2, 0, helloPayload2, 2, 16);
            Buffer.BlockCopy(clientNonce, 0, helloPayload2, 18, 16);
            byte[] helloFrame2 = RrrFrame.Create(RrrMessageType.Hello, 0, 0, helloPayload2);
            using UdpClient phone2Socket = new(new IPEndPoint(IPAddress.Loopback, 0));
            byte[] helloReply2 = SendAndReceive(phone2Socket, remote, helloFrame2, 2000)!;
            (RrrMessageType helloType2, uint sessionId2, ulong helloSeq2, byte[] helloAckPayload2) = RrrFrame.Parse(helloReply2);
            Assert.Equal((byte)0x01, helloAckPayload2[1]);

            string password = JpakeParticipant.FormatPairingPassword(keys.PairingMaster);
            JpakeParticipant phone2 = new(JpakeRole.Phone, sessionId2, helloFrame2, helloReply2, password);
            byte[] s01 = phone2.CreateStage01();
            Assert.Equal(sessionId2, RrrFrame.Parse(s01).SessionId);
            int before02 = sends.Count;
            server.ProcessDatagram(s01, remote);
            byte[] s02 = sends[sends.Count - 1];
            byte[] s03 = phone2.ProcessStage02(s02);
            server.ProcessDatagram(s03, remote);
            byte[] s04 = phone2.CreateStage04();
            int before05 = sends.Count;
            server.ProcessDatagram(s04, remote);
            byte[] s05 = sends[sends.Count - 1];
            (RrrMessageType s05Type, uint s05Session, ulong s05Seq, byte[] s05Payload) = RrrFrame.Parse(s05);
            Assert.True(s05Type == RrrMessageType.Pair, $"s05Type={s05Type}, payload={Convert.ToHexString(s05Payload)}");
            JpakeSessionKeys keys2 = phone2.VerifyStage05(s05);
            RrrSessionCipher phoneCipher2 = RrrSessionCipher.FromPrk(keys2.Prk, sessionId2, SessionRole.Phone);

            byte[] open2 = phoneCipher2.Seal(RrrMessageType.Open, new byte[] { 0x02 });
            server.ProcessDatagram(open2, remote);
            byte[] ready2 = sends[sends.Count - 1];
            Assert.NotNull(ready2);
            Assert.Equal(2, injector.OpenCount);

            server.Dispose();
            receiver.Dispose();
        }
        finally
        {
            if (Directory.Exists(dir)) Directory.Delete(dir, recursive: true);
        }
    }

    [Fact]
    public void WrongPairingCodeIsRejected()
    {
        string dir = TempDir();
        try
        {
            PairingStore store = new(dir);
            FakeInjector injector = new();
            long now = 0;
            RrrUdpReceiver? receiver = null;
            List<byte[]> sends = new();
            CompanionServer server = new(store, injector, (d, r) => { sends.Add(d.ToArray()); receiver!.Send(d, r); }, () => now);
            receiver = new RrrUdpReceiver(new IPEndPoint(IPAddress.Loopback, 0), (d, r) => server.ProcessDatagram(d, r));
            receiver.Start();
            server.BeginPairing("654321");

            IPEndPoint remote = receiver.LocalEndPoint;
            using UdpClient phone = new(new IPEndPoint(IPAddress.Loopback, 0));

            byte[] handle = new byte[16];
            handle[0] = 0x33;
            byte[] clientNonce = new byte[16];
            byte[] helloPayload = new byte[34];
            helloPayload[0] = 0x01;
            helloPayload[1] = 0x01;
            Buffer.BlockCopy(handle, 0, helloPayload, 2, 16);
            Buffer.BlockCopy(clientNonce, 0, helloPayload, 18, 16);
            byte[] helloFrame = RrrFrame.Create(RrrMessageType.Hello, 0, 0, helloPayload);
            byte[] helloReply = SendAndReceive(phone, remote, helloFrame, 2000)!;

            JpakeParticipant phoneParticipant = new(
                JpakeRole.Phone,
                RrrFrame.Parse(helloReply).SessionId,
                helloFrame,
                helloReply,
                "000000");

            byte[] stage01 = phoneParticipant.CreateStage01();
            byte[] stage02 = SendAndReceive(phone, remote, stage01, 2000)!;
            byte[] stage03 = phoneParticipant.ProcessStage02(stage02);
            Send(phone, remote, stage03);
            Thread.Sleep(100);
            byte[] stage04 = phoneParticipant.CreateStage04();
            byte[] reply = SendAndReceive(phone, remote, stage04, 2000)!;

            (RrrMessageType type, uint sid, ulong seq, byte[] payload) = RrrFrame.Parse(reply);
            Assert.Equal(RrrMessageType.Error, type);
            Assert.Equal(0x00, payload[0]);
            Assert.Equal(0x04, payload[1]);

            server.Dispose();
            receiver.Dispose();
        }
        finally
        {
            if (Directory.Exists(dir)) Directory.Delete(dir, recursive: true);
        }
    }

    [Fact]
    public void TagErrorsDestroySessionAfterThreeFailures()
    {
        string dir = TempDir();
        try
        {
            PairingStore store = new(dir);
            FakeInjector injector = new();
            long now = 0;
            RrrUdpReceiver? receiver = null;
            CompanionServer server = new(store, injector, (d, r) => receiver!.Send(d, r), () => now);
            receiver = new RrrUdpReceiver(new IPEndPoint(IPAddress.Loopback, 0), (d, r) => server.ProcessDatagram(d, r));
            receiver.Start();
            server.BeginPairing("123456");

            IPEndPoint remote = receiver.LocalEndPoint;
            using UdpClient phone = new(new IPEndPoint(IPAddress.Loopback, 0));

            byte[] handle = new byte[16];
            handle[0] = 0x44;
            byte[] clientNonce = new byte[16];
            byte[] helloPayload = new byte[34];
            helloPayload[0] = 0x01;
            helloPayload[1] = 0x01;
            Buffer.BlockCopy(handle, 0, helloPayload, 2, 16);
            Buffer.BlockCopy(clientNonce, 0, helloPayload, 18, 16);
            byte[] helloFrame = RrrFrame.Create(RrrMessageType.Hello, 0, 0, helloPayload);
            byte[] helloReply = SendAndReceive(phone, remote, helloFrame, 2000)!;
            uint sessionId = RrrFrame.Parse(helloReply).SessionId;

            JpakeParticipant phoneParticipant = new(JpakeRole.Phone, sessionId, helloFrame, helloReply, "123456");
            byte[] stage01 = phoneParticipant.CreateStage01();
            byte[] stage02 = SendAndReceive(phone, remote, stage01, 2000)!;
            byte[] stage03 = phoneParticipant.ProcessStage02(stage02);
            Send(phone, remote, stage03);
            Thread.Sleep(100);
            byte[] stage04 = phoneParticipant.CreateStage04();
            byte[] stage05 = SendAndReceive(phone, remote, stage04, 2000)!;
            (RrrMessageType stage05Type, uint stage05Session, ulong stage05Seq, byte[] stage05Payload) = RrrFrame.Parse(stage05);
            Assert.True(stage05Type == RrrMessageType.Pair, $"stage05Type={stage05Type}, payload={Convert.ToHexString(stage05Payload)}");
            JpakeSessionKeys keys = phoneParticipant.VerifyStage05(stage05);
            RrrSessionCipher phoneCipher = RrrSessionCipher.FromPrk(keys.Prk, sessionId, SessionRole.Phone);

            byte[] openFrame = phoneCipher.Seal(RrrMessageType.Open, new byte[] { 0x01 });
            byte[] readyFrame = SendAndReceive(phone, remote, openFrame, 2000)!;
            Assert.NotNull(readyFrame);

            for (int i = 0; i < 3; i++)
            {
                byte[] badFrame = (byte[])openFrame.Clone();
                badFrame[^1] ^= 0xFF;
                // Use a fresh sequence by sealing a new STATE then tampering.
                byte[] stateFrame = phoneCipher.Seal(RrrMessageType.State, new byte[] { 0x01, 0x00, 0x00, 0x04 });
                byte[] tampered = (byte[])stateFrame.Clone();
                tampered[^1] ^= 0xFF;
                Send(phone, remote, tampered);
                Thread.Sleep(50);
            }

            Thread.Sleep(100);
            Assert.True(injector.CloseCount >= 1);

            server.Dispose();
            receiver.Dispose();
        }
        finally
        {
            if (Directory.Exists(dir)) Directory.Delete(dir, recursive: true);
        }
    }

    [Fact]
    public void InvalidStateIsRejectedWithoutInjection()
    {
        string dir = TempDir();
        try
        {
            PairingStore store = new(dir);
            FakeInjector injector = new();
            long now = 0;
            RrrUdpReceiver? receiver = null;
            CompanionServer server = new(store, injector, (d, r) => receiver!.Send(d, r), () => now);
            receiver = new RrrUdpReceiver(new IPEndPoint(IPAddress.Loopback, 0), (d, r) => server.ProcessDatagram(d, r));
            receiver.Start();
            server.BeginPairing("123456");

            IPEndPoint remote = receiver.LocalEndPoint;
            using UdpClient phone = new(new IPEndPoint(IPAddress.Loopback, 0));

            byte[] handle = new byte[16];
            handle[0] = 0x55;
            byte[] clientNonce = new byte[16];
            byte[] helloPayload = new byte[34];
            helloPayload[0] = 0x01;
            helloPayload[1] = 0x01;
            Buffer.BlockCopy(handle, 0, helloPayload, 2, 16);
            Buffer.BlockCopy(clientNonce, 0, helloPayload, 18, 16);
            byte[] helloFrame = RrrFrame.Create(RrrMessageType.Hello, 0, 0, helloPayload);
            byte[] helloReply = SendAndReceive(phone, remote, helloFrame, 2000)!;
            uint sessionId = RrrFrame.Parse(helloReply).SessionId;

            JpakeParticipant phoneParticipant = new(JpakeRole.Phone, sessionId, helloFrame, helloReply, "123456");
            byte[] stage01 = phoneParticipant.CreateStage01();
            byte[] stage02 = SendAndReceive(phone, remote, stage01, 2000)!;
            byte[] stage03 = phoneParticipant.ProcessStage02(stage02);
            Send(phone, remote, stage03);
            Thread.Sleep(100);
            byte[] stage04 = phoneParticipant.CreateStage04();
            byte[] stage05 = SendAndReceive(phone, remote, stage04, 2000)!;
            (RrrMessageType stage05Type, uint stage05Session, ulong stage05Seq, byte[] stage05Payload) = RrrFrame.Parse(stage05);
            Assert.True(stage05Type == RrrMessageType.Pair, $"stage05Type={stage05Type}, payload={Convert.ToHexString(stage05Payload)}");
            JpakeSessionKeys keys = phoneParticipant.VerifyStage05(stage05);
            RrrSessionCipher phoneCipher = RrrSessionCipher.FromPrk(keys.Prk, sessionId, SessionRole.Phone);

            byte[] openFrame = phoneCipher.Seal(RrrMessageType.Open, new byte[] { 0x01 });
            SendAndReceive(phone, remote, openFrame, 2000);

            int before = injector.ApplyCount;
            // Reserved mouse bits set: first byte 0x20.
            byte[] invalidState = new byte[] { 0x01, 0x20, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00 };
            byte[] stateFrame = phoneCipher.Seal(RrrMessageType.State, invalidState);
            Send(phone, remote, stateFrame);
            Thread.Sleep(100);

            Assert.Equal(before, injector.ApplyCount);

            server.Dispose();
            receiver.Dispose();
        }
        finally
        {
            if (Directory.Exists(dir)) Directory.Delete(dir, recursive: true);
        }
    }

    private static void Send(UdpClient client, IPEndPoint remote, byte[] data) =>
        client.Send(data, data.Length, remote);

    private static byte[]? SendAndReceive(UdpClient client, IPEndPoint remote, byte[] data, int timeoutMs)
    {
        client.Send(data, data.Length, remote);
        Task<UdpReceiveResult> receiveTask = client.ReceiveAsync();
        if (!receiveTask.Wait(timeoutMs))
        {
            return null;
        }

        return receiveTask.Result.Buffer;
    }

    private sealed class FakeInjector : IInputInjector
    {
        public int OpenCount;
        public int ApplyCount;
        public int CloseCount;
        public InputState? LastState;

        public void Open(DeviceKind device) => OpenCount++;

        public void Apply(DeviceKind device, InputState state)
        {
            ApplyCount++;
            LastState = state;
        }

        public void ReleaseAll() { }

        public void Close() => CloseCount++;

        public void Dispose() { }
    }
}
