using Org.BouncyCastle.Math;
using Rrr.Companion.Security;
using Xunit;

namespace Rrr.Companion.Tests;

public sealed class JpakeVectorTests
{
    private readonly JpakeVector _vector = JpakeVector.Load();

    [Fact]
    public void VectorMetadata_MatchesCurveAndParticipantIds()
    {
        JpakeVector v = _vector;
        Assert.Equal("1.80", v.BouncyCastleVersion);
        Assert.Equal(v.OrderHex, Convert.ToHexString(P256.ToFixed32(P256.Order)).ToLowerInvariant());
        Assert.Equal(v.GeneratorHex, Convert.ToHexString(P256.EncodePoint(P256.Generator)).ToLowerInvariant());
        Assert.Equal(JpakeParticipant.PhoneParticipantId, v.PhoneParticipantId);
        Assert.Equal(JpakeParticipant.PcParticipantId, v.PcParticipantId);

        string pairingPassword = JpakeParticipant.FormatPairingPassword(v.Outputs.PairingMaster);
        Assert.Equal(Convert.ToHexString(v.Outputs.PairingMaster).ToLowerInvariant(), pairingPassword);
        Assert.Equal(64, pairingPassword.Length);
        Assert.Equal(
            v.Outputs.ReconnectPasswordScalar,
            P256.EncodeScalar(JpakeParticipant.DeriveSecretScalar(pairingPassword)));
    }

    [Fact]
    public void PhoneSide_MatchesVector()
    {
        JpakeVector v = _vector;
        FixedScalarSource scalars = new(v.X1, v.X2, v.V1, v.V2, v.VA);
        JpakeParticipant phone = new(
            JpakeRole.Phone,
            v.SessionId,
            v.Hello,
            v.HelloAck,
            v.Code,
            scalars);

        Assert.Equal(v.PairStage01, phone.CreateStage01());
        Assert.Equal(v.PairStage03, phone.ProcessStage02(v.PairStage02));
        Assert.Equal(v.PairStage04, phone.CreateStage04());
        Assert.Equal(v.Outputs.SharedSecretX, phone.DerivedKeys.SharedSecretX);
        Assert.Equal(v.Outputs.TranscriptHash, phone.DerivedKeys.TranscriptHash);

        JpakeSessionKeys keys = phone.VerifyStage05(v.PairStage05);
        AssertKeysMatch(v.Outputs, keys);
    }

    [Fact]
    public void PcSide_MatchesVector()
    {
        JpakeVector v = _vector;
        FixedScalarSource scalars = new(v.X3, v.X4, v.V3, v.V4, v.VB);
        JpakeParticipant pc = new(
            JpakeRole.Pc,
            v.SessionId,
            v.Hello,
            v.HelloAck,
            v.Code,
            scalars);

        Assert.Equal(v.PairStage02, pc.ProcessStage01AndCreateStage02(v.PairStage01));
        pc.ProcessStage03(v.PairStage03);
        Assert.Equal(v.Outputs.SharedSecretX, pc.DerivedKeys.SharedSecretX);
        Assert.Equal(v.Outputs.TranscriptHash, pc.DerivedKeys.TranscriptHash);

        Assert.Equal(v.PairStage05, pc.VerifyStage04AndCreateStage05(v.PairStage04));
        AssertKeysMatch(v.Outputs, pc.SessionKeys);
    }

    [Fact]
    public void WrongCode_MatchesVectorAndPcRejectsConfirmation()
    {
        JpakeVector v = _vector;

        Assert.Equal(
            v.WrongCode.SHex,
            Convert.ToHexString(P256.EncodeScalar(JpakeParticipant.DeriveSecretScalar(v.WrongCode.Code))).ToLowerInvariant());
        Assert.Equal("pc-rejects-confirmation", v.WrongCode.Expected);

        JpakeParticipant phone = new(
            JpakeRole.Phone,
            v.SessionId,
            v.Hello,
            v.HelloAck,
            v.WrongCode.Code,
            new FixedScalarSource(v.X1, v.X2, v.V1, v.V2, v.VA));
        JpakeParticipant pc = CreatePc(v);

        byte[] stage01 = phone.CreateStage01();
        Assert.Equal(v.PairStage01, stage01);
        Assert.Equal(v.PairStage02, pc.ProcessStage01AndCreateStage02(stage01));

        byte[] wrongStage03 = phone.ProcessStage02(v.PairStage02);
        Assert.False(wrongStage03.SequenceEqual(v.PairStage03));

        pc.ProcessStage03(wrongStage03);
        Assert.False(pc.DerivedKeys.SharedSecretX.SequenceEqual(phone.DerivedKeys.SharedSecretX));

        byte[] wrongStage04 = phone.CreateStage04();
        Assert.Throws<RrrProtocolException>(() => pc.VerifyStage04AndCreateStage05(wrongStage04));
        Assert.Throws<RrrProtocolException>(() => _ = pc.SessionKeys);
    }

    [Fact]
    public void TamperedProofAndOffCurvePoint_AreRejected()
    {
        JpakeVector v = _vector;

        byte[] tamperedProof = (byte[])v.PairStage01.Clone();
        tamperedProof[^1] ^= 0x01;
        JpakeParticipant pc = CreatePc(v);
        Assert.Throws<RrrProtocolException>(() => pc.ProcessStage01AndCreateStage02(tamperedProof));

        byte[] offCurve = (byte[])v.PairStage01.Clone();
        offCurve[18 + 1] ^= 0x01;
        JpakeParticipant otherPc = CreatePc(v);
        Assert.Throws<RrrProtocolException>(() => otherPc.ProcessStage01AndCreateStage02(offCurve));
    }

    private static JpakeParticipant CreatePc(JpakeVector v) =>
        new(
            JpakeRole.Pc,
            v.SessionId,
            v.Hello,
            v.HelloAck,
            v.Code,
            new FixedScalarSource(v.X3, v.X4, v.V3, v.V4, v.VB));

    private static void AssertKeysMatch(JpakeOutputs expected, JpakeSessionKeys actual)
    {
        Assert.Equal(expected.TranscriptHash, actual.TranscriptHash);
        Assert.Equal(expected.SharedSecretX, actual.SharedSecretX);
        Assert.Equal(expected.Prk, actual.Prk);
        Assert.Equal(expected.KeyConfirmKey, actual.KeyConfirmKey);
        Assert.Equal(expected.ConfirmPhone, actual.ConfirmPhone);
        Assert.Equal(expected.ConfirmPc, actual.ConfirmPc);
        Assert.Equal(expected.PairingMaster, actual.PairingMaster);
        Assert.Equal(expected.PhoneToPcKey, actual.PhoneToPcKey);
        Assert.Equal(expected.PcToPhoneKey, actual.PcToPhoneKey);
    }

    private sealed class FixedScalarSource : IJpakeScalarSource
    {
        private readonly Queue<BigInteger> _values;

        public FixedScalarSource(params BigInteger[] values)
        {
            _values = new Queue<BigInteger>(values);
        }

        public BigInteger NextScalar() =>
            _values.Count > 0
                ? _values.Dequeue()
                : throw new InvalidOperationException("no scalar left");
    }
}
