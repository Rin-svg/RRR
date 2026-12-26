namespace Rrr.Companion.Protocol;

/// <summary>
/// Réduction des rafales d'états analogiques reçues sur le canal RFCOMM : quand plusieurs
/// trames STATE s'accumulent pendant une micro-coupure radio, les états consécutifs de même
/// type dont les parties discrètes sont identiques fusionnent en leur état le plus récent —
/// l'injecteur applique directement le plus récent au lieu de rejouer un vieux retard.
/// </summary>
public static class RrrStateCoalescer
{
    /// <summary>
    /// Renvoie, dans l'ordre, les indices des états à appliquer : un état n'est remplacé que
    /// par son successeur fusionnable immédiat, jamais au-delà, de sorte que chaque transition
    /// discrète — appui ou relâchement de bouton, D-Pad, touche clavier, texte Unicode —
    /// reste un survivant appliqué à sa place exacte dans la séquence.
    /// </summary>
    public static List<int> SelectSurvivors(IReadOnlyList<RrrInputState> states)
    {
        List<int> survivors = new(states.Count);
        for (int index = 0; index < states.Count; index++)
        {
            if (survivors.Count > 0 && Coalescible(states[survivors[^1]], states[index]))
            {
                survivors[^1] = index;
            }
            else
            {
                survivors.Add(index);
            }
        }

        return survivors;
    }

    /// <summary>
    /// Deux états ne fusionnent que s'ils portent les mêmes valeurs discrètes : boutons et
    /// D-Pad pour la manette, boutons pour la souris (axes et molettes sont des cumuls, le
    /// plus récent encode déjà le total). Le clavier et l'Unicode sont intégralement discrèts :
    /// jamais fusionnés.
    /// </summary>
    private static bool Coalescible(RrrInputState pending, RrrInputState incoming) =>
        (pending, incoming) switch
        {
            (RrrGamepadState previous, RrrGamepadState next) =>
                previous.Buttons == next.Buttons && previous.Dpad == next.Dpad,
            (RrrMouseState previous, RrrMouseState next) => previous.Buttons == next.Buttons,
            _ => false,
        };
}
