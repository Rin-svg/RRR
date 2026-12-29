namespace Rrr.Companion.Protocol;

/// <summary>
/// Réduction des rafales d'états reçues sur le canal RFCOMM (§3.3) :
/// - Manette : fusion autorisée si les boutons et le D-Pad sont identiques.
/// - Souris : fusion autorisée si les boutons sont identiques (cumuls).
/// - Clavier et texte Unicode : jamais fusionnés.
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
    /// Règle §3.3 : manette fusionnable si boutons et D-Pad égaux ; souris si boutons égaux ;
    /// clavier et Unicode jamais fusionnés.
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
