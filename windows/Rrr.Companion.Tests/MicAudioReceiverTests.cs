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
    public void AudioFormatConstantsMatch20msLowLatencyPcmFrame()
    {
        Assert.Equal(45801, MicAudioReceiver.DefaultPort);
        Assert.Equal(16_000, MicAudioReceiver.SampleRate);
        Assert.Equal(640, MicAudioReceiver.FrameBytes);
        Assert.Contains("VB-CABLE", MicAudioReceiver.MissingCableUserMessage);
    }
}
