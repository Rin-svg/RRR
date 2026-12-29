# Backend manette virtuelle Windows — VIIPER

Le compagnon Windows utilise l'API TCP locale de VIIPER pour créer ou réutiliser une
manette Xbox 360 virtuelle. Les demandes Xbox, PS4 et PS5 utilisent le mapping XInput
commun défini dans `protocole.md`.

## Versions validées lors du prototype J0 (résultat historique)

| Élément | Version / état |
|---|---|
| VIIPER | 0.10.1 (`%LOCALAPPDATA%\VIIPER\viiper.exe`) |
| usbip-win2 | 0.9.8.1 (`C:\Program Files\USBip`) |
| Pilotes | `usbip2_ude` et `usbip2_filter` en état Running |
| Manette virtuelle | `xbox360` (bus 1, `USB\VID_045E&PID_028E`) |

Les binaires VIIPER et usbip-win2 ne sont pas versionnés dans le dépôt.

Sur le poste de test, l'exécutable VIIPER 0.10.1 a été installé dans le profil utilisateur depuis la release officielle et son SHA-256 a été vérifié (`813509c17016934e0ed9349c4ff03ab1ad8ba23503aa8c3a9c1b4120f4abdd7f`). `viiper.exe server --no-tray` démarre et répond au ping de l'API. Le pilote usbip-win2 reste à installer avec élévation administrateur.

## Intégration au compagnon

- `windows/Rrr.Companion/ThirdParty/VIIPER/` : dossier prévu pour embarquer `viiper.exe` et l'installateur `usbip-win2` (copiés automatiquement au build et à la publication si présents, sans bloquer la compilation s'ils sont absents).
- `windows/Rrr.Companion/ViiperRuntimeManager.cs` : vérifie la présence du pilote `usbip-win2` au démarrage, affiche « Préparation unique des manettes : cliquez sur Oui si Windows demande votre accord. » et lance l'installateur silencieux embarqué avec élévation UAC (`Verb = "runas"`, sans fenêtre), puis démarre/arrête automatiquement `viiper.exe server --no-tray` (`CreateNoWindow = true`).
- `windows/Rrr.Companion/Input/ViiperGamepadInjector.cs` : essaie uniquement le profil natif demandé sur `127.0.0.1:3242` (`dualshock4` 31 o LE pour PS4, `dualsense` 33 o LE pour PS5, `xbox360` 20 o LE pour Xbox). RRR utilise Y négatif = haut, XInput utilise Y positif = haut : le compagnon inverse `leftY` et `rightY` sur le profil Xbox 360 (X reste inchangé, positif = droite). Aucun repli silencieux vers Xbox 360 : si le profil demandé est absent ou rejeté par VIIPER, le compagnon renvoie `DRIVER_MISSING` (`0x0006`) et l'application Android propose de passer en `Mode PC : Xbox`.
- À la fermeture ou à la perte de session, le compagnon envoie d'abord un état neutre pour relâcher boutons, gâchettes et sticks.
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
- Ce poste n'a pas le pilote usbip-win2 installé : l'injection dans un jeu ou `joy.cpl`
  reste à tester après son installation. L'installateur officiel redémarre brièvement les
  hubs USB 3.0 et recommande de créer un point de restauration avant l'installation.
- Le profil `xbox360` (XInput) est validé en jeu ; les profils natifs `dualshock4` et `dualsense` restent à confirmer avec le binaire `viiper.exe` embarqué. L'application Android propose une bascule explicite **« Mode PC : PlayStation » ↔ « Mode PC : Xbox »** dans la barre inférieure des écrans PS4 et PS5.
