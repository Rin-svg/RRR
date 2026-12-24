using System.Text;
using Org.BouncyCastle.Math;
using Org.BouncyCastle.Math.EC;

namespace Rrr.Companion.Security;

internal readonly record struct SchnorrProof(ECPoint V, BigInteger R)
{
    public static SchnorrProof Create(ECPoint basePoint, ECPoint publicPoint, BigInteger secret, BigInteger nonce, string userId)
    {
        basePoint = basePoint.Normalize();
        publicPoint = publicPoint.Normalize();
        ECPoint v = basePoint.Multiply(nonce).Normalize();
        BigInteger h = Challenge(basePoint, v, publicPoint, userId);
        BigInteger r = nonce.Subtract(secret.Multiply(h)).Mod(P256.Order);
        if (!Verify(basePoint, publicPoint, v, r, userId))
        {
            throw new RrrProtocolException("invalid proof");
        }

        return new SchnorrProof(v, r);
    }

    public static void VerifyOrThrow(ECPoint basePoint, ECPoint publicPoint, ECPoint v, BigInteger r, string userId)
    {
        if (!Verify(basePoint, publicPoint, v, r, userId))
        {
            throw new RrrProtocolException("invalid proof");
        }
    }

    private static bool Verify(ECPoint basePoint, ECPoint publicPoint, ECPoint v, BigInteger r, string userId)
    {
        if (basePoint.IsInfinity || publicPoint.IsInfinity || v.IsInfinity)
        {
            return false;
        }

        if (!basePoint.IsValid() || !publicPoint.IsValid() || !v.IsValid())
        {
            return false;
        }

        if (r.SignValue <= 0 || r.CompareTo(P256.Order) >= 0)
        {
            return false;
        }

        BigInteger h = Challenge(basePoint, v, publicPoint, userId);
        ECPoint check = basePoint.Multiply(r).Add(publicPoint.Multiply(h)).Normalize();
        return check.Equals(v.Normalize());
    }

    private static BigInteger Challenge(ECPoint basePoint, ECPoint vPoint, ECPoint publicPoint, string userId)
    {
        byte[] gb = P256.EncodeCompressedPoint(basePoint);
        byte[] vb = P256.EncodeCompressedPoint(vPoint);
        byte[] db = P256.EncodeCompressedPoint(publicPoint);
        byte[] uid = Encoding.UTF8.GetBytes(userId);
        byte[] input = CryptoPrimitives.Concat(
            CryptoPrimitives.Len4(gb), gb,
            CryptoPrimitives.Len4(vb), vb,
            CryptoPrimitives.Len4(db), db,
            CryptoPrimitives.Len4(uid), uid);

        // Bouncy Castle 1.80: the SHA-256 output is read as a signed big-endian
        // two's-complement integer, then reduced modulo n.
        byte[] hash = CryptoPrimitives.Sha256(input);
        byte[] bigEndian = (byte[])hash.Clone();
        Array.Reverse(bigEndian);
        return new BigInteger(bigEndian).Mod(P256.Order);
    }
}
