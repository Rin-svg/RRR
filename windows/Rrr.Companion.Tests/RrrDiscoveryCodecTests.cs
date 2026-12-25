using Rrr.Companion.Protocol;
using Rrr.Companion.Security;
using Xunit;

namespace Rrr.Companion.Tests;

public sealed class RrrDiscoveryCodecTests
{
    [Fact]
    public void DiscoveryResponseCarriesStableIdentityAndBluetoothAddress()
    {
        byte[] identity = Enumerable.Range(0, 16).Select(value => (byte)value).ToArray();
        const ulong bluetoothAddress = 0x001a7dda7113;
        byte[] encoded = RrrDiscoveryCodec.CreateResponse(
            identity,
            "Windows PC",
            bluetoothAddress);

        RrrDiscoveredCompanion decoded = RrrDiscoveryCodec.DecodeResponse(RrrFrame.Decode(encoded));

        Assert.Equal(identity, decoded.CompanionId);
        Assert.Equal("Windows PC", decoded.Name);
        Assert.Equal(bluetoothAddress, decoded.BluetoothAddress);
    }

    [Fact]
    public void CompanionIdentityRemainsStableAcrossLoads()
    {
        string path = Path.Combine(Path.GetTempPath(), $"rrr-identity-{Guid.NewGuid():N}.txt");
        try
        {
            byte[] first = CompanionIdentity.LoadOrCreate(path);
            byte[] second = CompanionIdentity.LoadOrCreate(path);

            Assert.Equal(16, first.Length);
            Assert.Equal(first, second);
        }
        finally
        {
            if (File.Exists(path))
            {
                File.Delete(path);
            }
        }
    }

    [Fact]
    public void InvalidDiscoveryIdentityFailsExplicitly()
    {
        string path = Path.Combine(Path.GetTempPath(), $"rrr-identity-{Guid.NewGuid():N}.txt");
        try
        {
            File.WriteAllText(path, "invalid");

            Assert.Throws<InvalidDataException>(() => CompanionIdentity.LoadOrCreate(path));
        }
        finally
        {
            if (File.Exists(path))
            {
                File.Delete(path);
            }
        }
    }
}
