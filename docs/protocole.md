# Protocole RRR

**Version :** 1 (révisée selon le cahier des charges du 29 décembre 2026)  
**Statut :** contrat v1 implémenté des deux côtés (inclut les mises à jour §17 : `OPEN=0x13/0x14`, `inputType=0x03`, reprise sans saut souris, maintien manette 30 s, Bluetooth 250 ms/1 s, repli manette explicite et appairage multiple simultané : 5 appareils connectés au plus, `ERROR 0x0004` au-delà).

Ce document est la référence pour les échanges entre l'application Android et le compagnon Windows. Le transport HID Bluetooth direct n'utilise pas le protocole RRR.

Les termes **DOIT**, **NE DOIT PAS** et **DEVRAIT** expriment des exigences normatives.

## 1. Transports et limites

- Wi-Fi et partage de connexion USB transportent un message RRR par datagramme UDP.
- RFCOMM transporte les mêmes messages dans un flux : chaque message est préfixé par sa longueur non signée sur 2 octets, en big-endian. Cette longueur compte le message RRR, mais pas le préfixe. L'UUID de service RFCOMM partagé est `29bfd374-9d37-44da-958b-1d2f9bd5b7ea`.
- La taille maximale d'un message RRR est de **1 200 octets**, préfixe RFCOMM exclu. Un récepteur rejette tout message plus grand ou tronqué.
- Les entiers multioctets sont en big-endian. Les champs signés utilisent le complément à deux.
- Un message inconnu, mal formé ou incompatible avec l'état de la session est rejeté sans injection d'entrée.
- Le compagnon accepte au plus **5 appareils connectés en même temps** (tous transports confondus). Chaque appareil a sa propre session. Un sixième appareil reçoit `ERROR 0x0004` à son HELLO. Dès qu'une place se libère, n'importe quel autre appareil peut s'y connecter, même jamais appairé auparavant.
- Le compagnon écoute sur UDP `45800` ; avant HELLO, le téléphone peut envoyer DISCOVER aux adresses de broadcast IPv4 des réseaux locaux pour détecter les compagnons.
- DISCOVER et DISCOVER_ACK sont des annonces non authentifiées et non chiffrées, hors session. Elles ne transportent aucun secret ni état d'entrée ; elles révèlent sur le réseau local l'identifiant stable du compagnon, son nom et éventuellement son adresse Bluetooth.

## 2. En-tête et protection

Chaque message contient un en-tête fixe de 17 octets, suivi de sa charge utile :

| Champ | Taille | Valeur |
|---|---:|---|
| Magic | 3 octets | ASCII `RRR` |
| Version | 1 octet | `0x01` |
| Type | 1 octet | Voir le registre des messages |
| Session ID | 4 octets | Entier non signé ; `0` avant l'allocation d'une session |
| Séquence | 8 octets | Entier non signé |

Après l'établissement des clés, la charge utile est chiffrée avec AES-256-GCM. Les 16 octets du tag GCM sont placés à la fin du message ; l'en-tête complet est authentifié comme donnée associée. Le nonce n'est pas transmis dans le message.

`HELLO`, `HELLO_ACK` et `PAIR` sont échangés avant l'établissement des clés et ne sont pas chiffrés. Une erreur de négociation peut aussi être envoyée sans chiffrement. Les autres messages de session DOIVENT être authentifiés et chiffrés.

La dérivation des clés, la construction du nonce, les étapes de PAIR et les contrôles anti-rejeu sont définis dans `securite.md`. Un implémenteur ne doit pas déduire ces paramètres ni créer sa propre cryptographie.

## 3. Registre des messages

| Type | Nom | Sens | État attendu |
|---:|---|---|---|
| `0x01` | HELLO | Téléphone → PC | Aucune session |
| `0x02` | PAIR | Bidirectionnel | Négociation/appairage |
| `0x03` | OPEN | Téléphone → PC | Clés établies |
| `0x04` | READY | PC → téléphone | Périphérique ouvert |
| `0x05` | HELLO_ACK | PC → téléphone | Réponse à HELLO |
| `0x06` | DISCOVER | Téléphone → PC | Aucune session |
| `0x07` | DISCOVER_ACK | PC → téléphone | Réponse à DISCOVER |
| `0x10` | STATE | Téléphone → PC | Périphérique ouvert |
| `0x20` | PING | Téléphone → PC | Session établie |
| `0x21` | PONG | PC → téléphone | Réponse à PING |
| `0x30` | CLOSE | Bidirectionnel | Session établie |
| `0x3F` | ERROR | PC → téléphone | Toute étape |

Les champs de charge utile ci-dessous sont inclus dans la charge chiffrée après établissement des clés. Les messages de négociation restent en clair.

### DISCOVER et DISCOVER_ACK

La découverte est définie pour UDP sur le port `45800` et ne crée pas de session. Le téléphone envoie DISCOVER en broadcast IPv4 sur chaque réseau local IPv4 disponible ; son en-tête utilise Session ID `0` et séquence `0`. Sa charge utile est la version de schéma (`0x01`). Le compagnon répond à l'adresse source avec DISCOVER_ACK, Session ID `0`, séquence `0` et la charge utile suivante :

| Champ | Taille | Description |
|---|---:|---|
| Version de schéma | 1 octet | `0x01` |
| Identifiant compagnon | 16 octets | Identité stable générée aléatoirement par le compagnon |
| Longueur du nom | 1 octet | Nombre d'octets UTF-8, de 1 à 64 |
| Nom | Variable | Nom de machine Windows en UTF-8 |
| Longueur de l'adresse Bluetooth | 1 octet | `0` si absente, sinon `6` |
| Adresse Bluetooth | 0 ou 6 octets | Six octets d'adresse, dans l'ordre réseau |

Un récepteur rejette les versions, longueurs, encodages UTF-8 et octets supplémentaires invalides. La découverte identifie les PC compagnons seulement : elle ne détecte pas les claviers, souris ni manettes. L'application peut conserver localement les compagnons connectés et réutiliser leurs adresses réseau/Bluetooth ; ce registre reste sur le téléphone et ne constitue pas un secret d'authentification.

### HELLO et HELLO_ACK

- `HELLO` a un en-tête avec Session ID `0`. Sa charge utile est : version minimale (1 octet), version maximale (1 octet), identifiant d'appairage aléatoire (16 octets), nonce aléatoire du client (16 octets). Pour cette proposition, les deux versions valent `0x01`. L'identifiant est propre à l'appairage avec ce PC ; ce n'est ni un identifiant Android ni une donnée personnelle.
- `HELLO_ACK` porte le Session ID non nul nouvellement alloué par le PC. Sa charge utile est : version retenue (1 octet), état d'appairage (1 octet : `0x00` nouvel appairage requis, `0x01` identifiant connu), nonce aléatoire du PC (16 octets).
- Un nouvel HELLO du même identifiant d'appairage remplace l'ancienne session de cet appareil (reconnexion ou changement de transport) sans consommer une place supplémentaire. Si les 5 places sont occupées par d'autres appareils, le PC répond `ERROR 0x0004` (Session ID `0`) et ne crée aucune session.
- Un nouvel identifiant d'appairage est généré aléatoirement par le téléphone et conservé avec le secret partagé après réussite de l'appairage. L'identifiant est visible avant authentification et permet au PC de sélectionner le secret correspondant ; un observateur du réseau local peut donc reconnaître les connexions provenant du même appairage.
- Une version non prise en charge ou un état d'appairage inconnu termine la négociation.
- Le PC génère avec un générateur cryptographiquement sûr un Session ID aléatoire non nul, unique parmi ses sessions actives. HELLO et les réponses d'erreur pré-session utilisent le Session ID `0`.
- HELLO et HELLO_ACK utilisent la séquence `0`. Les PAIR commencent à `0` dans chaque direction et incrémentent la séquence pour chaque nouvelle trame ; une retransmission reprend exactement les mêmes octets et le même numéro.

### PAIR

Le Session ID alloué dans `HELLO_ACK` est repris dans les messages `PAIR`. Le téléphone initie l'échange ; le PC répond ; le téléphone termine. Les étapes cryptographiques, leurs encodages binaires et la confirmation de clé sont définis dans `securite.md`. Les nouvelles étapes PAIR sont traitées dans l'ordre ; un doublon exact est reconnu comme retransmission, tandis qu'un contenu différent pour une étape déjà traitée termine la négociation.

### OPEN et READY

- `OPEN` contient un octet identifiant le périphérique demandé : `0x01` clavier, `0x02` souris, `0x03` ordinateur (clavier et souris), `0x10` Xbox, `0x11` PS4, `0x12` PS5, `0x13` manette arcade (profil Xbox 360) ou `0x14` manette arcade (profil DualShock 4).
- `READY` a une charge utile vide et confirme l'ouverture du périphérique demandé dans `OPEN`.
- En cas d'échec, le PC envoie `ERROR` au lieu de `READY`.

### STATE

`STATE` commence par un octet `schemaVersion` (`0x01`), suivi de l'état complet du périphérique sélectionné dans `OPEN`. Pour `OPEN=0x03` (ordinateur), un octet `inputType` précède chaque état : `0x01` clavier, `0x02` souris ou `0x03` texte Unicode. Aucun champ de périphérique n'est répété autrement dans STATE. Les tailles ci-dessous excluent l'en-tête RRR, le tag GCM et l'octet de version du schéma.

**Texte Unicode** (`OPEN=0x03`, `inputType=0x03`) — `byteCount:u8` (1 à 64), puis `byteCount` octets UTF-8. Windows l'injecte avec `KEYEVENTF_UNICODE`. Ce message est un événement ponctuel : en UDP, le téléphone scelle la trame une seule fois et envoie les trois copies identiques (même numéro de séquence) à 0, 5 et 15 ms sans rien intercaler ; le récepteur ignore les doublons déjà reçus.

**Clavier** — `modifiers:u8`, `keyCount:u8`, puis `keyCount` codes d'usage HID clavier. Les bits 0 à 7 de `modifiers` représentent, dans l'ordre, Ctrl gauche, Shift gauche, Alt gauche, GUI gauche, Ctrl droit, Shift droit, Alt droit et GUI droit. `keyCount` est compris entre 0 et 32 ; les codes sont uniques, strictement croissants et compris entre `0x04` et `0xDF`. Un état tout à zéro relâche toutes les touches. Ces usages décrivent des **positions physiques** (comme un clavier USB HID) : le compagnon Windows les injecte via le code de scan PS/2 set 1 correspondant (`KEYEVENTF_SCANCODE` + `KEYEVENTF_EXTENDEDKEY` si besoin), afin que la disposition active du PC détermine les caractères ; seule la touche Pause, qui nécessite le préfixe `E1 1D 45`, est injectée par code virtuel. La bascule Verr Maj est émise par une impulsion HID `0x39` de 120 ms, `READY` restant à charge utile vide.

**Souris** — `buttons:u8`, `x:i32`, `y:i32`, `wheelVertical:i32`, `wheelHorizontal:i32`. Les bits 0 à 4 de `buttons` désignent gauche, droite, milieu, arrière et avant ; les bits 5 à 7 doivent être nuls. `x`, `y` et les molettes sont des positions cumulées depuis OPEN, initialisées à zéro ; elles ne sont pas des deltas. Le compagnon calcule le déplacement à partir de la dernière position acceptée. Le téléphone fait envelopper chaque cumul modulo 2^32 (`wrapToInt32`) et le compagnon reconstruit le delta sur 64 bits puis le ramène au delta signé 32 bits le plus proche : les sessions très longues restent exactes sans fermeture ni saut lors d'un passage par `Int32.MaxValue` / `Int32.MinValue`. Pour relâcher les boutons, le téléphone envoie `buttons=0` et conserve les compteurs cumulés des axes et molettes ; remettre ces compteurs à zéro pendant la session produirait un déplacement inverse.

**Manette** (`OPEN=0x10` Xbox 360, `0x11` PS4 DualShock 4, `0x12` PS5 DualSense, `0x13` ou `0x14` manette arcade : même état `STATE` qu'une manette, le compagnon l'annonce comme « Manette arcade » et pilote le profil compatible Xbox 360 ou DualShock 4) — `buttons:u16`, `dpad:u8`, `leftX:i16`, `leftY:i16`, `rightX:i16`, `rightY:i16`, `leftTrigger:u8`, `rightTrigger:u8`. Chaque identifiant `OPEN` tente d'abord de créer son périphérique virtuel natif distinct côté PC :
- `0x10` → Xbox 360 (XInput)
- `0x11` → Sony DualShock 4 (`VID 0x054C`, `PID 0x09CC` v2 ou `0x05C4` v1)
- `0x12` → Sony DualSense (`VID 0x054C`, `PID 0x0CE6`)

Si le profil natif `dualshock4` ou `dualsense` est absent ou rejeté par VIIPER, le compagnon n'effectue aucun repli silencieux : il renvoie `ERROR 0x0006` (`DRIVER_MISSING`). Pour PS4, PS5 ou Arcade DS4, l'application propose alors « Jouer en profil Xbox » (`0x10` ou `0x13`) et mémorise ce choix pour ce PC.

Bits de `buttons` (rétrocompatible v1 — les anciens paquets avec les bits 11–13 à `0` restent valides) :
- Bits `0..10` : A/Croix (`0x0001`), B/Rond (`0x0002`), X/Carré (`0x0004`), Y/Triangle (`0x0008`), LB/L1 (`0x0010`), RB/R1 (`0x0020`), Back/Share/Create (`0x0040`), Start/Options (`0x0080`), stick gauche cliqué LS/L3 (`0x0100`), stick droit cliqué RS/R3 (`0x0200`), Guide/PS (`0x0400`).
- Bit `11` (`0x0800`) : `TOUCHPAD` (clic pavé tactile PS4/PS5).
- Bit `12` (`0x1000`) : `MUTE` (micro PS5 DualSense).
- Bit `13` (`0x2000`) : `SHARE` (bouton Share Xbox ; cliquable dans l'UI mais volontairement neutre en mode XInput Xbox 360).
- Bits `14..15` (`0xC000`) : réservés, doivent être nuls.

`dpad` vaut 0 (neutre), 1 (haut), 2 (haut-droite), 3 (droite), 4 (bas-droite), 5 (bas), 6 (bas-gauche), 7 (gauche) ou 8 (haut-gauche). Les axes vont de -32768 à 32767 ; X négatif signifie gauche et Y négatif signifie haut (le backend XInput inverse l'axe Y car XInput utilise +Y = haut). Les gâchettes vont de 0 à 255. Un état tout à zéro est neutre.

Tout champ réservé non nul, dénombrement incohérent, usage invalide, type d'entrée inconnu ou STATE dont le périphérique ne correspond pas à OPEN est rejeté sans injection. Une session ordinateur accepte des états clavier et souris dans la même séquence et maintient séparément leurs états.

L'application envoie l'état courant au moins toutes les **50 ms**, y compris lorsqu'il est inchangé. Le compagnon ignore tout état plus ancien que le dernier état accepté. Les champs cumulatifs de souris permettent de récupérer un mouvement après une perte UDP.

### PING, PONG, CLOSE et ERROR

- `PING` contient un jeton opaque de 8 octets. `PONG` renvoie exactement le même jeton ; les horloges des deux machines ne sont pas comparées.
- `CLOSE` contient un code de raison sur 1 octet : `0x00` utilisateur, `0x01` fermeture de l'application, `0x02` changement de périphérique, `0x03` abandon de la connexion.
- `ERROR` contient un code d'erreur sur 2 octets : `0x0001` version non prise en charge, `0x0002` message mal formé, `0x0003` périphérique non pris en charge, `0x0004` appairage refusé ou limite de 5 appareils connectés atteinte, `0x0005` authentification échouée, `0x0006` pilote manquant, `0x0007` création du périphérique échouée, `0x0008` réservé (n'est plus envoyé : `OPEN` n'est plus refusé quand un autre téléphone est actif). Tout autre code est réservé.

## 4. Séquences, pertes et arrêt de sécurité

- Après établissement des clés, chaque direction possède son propre compteur de séquence, initialisé à zéro pour la session. Le compteur augmente de un pour chaque message protégé émis dans cette direction. Il ne revient jamais à zéro pendant une session.
- Une session utilise un Session ID non nul et ne réutilise pas ses clés ni ses compteurs. Après reconnexion, une nouvelle session est établie. Le même téléphone appairé (`PairingId`) remplace immédiatement sa propre session.
- Le récepteur n'accepte qu'un numéro strictement supérieur au dernier numéro accepté dans la direction concernée. Les messages rejoués, dupliqués ou plus anciens sont ignorés ; les trous sont permis pour tolérer la perte UDP.
- UDP peut perdre, dupliquer ou réordonner les messages. En plus du renvoi périodique du dernier état envoyé toutes les 50 ms, après un nouvel appui le téléphone renvoie ce dernier état à +10 ms et +20 ms (avec un nouveau numéro de séquence) si la file est vide. Le texte Unicode (`0x03`) est envoyé 3 fois à l'identique (0, 5 et 15 ms). HELLO, OPEN et l'étape PAIR en attente sont retransmis après 500 ms, 1 s puis 2 s, avec les mêmes octets ; après trois retransmissions sans réponse, la connexion échoue. Le récepteur traite les doublons exacts de HELLO/OPEN/PAIR de manière idempotente et renvoie la réponse déjà produite.
- Le téléphone envoie PING chaque seconde en UDP ; en RFCOMM, tant qu'une entrée est maintenue le téléphone renvoie le dernier état toutes les 250 ms, et au repos un PING de veille part après 2 s sans trame. Les messages de contrôle RFCOMM ne sont pas retransmis au niveau protocole, le flux fiable signale la déconnexion.
- Avant le premier `STATE` valide après l'appairage, le compagnon laisse **10 s** à l'ouverture et à ses retransmissions UDP (`OPEN` après 500 ms, 1 s et 2 s) ; à l'expiration, il relâche les entrées et détruit la session. Cette fenêtre permet de récupérer un `READY` perdu.
- Après le premier `STATE` valide, **250 ms sans message valide au maximum** font relâcher toutes les touches et boutons, oublier la référence souris (reprise sans saut du curseur) et remettre la souris ou la manette à l'état neutre (UDP). En RFCOMM, ce délai est de **1 s** lorsqu'une entrée est maintenue et **5 s** au repos. La session authentifiée reste disponible jusqu'à **10 s** pour permettre la reprise après un retard transitoire ; la manette virtuelle reste parquée au neutre jusqu'à **30 s** (détruite immédiatement sur `CLOSE 0x00`, `0x01`, `0x02`, changement de profil du même téléphone ou arrêt du compagnon ; la manette parquée d'un autre téléphone est conservée).
- Le client Android traite l'absence de PONG correspondant pendant **3,5 s** comme une perte de session : il tente un état neutre et CLOSE `0x03`, puis se reconnecte automatiquement avec une nouvelle session et de nouvelles clés (attentes de 500 ms, 1 s et 2 s). Si l'interface ne bat plus depuis **500 ms**, le téléphone envoie le neutre et cesse les renvois.
- Le PC n'injecte aucune entrée avant un OPEN valide et cesse toute injection à la fermeture ou à l'expiration de la session.

## 5. Cycle de session

1. Le téléphone envoie HELLO.
2. Le PC répond HELLO_ACK avec la version retenue, l'état d'appairage et un nouvel identifiant de session.
3. Les deux côtés effectuent PAIR et établissent les clés conformément à `securite.md`.
4. Le téléphone envoie OPEN ; le PC crée (ou reprend si parquée pour le même téléphone et le même profil) la manette virtuelle et répond READY.
5. Le téléphone envoie des STATE complets et des PING ; le PC répond PONG.
6. CLOSE, perte de connexion ou expiration provoque la libération de toutes les entrées.

Une reconnexion ne reprend jamais une ancienne session cryptographique.

## 6. Gouvernance du contrat

Toute modification ultérieure du contrat doit être approuvée par Rafael et Rivaldo et accompagnée d'une mise à jour des vecteurs de test dans `docs/test-vectors/`.
