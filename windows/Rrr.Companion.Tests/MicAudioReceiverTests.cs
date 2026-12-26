using Rrr.Companion;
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
        Assert.Equal(964, MicAudioReceiver.PacketBytes);
        Assert.Equal(6, MicAudioReceiver.BufferCount);
        Assert.Contains("VB-CABLE", MicAudioReceiver.MissingCableUserMessage);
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
