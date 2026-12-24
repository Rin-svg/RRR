namespace Rrr.Companion.Security;

public sealed class JpakeSessionKeys
{
    internal JpakeSessionKeys(
        byte[] sharedSecretX,
        byte[] transcriptHash,
        byte[] prk,
        byte[] keyConfirmKey,
        byte[] confirmPhone,
        byte[] confirmPc,
        byte[] pairingMaster,
        byte[] phoneToPcKey,
        byte[] pcToPhoneKey)
    {
        SharedSecretX = sharedSecretX;
        TranscriptHash = transcriptHash;
        Prk = prk;
        KeyConfirmKey = keyConfirmKey;
        ConfirmPhone = confirmPhone;
        ConfirmPc = confirmPc;
        PairingMaster = pairingMaster;
        PhoneToPcKey = phoneToPcKey;
        PcToPhoneKey = pcToPhoneKey;
    }

    public byte[] SharedSecretX { get; }
    public byte[] TranscriptHash { get; }
    public byte[] Prk { get; }
    public byte[] KeyConfirmKey { get; }
    public byte[] ConfirmPhone { get; }
    public byte[] ConfirmPc { get; }
    public byte[] PairingMaster { get; }
    public byte[] PhoneToPcKey { get; }
    public byte[] PcToPhoneKey { get; }
}
