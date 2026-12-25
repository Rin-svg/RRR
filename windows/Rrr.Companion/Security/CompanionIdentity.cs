using System.Security.Cryptography;

namespace Rrr.Companion.Security;

internal static class CompanionIdentity
{
    private static readonly object FileLock = new();

    public static byte[] LoadOrCreate(string? filePath = null)
    {
        string path = filePath ?? Path.Combine(
            Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
            "RRR",
            "companion.id");

        lock (FileLock)
        {
            if (File.Exists(path))
            {
                return Read(path);
            }

            string? directory = Path.GetDirectoryName(path);
            if (!string.IsNullOrEmpty(directory))
            {
                Directory.CreateDirectory(directory);
            }

            byte[] identity = RandomNumberGenerator.GetBytes(16);
            string temporaryPath = $"{path}.{Guid.NewGuid():N}.tmp";
            try
            {
                File.WriteAllText(temporaryPath, Convert.ToHexString(identity));
                try
                {
                    File.Move(temporaryPath, path);
                }
                catch (IOException) when (File.Exists(path))
                {
                    CryptographicOperations.ZeroMemory(identity);
                    return Read(path);
                }

                return identity;
            }
            finally
            {
                if (File.Exists(temporaryPath))
                {
                    File.Delete(temporaryPath);
                }
            }
        }
    }

    private static byte[] Read(string path)
    {
        string encoded = File.ReadAllText(path).Trim();
        if (encoded.Length != 32)
        {
            throw new InvalidDataException("Companion identity has an invalid length");
        }

        try
        {
            return Convert.FromHexString(encoded);
        }
        catch (FormatException exception)
        {
            throw new InvalidDataException("Companion identity is malformed", exception);
        }
    }
}
