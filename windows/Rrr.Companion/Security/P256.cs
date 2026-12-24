using Org.BouncyCastle.Asn1.X9;
using Org.BouncyCastle.Crypto.EC;
using Org.BouncyCastle.Math;
using Org.BouncyCastle.Math.EC;

namespace Rrr.Companion.Security;

internal static class P256
{
    private static readonly X9ECParameters Curve = CustomNamedCurves.GetByName("secp256r1");

    public static readonly BigInteger Order = Curve.N;
    public static readonly ECPoint Generator = Curve.G.Normalize();

    public const int PointSize = 65;
    public const int ScalarSize = 32;

    public static byte[] EncodePoint(ECPoint point)
    {
        byte[] encoded = point.Normalize().GetEncoded(false);
        if (encoded.Length != PointSize)
        {
            throw new RrrProtocolException("invalid point encoding");
        }

        return encoded;
    }

    public static byte[] EncodeCompressedPoint(ECPoint point)
    {
        byte[] encoded = point.Normalize().GetEncoded(true);
        if (encoded.Length != 33 || (encoded[0] != 0x02 && encoded[0] != 0x03))
        {
            throw new RrrProtocolException("invalid compressed point encoding");
        }

        return encoded;
    }

    public static ECPoint DecodePoint(ReadOnlySpan<byte> encoded)
    {
        if (encoded.Length != PointSize || encoded[0] != 0x04)
        {
            throw new RrrProtocolException("invalid point encoding");
        }

        ECPoint point;
        try
        {
            point = Curve.Curve.DecodePoint(encoded.ToArray()).Normalize();
        }
        catch (Exception)
        {
            throw new RrrProtocolException("invalid point encoding");
        }

        if (point.IsInfinity || !point.IsValid())
        {
            throw new RrrProtocolException("invalid point");
        }

        return point;
    }

    public static byte[] EncodeScalar(BigInteger value)
    {
        if (value.SignValue <= 0 || value.CompareTo(Order) >= 0)
        {
            throw new RrrProtocolException("invalid scalar");
        }

        return ToFixed32(value);
    }

    public static BigInteger DecodeScalar(ReadOnlySpan<byte> encoded)
    {
        if (encoded.Length != ScalarSize)
        {
            throw new RrrProtocolException("invalid scalar length");
        }

        BigInteger value = new(1, encoded.ToArray());
        if (value.SignValue <= 0 || value.CompareTo(Order) >= 0)
        {
            throw new RrrProtocolException("invalid scalar");
        }

        return value;
    }

    public static byte[] EncodeXCoordinate(ECPoint point)
    {
        byte[] encoded = EncodePoint(point);
        return encoded[1..33];
    }

    internal static byte[] ToFixed32(BigInteger value)
    {
        byte[] unsigned = value.ToByteArrayUnsigned();
        if (unsigned.Length > ScalarSize)
        {
            throw new RrrProtocolException("invalid scalar");
        }

        byte[] result = new byte[ScalarSize];
        unsigned.CopyTo(result, ScalarSize - unsigned.Length);
        return result;
    }
}
