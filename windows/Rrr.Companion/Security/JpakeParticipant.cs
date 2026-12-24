using System.Security.Cryptography;
using System.Text;
using Org.BouncyCastle.Math;
using Rrr.Companion.Protocol;
using ECPoint = Org.BouncyCastle.Math.EC.ECPoint;

namespace Rrr.Companion.Security;

public enum JpakeRole
{
    Phone,
    Pc,
}

/// <summary>
/// J-PAKE elliptique P-256 avec preuves Schnorr RFC 8235, confirmation et dérivation de clés RRR v1.
/// Les primitives EC, SHA-256, HMAC et HKDF viennent de Bouncy Castle.
/// </summary>
public sealed class JpakeParticipant : IDisposable
{
    internal const string PhoneParticipantId = "RRR-phone-v1";
    internal const string PcParticipantId = "RRR-pc-v1";

    private const byte Stage01 = 0x01;
    private const byte Stage02 = 0x02;
    private const byte Stage03 = 0x03;
    private const byte Stage04 = 0x04;
    private const byte Stage05 = 0x05;

    private const int Stage01ContentLength = 324;
    private const int Stage02ContentLength = 486;
    private const int Stage03ContentLength = 162;
    private const int ConfirmationLength = 32;
    private const int DerivedKeyLength = 32;

    private enum Step
    {
        Initial,
        PhoneStage01Sent,
        PhoneStage03Sent,
        PhoneStage04Sent,
        PcStage01Processed,
        PcStage03Processed,
        Completed,
    }

    private readonly JpakeRole _role;
    private readonly uint _sessionId;
    private readonly byte[] _helloFrame;
    private readonly byte[] _helloAckFrame;
    private readonly BigInteger _secret;
    private readonly IJpakeScalarSource _scalars;
    private readonly string _ownId;
    private readonly string _peerId;

    private Step _step = Step.Initial;
    private BigInteger _x2 = BigInteger.Zero;
    private BigInteger _x4 = BigInteger.Zero;
    private ECPoint? _g1;
    private ECPoint? _g2;
    private ECPoint? _g3;
    private ECPoint? _g4;
    private byte[]? _frame01;
    private byte[]? _frame02;
    private byte[]? _frame03;
    private JpakeSessionKeys? _keys;

    public JpakeParticipant(
        JpakeRole role,
        uint sessionId,
        byte[] helloFrame,
        byte[] helloAckFrame,
        string password,
        IJpakeScalarSource? scalars = null)
    {
        if (sessionId == 0)
        {
            throw new RrrProtocolException("session id must be non-zero");
        }

        if (string.IsNullOrEmpty(password))
        {
            throw new RrrProtocolException("missing password");
        }

        RrrFrame.Validate(helloFrame, RrrMessageType.Hello, 0, 0);
        RrrFrame.Validate(helloAckFrame, RrrMessageType.HelloAck, sessionId, 0);

        _role = role;
        _sessionId = sessionId;
        _helloFrame = (byte[])helloFrame.Clone();
        _helloAckFrame = (byte[])helloAckFrame.Clone();
        _secret = DeriveSecretScalar(password);
        _scalars = scalars ?? new SecureJpakeScalarSource();
        _ownId = role == JpakeRole.Phone ? PhoneParticipantId : PcParticipantId;
        _peerId = role == JpakeRole.Phone ? PcParticipantId : PhoneParticipantId;
    }

    /// <summary>Représente le secret d'appairage de 32 octets par 64 caractères hexadécimaux minuscules ASCII.</summary>
    public static string FormatPairingPassword(byte[] pairingMaster)
    {
        if (pairingMaster is null || pairingMaster.Length != 32)
        {
            throw new RrrProtocolException("invalid pairing secret");
        }

        return Convert.ToHexString(pairingMaster).ToLowerInvariant();
    }

    internal static BigInteger DeriveSecretScalar(string password)
    {
        BigInteger secret = new BigInteger(1, Encoding.UTF8.GetBytes(password)).Mod(P256.Order);
        if (secret.SignValue == 0)
        {
            throw new RrrProtocolException("invalid password scalar");
        }

        return secret;
    }

    public byte[] CreateStage01()
    {
        RequireRole(JpakeRole.Phone);
        RequireStep(Step.Initial);

        BigInteger x1 = _scalars.NextScalar();
        BigInteger x2 = _scalars.NextScalar();
        BigInteger v1 = _scalars.NextScalar();
        BigInteger v2 = _scalars.NextScalar();

        ECPoint g1 = P256.Generator.Multiply(x1).Normalize();
        ECPoint g2 = P256.Generator.Multiply(x2).Normalize();
        SchnorrProof proof1 = SchnorrProof.Create(P256.Generator, g1, x1, v1, _ownId);
        SchnorrProof proof2 = SchnorrProof.Create(P256.Generator, g2, x2, v2, _ownId);

        _x2 = x2;
        _g1 = g1;
        _g2 = g2;

        byte[] content = CryptoPrimitives.Concat(
            P256.EncodePoint(g1), P256.EncodePoint(proof1.V), P256.EncodeScalar(proof1.R),
            P256.EncodePoint(g2), P256.EncodePoint(proof2.V), P256.EncodeScalar(proof2.R));
        if (content.Length != Stage01ContentLength)
        {
            throw new RrrProtocolException("invalid stage 0x01 size");
        }

        _frame01 = BuildFrame(Stage01, 0, content);
        _step = Step.PhoneStage01Sent;
        return _frame01;
    }

    public byte[] ProcessStage02(byte[] frame02)
    {
        RequireRole(JpakeRole.Phone);
        RequireStep(Step.PhoneStage01Sent);

        byte[] payload = RrrFrame.ParsePayload(frame02, RrrMessageType.Pair, _sessionId, 0);
        if (payload.Length != 1 + Stage02ContentLength || payload[0] != Stage02)
        {
            throw new RrrProtocolException("invalid stage 0x02");
        }

        int offset = 1;
        ECPoint g3 = ReadPoint(payload, ref offset);
        ECPoint v3 = ReadPoint(payload, ref offset);
        BigInteger r3 = ReadScalar(payload, ref offset);
        ECPoint g4 = ReadPoint(payload, ref offset);
        ECPoint v4 = ReadPoint(payload, ref offset);
        BigInteger r4 = ReadScalar(payload, ref offset);
        ECPoint b = ReadPoint(payload, ref offset);
        ECPoint vB = ReadPoint(payload, ref offset);
        BigInteger rB = ReadScalar(payload, ref offset);

        SchnorrProof.VerifyOrThrow(P256.Generator, g3, v3, r3, _peerId);
        SchnorrProof.VerifyOrThrow(P256.Generator, g4, v4, r4, _peerId);

        ECPoint genA = AddPoints(_g1!, g3, g4);
        ECPoint genB = AddPoints(_g1!, _g2!, g3);
        SchnorrProof.VerifyOrThrow(genB, b, vB, rB, _peerId);

        BigInteger x2s = _x2.Multiply(_secret).Mod(P256.Order);
        ECPoint a = genA.Multiply(x2s).Normalize();
        BigInteger vA = _scalars.NextScalar();
        SchnorrProof proofA = SchnorrProof.Create(genA, a, x2s, vA, _ownId);

        ECPoint sharedPoint = b.Subtract(g4.Multiply(x2s)).Normalize().Multiply(_x2).Normalize();
        if (sharedPoint.IsInfinity)
        {
            throw new RrrProtocolException("invalid shared secret");
        }

        byte[] sharedX = P256.EncodeXCoordinate(sharedPoint);
        byte[] content = CryptoPrimitives.Concat(
            P256.EncodePoint(a), P256.EncodePoint(proofA.V), P256.EncodeScalar(proofA.R));
        if (content.Length != Stage03ContentLength)
        {
            throw new RrrProtocolException("invalid stage 0x03 size");
        }

        byte[] frame03 = BuildFrame(Stage03, 1, content);
        _g3 = g3;
        _g4 = g4;
        _frame02 = (byte[])frame02.Clone();
        _frame03 = frame03;
        _keys = DeriveKeys(sharedX);
        _step = Step.PhoneStage03Sent;
        return frame03;
    }

    public byte[] CreateStage04()
    {
        RequireRole(JpakeRole.Phone);
        RequireStep(Step.PhoneStage03Sent);

        byte[] frame04 = BuildFrame(Stage04, 2, _keys!.ConfirmPhone);
        _step = Step.PhoneStage04Sent;
        return frame04;
    }

    public JpakeSessionKeys VerifyStage05(byte[] frame05)
    {
        RequireRole(JpakeRole.Phone);
        RequireStep(Step.PhoneStage04Sent);

        byte[] payload = RrrFrame.ParsePayload(frame05, RrrMessageType.Pair, _sessionId, 1);
        if (payload.Length != 1 + ConfirmationLength || payload[0] != Stage05)
        {
            throw new RrrProtocolException("invalid stage 0x05");
        }

        if (!CryptographicOperations.FixedTimeEquals(payload.AsSpan(1), _keys!.ConfirmPc))
        {
            throw new RrrProtocolException("invalid confirmation");
        }

        _step = Step.Completed;
        return _keys;
    }

    public byte[] ProcessStage01AndCreateStage02(byte[] frame01)
    {
        RequireRole(JpakeRole.Pc);
        RequireStep(Step.Initial);

        byte[] payload = RrrFrame.ParsePayload(frame01, RrrMessageType.Pair, _sessionId, 0);
        if (payload.Length != 1 + Stage01ContentLength || payload[0] != Stage01)
        {
            throw new RrrProtocolException("invalid stage 0x01");
        }

        int offset = 1;
        ECPoint g1 = ReadPoint(payload, ref offset);
        ECPoint v1 = ReadPoint(payload, ref offset);
        BigInteger r1 = ReadScalar(payload, ref offset);
        ECPoint g2 = ReadPoint(payload, ref offset);
        ECPoint v2 = ReadPoint(payload, ref offset);
        BigInteger r2 = ReadScalar(payload, ref offset);

        SchnorrProof.VerifyOrThrow(P256.Generator, g1, v1, r1, _peerId);
        SchnorrProof.VerifyOrThrow(P256.Generator, g2, v2, r2, _peerId);

        BigInteger x3 = _scalars.NextScalar();
        BigInteger x4 = _scalars.NextScalar();
        BigInteger v3 = _scalars.NextScalar();
        BigInteger v4 = _scalars.NextScalar();

        ECPoint g3 = P256.Generator.Multiply(x3).Normalize();
        ECPoint g4 = P256.Generator.Multiply(x4).Normalize();
        SchnorrProof proof3 = SchnorrProof.Create(P256.Generator, g3, x3, v3, _ownId);
        SchnorrProof proof4 = SchnorrProof.Create(P256.Generator, g4, x4, v4, _ownId);

        ECPoint genB = AddPoints(g1, g2, g3);
        BigInteger x4s = x4.Multiply(_secret).Mod(P256.Order);
        ECPoint b = genB.Multiply(x4s).Normalize();
        BigInteger vB = _scalars.NextScalar();
        SchnorrProof proofB = SchnorrProof.Create(genB, b, x4s, vB, _ownId);

        byte[] content = CryptoPrimitives.Concat(
            P256.EncodePoint(g3), P256.EncodePoint(proof3.V), P256.EncodeScalar(proof3.R),
            P256.EncodePoint(g4), P256.EncodePoint(proof4.V), P256.EncodeScalar(proof4.R),
            P256.EncodePoint(b), P256.EncodePoint(proofB.V), P256.EncodeScalar(proofB.R));
        if (content.Length != Stage02ContentLength)
        {
            throw new RrrProtocolException("invalid stage 0x02 size");
        }

        byte[] frame02 = BuildFrame(Stage02, 0, content);
        _x4 = x4;
        _g1 = g1;
        _g2 = g2;
        _g3 = g3;
        _g4 = g4;
        _frame01 = (byte[])frame01.Clone();
        _frame02 = frame02;
        _step = Step.PcStage01Processed;
        return frame02;
    }

    public void ProcessStage03(byte[] frame03)
    {
        RequireRole(JpakeRole.Pc);
        RequireStep(Step.PcStage01Processed);

        byte[] payload = RrrFrame.ParsePayload(frame03, RrrMessageType.Pair, _sessionId, 1);
        if (payload.Length != 1 + Stage03ContentLength || payload[0] != Stage03)
        {
            throw new RrrProtocolException("invalid stage 0x03");
        }

        int offset = 1;
        ECPoint a = ReadPoint(payload, ref offset);
        ECPoint vA = ReadPoint(payload, ref offset);
        BigInteger rA = ReadScalar(payload, ref offset);
        ECPoint genA = AddPoints(_g1!, _g3!, _g4!);
        SchnorrProof.VerifyOrThrow(genA, a, vA, rA, _peerId);

        BigInteger x4s = _x4.Multiply(_secret).Mod(P256.Order);
        ECPoint sharedPoint = a.Subtract(_g2!.Multiply(x4s)).Normalize().Multiply(_x4).Normalize();
        if (sharedPoint.IsInfinity)
        {
            throw new RrrProtocolException("invalid shared secret");
        }

        byte[] sharedX = P256.EncodeXCoordinate(sharedPoint);
        _frame03 = (byte[])frame03.Clone();
        _keys = DeriveKeys(sharedX);
        _step = Step.PcStage03Processed;
    }

    public byte[] VerifyStage04AndCreateStage05(byte[] frame04)
    {
        RequireRole(JpakeRole.Pc);
        RequireStep(Step.PcStage03Processed);

        byte[] payload = RrrFrame.ParsePayload(frame04, RrrMessageType.Pair, _sessionId, 2);
        if (payload.Length != 1 + ConfirmationLength || payload[0] != Stage04)
        {
            throw new RrrProtocolException("invalid stage 0x04");
        }

        if (!CryptographicOperations.FixedTimeEquals(payload.AsSpan(1), _keys!.ConfirmPhone))
        {
            throw new RrrProtocolException("invalid confirmation");
        }

        byte[] frame05 = BuildFrame(Stage05, 1, _keys.ConfirmPc);
        _step = Step.Completed;
        return frame05;
    }

    internal JpakeSessionKeys DerivedKeys => _keys ?? throw new RrrProtocolException("keys not derived");

    public JpakeSessionKeys SessionKeys => _step == Step.Completed && _keys is not null
        ? _keys
        : throw new RrrProtocolException("keys not confirmed");

    public void Dispose()
    {
        Clear(_frame01);
        Clear(_frame02);
        Clear(_frame03);
        if (_keys is not null)
        {
            Clear(_keys.SharedSecretX);
            Clear(_keys.TranscriptHash);
            Clear(_keys.Prk);
            Clear(_keys.KeyConfirmKey);
            Clear(_keys.ConfirmPhone);
            Clear(_keys.ConfirmPc);
            Clear(_keys.PairingMaster);
            Clear(_keys.PhoneToPcKey);
            Clear(_keys.PcToPhoneKey);
        }
    }

    private byte[] BuildFrame(byte stage, ulong sequence, byte[] content)
    {
        byte[] payload = CryptoPrimitives.Concat(new byte[] { stage }, content);
        return RrrFrame.Create(RrrMessageType.Pair, _sessionId, sequence, payload);
    }

    private JpakeSessionKeys DeriveKeys(byte[] sharedSecretX)
    {
        byte[] transcript = CryptoPrimitives.Concat(_helloFrame, _helloAckFrame, _frame01!, _frame02!, _frame03!);
        byte[] th = CryptoPrimitives.Sha256(transcript);
        byte[] prk = CryptoPrimitives.HmacSha256(th, sharedSecretX);
        byte[] keyConfirmKey = CryptoPrimitives.HkdfExpand(prk, "RRR/v1/key-confirm", DerivedKeyLength);
        byte[] confirmPhone = CryptoPrimitives.HmacSha256(
            keyConfirmKey,
            CryptoPrimitives.Concat(Encoding.UTF8.GetBytes("RRR/v1/key-confirm/phone"), th));
        byte[] confirmPc = CryptoPrimitives.HmacSha256(
            keyConfirmKey,
            CryptoPrimitives.Concat(Encoding.UTF8.GetBytes("RRR/v1/key-confirm/pc"), th));
        byte[] pairingMaster = CryptoPrimitives.HkdfExpand(prk, "RRR/v1/pairing-master", DerivedKeyLength);
        byte[] phoneToPcKey = CryptoPrimitives.HkdfExpand(prk, "RRR/v1/aes-256-gcm/phone-to-pc", DerivedKeyLength);
        byte[] pcToPhoneKey = CryptoPrimitives.HkdfExpand(prk, "RRR/v1/aes-256-gcm/pc-to-phone", DerivedKeyLength);
        return new JpakeSessionKeys(
            sharedSecretX,
            th,
            prk,
            keyConfirmKey,
            confirmPhone,
            confirmPc,
            pairingMaster,
            phoneToPcKey,
            pcToPhoneKey);
    }

    private static ECPoint AddPoints(params ECPoint[] points)
    {
        ECPoint sum = points[0];
        for (int i = 1; i < points.Length; i++)
        {
            sum = sum.Add(points[i]);
        }

        sum = sum.Normalize();
        if (sum.IsInfinity)
        {
            throw new RrrProtocolException("invalid point sum");
        }

        return sum;
    }

    private static ECPoint ReadPoint(byte[] payload, ref int offset)
    {
        ECPoint point = P256.DecodePoint(payload.AsSpan(offset, P256.PointSize));
        offset += P256.PointSize;
        return point;
    }

    private static BigInteger ReadScalar(byte[] payload, ref int offset)
    {
        BigInteger value = P256.DecodeScalar(payload.AsSpan(offset, P256.ScalarSize));
        offset += P256.ScalarSize;
        return value;
    }

    private void RequireRole(JpakeRole role)
    {
        if (_role != role)
        {
            throw new RrrProtocolException("unexpected role for this step");
        }
    }

    private void RequireStep(Step expected)
    {
        if (_step != expected)
        {
            throw new RrrProtocolException("unexpected step order");
        }
    }

    private static void Clear(byte[]? value)
    {
        if (value is not null)
        {
            CryptographicOperations.ZeroMemory(value);
        }
    }
}
