namespace Rrr.Companion;

/// <summary>Erreur de protocole ou de validation cryptographique. Le message ne contient aucune donnée sensible.</summary>
public sealed class RrrProtocolException : Exception
{
    public RrrProtocolException(string message) : base(message)
    {
    }
}
