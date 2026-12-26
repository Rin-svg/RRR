# Pilote embarqué — VB-CABLE

Déposez dans ce dossier (`windows/Rrr.Companion/ThirdParty/VBCABLE/`) les fichiers extraits de `VBCABLE_Driver_Pack46.zip` :

1. **`VBCABLE_Setup_x64.exe`** — installateur 64 bits, lancé silencieusement (`-i -h`) avec élévation UAC au premier démarrage si « CABLE Input » est absent.
2. **`vbMmeCable64_win10.inf`** — définition du pilote pour Windows 10 / 11 x64.
3. **`vbaudio_cable64_win10.cat`** — signature du pilote Windows 10 / 11 x64.
4. **`vbaudio_cable64_win10.sys`** — pilote audio virtuel Windows 10 / 11 x64.

Vous pouvez aussi copier tout le contenu extrait du pack : seuls les fichiers ci-dessus sont nécessaires pour Windows 10 / 11 x64.

Ces fichiers sont copiés automatiquement vers `<sortie>\ThirdParty\VBCABLE\` lors de `dotnet build` et `dotnet publish` (le `README.md` est exclu). S'ils sont absents, la compilation et les tests continuent de réussir normalement.
