namespace Rrr.Companion.Protocol;

/// <summary>
/// Fenêtre glissante bornée pour calculer p50 et p95 (en ms), sans donnée saisie ni secret (§12.1).
/// </summary>
public sealed class LatencyStats(int capacity = LatencyStats.DefaultCapacity)
{
    public const int DefaultCapacity = 256;

    private readonly object _lock = new();
    private readonly double[] _samples = new double[capacity];
    private int _count;
    private int _index;

    public void Record(double valueMs)
    {
        if (!double.IsFinite(valueMs) || valueMs < 0)
        {
            return;
        }

        lock (_lock)
        {
            _samples[_index] = valueMs;
            _index = (_index + 1) % _samples.Length;
            if (_count < _samples.Length)
            {
                _count++;
            }
        }
    }

    public LatencySnapshot GetSnapshot()
    {
        lock (_lock)
        {
            if (_count == 0)
            {
                return new LatencySnapshot(0, null, null);
            }

            double[] sorted = new double[_count];
            Array.Copy(_samples, sorted, _count);
            Array.Sort(sorted);
            return new LatencySnapshot(
                Count: _count,
                P50Ms: Percentile(sorted, 0.50),
                P95Ms: Percentile(sorted, 0.95));
        }
    }

    public void Clear()
    {
        lock (_lock)
        {
            _count = 0;
            _index = 0;
        }
    }

    private static double Percentile(double[] sorted, double p)
    {
        int index = Math.Clamp((int)((sorted.Length - 1) * p), 0, sorted.Length - 1);
        return sorted[index];
    }
}

public sealed record LatencySnapshot(int Count, double? P50Ms, double? P95Ms);
