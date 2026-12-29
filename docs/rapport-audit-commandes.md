# Rapport d'audit — précision et fluidité des commandes de jeu

**Date :** 2026-12-28  
**Branche auditée :** `main` (= `feature/android-rayann`, commit `5693dd6`)  
**Sauvegarde préalable :** branche `backup/main-stable-5693dd6`, tag `backup-main-stable-2026-12-28`  
**Portée :** phase 1 uniquement (lecture seule, aucune modification du code source).  
**Méthode :** lecture du chemin complet Android → transport → compagnon Windows → injecteur VIIPER, et comparaison avec les exigences R1 à R10.

---

## 1. Chaîne réellement observée

| Étape | Fichier / fonction |
|---|---|
| Contact tactile, glissement, multi-doigts | `android/.../ui/control/GamepadControl.kt` : `GamepadSurface`, boucle `pointerInput`, `pressButton`, `releaseButton`, `ActiveTouch`, `SlideChordState` (`ui/control/gamepad/SlideChord.kt`) |
| État manette | `android/.../emulation/GamepadEmulator.kt` : `apply(event)` ; `emulation/InputState.kt` |
| File d'envoi Android | `android/.../ui/ControlSender.kt` : `submit`, `enqueue`, `resendLoop`, `toConnection` |
| Transport et conflation | `android/.../connection/protocol/RrrSessionTransport.kt` : `send`, `heartbeatLoop`, `ActiveSession.enqueueInput` ; `RrrInputConflation.kt` |
| Codage protocole | `android/.../connection/protocol/RrrStateCodec.kt` ; `docs/protocole.md` |
| Réception Windows | `windows/Rrr.Companion/UdpCompanionServer.cs` : `ProcessDatagramLockedAsync`, `HandleProtectedAsync`, `ApplyState`, `ApplyDecodedState`, `ExpireSessions` ; `RfcommCompanionServer.cs` |
| Réduction RFCOMM | `windows/Rrr.Companion/Protocol/RrrStateCoalescer.cs` : `SelectSurvivors` |
| Injection manette virtuelle | `windows/Rrr.Companion/Input/ViiperGamepadInjector.cs` : `Apply`, `EncodeStateInto`, `WriteState` |
| Diagnostic | `ControlSender.txCount` (Android) ; `GamepadDiagnostics` / `GetGamepadDiagnostics` (Windows) |

---

## 2. Problèmes confirmés

### P1 — Perte des mouvements analogiques brefs (R6, R7) — **critique**

**Comportement actuel :**
1. `GamepadControl.kt` (boucle `LaunchedEffect(device, leftStickActive, rightStickActive)`, ~ligne 411) échantillonne les sticks toutes les **8 ms** et écrase `pendingStick` à chaque événement (`onStickChange`, ~ligne 547). Si `Droite → Haut → Gauche → Centre` arrive dans la même fenêtre de 8 ms, seule la dernière position est envoyée. Au relâchement, la position `(0,0)` est envoyée et `pendingStickDirty` est remis à `false` : le dernier mouvement non encore envoyé disparaît.
2. `ControlSender.enqueue` (~ligne 89) fusionne deux `GamepadState` consécutifs dès que `buttons` et `dpad` sont égaux : l'état analogique en attente est remplacé par le plus récent. Cela s'applique **sur les trois transports** (Wi-Fi, USB, Bluetooth).
3. `RrrSessionTransport.ActiveSession.enqueueInput` (~ligne 854) et `RrrInputConflation.coalescible` (~ligne 24) refont la même fusion sur la manette, y compris sur UDP.
4. `RrrStateCoalescer.SelectSurvivors` (~ligne 17) refait encore cette fusion pour les rafales RFCOMM.

**Résultat :** une séquence rapide de directions peut devenir un seul état final (souvent le centre). Les positions intermédiaires ne sont jamais injectées.

**Risque de régression :** la fusion a été ajoutée pour éviter l'accumulation si le réseau ralentit (voir `RrrInputConflationTest`, `RrrStateCoalescerTests`). Il faut la remplacer par une règle qui conserve les mouvements significatifs sans retard cumulé.

**Solution minimale proposée :** définir une règle unique et documentée de conservation des variations analogiques (par exemple : conserver tout changement significatif de direction/amplitude, ne fusionner que les états réellement intermédiaires ou trop proches), et l'appliquer de façon cohérente dans `GamepadControl`, `ControlSender`, `RrrSessionTransport`/`RrrInputConflation` et `RrrStateCoalescer`.

**Tests à ajouter :** séquence `Droite → Haut → Gauche → Centre` très rapide dans `ControlSender`, `RrrInputConflationTest`, `RrrStateCoalescerTests` et un test d'intégration Android→Windows vérifiant que plusieurs positions distinctes arrivent dans l'ordre.

---

### P2 — Maintien minimal arbitraire de 60 ms sur GUIDE (R1, R2) — **moyen**

**Comportement actuel :** `GamepadControl.releaseButton` (~ligne 370) retarde le relâchement de `GUIDE` de 60 ms (`guidePressedAtMs`, `scope.launch { delay(remaining) }`). Les autres boutons partent immédiatement.

**Écart au cahier des charges :** R1 interdit une durée minimale arbitraire, et R2 interdit d'inverser l'ordre des événements. Un relâchement retardé peut arriver après un autre bouton pressé/relâché entre-temps.

**Cause :** correctif historique pour la fiabilité de la barre de jeu Xbox (front montant/descendant).  
**Solution minimale proposée :** supprimer ce délai spécifique côté interface, ou le déplacer au niveau de l'injecteur Windows avec une gestion d'événements ordonnée, si le besoin de fiabilité Game Bar est confirmé.

**Tests :** appui très bref sur GUIDE suivi immédiatement d'un autre bouton ; vérifier que `ButtonDown(GUIDE)`, `ButtonUp(GUIDE)` restent dans l'ordre.

---

### P3 — Ordre D-Pad : ajout avant retrait dans un même glissement (R2) — **faible à moyen**

**Comportement actuel :** dans `GamepadControl.kt` (~lignes 1056-1102), `chord.move()` calcule `addedMask` et `removedMask`, mais le code traite **d'abord les ajouts** (`latestButtonDown`) puis **les retraits** (`latestButtonUp`). Un glissement direct d'un secteur du D-pad à un autre (par exemple Haut → Droite) produit l'état transitoire `Haut + Droite` avant `Droite` seul.

**Écart :** crée une diagonale involontaire et inverse l'ordre attendu (retrait puis ajout).  
**Solution minimale proposée :** traiter les retraits avant les ajouts pour le D-pad (ou produire un état unique cohérent sans état intermédiaire).

**Tests :** glissement D-pad Nord → Est sans secteur diagonal ; vérifier que `DPAD_UP` est relâché avant `DPAD_RIGHT` (ou en même temps, sans diagonale parasite).

---

### P4 — Diagnostics insuffisants (R9) — **moyen**

**Comportement actuel :**
- Android : `ControlSender.txCount` compte les états soumis, publié au plus toutes les 250 ms et affiché comme une pulsation. Aucun compteur d'appuis, de relâchements, de séquences, de trames reçues, de paquets perdus ou hors ordre, de latence par événement, ni journal horodaté.
- Windows : `GamepadDiagnostics` (`UdpCompanionServer.cs`, ~ligne 25) expose `StateReceivedCount`, `ViiperReportsSent` et le **dernier état** (`LastButtons`, `LastDpad`, axes, gâchettes). Aucun compteur d'événements `ButtonDown`/`ButtonUp`, aucun compteur de pertes, de désordre, de séquences interrompues, ni de fréquence analogique réelle.
- `RrrSessionCipher.TryOpen` ignore silencieusement les trames déjà vues ou hors séquence sans compteur.

**Conséquence :** impossible de localiser précisément où une commande est perdue (Android, transport, réception ou injection). Un affichage d'état courant ne montre pas un clic bref.

**Solution minimale proposée :** ajouter des compteurs atomiques des deux côtés (appuis, relâchements, états envoyés/reçus, rapports injectés, doublons/hors ordre, rejets) et un journal borné horodaté côté compagnon, exposés sans modifier le protocole.

**Tests :** tests unitaires de comptage (un appui bref incrémente appui + relâchement + état reçu + rapport injecté), test d'un paquet dupliqué ou hors ordre.

---

### P5 — Veilleur UDP à 200 ms au lieu des 250 ms documentées (R2, R3, R8) — **moyen**

**Comportement actuel :** `UdpCompanionServer.cs` ligne 47 : `WatchdogTimeout = 200 ms`, alors que `docs/protocole.md` annonce « 250 ms sans message valide au maximum ». La boucle d'expiration tourne toutes les 50 ms.

**Risque :** une gigue Wi-Fi ou une rafale de quelques dizaines de millisecondes suffit à relâcher tous les boutons en cours d'un combo, puis l'état suivant les réappuie. Le jeu voit un faux relâchement.

**Solution minimale proposée :** aligner le code et la documentation sur une marge réaliste (par exemple conserver 250 ms documentées), et vérifier le comportement avec les 50 ms d'envoi et la gigue réseau.

**Tests :** test d'intégration UDP avec une pause de 210 à 240 ms entre deux états tenus : les boutons doivent rester enfoncés ; au-delà du seuil, ils doivent être relâchés.

---

### P6 — Redirection arcade PS4/PS5 sans rouvrir la session (R10) — **moyen**

**Comportement actuel :** dans `ControlScreen.kt` (~ligne 98 et ~lignes 154-164), `onArcadeRedirect` change seulement `redirectedGamepadDevice` (PS4 ou PS5) pour l'interface. La session transport reste ouverte avec le type `OPEN` d'origine (`Device.ARCADE` → `ARCADE_XBOX` ou `ARCADE_PS4`). Windows garde donc l'ancienne manette virtuelle.

**Écart :** R10 demande que le basculement d'un profil libère l'ancien périphérique virtuel et ouvre le nouveau. Le toggle XBOX/PS4 du stick passe bien par `switchArcadeProfile` → `switchControlDevice` → reconnexion, mais le bouton de redirection vers l'écran PS4/PS5 ne le fait pas.

**Solution minimale proposée :** lors d'une redirection PS4/PS5, appeler `onSwitchDevice`/reconnecter la session avec le nouveau périphérique, ou interdire la redirection si le profil virtuel ne correspond pas.

**Tests :** test de commutation de profil : vérifier la fermeture de l'ancien injecteur et l'envoi d'un nouvel `OPEN` avec le bon type.

---

## 3. Points vérifiés conformes (sur lecture du code)

- **R1 (appuis brefs, cas général) :** chaque `ButtonDown` et `ButtonUp` crée un état complet distinct. `ControlSender.enqueue` ne fusionne que des états aux boutons/D-pad identiques : un appui puis un relâchement ne sont jamais fusionnés. Le transport et `RrrStateCoalescer` conservent aussi les transitions discrètes dans l'ordre. Seule exception confirmée : le délai GUIDE (P2).
- **R2 (ordre des événements discrets) :** file FIFO dans `ControlSender`, file par session dans `RrrSessionTransport`, traitement séquentiel sous verrou dans `UdpCompanionServer`, canal RFCOMM unique et ordonné. Pas de perte de relâchement détectée sur le chemin discret. Exception : P2 (GUIDE) et P3 (D-pad).
- **R3 (appuis simultanés) :** `GamepadEmulator` maintient un `Set<GamepadButton>`, encodé en masque de boutons ; aucune limite artificielle d'interface. Les boutons multiples sont transmis ensemble.
- **R4 (glissement cumulatif) :** `SlideChordState` cumule les boutons FACE/MENU/ARCADE jusqu'au relâchement du doigt. Épaules : bumper cumulé ; gâchette engagée maintenue jusqu'au `pointerId` levé, avec latch à 1,0 lors du glissement bumper → gâchette et suivi analogique lors d'un contact initial sur la gâchette, dans les deux sens. Les tests `SlideChordTest` couvrent ces cas.
- **R5 (contacts multiples) :** table `active` par `PointerId`, `buttonCounts` par bouton (comptage des appuis concurrents), relâchement d'un doigt indépendant des autres. Les tests `SlideChordTest` couvrent deux doigts indépendants.
- **R6 (précision analogique, hors mouvements brefs) :** vecteur stick calculé depuis le centre, normalisé et borné à 1, sans vitesse artificielle. Les deux sticks sont envoyés séparément.
- **R10 (mappings PS4/PS5/Xbox) :** les mappings boutons de `ViiperGamepadInjector.cs` correspondent aux formats VIIPER `dualshock4` (31 octets) et `dualsense` (33 octets) ; le repli Xbox 360 existe sur `main` et la documentation `docs/protocole.md` le décrit.

---

## 4. Points non vérifiés ou limites d'environnement

- Aucun test sur téléphone réel, manette physique ou jeu PC (KOF) n'a été fait pendant cet audit.
- Le comportement de VIIPER face à deux rapports très rapprochés (appui puis relâchement en moins d'une trame 60 Hz) n'est pas mesurable ici : `ViiperGamepadInjector.Apply` écrit chaque état, mais le jeu échantillonne à sa propre fréquence. À vérifier en réel (T1, T2, T10).
- La gigue réelle Wi-Fi/Bluetooth et le taux de perte UDP n'ont pas été mesurés.
- Les tests unitaires existants de `main` n'ont pas été réexécutés pendant cet audit (lecture seule) ; ils l'ont été lors des sessions précédentes (Android et C# verts sur ce commit).

---

## 5. Couverture de tests existante et lacunes

**Existant :** `SlideChordTest` (glissement, épaules, D-pad, deux doigts, ancrage stick), `GamepadEmulatorTest` (rapports et états), `ControlSenderTest` (encodage protocole, souris, clavier), `RrrInputConflationTest` (règles de fusion), `RrrStateCoalescerTests` (fusion Windows), `RrrSessionTransportTest`, `UdpInteroperabilityTests`.

**Lacunes par rapport au cahier des charges :**
- Aucun test de la file `ControlSender` pour l'ordre appui/relâchement et les séquences rapides (`A → B → X → Y`).
- Aucun test du maintien GUIDE (P2) ni de l'ordre D-pad (P3).
- Les tests de fusion affirment aujourd'hui que les états analogiques consécutifs doivent être réduits au dernier : ils devront être adaptés avec P1 (sans supprimer la couverture des transitions discrètes).
- Aucun test de bout en bout Android → Windows sur la séquence réellement injectée dans VIIPER.
- Aucun test de compteurs de diagnostic (R9), ni de gigue/veilleur (P5), ni de commutation de profil (P6).
- Les exigences T1 à T10 sur les quatre profils et les trois transports ne sont pas couvertes par des tests automatisés ni par des tests réels consignés.

---

## 6. Ordre d'implémentation proposé (phase 3)

1. **Fiabilité appuis/relâchements** : P2 (GUIDE), P3 (ordre D-pad), puis tests de séquence.
2. **Conservation de l'ordre et des mouvements brefs** : P1 (règle analogique unifiée), avec tests de séquence rapide.
3. **Glissements/contacts multiples** : déjà largement conformes ; ajouter seulement les tests de non-régression manquants.
4. **Analogiques** : affiner P1 (seuils de variation significative, sans durée minimale arbitraire).
5. **Diagnostics** : P4 (compteurs et journal).
6. **Compatibilité manettes** : P6 (redirection arcade), puis validation des quatre profils sur les trois transports.

Chaque étape devra être validée par les tests unitaires Android, les tests C# et, pour les points réseau, un test d'intégration avant le test réel.
