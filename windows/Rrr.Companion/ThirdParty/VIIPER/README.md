# Binaires embarqués — VIIPER & usbip-win2

Déposez dans ce dossier (`windows/Rrr.Companion/ThirdParty/VIIPER/`) avant de compiler ou publier `Rrr.Companion` :

1. **`viiper.exe`** — exécutable officiel VIIPER (lancé automatiquement en arrière-plan par `RRR Compagnon` avec `server --no-tray`, fenêtre masquée).
2. **Installateur `usbip-win2`** — fichier `.msi` ou `.exe` dont le nom contient `usbip` (ex. `usbip-win2-0.9.8.1-setup.exe` ou `usbip-win2.msi`). Il est lancé silencieusement avec élévation UAC standard uniquement lors du premier démarrage si le pilote `usbip2_ude` / `usbip2_filter` n'est pas encore installé.

Ces fichiers sont copiés automatiquement vers `<sortie>\ThirdParty\VIIPER\` lors de `dotnet build` et `dotnet publish`. S'ils sont absents, la compilation et les tests continuent de réussir normalement.
