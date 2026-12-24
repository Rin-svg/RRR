# Plan de travail — Rafael

Cette checklist suit le périmètre Rafael défini dans le README. Les tâches terminées restent marquées ; les tâches bloquées ne sont pas considérées comme terminées. Les changements de protocole exigent la revue de Rafael et Rivaldo.

## J0 — Contrat commun

- [x] Écrire la proposition protocolaire v1 : en-tête, transports, états, contrôle et temporisations (`protocole.md`).
- [x] Écrire la proposition de sécurité : J-PAKE, dérivation de clés, chiffrement et stockage (`securite.md`).
- [x] Ajouter les premiers vecteurs JSON partagés pour Kotlin et C# (`test-vectors/`).
- [ ] Faire relire et valider le protocole et la sécurité par Rivaldo ; incorporer les décisions avant de figer v1.

Le vecteur `test-vectors/jpake-v1.json` suit maintenant les encodages de preuve et la dérivation du mot de passe de Bouncy Castle 1.80 ; `JpakeVectorCompatibilityTest` vérifie les deux côtés, les trames, le transcript et les clés dérivées. Les 5 tests de vecteur de `feature/jpake-csharp` passent sous .NET 10, mais ils ne valident pas l'interopérabilité transport : le `Program.cs` de cette branche indique encore « transport UDP à venir », et son implémentation Schnorr doit être revue au regard du contrat interdisant les preuves maison. La factory HELLO/PAIR Android est bloquée : l'API publique de `ECJPAKEParticipant` 1.80 consomme des objets de payload, mais n'expose pas de parseur réseau ; le constructeur de `ECSchnorrZKP` nécessaire pour les créer est inaccessible hors de Bouncy Castle. Contourner cette limite par réflexion ou réimplémenter les preuves serait contraire au contrat de sécurité. Il faut une décision de Rivaldo sur une API/provider compatible avant de poursuivre ; aucun secret ne doit être enregistré avant confirmation mutuelle.

## Android — Connexion et sécurité

- [x] Créer le socle Android et le module `connection` avec les contrats typés de transport, session, cible, états et erreurs.
- [ ] Implémenter le cycle de vie, les états, la reconnexion, les timeouts et la libération de toutes les entrées. Le transport de session Android fournit heartbeat, reconnexion sur nouvelle session, timeout et tentative de libération. HELLO fonctionne désormais sur un canal RRR préconnecté, conserve les octets exacts pour le transcript et ne retransmet que sur UDP. Le pont UI accepte le code à six chiffres pour un transport qui demande l'appairage ; le provider utilise encore le transport de démonstration tant que la factory sécurisée n'est pas validée.
- [ ] Implémenter UDP pour Wi-Fi et partage USB, puis valider les vecteurs et les pertes de paquets. Le gestionnaire Android chiffre OPEN/READY/STATE/PING/PONG/CLOSE et des tests loopback couvrent pertes et reconnexion ; la factory HELLO/PAIR et l'intégration Windows restent à faire.
- [ ] Implémenter l'appairage, J-PAKE, AES-GCM, le stockage protégé et les tests négatifs. Le stockage peut maintenant associer atomiquement un Pairing ID et son secret à l'adresse de la cible (adresse hachée pour la clé locale). **Bloqué** sur le décodage PAIR avec Bouncy Castle 1.80 ; voir la décision requise ci-dessus. Ne pas remplacer l'API manquante par une preuve cryptographique maison.
- [ ] Implémenter RFCOMM et le transport HID Device direct, avec détection de compatibilité et tests. L'UUID partagé choisi est `29bfd374-9d37-44da-958b-1d2f9bd5b7ea` ; essais matériels encore requis.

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
