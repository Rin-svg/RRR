namespace Rrr.Companion.Protocol;

/// <summary>
/// Découpe des grands déplacements souris reçus en rafale RFCOMM : un bond accumulé pendant
/// une micro-coupure radio (|dx| + |dy| au-delà de <see cref="SplitThreshold"/> pixels) est
/// injecté en 2 à 4 sous-pas égaux plutôt qu'en un seul saut, pour un curseur plus fluide
/// en Bluetooth. Aucun facteur de sensibilité n'est appliqué ici — l'échelle dx/dy est la
/// même qu'en Wi-Fi/USB (l'injecteur injecte la différence brute de deux cumuls).
/// </summary>
public static class RrrMouseSmoothing
{
    /// <summary>Seuil au-delà duquel un déplacement est découpé (en pixels, |dx| + |dy|).</summary>
    public const int SplitThreshold = 16;

    /// <summary>Nombre maximal de sous-pas.</summary>
    public const int MaxSteps = 4;

    /// <summary>Vrai si le déplacement dépasse le seuil et doit être découpé.</summary>
    public static bool RequiresSplit(long dx, long dy) =>
        Math.Abs(dx) + Math.Abs(dy) > SplitThreshold;

    /// <summary>
    /// Nombre de sous-pas (1 si sous le seuil, sinon 2 à 4 : un pas tous les
    /// <see cref="SplitThreshold"/> pixels, borné à <see cref="MaxSteps"/>).
    /// </summary>
    public static int StepCount(long dx, long dy)
    {
        long magnitude = Math.Abs(dx) + Math.Abs(dy);
        if (magnitude <= SplitThreshold)
        {
            return 1;
        }

        long steps = (magnitude + SplitThreshold - 1) / SplitThreshold;
        return (int)Math.Min(MaxSteps, Math.Max(2, steps));
    }

    /// <summary>
    /// Découpe (dx, dy) en sous-pas égaux dont la somme est **exactement** (dx, dy) : les
    /// sous-pas sont les différences de positions télescopiques arrondies
    /// (k * d / steps), donc le reste entier est réparti sur les premiers sous-pas et aucun
    /// pixel n'est perdu ni compté deux fois, y compris pour des deltas négatifs.
    /// </summary>
    public static IReadOnlyList<(int Dx, int Dy)> SplitDelta(int dx, int dy)
    {
        int steps = StepCount(dx, dy);
        List<(int Dx, int Dy)> subSteps = new(steps);
        int previousX = 0;
        int previousY = 0;
        for (int position = 1; position <= steps; position++)
        {
            // Division entière vers zéro sur des cumuls télescopiques : p_steps == (dx, dy).
            int currentX = (int)((long)dx * position / steps);
            int currentY = (int)((long)dy * position / steps);
            subSteps.Add((currentX - previousX, currentY - previousY));
            previousX = currentX;
            previousY = currentY;
        }

        return subSteps;
    }
}
