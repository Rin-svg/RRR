using System.Diagnostics;
using System.Security.Cryptography;

namespace Rrr.Companion;

internal sealed class PairingCodeManager
{
    private const int LifetimeSeconds = 60;
    private const int MaximumFailures = 3;
    private readonly object _sync = new();
    private string? _code;
    private long _createdAt;
    private int _failures;
    private readonly Func<string> _codeGenerator;

    public PairingCodeManager(Func<string>? codeGenerator = null)
    {
        _codeGenerator = codeGenerator ??
            (() => RandomNumberGenerator.GetInt32(1_000_000).ToString("D6"));
    }

    public event Action? PairingSucceeded;
    public event Action<string>? CodeGenerated;

    public string GetActiveCode()
    {
        string code;
        bool generated = false;
        lock (_sync)
        {
            if (!IsActiveLocked(_code))
            {
                _code = _codeGenerator();
                _createdAt = Stopwatch.GetTimestamp();
                _failures = 0;
                generated = true;
                Console.WriteLine($"Code de premier appairage (valable 60 s) : {_code}");
            }

            code = _code!;
        }

        if (generated)
        {
            CodeGenerated?.Invoke(code);
        }

        return code;
    }

    public void Cancel()
    {
        lock (_sync)
        {
            Invalidate();
        }
    }

    public bool TryGetActiveCode(out string code, out TimeSpan remaining)
    {
        lock (_sync)
        {
            if (IsActiveLocked(_code))
            {
                code = _code!;
                remaining = TimeSpan.FromSeconds(LifetimeSeconds) - Stopwatch.GetElapsedTime(_createdAt);
                return true;
            }
        }

        code = string.Empty;
        remaining = TimeSpan.Zero;
        return false;
    }

    public bool IsActive(string? code)
    {
        lock (_sync)
        {
            return IsActiveLocked(code);
        }
    }

    public void RecordFailure(string? code)
    {
        bool invalidated = false;
        lock (_sync)
        {
            if (!IsActiveLocked(code))
            {
                return;
            }

            _failures++;
            if (_failures >= MaximumFailures)
            {
                Invalidate();
                invalidated = true;
            }
        }

        if (invalidated)
        {
            Console.WriteLine("Code d'appairage invalidé après trois échecs.");
        }
    }

    public void Consume(string? code)
    {
        bool consumed = false;
        lock (_sync)
        {
            if (IsActiveLocked(code))
            {
                Invalidate();
                consumed = true;
            }
        }

        if (consumed)
        {
            PairingSucceeded?.Invoke();
        }
    }

    private bool IsActiveLocked(string? code) =>
        code is not null &&
        code == _code &&
        Stopwatch.GetElapsedTime(_createdAt) < TimeSpan.FromSeconds(LifetimeSeconds);

    private void Invalidate()
    {
        _code = null;
        _createdAt = 0;
        _failures = 0;
    }
}
