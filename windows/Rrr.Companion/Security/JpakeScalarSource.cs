using Org.BouncyCastle.Math;
using Org.BouncyCastle.Security;

namespace Rrr.Companion.Security;

public interface IJpakeScalarSource
{
    BigInteger NextScalar();
}

public sealed class SecureJpakeScalarSource : IJpakeScalarSource
{
    private readonly SecureRandom _random = new();

    public BigInteger NextScalar()
    {
        byte[] bytes = new byte[P256.ScalarSize];
        while (true)
        {
            _random.NextBytes(bytes);
            BigInteger value = new(1, bytes);
            if (value.SignValue > 0 && value.CompareTo(P256.Order) < 0)
            {
                return value;
            }
        }
    }
}
