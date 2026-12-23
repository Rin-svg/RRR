# Plan de travail — Rafael

Cette checklist suit le périmètre Rafael défini dans le README. Les tâches terminées restent marquées ; les tâches bloquées ne sont pas considérées comme terminées. Les changements de protocole exigent la revue de Rafael et Rivaldo.

## J0 — Contrat commun

- [x] Écrire la proposition protocolaire v1 : en-tête, transports, états, contrôle et temporisations (`protocole.md`).
- [x] Écrire la proposition de sécurité : J-PAKE, dérivation de clés, chiffrement et stockage (`securite.md`).
- [x] Ajouter les premiers vecteurs JSON partagés pour Kotlin et C# (`test-vectors/`).
- [ ] Faire relire et valider le protocole et la sécurité par Rivaldo ; incorporer les décisions avant de figer v1.

## Android — Connexion et sécurité

- [ ] Créer le socle Android et le module `connection` avec les contrats typés de transport, session, cible, états et erreurs. (Fondation Kotlin/Gradle amorcée; validation bloquée par l'absence du toolchain Android.)
- [ ] Implémenter le cycle de vie, les états, la reconnexion, les timeouts et la libération de toutes les entrées.
- [ ] Implémenter UDP pour Wi-Fi et partage USB, puis valider les vecteurs et les pertes de paquets.
- [ ] Implémenter l'appairage, J-PAKE, AES-GCM, le stockage protégé et les tests négatifs.
- [ ] Implémenter RFCOMM et le transport HID Device direct, avec détection de compatibilité et tests.

## Intégration et équipe

- [ ] Organiser un tableau de suivi et maintenir les points d'équipe deux fois par semaine.
- [ ] Relire la partie `Security/` du compagnon Windows quand elle existe et corriger les écarts au contrat.
- [ ] Accompagner Rayan sur l'intégration Android et résoudre les dépendances entre `ui`, `emulation` et `connection`.
- [ ] Exécuter les tests Kotlin/C#, les tests d'intégration téléphone-PC et les contrôles de sécurité avant chaque jalon.

## Définition de terminé

Une tâche n'est terminée que lorsque son code ou sa documentation est présent, les tests applicables passent, les contrats partagés sont relus et aucun secret ni état de frappe n'est journalisé. Les travaux qui attendent un outil, un composant d'un autre membre ou une permission restent explicitement bloqués.
