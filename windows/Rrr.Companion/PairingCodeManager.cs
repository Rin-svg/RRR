using System.Diagnostics;
using System.Security.Cryptography;

namespace Rrr.Companion;

internal sealed class PairingCodeManager
{
    private const int LifetimeSeconds = 60;
    private const int MaximumFailures = 3;
    private string? _code;
    private long _createdAt;
    private int _failures;
    private readonly Func<string> _codeGenerator;

    public PairingCodeManager(Func<string>? codeGenerator = null)
    {
        _codeGenerator = codeGenerator ??
            (() => RandomNumberGenerator.GetInt32(1_000_000).ToString("D6"));
    }

    public string GetActiveCode()
    {
        if (!IsActive(_code))
        {
            _code = _codeGenerator();
            _createdAt = Stopwatch.GetTimestamp();
            _failures = 0;
            Console.WriteLine($"Code de premier appairage (valable 60 s) : {_code}");
        }

        return _code!;
    }

    public bool IsActive(string? code) =>
        code is not null &&
        code == _code &&
        Stopwatch.GetElapsedTime(_createdAt) < TimeSpan.FromSeconds(LifetimeSeconds);

    public void RecordFailure(string? code)
    {
        if (!IsActive(code))
        {
            return;
        }

        _failures++;
        if (_failures >= MaximumFailures)
        {
            Invalidate();
            Console.WriteLine("Code d'appairage invalidé après trois échecs.");
        }
    }

    public void Consume(string? code)
    {
        if (IsActive(code))
        {
            Invalidate();
        }
    }

    private void Invalidate()
    {
        _code = null;
        _createdAt = 0;
        _failures = 0;
    }
}
