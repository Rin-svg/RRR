# Sécurité RRR

**Version :** 1 (proposition J0)  
**Statut :** brouillon à valider avec le protocole et les vecteurs de test.

Ce document complète [`protocole.md`](protocole.md). Les opérations cryptographiques doivent s'appuyer sur Bouncy Castle côté Android et compagnon. Par décision de Rivaldo, confirmée par Rafael, le protocole J-PAKE et les preuves Schnorr du profil ci-dessous sont assemblés par un adaptateur RRR utilisant les primitives EC, SHA-256, HMAC et HKDF de Bouncy Castle ; l'API ECJPAKEParticipant 1.80 ne permet pas de décoder les payloads PAIR du réseau. Cette dérogation ne permet pas de remplacer ou d'implémenter soi-même une courbe, un digest, un MAC, un KDF ou un chiffrement.

## 1. Objectifs et limites

La connexion Wi-Fi, USB ou RFCOMM doit authentifier le téléphone et le PC, protéger l'intégrité et la confidentialité des états d'entrée, et empêcher le rejeu d'un ancien état. Le réseau est considéré comme hostile.

Le code à six chiffres sert uniquement au premier appairage. Il n'est jamais transmis sur le réseau ni écrit dans les journaux. Le mode Bluetooth HID direct s'appuie sur l'appairage Bluetooth du système et n'utilise pas ces clés.

## 2. Suite cryptographique

La proposition utilise :

- J-PAKE elliptique conforme à [RFC 8236, section 3](https://www.rfc-editor.org/rfc/rfc8236), sur NIST P-256 ;
- preuves de connaissance conformes à [RFC 8235](https://www.rfc-editor.org/rfc/rfc8235), avec SHA-256 ;
- HKDF-SHA-256 conforme à [RFC 5869](https://www.rfc-editor.org/rfc/rfc5869) ;
- HMAC-SHA-256 pour la confirmation explicite de clé ;
- AES-256-GCM avec nonce de 12 octets et tag de 16 octets.

Les mêmes paramètres, encodages canoniques et vecteurs doivent être utilisés en Kotlin et C#. Une implémentation ne doit pas accepter silencieusement une autre courbe, un autre digest, un encodage alternatif ou un mode sans authentification.

L'adaptateur RRR implémente uniquement l'assemblage défini par RFC 8236/8235 : opérations de points et scalaires via Bouncy Castle, challenge Schnorr selon les octets du profil v1 ci-dessous, et les étapes J-PAKE déterminées par le protocole. Toute modification de ces équations ou encodages nécessite un vecteur partagé mis à jour et une revue croisée Kotlin/C# avant intégration.

## 3. Code initial et appairage

1. Le PC génère uniformément un code de `000000` à `999999` avec un générateur cryptographiquement sûr, l'affiche localement et démarre une expiration monotone de **60 secondes**.
2. Le téléphone présente une saisie à six chiffres. Le code est converti en octets ASCII UTF-8 et n'est envoyé qu'à la primitive J-PAKE locale.
3. Le téléphone génère un identifiant d'appairage aléatoire de 16 octets. L'identifiant est envoyé dans HELLO ; il n'est pas dérivé d'un identifiant Android.
4. Les deux côtés effectuent l'échange J-PAKE décrit ci-dessous. Après confirmation mutuelle réussie, ils dérivent et enregistrent le même secret d'appairage.
5. Le code et l'état temporaire J-PAKE sont effacés de la mémoire dès réussite, expiration ou échec définitif. Un code ne peut réussir qu'une fois.

Le PC autorise au plus **3 négociations échouées** par code ; une erreur de preuve ou de confirmation compte comme un échec. Il invalide ensuite le code et demande à l'utilisateur d'en générer un nouveau. Une session commencée après expiration est refusée. Les réponses d'erreur d'appairage ne distinguent pas un mauvais code, une preuve invalide ou une clé inconnue.

Un identifiant déjà connu utilise le secret d'appairage enregistré comme secret J-PAKE pour une nouvelle négociation fraîche, sans demander un nouveau code. Si le PC connaît l'identifiant mais que le téléphone n'a plus son secret, la connexion échoue ; aucun retour silencieux au mode nouvel appairage n'est permis.

## 4. Format des messages PAIR

Le type RRR `PAIR` transporte un octet `stage`, suivi d'un contenu de taille fixe. Les points sont encodés en SEC1 non compressé (65 octets : `0x04 || X[32] || Y[32]`) ; les réponses Schnorr `r` sont des entiers non signés de 32 octets en big-endian dans `[1, n-1]`, conformément à l'implémentation C# de référence.

Les identifiants de participant, utilisés par les preuves J-PAKE, sont les chaînes UTF-8 constantes `RRR-phone-v1` et `RRR-pc-v1`. Ils sont liés aux rôles et ne sont pas fournis par le pair.

Le profil v1 est celui de `ECJPAKEParticipant` de Bouncy Castle 1.80 avec SHA-256. Les points transmis sur le réseau restent SEC1 non compressés, mais le défi Schnorr est calculé par la bibliothèque sur les encodages SEC1 compressés : `len4be(Gc)||Gc||len4be(Vc)||Vc||len4be(Dc)||Dc||len4be(UserID)||UserID`, où chaque point compressé fait 33 octets. L'encodage du défi est distinct de celui des points PAIR sur le fil et ne doit pas être substitué. Après SHA-256, l'entier est lu comme un entier signé big-endian Java, puis réduit modulo `n`, conformément à Bouncy Castle.

| Stage | Sens | Contenu après l'octet `stage` |
|---:|---|---|
| `0x01` | Téléphone → PC | `G1, V1, r1, G2, V2, r2` (324 octets) |
| `0x02` | PC → téléphone | `G3, V3, r3, G4, V4, r4, B, VB, rB` (486 octets) |
| `0x03` | Téléphone → PC | `A, VA, rA` (162 octets) |
| `0x04` | Téléphone → PC | Confirmation HMAC (32 octets) |
| `0x05` | PC → téléphone | Confirmation HMAC (32 octets) |

`G1` à `G4`, `A` et `B` sont les points J-PAKE ; chaque `V` et `r` forme la preuve Schnorr associée, dans l'ordre spécifié par RFC 8236. Toute taille incorrecte, valeur hors plage, point à l'infini, point hors courbe, preuve invalide ou stage reçu dans le mauvais ordre fait échouer et détruire la négociation. Les retransmissions UDP exactes reprennent le même stage, numéro de séquence et octets ; un doublon exact reçoit la réponse mise en cache, mais un contenu différent pour un stage déjà traité termine l'échange.

Le mot de passe fourni à `ECJPAKEParticipant` est converti en scalaire ainsi : `s = OS2IP(UTF8(password)) mod n`, où `n` est l'ordre du générateur P-256 ; une valeur nulle est refusée. Pour le premier appairage, `password` est le code ASCII à six chiffres. Pour les connexions suivantes, le secret d'appairage de 32 octets est représenté par ses 64 caractères hexadécimaux minuscules ASCII avant d'être fourni à la bibliothèque ; les octets binaires du secret ne sont jamais convertis directement en `char[]`.

## 5. Confirmation, dérivation et chiffrement

Le transcript `T` est la concaténation exacte, dans l'ordre, des messages HELLO, HELLO_ACK et des PAIR stages `0x01` à `0x03` (en-tête complet et charge utile, préfixe RFCOMM exclu). `th = SHA-256(T)`. Le secret J-PAKE `K` est l'encodage sur 32 octets de la coordonnée X du point commun P-256.

Les deux côtés calculent `PRK = HKDF-Extract(salt=th, IKM=K)`. Ils dérivent la clé de confirmation avec `HKDF-Expand(PRK, UTF8("RRR/v1/key-confirm"), 32)`. Le stage `0x04` contient :

`HMAC-SHA-256(Kconfirm, UTF8("RRR/v1/key-confirm/phone") || th)`

Le PC vérifie cette valeur avant d'envoyer le stage `0x05`, qui contient :

`HMAC-SHA-256(Kconfirm, UTF8("RRR/v1/key-confirm/pc") || th)`

Le téléphone vérifie le stage `0x05`. Les deux vérifications réussies sont obligatoires avant tout message de session ou toute injection. Lors du premier appairage seulement, le secret conservé est `HKDF-Expand(PRK, UTF8("RRR/v1/pairing-master"), 32)` ; il est enregistré uniquement après la confirmation mutuelle.

Les clés de trafic sont dérivées indépendamment :

- téléphone vers PC : `HKDF-Expand(PRK, UTF8("RRR/v1/aes-256-gcm/phone-to-pc"), 32)` ;
- PC vers téléphone : `HKDF-Expand(PRK, UTF8("RRR/v1/aes-256-gcm/pc-to-phone"), 32)`.

Pour chaque message protégé, le nonce GCM est `SessionID[4] || sequence[8]`, les deux champs en big-endian. L'en-tête RRR complet est la donnée associée ; le corps est chiffré et le tag de 16 octets est ajouté à la fin. Les clés directionnelles sont distinctes. Elles ne servent qu'à une session ; une reconnexion impose une nouvelle négociation J-PAKE et de nouvelles clés. Un nonce ne doit jamais être réutilisé avec une clé pour un contenu différent. Une retransmission renvoie le datagramme déjà construit octet pour octet, sans rechiffrer.

## 6. Rejeu, stockage et données sensibles

- Le récepteur authentifie le paquet avant de faire avancer le plus grand numéro de séquence accepté pour cette direction. Il accepte les trous, ignore les doublons et les numéros plus anciens, et ne rafraîchit pas le watchdog sur un paquet invalide.
- Une erreur d'authentification ne provoque aucune injection. Après 3 erreurs de tag dans une session, le compagnon détruit la session et relâche les entrées.
- Android conserve le secret d'appairage chiffré avec une clé AES-256 non exportable de l'Android Keystore. Le PC le protège avec DPAPI `CurrentUser`, lié à l'identifiant d'appairage. Le secret en clair n'est gardé en mémoire que pendant l'opération et est effacé dès que possible.
- La suppression d'un appairage retire l'identifiant et le secret du stockage local ; l'utilisateur doit pouvoir révoquer séparément l'entrée de l'autre appareil.
- Aucun code, secret, clé, état clavier, touche, paquet PAIR ou charge utile n'est écrit dans les logs. Les logs peuvent contenir le type de message, l'état de connexion et un code d'erreur non sensible.
- Une perte de session relâche toutes les touches, boutons et états de souris selon le délai défini dans `protocole.md`.

## 7. Références de validation

Les tests doivent couvrir les deux côtés avec les mêmes vecteurs : transcript valide, échec de preuve, mauvais code, clé de confirmation modifiée, mauvais tag GCM, rejeu, ordre de séquence, nonce/clé directionnelle distincts, session expirée et relâchement des entrées. Aucun vecteur ne doit contenir un secret de production.

Références : [RFC 8236](https://www.rfc-editor.org/rfc/rfc8236), [RFC 8235](https://www.rfc-editor.org/rfc/rfc8235), [RFC 5869](https://www.rfc-editor.org/rfc/rfc5869).
