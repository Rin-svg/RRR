using System.Text.Json;
using Rrr.Companion.Protocol;
using Rrr.Companion.Security;
using Xunit;

namespace Rrr.Companion.Tests;

public sealed class SessionCipherTests
{
    private readonly CryptoVector _vector = CryptoVector.Load();

    [Fact]
    public void PhoneSeal_MatchesSequenceZeroAndSequenceSevenVectors()
    {
        using RrrSessionCipher phone = RrrSessionCipher.FromPrk(_vector.Prk, _vector.SessionId, SessionRole.Phone);

        byte[] first = phone.Seal(RrrMessageType.Open, _vector.Plaintext);
        Assert.Equal(_vector.SequenceZeroHeader, first[..RrrFrame.HeaderLength]);
        Assert.Equal(_vector.SequenceZeroCiphertextAndTag, first[RrrFrame.HeaderLength..]);

        for (int i = 0; i < 6; i++)
        {
            _ = phone.Seal(RrrMessageType.Open, new byte[] { 0x00 });
        }

        byte[] last = phone.Seal(RrrMessageType.Open, _vector.Plaintext);

        (RrrMessageType type, uint sessionId, ulong sequence, byte[] payload) = RrrFrame.Parse(last);
        Assert.Equal(RrrMessageType.Open, type);
        Assert.Equal(_vector.SessionId, sessionId);
        Assert.Equal(_vector.Sequence, sequence);
        Assert.Equal(_vector.AadHeader, last[..RrrFrame.HeaderLength]);
        Assert.Equal(_vector.CiphertextAndTag, payload);
    }

    [Fact]
    public void Open_DecryptsOnlyOnceAndDoesNotAdvanceOnInvalidTag()
    {
        using RrrSessionCipher phone = RrrSessionCipher.FromPrk(_vector.Prk, _vector.SessionId, SessionRole.Phone);
        using RrrSessionCipher pc = RrrSessionCipher.FromPrk(_vector.Prk, _vector.SessionId, SessionRole.Pc);
        byte[] original = phone.Seal(RrrMessageType.Open, new byte[] { 0x10 });
        byte[] tampered = (byte[])original.Clone();
        tampered[^1] ^= 0x01;

        Assert.Throws<RrrProtocolException>(() => pc.Open(tampered));
        Assert.Equal(new byte[] { 0x10 }, pc.Open(original));
        Assert.Throws<RrrProtocolException>(() => pc.Open(original));
        Assert.Null(pc.OpenIfFresh(original));
    }

    [Fact]
    public void OpenIfFresh_IgnoresDuplicatesAndOlderFramesAndAcceptsGaps()
    {
        using RrrSessionCipher phone = RrrSessionCipher.FromPrk(_vector.Prk, _vector.SessionId, SessionRole.Phone);
        using RrrSessionCipher pc = RrrSessionCipher.FromPrk(_vector.Prk, _vector.SessionId, SessionRole.Pc);
        byte[] first = phone.Seal(RrrMessageType.Open, new byte[] { 0x01 });
        byte[] second = phone.Seal(RrrMessageType.State, new byte[] { 0x02 });
        byte[] third = phone.Seal(RrrMessageType.State, new byte[] { 0x03 });

        Assert.Equal(new byte[] { 0x01 }, pc.Open(first));
        Assert.Null(pc.OpenIfFresh(first));
        Assert.Equal(new byte[] { 0x03 }, pc.OpenIfFresh(third));
        Assert.Null(pc.OpenIfFresh(second));
        Assert.Equal(new byte[] { 0x04 }, pc.OpenIfFresh(phone.Seal(RrrMessageType.State, new byte[] { 0x04 })));
    }

    [Fact]
    public void Directions_UseIndependentKeysAndCounters()
    {
        using RrrSessionCipher phone = RrrSessionCipher.FromPrk(_vector.Prk, _vector.SessionId, SessionRole.Phone);
        using RrrSessionCipher pc = RrrSessionCipher.FromPrk(_vector.Prk, _vector.SessionId, SessionRole.Pc);
        byte[] phoneFrame = phone.Seal(RrrMessageType.Open, new byte[] { 0x01 });
        byte[] pcFrame = pc.Seal(RrrMessageType.Ready, new byte[] { 0x02 });

        Assert.Equal(0UL, RrrFrame.Parse(phoneFrame).Sequence);
        Assert.Equal(0UL, RrrFrame.Parse(pcFrame).Sequence);
        Assert.Equal(new byte[] { 0x01 }, pc.Open(phoneFrame));
        Assert.Equal(new byte[] { 0x02 }, phone.Open(pcFrame));
        Assert.Throws<RrrProtocolException>(() => phone.Open(phoneFrame));
        Assert.Throws<RrrProtocolException>(() => pc.Open(pcFrame));
    }

    [Fact]
    public void RejectsUnprotectedTypesInvalidSessionIdsAndWrongDirection()
    {
        Assert.Throws<RrrProtocolException>(() => RrrSessionCipher.FromPrk(new byte[31], _vector.SessionId, SessionRole.Phone));
        Assert.Throws<RrrProtocolException>(() => RrrSessionCipher.FromPrk(_vector.Prk, 0, SessionRole.Phone));

        RrrSessionCipher phone = RrrSessionCipher.FromPrk(_vector.Prk, _vector.SessionId, SessionRole.Phone);
        Assert.Throws<RrrProtocolException>(() => phone.Seal(RrrMessageType.Hello, Array.Empty<byte>()));
        Assert.Throws<RrrProtocolException>(() => phone.Seal(RrrMessageType.Ready, Array.Empty<byte>()));

        byte[] frame = phone.Seal(RrrMessageType.Open, new byte[] { 0x10 });
        RrrSessionCipher otherSession = RrrSessionCipher.FromPrk(_vector.Prk, _vector.SessionId + 1, SessionRole.Pc);
        RrrSessionCipher pc = RrrSessionCipher.FromPrk(_vector.Prk, _vector.SessionId, SessionRole.Pc);
        byte[] truncated = frame[..(RrrFrame.HeaderLength + 15)];

        Assert.Throws<RrrProtocolException>(() => otherSession.Open(frame));
        Assert.Throws<RrrProtocolException>(() => pc.Open(truncated));
        Assert.Throws<RrrProtocolException>(() => pc.Open(RrrFrame.Create(RrrMessageType.Hello, 0, 0, Array.Empty<byte>())));

        phone.Dispose();
        Assert.Throws<RrrProtocolException>(() => phone.Seal(RrrMessageType.State, Array.Empty<byte>()));
        Assert.Throws<RrrProtocolException>(() => phone.Open(frame));
        otherSession.Dispose();
        pc.Dispose();
    }

    private sealed class CryptoVector
    {
        public required byte[] Prk { get; init; }
        public required uint SessionId { get; init; }
        public required byte[] SequenceZeroHeader { get; init; }
        public required byte[] SequenceZeroCiphertextAndTag { get; init; }
        public required ulong Sequence { get; init; }
        public required byte[] AadHeader { get; init; }
        public required byte[] Plaintext { get; init; }
        public required byte[] CiphertextAndTag { get; init; }

        public static CryptoVector Load()
        {
            string path = FindPath();
            using JsonDocument document = JsonDocument.Parse(File.ReadAllBytes(path));
            foreach (JsonElement candidate in document.RootElement.GetProperty("vectors").EnumerateArray())
            {
                if (candidate.GetProperty("name").GetString() != "rrr-session-keys-and-open-aead")
                {
                    continue;
                }

                return new CryptoVector
                {
                    Prk = Hex(candidate, "prkHex"),
                    SessionId = Convert.ToUInt32(candidate.GetProperty("sessionIdHex").GetString(), 16),
                    SequenceZeroHeader = Hex(candidate, "sequenceZeroAadHeaderHex"),
                    SequenceZeroCiphertextAndTag = Hex(candidate, "sequenceZeroCiphertextAndTagHex"),
                    Sequence = Convert.ToUInt64(candidate.GetProperty("sequenceHex").GetString(), 16),
                    AadHeader = Hex(candidate, "aadHeaderHex"),
                    Plaintext = Hex(candidate, "plaintextHex"),
                    CiphertextAndTag = Hex(candidate, "ciphertextAndTagHex"),
                };
            }

            throw new InvalidOperationException("rrr-session-keys-and-open-aead vector not found");
        }

        private static byte[] Hex(JsonElement element, string name) =>
            Convert.FromHexString(element.GetProperty(name).GetString()!);

        private static string FindPath()
        {
            DirectoryInfo? directory = new(AppContext.BaseDirectory);
            while (directory is not null)
            {
                string candidate = Path.Combine(directory.FullName, "docs", "test-vectors", "crypto-v1.json");
                if (File.Exists(candidate))
                {
                    return candidate;
                }

                directory = directory.Parent;
            }

            throw new FileNotFoundException("docs/test-vectors/crypto-v1.json not found");
        }
    }
}
