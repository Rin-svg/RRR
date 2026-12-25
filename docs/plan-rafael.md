# Plan de travail — Rafael

Cette checklist suit le périmètre Rafael défini dans le README. Les tâches terminées restent marquées ; les tâches bloquées ne sont pas considérées comme terminées. Les changements de protocole exigent la revue de Rafael et Rivaldo.

## J0 — Contrat commun

- [x] Écrire la proposition protocolaire v1 : en-tête, transports, états, contrôle et temporisations (`protocole.md`).
- [x] Écrire la proposition de sécurité : J-PAKE, dérivation de clés, chiffrement et stockage (`securite.md`).
- [x] Ajouter les premiers vecteurs JSON partagés pour Kotlin et C# (`test-vectors/`).
- [x] Faire relire et valider le protocole et la sécurité par Rivaldo ; incorporer les décisions avant de figer v1. Rivaldo a approuvé dans l'issue #7.

La décision confirmée de Rivaldo autorise l'adaptateur RRR fondé sur les primitives bas niveau Bouncy Castle. `RrrJpakeParticipant` et `BcSecureRrrSessionFactory` portent le côté Android. Le compagnon C# implémente UDP `45800`, RFCOMM, HELLO/PAIR, confirmation J-PAKE, AES-256-GCM, le stockage DPAPI et l'injection clavier/souris. Les manettes sont reliées à VIIPER 0.10.1 et usbip-win2 0.9.8.1 est installé. La règle Windows Firewall UDP 45800 est active. Le Pixel 6a et le PC ont Bluetooth actif, `BLUETOOTH_CONNECT` est accordée et l'association système est établie. En USB tether, le Pixel 6a a terminé HELLO/PAIR sécurisé et OPEN/READY ; VIIPER a exposé une manette XInput, A et l'axe du stick gauche ont été vérifiés, et une coupure forcée a relâché l'état en 216 ms. La souris USB déplace le curseur et clique ; les profils PS4/PS5 USB connectent et Cross produit XInput A. Le clavier USB produit un key-down Windows mais l'insertion de texte n'est pas confirmée. Sur le hotspot Wi-Fi du Pixel, HELLO/PAIR et l'écran connecté ont été obtenus pour clavier et souris ; le curseur a bougé de 66 px, mais le clavier n'a pas inséré de texte. Les essais PS4/PS5 Wi-Fi n'atteignent pas OPEN/READY. Les essais de perte, réordonnancement et reconnexion restent ouverts ; une perte de session a aussi fait planter l'écran Android pendant le renvoi d'état.

## Android — Connexion et sécurité

- [x] Créer le socle Android et le module `connection` avec les contrats typés de transport, session, cible, états et erreurs.
- [x] Implémenter le cycle de vie, les états, la reconnexion, les timeouts et la libération de toutes les entrées. La session Android fournit heartbeat, reconnexion avec nouvelle session, timeout et tentative de libération ; HELLO/PAIR et la demande de code sont intégrés au transport.
- [x] Implémenter UDP pour Wi-Fi et partage USB, avec validation unitaire des trames, retransmissions exactes et pertes/reconnexion Android.
- [x] Implémenter l'appairage, J-PAKE, AES-GCM, le stockage protégé et les tests négatifs côté Android. Le stockage associe atomiquement Pairing ID et secret à la cible ; la sauvegarde attend la confirmation mutuelle.
- [x] Implémenter RFCOMM Android et le transport HID Device direct, avec détection de compatibilité et tests loopback. L'UUID partagé choisi est `29bfd374-9d37-44da-958b-1d2f9bd5b7ea` ; RFCOMM Windows est aussi implémenté, mais les essais matériels restent à faire.
- [x] Ajouter la découverte UDP des compagnons sur les réseaux IPv4 locaux, le bouton de scan, la sélection de l'adresse propre au mode et le registre local des PC connectés ; la permission réseau local est demandée sur Android 17 (API 37+). Le scan ne découvre pas directement les périphériques clavier, souris ou manette.

## Compagnon Windows — intégration UDP

- [x] Implémenter le codec RRR, les états clavier/souris/manette et AES-256-GCM avec séquences anti-rejeu.
- [x] Implémenter HELLO/PAIR, la confirmation mutuelle, le code de premier appairage à usage unique et le stockage DPAPI CurrentUser.
- [x] Implémenter le serveur UDP, le watchdog de 200 ms, la libération des entrées et l'injection `SendInput` clavier/souris.
- [x] Valider le chiffrement contre `crypto-v1.json` et exécuter un appairage/session UDP complet en boucle locale ; le test vérifie aussi le refus explicite du backend manette absent.
- [x] Implémenter RFCOMM côté Windows avec l'UUID partagé, le framing par longueur et le partage des sessions sécurisées.
- [x] Relier les états Xbox/PS4/PS5 à VIIPER. usbip-win2 est installé, le contrôleur XBOX 360 est visible dans PnP, les périphériques PS4/PS5 sont visibles en HID et les streams de contrôle restent actifs dans les tests.
- [ ] Réaliser les essais croisés Android-PC sur Wi-Fi et partage USB, y compris les pertes, la reconnexion et la libération d'entrée en moins de 250 ms. Android 17 (API 37) exige `ACCESS_LOCAL_NETWORK` pour le trafic LAN ; l'app demande maintenant cette permission et lie UDP au réseau dont la route correspond le mieux à la cible. En partage USB, HELLO/HELLO_ACK, PAIR mutuel, OPEN/READY et le transport d'états sont vérifiés ; l'arrêt forcé pendant A maintenu a relâché XInput en 216 ms. Sur le hotspot Wi-Fi, clavier et souris atteignent l'écran connecté et la souris déplace le curseur ; le clavier n'écrit pas dans Notepad. PS4/PS5 n'atteignent pas OPEN/READY (PAIR stage 04). Les essais de perte, réordonnancement et reconnexion restent à faire ; l'écran Android plante après perte de session (`IllegalStateException: RRR session is not connected` dans `ControlSender.resendLoop`).
- [ ] Finaliser `joy.cpl`/XInput sur le PC de test avec Xbox, PS4 et PS5. La manette Xbox virtuelle est visible, A produit `0x1000`, l'axe X du stick gauche et l'état neutre sont vérifiés. En USB, Cross des profils PS4 et PS5 produit également XInput A ; les autres axes/boutons et les sessions PS4/PS5 sur Wi-Fi/Bluetooth restent à valider.

## Tests préparatoires hors revue

- [x] Rejouer les tests loopback de perte UDP, PONG invalide/réjoué, épuisement/annulation de reconnexion et relâchement des états clavier, souris et manette après chaque changement de session.
- [x] Rejouer la session RFCOMM en boucle locale : OPEN/READY, STATE/PING/PONG, absence de retransmission des contrôles, délai de lecture et relâchement des trois types d'entrée.
- [x] Émettre HELLO sur UDP et un flux RFCOMM préconnecté ; vérifier les octets partagés et conserver les trames HELLO/HELLO_ACK pour le transcript.
- [ ] Sur un appareil réel, vérifier le maintien clavier/souris puis la coupure brutale, relâchement côté PC en moins de 250 ms, reconnexion avec nouvelles clés et absence de réutilisation d'entrées de l'ancienne session. La coupure forcée avec A maintenu a relâché la manette en 216 ms ; la souris USB a déplacé le curseur et cliqué, mais le relâchement clavier/souris reste à vérifier.
- [ ] Répéter les scénarios UDP sur Wi-Fi et partage USB : perte, doublons et réordonnancement, heartbeat expiré, nouvel OPEN et reprise après reconnexion. L'ouverture USB sécurisée et l'envoi d'états sont maintenant validés sur le Pixel 6a.
- [x] Vérifier les prérequis matériels sur Pixel 6a : appareil visible par ADB, Bluetooth activé, permission `BLUETOOTH_CONNECT` accordée et association Bluetooth système établie avec le PC.
- [ ] Terminer l'essai RFCOMM réel : clavier sur Pixel 6a atteint maintenant la confirmation PAIR mutuelle et OPEN/READY. Des PING/PONG authentifiés arrivent, mais avec une latence irrégulière (jusqu'à ~1,8 s) ; le flux cesse ensuite de livrer des trames et Android déclenche une reconnexion. Le watchdog Windows libère les contrôles en ~200–250 ms et conserve la session pour reprise, mais maintien clavier/souris et coupure volontaire n'ont pas encore été validés. Les contrôleurs PS4/PS5 Bluetooth restent à tester.
- [ ] Vérifier sur appareil réel l'autorisation Bluetooth refusée/révoquée et le HID direct ; ces scénarios restent à tester.

## Intégration et équipe

- [x] Créer le suivi d'équipe GitHub : issue [#7](https://github.com/Rin-svg/RRR/issues/7), avec critères de revue Rivaldo, validation Rayan et cadence.
- [ ] Choisir avec l'équipe deux créneaux récurrents de 20 minutes par semaine et inscrire le prochain point au calendrier.
- [x] Relire la partie `Security/` du compagnon Windows contre `securite.md` et les vecteurs partagés ; les essais matériels restent à faire.
- [x] Intégrer Android `ui`, `emulation` et `connection` aux transports réels via `TransportProvider` ; les cas démo restent explicitement séparés du transport RRR.
- [ ] Exécuter les tests Kotlin/C#, les tests d'intégration téléphone-PC et les contrôles de sécurité avant chaque jalon.

La revue formelle du protocole par Rivaldo est approuvée dans l'issue #7. Les validations matérielles et l'intégration finale restent les jalons ouverts.

## Définition de terminé

Une tâche n'est terminée que lorsque son code ou sa documentation est présent, les tests applicables passent, les contrats partagés sont relus et aucun secret ni état de frappe n'est journalisé. Les travaux qui attendent un outil, un composant d'un autre membre ou une permission restent explicitement bloqués.
