# Plan de travail — Rafael

Cette checklist suit le périmètre Rafael défini dans le README. Les tâches terminées restent marquées ; les tâches bloquées ne sont pas considérées comme terminées. Les changements de protocole exigent la revue de Rafael et Rivaldo.

## J0 — Contrat commun

- [x] Écrire la proposition protocolaire v1 : en-tête, transports, états, contrôle et temporisations (`protocole.md`).
- [x] Écrire la proposition de sécurité : J-PAKE, dérivation de clés, chiffrement et stockage (`securite.md`).
- [x] Ajouter les premiers vecteurs JSON partagés pour Kotlin et C# (`test-vectors/`).
- [x] Faire relire et valider le protocole et la sécurité par Rivaldo ; incorporer les décisions avant de figer v1. Rivaldo a approuvé dans l'issue #7.

La décision confirmée de Rivaldo autorise l'adaptateur RRR fondé sur les primitives bas niveau Bouncy Castle. `RrrJpakeParticipant` et `BcSecureRrrSessionFactory` portent le côté Android. Le compagnon C# implémente UDP `45800`, RFCOMM, HELLO/PAIR, confirmation J-PAKE, AES-256-GCM, le stockage DPAPI et l'injection clavier/souris. Les manettes sont reliées à VIIPER 0.10.1 et usbip-win2 0.9.8.1 est installé. La règle Windows Firewall UDP 45800 est active. Le Pixel 6a et le PC ont Bluetooth actif, `BLUETOOTH_CONNECT` est accordée et l'association système est établie. Essais réels du 25/12/2026 : en Wi‑Fi (hotspot du Pixel) et en USB (tethering NCM), les sessions sécurisées aboutissent pour clavier/souris (mode Desktop) et pour Xbox, PS4 et PS5. Le clavier écrit dans Notepad (`qaw` confirmé en USB et en Wi‑Fi, y compris après reconnexion), la souris déplace le curseur et le clic change la fenêtre active. Les 16 entrées (A/B/X/Y, croix, LB/RB, LT/RT analogiques, Back, Start, L3, R3) et les deux sticks analogiques des trois profils manette atteignent la manette XInput virtuelle VIIPER. Coupure brutale de l'app : relâchement côté PC en 95 ms (clavier USB), 152 ms (clavier Wi‑Fi), 119 ms (clic souris USB) et 216 ms (manette USB). Le redémarrage du compagnon provoque timeout heartbeat, puis reconnexion avec nouvel appairage J-PAKE et nouvelle session ; le redémarrage de l'app reconnecte sans nouveau code. Les appareils enregistrés persistent après redémarrage et leur adresse se met à jour après un scan réseau ; le scan détecte le compagnon en partage USB à sa nouvelle adresse. Restent ouverts : stabilité RFCOMM (affectée à un autre membre), capture fiable du refus de permission `ACCESS_LOCAL_NETWORK` (l'écran de demande est réaffiché et l'accès rétabli), coupure radio transitoire réelle < 3,5 s non rejouée (pertes, doublons et réordonnancement couverts par les tests automatisés).

## Android — Connexion et sécurité

- [x] Créer le socle Android et le module `connection` avec les contrats typés de transport, session, cible, états et erreurs.
- [x] Implémenter le cycle de vie, les états, la reconnexion, les timeouts et la libération de toutes les entrées. La session Android fournit heartbeat, reconnexion avec nouvelle session, timeout et tentative de libération ; HELLO/PAIR et la demande de code sont intégrés au transport.
- [x] Implémenter UDP pour Wi-Fi et partage USB, avec validation unitaire des trames, retransmissions exactes et pertes/reconnexion Android.
- [x] Implémenter l'appairage, J-PAKE, AES-GCM, le stockage protégé et les tests négatifs côté Android. Le stockage associe atomiquement Pairing ID et secret à la cible ; la sauvegarde attend la confirmation mutuelle.
- [x] Implémenter RFCOMM Android et le transport HID Device direct, avec détection de compatibilité et tests loopback. L'UUID partagé choisi est `29bfd374-9d37-44da-958b-1d2f9bd5b7ea` ; RFCOMM Windows est aussi implémenté, mais les essais matériels restent à faire.
- [x] Ajouter la découverte UDP des compagnons sur les réseaux IPv4 locaux, le bouton de scan, la sélection de l'adresse propre au mode et le registre local des PC connectés ; la permission réseau local est demandée sur Android 17 (API 37+). Le scan ne découvre pas directement les périphériques clavier, souris ou manette. Le scan a été validé sur le hotspot Wi‑Fi et sur le partage USB ; la liste Enregistrés survit au redémarrage de l'app et son adresse est actualisée par le scan après un changement de réseau.

## Compagnon Windows — intégration UDP

- [x] Implémenter le codec RRR, les états clavier/souris/manette et AES-256-GCM avec séquences anti-rejeu.
- [x] Implémenter HELLO/PAIR, la confirmation mutuelle, le code de premier appairage à usage unique et le stockage DPAPI CurrentUser.
- [x] Implémenter le serveur UDP, le watchdog de 200 ms, la libération des entrées et l'injection `SendInput` clavier/souris.
- [x] Valider le chiffrement contre `crypto-v1.json` et exécuter un appairage/session UDP complet en boucle locale ; le test vérifie aussi le refus explicite du backend manette absent.
- [x] Implémenter RFCOMM côté Windows avec l'UUID partagé, le framing par longueur et le partage des sessions sécurisées.
- [x] Relier les états Xbox/PS4/PS5 à VIIPER. usbip-win2 est installé, le contrôleur XBOX 360 est visible dans PnP, les périphériques PS4/PS5 sont visibles en HID et les streams de contrôle restent actifs dans les tests.
- [x] Réaliser les essais croisés Android-PC sur Wi-Fi et partage USB, y compris la reconnexion et la libération d'entrée en moins de 250 ms. Android 17 (API 37) exige `ACCESS_LOCAL_NETWORK` ; l'app demande cette permission et lie UDP au réseau dont la route correspond le mieux à la cible. En Wi‑Fi (hotspot du Pixel) et en partage USB : HELLO/HELLO_ACK, PAIR mutuel, OPEN/READY et STATE sont vérifiés pour clavier/souris et pour Xbox, PS4 et PS5 (les 16 entrées et les sticks/gâchettes sont confirmés côté XInput). Le clavier écrit dans Notepad, la souris déplace le curseur et le clic change la fenêtre active. Relâchement après coupure brutale : 95 ms clavier USB, 152 ms clavier Wi‑Fi, 119 ms clic souris USB, 216 ms manette USB ; reconnexion après arrêt de l'app ou du compagnon avec nouvelle session. L'écran Android ne plante plus après perte de session (`ControlSender` protégé). Les pertes/doublons/réordonnancement UDP restent couverts par les tests automatisés ; une coupure radio transitoire réelle < 3,5 s reste à rejouer.
- [x] Finaliser le contrôle XInput sur le PC de test avec Xbox, PS4 et PS5. La manette Xbox virtuelle est visible et les 16 entrées (A/B/X/Y, croix, LB/RB, LT/RT analogiques, Back, Start, L3, R3) ainsi que les deux sticks analogiques sont vérifiés via `XInputGetState` pour les trois profils, en Wi‑Fi et en USB. Le bouton Guide s'allume sur le téléphone mais n'est pas exposé par XInput ; Touchpad et Mute n'ont pas d'équivalent XInput.

## Tests préparatoires hors revue

- [x] Rejouer les tests loopback de perte UDP, PONG invalide/réjoué, épuisement/annulation de reconnexion et relâchement des états clavier, souris et manette après chaque changement de session.
- [x] Rejouer la session RFCOMM en boucle locale : OPEN/READY, STATE/PING/PONG, absence de retransmission des contrôles, délai de lecture et relâchement des trois types d'entrée.
- [x] Émettre HELLO sur UDP et un flux RFCOMM préconnecté ; vérifier les octets partagés et conserver les trames HELLO/HELLO_ACK pour le transcript.
- [x] Sur un appareil réel, vérifier le maintien clavier/souris puis la coupure brutale, relâchement côté PC en moins de 250 ms, reconnexion avec nouvelles clés et absence de réutilisation d'entrées de l'ancienne session. Mesures `GetAsyncKeyState` après arrêt forcé de l'app : touche Q relâchée en 95 ms (USB) et 152 ms (Wi‑Fi), clic gauche relâché en 119 ms (USB), manette XInput relâchée en 216 ms (USB). Après redémarrage du compagnon : timeout heartbeat, nouvel appairage J-PAKE, nouvelle session et saisie OK.
- [ ] Répéter les scénarios UDP sur Wi-Fi et partage USB : perte, doublons et réordonnancement, heartbeat expiré, nouvel OPEN et reprise après reconnexion. Les tests automatisés couvrent pertes, doublons, réordonnancement, PONG tardif et reprise ; sur appareil réel, l'expiration heartbeat, le nouvel OPEN et la reconnexion après redémarrage du compagnon ou de l'app sont validés. Une coupure radio transitoire réelle de moins de 3,5 s sans reconnexion reste à rejouer.
- [x] Vérifier les prérequis matériels sur Pixel 6a : appareil visible par ADB, Bluetooth activé, permission `BLUETOOTH_CONNECT` accordée et association Bluetooth système établie avec le PC.
- [ ] (Bluetooth, affecté à un autre membre) Terminer l'essai RFCOMM réel : clavier sur Pixel 6a atteint maintenant la confirmation PAIR mutuelle et OPEN/READY. Des PING/PONG authentifiés arrivent, mais avec une latence irrégulière (jusqu'à ~1,8 s) ; le flux cesse ensuite de livrer des trames et Android déclenche une reconnexion. Le watchdog Windows libère les contrôles en ~200–250 ms et conserve la session pour reprise, mais maintien clavier/souris et coupure volontaire n'ont pas encore été validés. Les contrôleurs PS4/PS5 Bluetooth restent à tester.
- [ ] (Bluetooth, affecté à un autre membre) Vérifier sur appareil réel l'autorisation Bluetooth refusée/révoquée et le HID direct ; ces scénarios restent à tester.

## Intégration et équipe

- [x] Créer le suivi d'équipe GitHub : issue [#7](https://github.com/Rin-svg/RRR/issues/7), avec critères de revue Rivaldo, validation Rayan et cadence.
- [ ] Choisir avec l'équipe deux créneaux récurrents de 20 minutes par semaine et inscrire le prochain point au calendrier.
- [x] Relire la partie `Security/` du compagnon Windows contre `securite.md` et les vecteurs partagés ; les essais matériels restent à faire.
- [x] Intégrer Android `ui`, `emulation` et `connection` aux transports réels via `TransportProvider` ; les cas démo restent explicitement séparés du transport RRR.
- [ ] Exécuter les tests Kotlin/C#, les tests d'intégration téléphone-PC et les contrôles de sécurité avant chaque jalon.

La revue formelle du protocole par Rivaldo est approuvée dans l'issue #7. Les validations matérielles et l'intégration finale restent les jalons ouverts.

## Définition de terminé

Une tâche n'est terminée que lorsque son code ou sa documentation est présent, les tests applicables passent, les contrats partagés sont relus et aucun secret ni état de frappe n'est journalisé. Les travaux qui attendent un outil, un composant d'un autre membre ou une permission restent explicitement bloqués.
