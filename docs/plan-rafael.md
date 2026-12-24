# Plan de travail — Rafael

Cette checklist suit le périmètre Rafael défini dans le README. Les tâches terminées restent marquées ; les tâches bloquées ne sont pas considérées comme terminées. Les changements de protocole exigent la revue de Rafael et Rivaldo.

## J0 — Contrat commun

- [x] Écrire la proposition protocolaire v1 : en-tête, transports, états, contrôle et temporisations (`protocole.md`).
- [x] Écrire la proposition de sécurité : J-PAKE, dérivation de clés, chiffrement et stockage (`securite.md`).
- [x] Ajouter les premiers vecteurs JSON partagés pour Kotlin et C# (`test-vectors/`).
- [ ] Faire relire et valider le protocole et la sécurité par Rivaldo ; incorporer les décisions avant de figer v1.

La décision confirmée de Rivaldo autorise l'adaptateur RRR fondé sur les primitives bas niveau Bouncy Castle. `RrrJpakeParticipant` porte les étapes Kotlin compatibles avec le vecteur partagé ; `BcSecureRrrSessionFactory` enchaîne HELLO/PAIR, retransmet les mêmes trames UDP, vérifie les confirmations mutuelles, puis seulement enregistre l'appairage et crée le chiffrement de session. Le provider utilise cette factory sur UDP (Wi-Fi/USB) et RFCOMM, en gardant la cible démo explicitement séparée. Les tests Android couvrent les vecteurs, les preuves/code erronés, les points invalides, les confirmations et la retransmission. Cela ne valide pas encore l'interopérabilité avec Windows : le compagnon n'a pas encore son transport UDP/RFCOMM, et les essais physiques restent à faire.

## Android — Connexion et sécurité

- [x] Créer le socle Android et le module `connection` avec les contrats typés de transport, session, cible, états et erreurs.
- [x] Implémenter le cycle de vie, les états, la reconnexion, les timeouts et la libération de toutes les entrées. La session Android fournit heartbeat, reconnexion avec nouvelle session, timeout et tentative de libération ; HELLO/PAIR et la demande de code sont intégrés au transport.
- [x] Implémenter UDP pour Wi-Fi et partage USB, avec validation unitaire des trames, retransmissions exactes et pertes/reconnexion. L'interopérabilité avec le compagnon Windows reste à faire.
- [x] Implémenter l'appairage, J-PAKE, AES-GCM, le stockage protégé et les tests négatifs côté Android. Le stockage associe atomiquement Pairing ID et secret à la cible ; la sauvegarde attend la confirmation mutuelle.
- [x] Implémenter RFCOMM et le transport HID Device direct, avec détection de compatibilité et tests loopback. L'UUID partagé choisi est `29bfd374-9d37-44da-958b-1d2f9bd5b7ea` ; les essais matériels et l'interopérabilité Windows restent à faire.

## Tests préparatoires hors revue

- [x] Rejouer les tests loopback de perte UDP, PONG invalide/réjoué, épuisement/annulation de reconnexion et relâchement des états clavier, souris et manette après chaque changement de session.
- [x] Rejouer la session RFCOMM en boucle locale : OPEN/READY, STATE/PING/PONG, absence de retransmission des contrôles, délai de lecture et relâchement des trois types d'entrée.
- [x] Émettre HELLO sur UDP et un flux RFCOMM préconnecté ; vérifier les octets partagés et conserver les trames HELLO/HELLO_ACK pour le transcript.
- [ ] Sur un appareil réel avec le compagnon correspondant, vérifier l'autorisation Bluetooth refusée/révoquée, connexion HID et RFCOMM avec l'UUID commun, maintien d'une touche/bouton puis coupure brutale, relâchement côté PC en moins de 250 ms, reconnexion avec nouvelles clés et absence de réutilisation d'entrées de l'ancienne session.
- [ ] Répéter les scénarios sur Wi-Fi et partage USB : perte, doublons et réordonnancement UDP, heartbeat expiré, nouvel OPEN et reprise après reconnexion.

## Intégration et équipe

- [ ] Organiser un tableau de suivi et maintenir les points d'équipe deux fois par semaine.
- [ ] Relire la partie `Security/` du compagnon Windows quand elle existe et corriger les écarts au contrat.
- [ ] Accompagner Rayan sur l'intégration Android et résoudre les dépendances entre `ui`, `emulation` et `connection`.
- [ ] Exécuter les tests Kotlin/C#, les tests d'intégration téléphone-PC et les contrôles de sécurité avant chaque jalon.

## Définition de terminé

Une tâche n'est terminée que lorsque son code ou sa documentation est présent, les tests applicables passent, les contrats partagés sont relus et aucun secret ni état de frappe n'est journalisé. Les travaux qui attendent un outil, un composant d'un autre membre ou une permission restent explicitement bloqués.
