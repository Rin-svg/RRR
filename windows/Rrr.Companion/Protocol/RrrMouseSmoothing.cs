namespace Rrr.Companion.Protocol;

/// <summary>
/// Lissage et resynchronisation des déplacements souris reçus en Bluetooth RFCOMM :
/// - découpe optionnelle des rafales (SplitDelta) avec somme entière exacte ;
/// - accumulateur de lissage plafonné à <see cref="MaxPixelsPerMs"/> pixels/ms (6 à 8 px/ms)
///   avec conservation exacte du reste entier et vidage immédiat avant clic / relâchement ;
/// - détection de réinitialisation du cumul (x, y) -> (0, 0) après reconnexion ou reprise.
/// </summary>
public static class RrrMouseSmoothing
{
    /// <summary>Seuil au-delà duquel un déplacement est découpé (en pixels, |dx| + |dy|).</summary>
    public const int SplitThreshold = 16;

    /// <summary>Nombre maximal de sous-pas.</summary>
    public const int MaxSteps = 4;

    /// <summary>Débit maximal du worker de lissage RFCOMM (pixels/ms, plage 6..8 px/ms).</summary>
    public const int MaxPixelsPerMs = 7;

    /// <summary>Seuil de saut vers (0, 0) indiquant une remise à zéro du cumul côté téléphone.</summary>
    public const int ResyncZeroThreshold = 32;

    /// <summary>
    /// Vrai si la référence de position cumulée doit être resynchronisée sans déplacer le curseur
    /// (première trame de session ou après un relâchement du veilleur, §10.3).
    /// La détection « retour à (0,0) » a été retirée pour ne pas avaler un vrai mouvement.
    /// </summary>
    public static bool ShouldResyncReference(
        bool hasReference,
        long previousX,
        long previousY,
        int incomingX,
        int incomingY) => !hasReference;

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

/// <summary>
/// Accumulateur entier de lissage souris RFCOMM : plafonne chaque restitution à
/// <see cref="MaxPixelsPerMs"/> pixels/ms (Manhattan) tout en conservant exactement le reste
/// entier jusqu'à épuisement complet ou vidage immédiat (<see cref="FlushAll"/>).
/// </summary>
public sealed class RfcommMouseSmoother(int maxPixelsPerMs = RrrMouseSmoothing.MaxPixelsPerMs)
{
    private readonly int _maxPixelsPerMs = Math.Clamp(maxPixelsPerMs, 6, 8);
    private long _pendingX;
    private long _pendingY;

    public int MaxPixelsPerMs => _maxPixelsPerMs;
    public long PendingX => _pendingX;
    public long PendingY => _pendingY;
    public bool HasPending => _pendingX != 0 || _pendingY != 0;

    /// <summary>
    /// Ajoute (dx, dy). En cas de demi-tour sur un axe (signe opposé au reliquat en attente),
    /// retourne le reliquat à injecter immédiatement avant d'accumuler le nouveau mouvement (§5.6).
    /// </summary>
    public (int FlushedDx, int FlushedDy) EnqueueWithReversalFlush(int dx, int dy)
    {
        bool reverseX = (dx > 0 && _pendingX < 0) || (dx < 0 && _pendingX > 0);
        bool reverseY = (dy > 0 && _pendingY < 0) || (dy < 0 && _pendingY > 0);
        (int FlushedDx, int FlushedDy) flushed = (0, 0);
        if (reverseX || reverseY)
        {
            flushed = FlushAll();
        }

        _pendingX += dx;
        _pendingY += dy;
        return flushed;
    }

    public void Enqueue(int dx, int dy)
    {
        _ = EnqueueWithReversalFlush(dx, dy);
    }

    public (int Dx, int Dy) DrainStep(int elapsedMs)
    {
        if (!HasPending)
        {
            return (0, 0);
        }

        long budget = (long)Math.Max(1, elapsedMs) * _maxPixelsPerMs;
        long absX = Math.Abs(_pendingX);
        long absY = Math.Abs(_pendingY);
        long magnitude = absX + absY;

        int stepX;
        int stepY;
        if (magnitude <= budget)
        {
            stepX = ClampToInt(_pendingX);
            stepY = ClampToInt(_pendingY);
        }
        else
        {
            stepX = (int)(_pendingX * budget / magnitude);
            stepY = (int)(_pendingY * budget / magnitude);
            if (stepX == 0 && stepY == 0)
            {
                if (absX >= absY)
                {
                    stepX = _pendingX > 0 ? 1 : -1;
                }
                else
                {
                    stepY = _pendingY > 0 ? 1 : -1;
                }
            }
        }

        _pendingX -= stepX;
        _pendingY -= stepY;
        return (stepX, stepY);
    }

    public (int Dx, int Dy) FlushAll()
    {
        int dx = ClampToInt(_pendingX);
        int dy = ClampToInt(_pendingY);
        _pendingX -= dx;
        _pendingY -= dy;
        return (dx, dy);
    }

    public void Clear()
    {
        _pendingX = 0;
        _pendingY = 0;
    }

    private static int ClampToInt(long value) =>
        (int)Math.Clamp(value, int.MinValue, int.MaxValue);
}
