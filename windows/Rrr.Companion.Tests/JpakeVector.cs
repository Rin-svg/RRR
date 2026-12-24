using System.Text.Json;
using Org.BouncyCastle.Math;

namespace Rrr.Companion.Tests;

internal sealed record JpakeOutputs(
    byte[] TranscriptHash,
    byte[] SharedSecretX,
    byte[] Prk,
    byte[] KeyConfirmKey,
    byte[] ConfirmPhone,
    byte[] ConfirmPc,
    byte[] PairingMaster,
    byte[] ReconnectPasswordScalar,
    byte[] PhoneToPcKey,
    byte[] PcToPhoneKey);

internal sealed record WrongCodeCase(string Code, string SHex, string Expected);

internal sealed class JpakeVector
{
    public required string BouncyCastleVersion { get; init; }
    public required string PhoneParticipantId { get; init; }
    public required string PcParticipantId { get; init; }
    public required string Code { get; init; }
    public required string OrderHex { get; init; }
    public required string GeneratorHex { get; init; }
    public required uint SessionId { get; init; }
    public required byte[] Hello { get; init; }
    public required byte[] HelloAck { get; init; }
    public required BigInteger X1 { get; init; }
    public required BigInteger X2 { get; init; }
    public required BigInteger X3 { get; init; }
    public required BigInteger X4 { get; init; }
    public required BigInteger V1 { get; init; }
    public required BigInteger V2 { get; init; }
    public required BigInteger V3 { get; init; }
    public required BigInteger V4 { get; init; }
    public required BigInteger VA { get; init; }
    public required BigInteger VB { get; init; }
    public required byte[] PairStage01 { get; init; }
    public required byte[] PairStage02 { get; init; }
    public required byte[] PairStage03 { get; init; }
    public required byte[] PairStage04 { get; init; }
    public required byte[] PairStage05 { get; init; }
    public required JpakeOutputs Outputs { get; init; }
    public required WrongCodeCase WrongCode { get; init; }

    public static JpakeVector Load()
    {
        string path = FindPath();
        using JsonDocument document = JsonDocument.Parse(File.ReadAllBytes(path));
        JsonElement root = document.RootElement.GetProperty("vectors")[0];
        JsonElement inputs = root.GetProperty("inputs");
        JsonElement messages = root.GetProperty("messages");
        JsonElement outputs = root.GetProperty("outputs");
        JsonElement wrong = root.GetProperty("wrongCodeCase");

        return new JpakeVector
        {
            BouncyCastleVersion = root.GetProperty("bouncyCastleVersion").GetString()!,
            PhoneParticipantId = root.GetProperty("phoneParticipantId").GetString()!,
            PcParticipantId = root.GetProperty("pcParticipantId").GetString()!,
            Code = root.GetProperty("code").GetString()!,
            OrderHex = root.GetProperty("orderHex").GetString()!,
            GeneratorHex = root.GetProperty("generatorHex").GetString()!,
            SessionId = Convert.ToUInt32(root.GetProperty("sessionIdHex").GetString(), 16),
            Hello = Hex(root, "helloHex"),
            HelloAck = Hex(root, "helloAckHex"),
            X1 = Scalar(inputs, "x1Hex"),
            X2 = Scalar(inputs, "x2Hex"),
            X3 = Scalar(inputs, "x3Hex"),
            X4 = Scalar(inputs, "x4Hex"),
            V1 = Scalar(inputs, "v1Hex"),
            V2 = Scalar(inputs, "v2Hex"),
            V3 = Scalar(inputs, "v3Hex"),
            V4 = Scalar(inputs, "v4Hex"),
            VA = Scalar(inputs, "vAHex"),
            VB = Scalar(inputs, "vBHex"),
            PairStage01 = Hex(messages, "pairStage01Hex"),
            PairStage02 = Hex(messages, "pairStage02Hex"),
            PairStage03 = Hex(messages, "pairStage03Hex"),
            PairStage04 = Hex(messages, "pairStage04Hex"),
            PairStage05 = Hex(messages, "pairStage05Hex"),
            Outputs = new JpakeOutputs(
                Hex(outputs, "transcriptSha256Hex"),
                Hex(outputs, "sharedSecretXHex"),
                Hex(outputs, "prkHex"),
                Hex(outputs, "keyConfirmKeyHex"),
                Hex(outputs, "confirmPhoneHex"),
                Hex(outputs, "confirmPcHex"),
                Hex(outputs, "pairingMasterHex"),
                Hex(outputs, "reconnectPasswordScalarHex"),
                Hex(outputs, "phoneToPcKeyHex"),
                Hex(outputs, "pcToPhoneKeyHex")),
            WrongCode = new WrongCodeCase(
                wrong.GetProperty("code").GetString()!,
                wrong.GetProperty("sHex").GetString()!,
                wrong.GetProperty("expected").GetString()!),
        };
    }

    private static byte[] Hex(JsonElement element, string name) =>
        Convert.FromHexString(element.GetProperty(name).GetString()!);

    private static BigInteger Scalar(JsonElement element, string name) =>
        new(1, Hex(element, name));

    private static string FindPath()
    {
        DirectoryInfo? directory = new(AppContext.BaseDirectory);
        while (directory is not null)
        {
            string candidate = Path.Combine(directory.FullName, "docs", "test-vectors", "jpake-v1.json");
            if (File.Exists(candidate))
            {
                return candidate;
            }

            directory = directory.Parent;
        }

        throw new FileNotFoundException("docs/test-vectors/jpake-v1.json not found");
    }
}
