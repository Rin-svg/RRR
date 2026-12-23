# Prototype VIIPER — manette Xbox 360 virtuelle (J0)

Prototype local pour vérifier que VIIPER crée une manette virtuelle utilisable par Windows.
Ce n'est pas encore le compagnon : le compagnon C# appellera plus tard la même API.

## Logiciels testés

| Élément | Version / état |
|---|---|
| VIIPER | 0.10.1 (`%LOCALAPPDATA%\VIIPER\viiper.exe`) |
| usbip-win2 | 0.9.8.1 (`C:\Program Files\USBip`) |
| Pilotes | `usbip2_ude` et `usbip2_filter` en état Running |
| Manette virtuelle | `xbox360` (bus 1, `USB\VID_045E&PID_028E`) |

Les binaires VIIPER et usbip-win2 ne sont pas versionnés dans le dépôt.

## Fichiers

- `windows/prototypes/viiper/probe.py` : crée un bus et une manette Xbox 360 virtuels, ouvre le flux et envoie des entrées animées (boutons, sticks, gâchettes, croix).
- `windows/prototypes/viiper/check_xinput.ps1` : lit l'état de la manette avec XInput et affiche les valeurs.

## Lancer le prototype

1. Démarrer le serveur VIIPER : `viiper.exe server --no-tray`. Le serveur écoute sur `127.0.0.1` (USBIP 3241, API 3242). Le mot de passe API est stocké dans `%APPDATA%\VIIPER\viiper.key.txt` ; ne pas l'afficher.
2. Dans un autre terminal : `py -3 windows/prototypes/viiper/probe.py` (durée par défaut : 600 s ; passer une durée en secondes en argument, par exemple `60`).
3. Ouvrir `joy.cpl`, ou lancer `powershell.exe -NoProfile -ExecutionPolicy Bypass -File windows/prototypes/viiper/check_xinput.ps1`.

## Résultats observés

- Le serveur répond à `ping` et crée le bus et la manette `xbox360`.
- Windows affiche « Contrôleur XBOX 360 pour Windows » dans `joy.cpl`, avec le statut OK.
- `check_xinput.ps1` voit la manette (index 0) et les valeurs changent pendant l'animation : boutons (`0x1000`, `0x2000`, ...), gâchettes (`lt`, `rt`), sticks.

## Limites

- Le script Python sert uniquement à la vérification J0. Ce n'est pas un composant du produit.
- L'installation de VIIPER, d'usbip-win2 et des pilotes sera intégrée au compagnon plus tard (jalon J5).
- Aucun test hors réseau local de test.
