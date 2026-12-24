using Rrr.Companion.Protocol;
using Rrr.Companion.Security;
using Xunit;

namespace Rrr.Companion.Tests;

public sealed class PairingStoreTests
{
    private static string TempDir() => Path.Combine(Path.GetTempPath(), "rrr-pairing-" + Guid.NewGuid());

    [Fact]
    public void SaveAndLoad_RoundTripsSecret()
    {
        string dir = TempDir();
        try
        {
            PairingStore store = new(dir);
            byte[] handle = new byte[16];
            for (int i = 0; i < handle.Length; i++) handle[i] = (byte)(i + 1);
            byte[] secret = new byte[32];
            for (int i = 0; i < secret.Length; i++) secret[i] = (byte)(i + 42);

            store.Save(handle, secret);
            Assert.True(store.Contains(handle));
            Assert.True(store.TryLoad(handle, out byte[] loaded));
            Assert.Equal(secret, loaded);
        }
        finally
        {
            if (Directory.Exists(dir)) Directory.Delete(dir, recursive: true);
        }
    }

    [Fact]
    public void TryLoad_ReturnsFalseForUnknownOrTamperedHandle()
    {
        string dir = TempDir();
        try
        {
            PairingStore store = new(dir);
            byte[] handle = new byte[16];
            byte[] otherHandle = new byte[16];
            otherHandle[0] = 1;
            byte[] secret = new byte[32];
            store.Save(handle, secret);

            Assert.False(store.TryLoad(otherHandle, out _));
            Assert.False(store.Remove(otherHandle));

            string path = Path.Combine(dir, Convert.ToHexString(handle).ToLowerInvariant() + ".bin");
            byte[] bytes = File.ReadAllBytes(path);
            bytes[^1] ^= 0xFF;
            File.WriteAllBytes(path, bytes);
            Assert.False(store.TryLoad(handle, out _));
        }
        finally
        {
            if (Directory.Exists(dir)) Directory.Delete(dir, recursive: true);
        }
    }

    [Fact]
    public void Remove_DeletesStoredSecret()
    {
        string dir = TempDir();
        try
        {
            PairingStore store = new(dir);
            byte[] handle = new byte[16];
            byte[] secret = new byte[32];
            store.Save(handle, secret);
            Assert.True(store.Remove(handle));
            Assert.False(store.Contains(handle));
            Assert.False(store.TryLoad(handle, out _));
        }
        finally
        {
            if (Directory.Exists(dir)) Directory.Delete(dir, recursive: true);
        }
    }
}
