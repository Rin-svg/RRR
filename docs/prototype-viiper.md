# Backend manette virtuelle Windows — VIIPER

Le compagnon Windows utilise l'API TCP locale de VIIPER pour créer ou réutiliser une
manette Xbox 360 virtuelle. Les demandes Xbox, PS4 et PS5 utilisent le mapping XInput
commun défini dans `protocole.md`.

## Logiciels testés

| Élément | Version / état |
|---|---|
| VIIPER | 0.10.1 (`%LOCALAPPDATA%\VIIPER\viiper.exe`) |
| usbip-win2 | 0.9.8.1 (`C:\Program Files\USBip`) |
| Pilotes | `usbip2_ude` et `usbip2_filter` en état Running |
| Manette virtuelle | `xbox360` (bus 1, `USB\VID_045E&PID_028E`) |

Les binaires VIIPER et usbip-win2 ne sont pas versionnés dans le dépôt.

## Intégration au compagnon

- `windows/Rrr.Companion/Input/ViiperGamepadInjector.cs` : appelle l'API sur `127.0.0.1:3242`, crée/réutilise un bus et un périphérique `xbox360`, puis écrit les états XInput au format VIIPER de 20 octets little-endian.
- À la fermeture ou à la perte de session, le compagnon envoie d'abord un état neutre pour relâcher boutons, gâchettes et sticks.
- Si l'API ou le pilote n'est pas disponible, `OPEN` renvoie `DRIVER_MISSING` (`0x0006`).
- `windows/prototypes/viiper/probe.py` et `check_xinput.ps1` restent des outils manuels pour tester le pilote hors du compagnon.

## Prérequis d'installation

Installer VIIPER 0.10.1 et usbip-win2 0.9.8.1 avec leurs pilotes depuis leurs sources
officielles, puis démarrer le service VIIPER :

```powershell
viiper.exe server --no-tray
```

Le serveur doit écouter uniquement sur la boucle locale : USBIP `3241`, API `3242`.
L'installation de pilotes système demande des droits administrateur ; le compagnon ne
télécharge ni n'installe de pilotes.

## Validation et limites

- Les tests C# vérifient la création/réutilisation du périphérique, le mapping XInput,
  le format binaire envoyé et l'envoi d'un état neutre à la fermeture.
- Ce poste n'a pas VIIPER ni ses pilotes installés : l'injection dans un jeu ou `joy.cpl`
  reste à tester après installation.
- PS4 et PS5 sont exposées au PC comme manette Xbox 360/XInput, pas comme périphériques
  DirectInput ou HID PlayStation natifs.
