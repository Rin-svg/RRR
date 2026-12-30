using System.Buffers.Binary;
using System.Net;
using Rrr.Companion;
using Rrr.Companion.Security;
using Xunit;

namespace Rrr.Companion.Tests;

public sealed class MicAudioReceiverTests
{
    [Fact]
    public void SelectsVbCableInputDeviceWhenPresent()
    {
        string[] devices =
        [
            "Haut-parleurs (2- Realtek(R) Audio)",
            "CABLE Input (VB-Audio Virtual C",
            "Casque USB",
        ];

        int index = MicAudioReceiver.SelectVirtualCableDeviceIndex(devices);

        Assert.Equal(1, index);
    }

    [Fact]
    public void ReturnsNegativeOneWhenNoVirtualCableIsInstalled()
    {
        string[] devices =
        [
            "Haut-parleurs (2- Realtek(R) Audio)",
            "HDMI Display Audio",
        ];

        int index = MicAudioReceiver.SelectVirtualCableDeviceIndex(devices);

        Assert.Equal(-1, index);
    }

    [Fact]
    public void AudioFormatConstantsMatch10ms48kHzPcmFrame()
    {
        Assert.Equal(45801, MicAudioReceiver.DefaultPort);
        Assert.Equal(48_000, MicAudioReceiver.SampleRate);
        Assert.Equal(960, MicAudioReceiver.FrameBytes);
        Assert.Equal(4, MicAudioReceiver.SessionIdBytes);
        Assert.Equal(8, MicAudioReceiver.HeaderBytes);
        Assert.Equal(16, MicAudioReceiver.TagBytes);
        Assert.Equal(984, MicAudioReceiver.PacketBytes);
        Assert.Equal(6, MicAudioReceiver.BufferCount);
        Assert.Contains("VB-CABLE", MicAudioReceiver.MissingCableUserMessage);
    }

    private static byte[] BuildSignedPacket(uint sessionId, uint sequence, byte[] key)
    {
        byte[] packet = new byte[MicAudioReceiver.PacketBytes];
        BinaryPrimitives.WriteUInt32LittleEndian(packet.AsSpan(0, 4), sessionId);
        BinaryPrimitives.WriteUInt32LittleEndian(packet.AsSpan(4, 4), sequence);
        for (int i = 0; i < MicAudioReceiver.FrameBytes; i++)
        {
            packet[MicAudioReceiver.HeaderBytes + i] = (byte)(i * 7 + 1);
        }

        int payloadLength = MicAudioReceiver.PacketBytes - MicAudioReceiver.TagBytes;
        byte[] tag = CryptoPrimitives.HmacSha256(key, packet.AsSpan(0, payloadLength).ToArray());
        tag.AsSpan(0, MicAudioReceiver.TagBytes).CopyTo(packet.AsSpan(payloadLength));
        return packet;
    }

    [Fact]
    public void AcceptsSignedPacketFromPairedPhone()
    {
        byte[] key = [.. Enumerable.Range(0, 32).Select(i => (byte)i)];
        byte[] packet = BuildSignedPacket(0x01020304u, 42u, key);

        bool ok = MicAudioReceiver.VerifyDatagram(
            packet, key, IPAddress.Parse("192.168.1.10"), IPAddress.Parse("192.168.1.10"), out uint sequence);

        Assert.True(ok);
        Assert.Equal(42u, sequence);
    }

    [Fact]
    public void AcceptsIpv4MappedSourceAddress()
    {
        byte[] key = new byte[32];
        key[0] = 9;
        byte[] packet = BuildSignedPacket(7u, 1u, key);

        bool ok = MicAudioReceiver.VerifyDatagram(
            packet, key, IPAddress.Parse("::ffff:192.168.1.10"), IPAddress.Parse("192.168.1.10"), out _);

        Assert.True(ok);
    }

    [Fact]
    public void RejectsPacketFromAnotherSourceIp()
    {
        byte[] key = new byte[32];
        byte[] packet = BuildSignedPacket(7u, 1u, key);

        bool ok = MicAudioReceiver.VerifyDatagram(
            packet, key, IPAddress.Parse("192.168.1.10"), IPAddress.Parse("192.168.1.99"), out _);

        Assert.False(ok);
    }

    [Fact]
    public void RejectsTamperedPcmOrHeader()
    {
        byte[] key = [.. Enumerable.Range(0, 32).Select(i => (byte)(i + 5))];
        byte[] packet = BuildSignedPacket(7u, 1u, key);
        packet[MicAudioReceiver.HeaderBytes + 12] ^= 0x01;

        bool tamperedPcm = MicAudioReceiver.VerifyDatagram(
            packet, key, IPAddress.Parse("192.168.1.10"), IPAddress.Parse("192.168.1.10"), out _);

        packet = BuildSignedPacket(7u, 1u, key);
        packet[5] ^= 0x01; // numéro de séquence modifié
        bool tamperedHeader = MicAudioReceiver.VerifyDatagram(
            packet, key, IPAddress.Parse("192.168.1.10"), IPAddress.Parse("192.168.1.10"), out _);

        Assert.False(tamperedPcm);
        Assert.False(tamperedHeader);
    }

    [Fact]
    public void RejectsPacketWithWrongKey()
    {
        byte[] key = [.. Enumerable.Range(0, 32).Select(i => (byte)i)];
        byte[] otherKey = [.. Enumerable.Range(0, 32).Select(i => (byte)(i + 1))];
        byte[] packet = BuildSignedPacket(7u, 1u, key);

        bool ok = MicAudioReceiver.VerifyDatagram(
            packet, otherKey, IPAddress.Parse("192.168.1.10"), IPAddress.Parse("192.168.1.10"), out _);

        Assert.False(ok);
    }

    [Fact]
    public void RejectsLegacyUnsignedPacketSizes()
    {
        byte[] key = new byte[32];
        byte[] legacy = new byte[964];
        byte[] raw = new byte[960];
        IPAddress peer = IPAddress.Parse("192.168.1.10");

        Assert.False(MicAudioReceiver.VerifyDatagram(legacy, key, peer, peer, out _));
        Assert.False(MicAudioReceiver.VerifyDatagram(raw, key, peer, peer, out _));
        Assert.False(MicAudioReceiver.VerifyDatagram(new byte[MicAudioReceiver.PacketBytes], key, peer, peer, out _));
        Assert.False(MicAudioReceiver.VerifyDatagram(new byte[MicAudioReceiver.PacketBytes], key, null, peer, out _));
    }

    [Fact]
    public void ReadsLittleEndianSequenceHeader()
    {
        byte[] datagram = [0x04, 0x03, 0x02, 0x01, 0x00, 0x00];
        Assert.Equal(0x01020304u, MicAudioReceiver.ReadSequence(datagram));
    }

    [Fact]
    public void FadeOutFrameDecaysSmoothlyToSilence()
    {
        byte[] frame = new byte[MicAudioReceiver.FrameBytes];
        MicAudioReceiver.WriteFadeOutFrame(frame, 4000);

        short ReadSample(int index) => (short)(frame[index * 2] | (frame[index * 2 + 1] << 8));

        Assert.Equal((short)4000, ReadSample(0));
        short tail = ReadSample(119);
        Assert.True(tail > 0 && tail < 4000);
        Assert.Equal((short)0, ReadSample(120));
        Assert.Equal((short)0, ReadSample(MicAudioReceiver.FrameBytes / 2 - 1));
    }
}
