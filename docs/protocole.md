# Protocole RRR

**Version :** 1 (proposition J0)  
**Statut :** brouillon à valider par Rafael et Rivaldo avant implémentation.

Ce document est la référence pour les échanges entre l'application Android et le compagnon Windows. Le transport HID Bluetooth direct n'utilise pas le protocole RRR.

Les termes **DOIT**, **NE DOIT PAS** et **DEVRAIT** expriment des exigences normatives.

## 1. Transports et limites

- Wi-Fi et partage de connexion USB transportent un message RRR par datagramme UDP.
- RFCOMM transporte les mêmes messages dans un flux : chaque message est préfixé par sa longueur non signée sur 2 octets, en big-endian. Cette longueur compte le message RRR, mais pas le préfixe.
- La taille maximale d'un message RRR est de **1 200 octets**, préfixe RFCOMM exclu. Un récepteur rejette tout message plus grand ou tronqué.
- Les entiers multioctets sont en big-endian. Les champs signés utilisent le complément à deux.
- Un message inconnu, mal formé ou incompatible avec l'état de la session est rejeté sans injection d'entrée.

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
| `0x10` | STATE | Téléphone → PC | Périphérique ouvert |
| `0x20` | PING | Téléphone → PC | Session établie |
| `0x21` | PONG | PC → téléphone | Réponse à PING |
| `0x30` | CLOSE | Bidirectionnel | Session établie |
| `0x3F` | ERROR | PC → téléphone | Toute étape |

Les champs de charge utile ci-dessous sont inclus dans la charge chiffrée après établissement des clés. Les messages de négociation restent en clair.

### HELLO et HELLO_ACK

- `HELLO` a un en-tête avec Session ID `0`. Sa charge utile est : version minimale (1 octet), version maximale (1 octet), nonce aléatoire du client (16 octets). Pour cette proposition, les deux versions valent `0x01`.
- `HELLO_ACK` porte le Session ID non nul nouvellement alloué par le PC. Sa charge utile est : version retenue (1 octet), état d'appairage (1 octet : `0x00` nouvel appairage requis, `0x01` téléphone déjà appairé).
- Le téléphone ne transmet pas d'identifiant stable avant l'authentification.
- Une version non prise en charge ou un état d'appairage inconnu termine la négociation.

### PAIR

Le Session ID alloué dans `HELLO_ACK` est repris dans les messages `PAIR`. L'encodage des étapes et des données cryptographiques est défini dans `securite.md`; jusqu'à cette définition, le format interne de `PAIR` reste **à spécifier** et ne doit pas être implémenté de façon indépendante côté Android et Windows.

### OPEN et READY

- `OPEN` contient un octet identifiant le périphérique demandé : `0x01` clavier, `0x02` souris, `0x10` Xbox, `0x11` PS4 ou `0x12` PS5.
- `READY` a une charge utile vide et confirme l'ouverture du périphérique demandé dans `OPEN`.
- En cas d'échec, le PC envoie `ERROR` au lieu de `READY`.
- PS3 n'a pas d'identifiant valide : une demande pour PS3 est rejetée.

### STATE

`STATE` transporte un état complet, jamais un différentiel. Sa première version doit contenir un identifiant de schéma et un état propre au périphérique sélectionné dans `OPEN`. **Les encodages clavier, souris et manette restent à spécifier avant J1** : ils doivent préciser notamment les usages clavier, les bornes et signes des axes, les boutons, et les positions cumulées de la souris. Un STATE dont le périphérique ne correspond pas à OPEN est rejeté.

L'application envoie l'état courant au moins toutes les **50 ms**, y compris lorsqu'il est inchangé. Le compagnon ignore tout état plus ancien que le dernier état accepté. Les champs cumulatifs de souris permettent de récupérer un mouvement après une perte UDP.

### PING, PONG, CLOSE et ERROR

- `PING` contient un jeton opaque de 8 octets. `PONG` renvoie exactement le même jeton ; les horloges des deux machines ne sont pas comparées.
- `CLOSE` contient un code de raison sur 1 octet. `0x00` signifie fermeture demandée par l'utilisateur ; les autres codes restent à définir.
- `ERROR` contient un code d'erreur sur 2 octets. Les codes et leur correspondance avec les messages UI doivent être normalisés avec `securite.md` et les vecteurs de test.

## 4. Séquences, pertes et arrêt de sécurité

- Après établissement des clés, chaque direction possède son propre compteur de séquence, initialisé à zéro pour la session. Le compteur augmente de un pour chaque message protégé émis dans cette direction.
- Une session utilise un Session ID non nul et ne réutilise pas ses clés ni ses compteurs. Après reconnexion, une nouvelle session est établie.
- Les messages de session rejoués ou plus anciens sont ignorés ; les numéros de séquence ne bouclent pas.
- UDP peut perdre, dupliquer ou réordonner les messages. Les états complets répétés rendent la perte d'un STATE récupérable. Les temporisations et la retransmission des messages de contrôle doivent être définies avant l'implémentation.
- Après **250 ms sans message valide**, le compagnon relâche toutes les touches et boutons, remet la souris à l'état neutre et détruit la session.
- Le PC n'injecte aucune entrée avant un OPEN valide et cesse toute injection à la fermeture ou à l'expiration de la session.

## 5. Cycle de session proposé

1. Le téléphone envoie HELLO.
2. Le PC répond HELLO_ACK avec la version retenue, l'état d'appairage et un nouvel identifiant de session.
3. Les deux côtés effectuent PAIR et établissent les clés conformément à `securite.md`.
4. Le téléphone envoie OPEN ; le PC crée le périphérique virtuel et répond READY.
5. Le téléphone envoie des STATE complets et des PING ; le PC répond PONG.
6. CLOSE, perte de connexion ou expiration provoque la libération de toutes les entrées.

Le comportement exact de reprise après perte UDP et l'idempotence de OPEN restent à valider. Une reconnexion ne reprend jamais une ancienne session cryptographique.

## 6. Décisions restantes avant implémentation

Ces décisions doivent être finalisées, documentées et couvertes par les mêmes vecteurs de test Kotlin et C# avant d'annoncer le protocole v1 comme figé :

1. Le format binaire de chaque STATE et les correspondances logiques des boutons de manette.
2. Le format d'échange PAIR, les clés/nonce de session et les règles exactes de validation de séquence dans `securite.md`.
3. Les codes d'erreur et de fermeture, ainsi que les règles de retransmission et d'idempotence.
4. La validation par Rivaldo du contrat et des contraintes d'injection Windows.

Toute modification du contrat doit être approuvée par Rafael et Rivaldo et accompagnée d'une mise à jour des vecteurs de test.
