using System.Security.Cryptography;
using System.Text;

namespace Rrr.Companion.Security;

/// <summary>
/// Stocke le secret d'appairage de 32 octets avec DPAPI CurrentUser.
/// Le chiffrement est lié à l'identifiant d'appairage : une autre entrée ne peut pas le déchiffrer.
/// Le secret en clair n'est jamais écrit sur disque et il est effacé de la mémoire après usage.
/// </summary>
public sealed class PairingStore
{
    private const int HandleLength = 16;
    private const int SecretLength = 32;
    private const int HeaderLength = 5 + HandleLength;
    private static readonly byte[] Magic = "RRRP"u8.ToArray();
    private static readonly byte[] EntropyLabel = "RRR/v1/dpapi/pairing-master"u8.ToArray();

    private readonly string _directory;

    public PairingStore(string? directory = null)
    {
        _directory = directory ?? Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "RRR",
            "pairings");
    }

    public string DirectoryPath => _directory;

    public bool Contains(byte[] pairingHandle)
    {
        ValidateHandle(pairingHandle);
        return File.Exists(PathFor(pairingHandle));
    }

    public void Save(byte[] pairingHandle, byte[] pairingMaster)
    {
        ValidateHandle(pairingHandle);
        if (pairingMaster is null || pairingMaster.Length != SecretLength)
        {
            throw new RrrProtocolException("invalid pairing secret");
        }

        byte[] plaintext = new byte[HeaderLength + SecretLength];
        try
        {
            Buffer.BlockCopy(Magic, 0, plaintext, 0, Magic.Length);
            plaintext[Magic.Length] = 0x01;
            Buffer.BlockCopy(pairingHandle, 0, plaintext, 5, HandleLength);
            Buffer.BlockCopy(pairingMaster, 0, plaintext, HeaderLength, SecretLength);

            byte[] protectedBlob = ProtectedData.Protect(
                plaintext,
                BuildEntropy(pairingHandle),
                DataProtectionScope.CurrentUser);

            System.IO.Directory.CreateDirectory(_directory);
            string path = PathFor(pairingHandle);
            string temporary = path + ".tmp";
            File.WriteAllBytes(temporary, protectedBlob);
            File.Move(temporary, path, overwrite: true);
        }
        finally
        {
            CryptographicOperations.ZeroMemory(plaintext);
        }
    }

    public bool TryLoad(byte[] pairingHandle, out byte[] pairingMaster)
    {
        ValidateHandle(pairingHandle);
        pairingMaster = Array.Empty<byte>();
        string path = PathFor(pairingHandle);
        if (!File.Exists(path))
        {
            return false;
        }

        byte[] plaintext = Array.Empty<byte>();
        try
        {
            byte[] protectedBlob = File.ReadAllBytes(path);
            plaintext = ProtectedData.Unprotect(
                protectedBlob,
                BuildEntropy(pairingHandle),
                DataProtectionScope.CurrentUser);

            if (plaintext.Length != HeaderLength + SecretLength
                || !plaintext.AsSpan(0, Magic.Length).SequenceEqual(Magic)
                || plaintext[Magic.Length] != 0x01
                || !plaintext.AsSpan(5, HandleLength).SequenceEqual(pairingHandle))
            {
                return false;
            }

            byte[] secret = plaintext[HeaderLength..].ToArray();
            CryptographicOperations.ZeroMemory(plaintext);
            plaintext = Array.Empty<byte>();
            pairingMaster = secret;
            return true;
        }
        catch (CryptographicException)
        {
            return false;
        }
        catch (IOException)
        {
            return false;
        }
        finally
        {
            CryptographicOperations.ZeroMemory(plaintext);
        }
    }

    public bool Remove(byte[] pairingHandle)
    {
        ValidateHandle(pairingHandle);
        string path = PathFor(pairingHandle);
        bool existed = File.Exists(path);
        if (existed)
        {
            File.Delete(path);
        }

        return existed;
    }

    private string PathFor(byte[] pairingHandle) =>
        Path.Combine(_directory, Convert.ToHexString(pairingHandle).ToLowerInvariant() + ".bin");

    private static byte[] BuildEntropy(byte[] pairingHandle)
    {
        byte[] input = new byte[EntropyLabel.Length + HandleLength];
        Buffer.BlockCopy(EntropyLabel, 0, input, 0, EntropyLabel.Length);
        Buffer.BlockCopy(pairingHandle, 0, input, EntropyLabel.Length, HandleLength);
        return SHA256.HashData(input);
    }

    private static void ValidateHandle(byte[] pairingHandle)
    {
        if (pairingHandle is null || pairingHandle.Length != HandleLength)
        {
            throw new RrrProtocolException("invalid pairing handle");
        }
    }
}
