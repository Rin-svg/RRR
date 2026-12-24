using System.Security.Cryptography;
using System.Text.Json;
using Rrr.Companion.Protocol;
using Rrr.Companion.Security;
using Xunit;

namespace Rrr.Companion.Tests;

public sealed class SessionCipherTests
{
    [Fact]
    public void PhoneCipher_MatchesSharedAeadVectors_AndPcRejectsReplay()
    {
        JsonElement vector = LoadVector();
        byte[] prk = Hex(vector, "prkHex");
        uint sessionId = Convert.ToUInt32(vector.GetProperty("sessionIdHex").GetString(), 16);
        using RrrSessionCipher phone = RrrSessionCipher.FromPrk(sessionId, RrrSessionRole.Phone, prk);
        using RrrSessionCipher pc = RrrSessionCipher.FromPrk(sessionId, RrrSessionRole.Pc, prk);

        byte[] sequenceZero = phone.Seal(RrrMessageType.Open, [0x10]);
        Assert.Equal(
            Hex(vector, "sequenceZeroAadHeaderHex").Concat(Hex(vector, "sequenceZeroCiphertextAndTagHex")).ToArray(),
            sequenceZero);

        for (int sequence = 1; sequence < 7; sequence++)
        {
            _ = phone.Seal(RrrMessageType.Ping, []);
        }

        byte[] sequenceSeven = phone.Seal(RrrMessageType.Open, [0x10]);
        Assert.Equal(
            Hex(vector, "aadHeaderHex").Concat(Hex(vector, "ciphertextAndTagHex")).ToArray(),
            sequenceSeven);
        Assert.True(pc.TryOpen(sequenceSeven, out RrrPacket? packet, out byte[]? plaintext));
        Assert.Equal(7UL, packet!.Sequence);
        Assert.Equal([0x10], plaintext);
        Assert.False(pc.TryOpen(sequenceSeven, out _, out _));
    }

    [Fact]
    public void TamperedAuthenticationTag_IsRejected()
    {
        JsonElement vector = LoadVector();
        byte[] prk = Hex(vector, "prkHex");
        uint sessionId = Convert.ToUInt32(vector.GetProperty("sessionIdHex").GetString(), 16);
        using RrrSessionCipher phone = RrrSessionCipher.FromPrk(sessionId, RrrSessionRole.Phone, prk);
        using RrrSessionCipher pc = RrrSessionCipher.FromPrk(sessionId, RrrSessionRole.Pc, prk);
        byte[] encoded = phone.Seal(RrrMessageType.Open, [0x10]);
        encoded[^1] ^= 0x01;

        Assert.ThrowsAny<CryptographicException>(() => pc.TryOpen(encoded, out _, out _));
    }

    private static JsonElement LoadVector()
    {
        DirectoryInfo? directory = new(AppContext.BaseDirectory);
        while (directory is not null)
        {
            string path = Path.Combine(directory.FullName, "docs", "test-vectors", "crypto-v1.json");
            if (File.Exists(path))
            {
                using JsonDocument document = JsonDocument.Parse(File.ReadAllBytes(path));
                return document.RootElement.GetProperty("vectors")
                    .EnumerateArray()
                    .Single(item => item.GetProperty("name").GetString() == "rrr-session-keys-and-open-aead")
                    .Clone();
            }

            directory = directory.Parent;
        }

        throw new FileNotFoundException("docs/test-vectors/crypto-v1.json not found");
    }

    private static byte[] Hex(JsonElement element, string property) =>
        Convert.FromHexString(element.GetProperty(property).GetString()!);
}
