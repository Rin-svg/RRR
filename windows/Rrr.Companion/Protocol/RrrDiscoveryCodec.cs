using System.Text;

namespace Rrr.Companion.Protocol;

internal sealed record RrrDiscoveredCompanion(
    byte[] CompanionId,
    string Name,
    ulong? BluetoothAddress);

internal static class RrrDiscoveryCodec
{
    private const byte SchemaVersion = 1;
    private const int CompanionIdLength = 16;
    private const int MaximumNameLength = 64;

    public static bool IsRequest(RrrPacket packet)
    {
        if (packet.Type != RrrMessageType.Discover)
        {
            return false;
        }

        if (packet.SessionId != 0 ||
            packet.Sequence != 0 ||
            packet.Payload.Length != 1 ||
            packet.Payload[0] != SchemaVersion)
        {
            throw new RrrProtocolException("invalid discovery request");
        }

        return true;
    }

    public static byte[] CreateResponse(
        ReadOnlySpan<byte> companionId,
        string name,
        ulong? bluetoothAddress)
    {
        if (companionId.Length != CompanionIdLength)
        {
            throw new ArgumentException("Companion ID must be 16 bytes", nameof(companionId));
        }

        byte[] nameBytes = Encoding.UTF8.GetBytes(name);
        if (nameBytes.Length is < 1 or > MaximumNameLength)
        {
            throw new ArgumentException(
                $"Companion name must contain 1 to {MaximumNameLength} UTF-8 bytes",
                nameof(name));
        }

        bool hasBluetoothAddress = bluetoothAddress is > 0;
        int addressLength = hasBluetoothAddress ? 6 : 0;
        byte[] payload = new byte[1 + CompanionIdLength + 1 + nameBytes.Length + 1 + addressLength];
        int offset = 0;
        payload[offset++] = SchemaVersion;
        companionId.CopyTo(payload.AsSpan(offset));
        offset += CompanionIdLength;
        payload[offset++] = checked((byte)nameBytes.Length);
        nameBytes.CopyTo(payload.AsSpan(offset));
        offset += nameBytes.Length;
        payload[offset++] = checked((byte)addressLength);
        if (hasBluetoothAddress)
        {
            for (int octet = 5; octet >= 0; octet--)
            {
                payload[offset++] = (byte)(bluetoothAddress!.Value >> (octet * 8));
            }
        }

        return RrrFrame.Create(RrrMessageType.DiscoverAck, 0, 0, payload);
    }

    public static RrrDiscoveredCompanion DecodeResponse(RrrPacket packet)
    {
        if (packet.Type != RrrMessageType.DiscoverAck ||
            packet.SessionId != 0 ||
            packet.Sequence != 0 ||
            packet.Payload.Length < 1 + CompanionIdLength + 1 + 1)
        {
            throw new RrrProtocolException("invalid discovery response");
        }

        ReadOnlySpan<byte> payload = packet.Payload;
        if (payload[0] != SchemaVersion)
        {
            throw new RrrProtocolException("unsupported discovery schema");
        }

        byte[] companionId = payload.Slice(1, CompanionIdLength).ToArray();
        int nameLength = payload[1 + CompanionIdLength];
        int nameOffset = 1 + CompanionIdLength + 1;
        if (nameLength is < 1 or > MaximumNameLength ||
            payload.Length < nameOffset + nameLength + 1)
        {
            throw new RrrProtocolException("invalid discovery name length");
        }

        string name;
        try
        {
            name = new UTF8Encoding(false, true).GetString(payload.Slice(nameOffset, nameLength));
        }
        catch (DecoderFallbackException exception)
        {
            throw new RrrProtocolException($"invalid discovery name: {exception.Message}");
        }

        if (string.IsNullOrWhiteSpace(name))
        {
            throw new RrrProtocolException("empty discovery name");
        }

        int addressOffset = nameOffset + nameLength;
        int addressLength = payload[addressOffset];
        ulong? bluetoothAddress = addressLength switch
        {
            0 => null,
            6 when payload.Length == addressOffset + 1 + 6 =>
                ((ulong)payload[addressOffset + 1] << 40) |
                ((ulong)payload[addressOffset + 2] << 32) |
                ((ulong)payload[addressOffset + 3] << 24) |
                ((ulong)payload[addressOffset + 4] << 16) |
                ((ulong)payload[addressOffset + 5] << 8) |
                payload[addressOffset + 6],
            _ => throw new RrrProtocolException("invalid Bluetooth address length"),
        };
        if (payload.Length != addressOffset + 1 + addressLength)
        {
            throw new RrrProtocolException("trailing discovery response data");
        }

        return new RrrDiscoveredCompanion(companionId, name, bluetoothAddress);
    }
}
