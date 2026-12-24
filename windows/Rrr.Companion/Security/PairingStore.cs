using System.Security.Cryptography;
using System.Runtime.Versioning;
using System.Text.Json;

namespace Rrr.Companion.Security;

[SupportedOSPlatform("windows")]
public sealed class PairingStore
{
    private static readonly object FileLock = new();
    private readonly string _filePath;

    public PairingStore(string? filePath = null)
    {
        _filePath = filePath ?? Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "RRR",
            "pairings.json");
    }

    public byte[]? Load(ReadOnlySpan<byte> pairingId)
    {
        ValidatePairingId(pairingId);

        lock (FileLock)
        {
            Dictionary<string, string> entries = ReadEntries();
            if (!entries.TryGetValue(Convert.ToHexString(pairingId), out string? encoded))
            {
                return null;
            }

            byte[] encrypted = Convert.FromBase64String(encoded);
            byte[] secret = ProtectedData.Unprotect(
                encrypted,
                pairingId.ToArray(),
                DataProtectionScope.CurrentUser);
            if (secret.Length != 32)
            {
                CryptographicOperations.ZeroMemory(secret);
                throw new CryptographicException("Stored pairing secret has an invalid length");
            }

            return secret;
        }
    }

    public void Save(ReadOnlySpan<byte> pairingId, ReadOnlySpan<byte> secret)
    {
        ValidatePairingId(pairingId);
        if (secret.Length != 32)
        {
            throw new ArgumentException("Pairing secret must be 32 bytes", nameof(secret));
        }

        lock (FileLock)
        {
            Dictionary<string, string> entries = ReadEntries();
            byte[] clearSecret = secret.ToArray();
            byte[]? protectedSecret = null;
            try
            {
                protectedSecret = ProtectedData.Protect(
                    clearSecret,
                    pairingId.ToArray(),
                    DataProtectionScope.CurrentUser);
                entries[Convert.ToHexString(pairingId)] = Convert.ToBase64String(protectedSecret);
                WriteEntries(entries);
            }
            finally
            {
                CryptographicOperations.ZeroMemory(clearSecret);
                if (protectedSecret is not null)
                {
                    CryptographicOperations.ZeroMemory(protectedSecret);
                }
            }
        }
    }

    public bool Remove(ReadOnlySpan<byte> pairingId)
    {
        ValidatePairingId(pairingId);

        lock (FileLock)
        {
            Dictionary<string, string> entries = ReadEntries();
            if (!entries.Remove(Convert.ToHexString(pairingId)))
            {
                return false;
            }

            WriteEntries(entries);
            return true;
        }
    }

    private Dictionary<string, string> ReadEntries()
    {
        if (!File.Exists(_filePath))
        {
            return new Dictionary<string, string>(StringComparer.Ordinal);
        }

        using FileStream stream = File.OpenRead(_filePath);
        return JsonSerializer.Deserialize<Dictionary<string, string>>(stream)
            ?? throw new InvalidDataException("Pairing store is empty or invalid");
    }

    private void WriteEntries(Dictionary<string, string> entries)
    {
        string? directory = Path.GetDirectoryName(_filePath);
        if (!string.IsNullOrEmpty(directory))
        {
            Directory.CreateDirectory(directory);
        }

        string temporaryPath = $"{_filePath}.{Guid.NewGuid():N}.tmp";
        try
        {
            using (FileStream stream = new(
                temporaryPath,
                FileMode.CreateNew,
                FileAccess.Write,
                FileShare.None))
            {
                JsonSerializer.Serialize(stream, entries);
                stream.Flush(flushToDisk: true);
            }

            File.Move(temporaryPath, _filePath, overwrite: true);
        }
        finally
        {
            if (File.Exists(temporaryPath))
            {
                File.Delete(temporaryPath);
            }
        }
    }

    private static void ValidatePairingId(ReadOnlySpan<byte> pairingId)
    {
        if (pairingId.Length != 16)
        {
            throw new ArgumentException("Pairing id must be 16 bytes", nameof(pairingId));
        }
    }

}
