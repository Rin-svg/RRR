# 🎮 RRR

> **Ton téléphone Android devient la manette, le clavier ou la souris de ton PC Windows.**

![Statut](https://img.shields.io/badge/statut-en%20d%C3%A9veloppement-orange)
![Android](https://img.shields.io/badge/Android-9%2B-green)
![Windows](https://img.shields.io/badge/Windows-10%2F11-blue)
![Kotlin](https://img.shields.io/badge/Kotlin-Jetpack%20Compose-purple)
![CSharp](https://img.shields.io/badge/Compagnon-C%23-239120)

## 📑 Sommaire

1. [Vision](#-vision)
2. [Compatibilité](#-compatibilité)
3. [Parcours utilisateur](#-parcours-utilisateur)
4. [Architecture](#-architecture)
5. [Flux et états](#-flux-et-états)
6. [Protocole](#-protocole-rrr)
7. [Sécurité](#-sécurité)
8. [Contraintes et risques](#-contraintes-et-risques)
9. [Structure du dépôt](#-structure-du-dépôt)
10. [L'équipe](#-léquipe)
11. [Jalons](#-jalons)
12. [Workflow](#-workflow)
13. [Installation](#-installation)
14. [Démarrage](#-démarrage)

---

## 🎯 Vision

**RRR** se compose de deux programmes :

| Programme | Technologie | Rôle |
|---|---|---|
| 📱 Application | Kotlin, Jetpack Compose | Capte les gestes et produit les états d'entrée |
| 🖥️ Compagnon | C# (.NET) | Reçoit les états et les injecte dans Windows |

**Périphériques :** Xbox, manette arcade (stick), PS4, PS5, clavier, souris.
**Hors périmètre :** la PS3 (retirée de l'application, remplacée par la manette arcade).

> **Manette arcade :** stick de combat à levier 8 directions sur porte octogonale et 8 boutons (X, Y, RB, LB, A, B, RT, LT), avec SELECT / SHARE (Back), START / OPTIONS (Start), AUDIO, la pastille d'état **CONNECTED / CONNECTING** (comme sur les manettes Xbox et PlayStation) et un bouton **DISCONNECT** en bas à droite du panneau. Le levier est numérique : il alimente à la fois la croix directionnelle et le stick gauche ; LT et RT sont des gâchettes numériques (0 ou 255). Le sélecteur **XBOX / PS4** du bandeau choisit le profil exposé au PC : manette Xbox 360 (XInput, profil par défaut) ou DualShock 4. L'application envoie un identifiant propre à la manette arcade (`0x13` profil Xbox 360, `0x14` profil PS4) : le compagnon l'annonce toujours comme « Manette arcade », jamais comme une Xbox ou une PS4. Côté Windows, le pilote virtuel reste le profil compatible choisi (Xbox 360 XInput ou DualShock 4), car VIIPER ne propose pas de profil « stick arcade » ; c'est aussi ce que fait un vrai stick arcade sur PC.

> **Clavier mode jeu / texte :** par défaut, le clavier est en **mode JEU** (toutes les touches, y compris les lettres et Alt Gr, sont envoyées en HID maintenable pour jouer avec ZQSD/WASD). Le bouton **JEU / TEXTE** du bandeau bascule vers la saisie Unicode et mémorise la disposition (AZERTY/QWERTY).
>
> **Manettes — boutons dédiés et confort :** les clics **L3 / R3** (PS4, PS5) et **LS / RS** (Xbox) sont déclenchés uniquement par leurs boutons dédiés ; toucher ou relâcher un stick n'envoie plus de clic. Le bouton **Confort** (dans le mode Personnaliser) règle la zone morte, la courbe, la course des sticks, la taille des boutons et le seuil de glissé ; ces réglages sont mémorisés sur le téléphone.
>
> **Modes PC PS4 / PS5 :** les écrans PS4 et PS5 affichent un sélecteur **Mode PC : PlayStation** ↔ **Mode PC : Xbox**. En mode PlayStation, le PC expose un DualShock 4 (PS4) ou un DualSense (PS5) ; en mode Xbox, une manette Xbox 360 compatible avec la plupart des jeux PC. Le choix est mémorisé par PC. Si le pilote natif PlayStation manque, le compagnon n'expose plus une Xbox à la place : l'application propose **Jouer en profil Xbox**.
>
> **Reconnexion et limites connues :** en cas de coupure, la manette virtuelle reste branchée au neutre pendant 30 s, un bandeau discret **Reconnexion…** s'affiche sans quitter l'écran de contrôle, et un bouton **Reconnecter** apparaît si les trois tentatives automatiques échouent. Si une fenêtre Windows est lancée en administrateur, le compagnon le signale et propose de se relancer en administrateur (jamais automatiquement). Les jeux dont l'anti-triche refuse les manettes virtuelles ne sont pas contournés.
>
> **Appairage multiple simultané :** le compagnon accepte jusqu'à **5 appareils connectés en même temps** (Wi‑Fi, USB et Bluetooth confondus). Chaque appareil a sa propre session et son propre périphérique. Un sixième appareil est refusé (`ERROR 0x0004`). Quand une place se libère, n'importe quel autre appareil peut s'y connecter, même s'il ne s'est jamais connecté avant. Un appareil déjà connecté qui se reconnecte remplace sa propre session sans consommer de place en plus.

---

## 🧩 Compatibilité cible

| Périphérique | 🔵 Bluetooth | 📶 Wi-Fi (UDP) | 🔌 USB (partage de connexion) |
|---|:---:|:---:|:---:|
| ⌨️ Clavier | ✅ RFCOMM | ✅ | ✅ |
| 🖱️ Souris | ✅ RFCOMM | ✅ | ✅ |
| 🎮 Xbox | ✅ RFCOMM | ✅ | ✅ |
| 🎮 PS4 | ✅ RFCOMM | ✅ | ✅ |
| 🎮 PS5 | ✅ RFCOMM | ✅ | ✅ |
| 🕹️ Manette arcade | ✅ RFCOMM | ✅ | ✅ |

> ✅ **Bluetooth RFCOMM** : le flux est **stabilisé** (conflation des trames, veille 2 s, reconnexion transparente, audio honnête) et couvert par les tests unitaires des deux côtés — voir [ce qui a été fait](#-bluetooth-rfcomm--ce-qui-a-été-fait-26122026). Essai réel du 27/12/2026 (manette arcade, Pixel 6a ↔ compagnon Windows) : la session « Manette arcade via Bluetooth » s'ouvre, un appui maintenu (A) produit un seul front A=1 puis un seul front A=0 au relâchement, sans rejeu ni clignotement. Confirmé avec les assets publiés de la version officielle RRR v1.2.0, installés sur le Pixel 6a et sur le PC (`C:\RRR-Compagnon`). Android n'envoie plus d'état périodique sur RFCOMM ; le compagnon garde l'appui jusqu'au STATE neutre ou à la fermeture du socket (veilleur Bluetooth 5 s, PING de veille toutes les 2 s). Les autres périphériques partagent le même transport et restent à reconfirmer sur appareil réel.

> **Essais matériels (Pixel 6a ↔ PC Windows, 25/12/2026) :** en Wi‑Fi (hotspot du Pixel) et en USB (partage de connexion NCM), les sessions sécurisées HELLO/PAIR/OPEN/READY aboutissent pour clavier/souris et pour les profils Xbox, PS4 et PS5. Le clavier écrit réellement dans Notepad, la souris déplace le curseur et le clic change la fenêtre active. Pour les manettes, les 16 entrées (A/B/X/Y, croix, LB/RB, LT/RT analogiques, Back, Start, L3, R3) et les deux sticks analogiques atteignent la manette XInput virtuelle VIIPER. Sur coupure brutale de l'app, les entrées sont relâchées côté PC en moins de 250 ms (clavier 95 ms en USB et 152 ms en Wi‑Fi, clic souris 119 ms en USB, manette 216 ms en USB). Après un arrêt de l'app ou du compagnon, la reconnexion crée une nouvelle session et les entrées reprennent. Les appareils enregistrés persistent après redémarrage et leur adresse se met à jour après un scan réseau ; le scan détecte aussi le compagnon en partage USB. Pour les manettes, rien n'est envoyé au PC si le pilote virtuel VIIPER n'est pas lancé (`DRIVER_MISSING`). En Bluetooth RFCOMM, PAIR/OPEN/READY aboutissent ; le flux a été stabilisé côté logiciel (conflation des trames avant écriture, keepalive de veille après 2 s, reconnexion transparente, message audio dédié) et validé sur appareil réel le 27/12/2026 avec la manette arcade (appui maintenu puis relâché sans rejeu). Le bouton Guide est visible sur le téléphone mais n'est pas exposé par XInput ; les boutons Touchpad et Mute n'ont pas d'équivalent XInput. Coupures réelles rejouées en bloquant temporairement l'UDP 45800 côté PC : 2,1 s de perte → session maintenue sans reconnexion (entrée relâchée puis réappliquée) ; 5,7 s de perte → timeout heartbeat puis reconnexion automatique réussie au premier essai. Le refus de `ACCESS_LOCAL_NETWORK` affiche le message du scan puis l'écran « Connexion impossible » ; sur Android 17, la permission est accordée sans boîte de dialogue si une autre permission du groupe « Appareils à proximité » (Bluetooth) est déjà accordée. Si l'app passe en arrière-plan pendant une session, Android 17 bloque les envois réseau local (`EPERM`) : le transport termine en erreur et il faut se reconnecter.

- **Bluetooth RFCOMM, Wi-Fi, USB** : session RRR sécurisée ; le compagnon est obligatoire.
- **Cible** : PC Windows uniquement.

> **Essais manette arcade (Pixel 6a ↔ PC Windows, Wi‑Fi et USB, 26/12/2026) :** la session « Xbox via Wi‑Fi » s'ouvre. Levier Sud : croix bas (`0x0002`) et stick gauche `(0, -32767)` en XInput ; diagonale Nord-Ouest : croix haut+gauche (`0x0005`) et stick `(-23169, +23169)` ; relâchement : tout revient à 0. Bouton A : `0x1000` ; RT : `255` puis `0` ; SELECT : `0x0020`. Le sélecteur XBOX / PS4 rouvre la session en « Ps4 via Wi‑Fi », puis en « Xbox via Wi‑Fi » au retour.

L'écran de sélection propose **Scanner le réseau** pour détecter les compagnons RRR sur les réseaux IPv4 locaux et **Enregistrés** pour retrouver les PC déjà connectés. La découverte ne détecte pas les périphériques d'entrée eux-mêmes ; elle annonce des métadonnées de compagnon sur le réseau local. Sur Android 17 (API 37), l'accès au réseau local est demandé au lancement du scan.

### Messages d'incompatibilité

| Code | Message affiché |
|---|---|
| `DEVICE_MODE_UNSUPPORTED` | « Cette connexion ne prend pas en charge ce périphérique. » |
| `BT_HID_UNAVAILABLE` | « Le clavier/souris Bluetooth direct n'est pas disponible. Utilisez le compagnon RRR en Bluetooth, Wi-Fi ou USB. » |
| `BLUETOOTH_UNAVAILABLE` | « Activez le Bluetooth du téléphone pour utiliser RFCOMM. » |
| `WIFI_UNAVAILABLE` | « Le Wi-Fi n'est pas disponible sur ce téléphone. » |
| `COMPANION_UNREACHABLE` | « Compagnon introuvable. Vérifiez qu'il est lancé sur le PC. » |
| `USB_TETHERING_OFF` | « Activez le partage de connexion USB dans les réglages du téléphone. » |
| `DRIVER_MISSING` | « Le pilote de manette virtuelle est absent sur le PC. » |

---

## 🚶 Parcours utilisateur

```mermaid
flowchart TD
    A([Ouverture de RRR]) --> B[1. Choisir le périphérique]
    B --> C[2. Choisir le mode de connexion]
    C --> D[3. Choisir le PC cible]
    D --> E{4. Compatible ?}
    E -- Non --> F[Message explicite]
    F --> C
    E -- Oui --> G[5. Connexion]
    G -- Échec --> H[Erreur et bouton Réessayer]
    H --> G
    H -- Retour --> C
    G -- Succès --> I([6. Interface de contrôle])
```

---

## 🏗 Architecture

```mermaid
flowchart LR
    subgraph PHONE["📱 Android"]
        UI[ui] --> COMP[compatibility]
        UI --> EMU[emulation]
        UI --> CONN[connection]
        EMU -- InputState --> CONN
    end
    subgraph PC["🖥️ Compagnon Windows"]
        NET[Réception et sécurité] --> ROUTE[Routage]
        ROUTE --> SI[SendInput : clavier, souris]
        ROUTE --> VP[VIIPER : manettes]
    end
    CONN == "UDP (Wi-Fi ou USB)" ==> NET
    CONN == "Bluetooth RFCOMM" ==> NET
    SI --> WIN
    VP --> WIN
```

### Les quatre modules Android

| Module | Responsabilité | Ne fait pas |
|---|---|---|
| `ui` | Écrans Compose, navigation, gestes | Aucun accès réseau |
| `emulation` | Transforme les gestes en états ou rapports d'entrée | Aucun envoi |
| `connection` | Transports, états, erreurs, chiffrement | Aucune logique d'écran |
| `compatibility` | Matrice et messages | Aucun effet de bord |

### Interfaces (contrat de départ)

```kotlin
enum class Device { KEYBOARD, MOUSE, XBOX, ARCADE, PS4, PS5 }
enum class Mode { BLUETOOTH, WIFI, USB }

/** La cible est toujours un PC Windows. */
data class Target(val name: String, val address: String)

// emulation
interface InputEmulator<E> {
    val device: Device
    fun apply(event: E): InputState
    fun releaseAll(): InputState
}

// connection
interface Transport {
    val state: StateFlow<ConnectionState>
    suspend fun connect(target: Target)
    suspend fun send(input: InputState)
    suspend fun disconnect()
}

// compatibility
interface CompatibilityChecker {
    fun check(device: Device, mode: Mode): CompatibilityResult
}
```

`InputState` contient l'état **complet** du périphérique. Les modes Bluetooth RFCOMM, Wi-Fi et USB transportent les états dans des messages RRR sécurisés.

---

## 🔄 Flux et états

### Une session Wi-Fi ou USB

```mermaid
sequenceDiagram
    participant U as Utilisateur
    participant A as App RRR
    participant P as Compagnon PC
    U->>A: Choisit périphérique, mode, PC
    A->>A: Vérifie la compatibilité
    A->>P: HELLO (version, appairage, nonce)
    P-->>A: HELLO_ACK (version retenue, état d'appairage, nonce)
    P-->>U: Affiche un code à 6 chiffres (premier appairage)
    U->>A: Saisit le code
    A->>P: Échange J-PAKE
    P-->>A: Confirmation de clé
    A->>P: OPEN (type de périphérique)
    P-->>A: READY
    loop Pendant le contrôle
        A->>P: STATE (numéroté et chiffré)
        A->>P: PING
        P-->>A: PONG (mesure de latence)
    end
    A->>P: CLOSE
    P->>P: Relâche tout et retire le périphérique
```

### États de connexion

```mermaid
stateDiagram-v2
    [*] --> Deconnecte
    Deconnecte --> Connexion : connect()
    Connexion --> Appairage : PC inconnu
    Connexion --> Connecte : PC déjà appairé
    Appairage --> Connecte : code valide
    Appairage --> Erreur : code refusé
    Connexion --> Erreur : délai dépassé
    Connecte --> Reconnexion : silence réseau
    Reconnexion --> Connecte : réponse reçue
    Reconnexion --> Erreur : 3 échecs
    Connecte --> Deconnecte : disconnect()
    Erreur --> Connexion : réessayer
    Erreur --> Deconnecte : abandonner
```

---

## 📡 Protocole RRR

Spécification de travail : [`docs/protocole.md`](docs/protocole.md) (proposition v1, à valider avant implémentation). UDP, port `45800` (proposé). Octets en ordre réseau (big-endian).

```text
┌────────┬─────────┬──────┬───────────┬──────────┬──────────────────┬────────┐
│ "RRR"  │ version │ type │ sessionId │ sequence │ charge chiffrée  │  tag   │
│ 3 o    │ 1 o     │ 1 o  │ 4 o       │ 8 o      │ variable         │ 16 o   │
└────────┴─────────┴──────┴───────────┴──────────┴──────────────────┴────────┘
```

L'en-tête est authentifié (données associées AES-GCM). Les messages `HELLO`, `HELLO_ACK` et `PAIR` circulent avant la création des clés : ils ne sont pas chiffrés. `DISCOVER` et `DISCOVER_ACK` sont également en clair et hors session ; ils ne transportent que les métadonnées nécessaires au scan local.

| Type | Nom | Sens | Contenu |
|---:|---|---|---|
| `0x01` | HELLO | 📱→🖥️ | Versions supportées, identifiant d'appairage, nonce |
| `0x02` | PAIR | ↔ | Étapes J-PAKE |
| `0x03` | OPEN | 📱→🖥️ | Type de périphérique |
| `0x04` | READY | 🖥️→📱 | Périphérique créé |
| `0x05` | HELLO_ACK | 🖥️→📱 | Version retenue, état d'appairage |
| `0x06` | DISCOVER | 📱→🖥️ | Recherche broadcast locale |
| `0x07` | DISCOVER_ACK | 🖥️→📱 | Identité et adresses du compagnon |
| `0x10` | STATE | 📱→🖥️ | État complet |
| `0x20` | PING | 📱→🖥️ | Jeton opaque de 8 octets |
| `0x21` | PONG | 🖥️→📱 | Même jeton |
| `0x30` | CLOSE | ↔ | Raison |
| `0x3F` | ERROR | 🖥️→📱 | Code d'erreur |

**Règles**

- On envoie l'état complet : un paquet perdu est corrigé par le suivant.
- La souris envoie des **positions cumulées** : le mouvement perdu est rattrapé.
- Un paquet plus ancien que le dernier reçu est ignoré.
- En UDP, l'état est renvoyé au moins toutes les 50 ms. Sur RFCOMM (flux fiable et ordonné), aucun état n'est rejoué périodiquement : chaque transition part une seule fois, et un **PING de veille** part après **2 s** sans aucune trame. Le compagnon garde ainsi un appui jusqu'au STATE neutre ou à la fermeture du socket.
- En UDP, après **250 ms** de silence, le compagnon **relâche tous les contrôles** ; une session authentifiée peut reprendre si le transport récupère, et elle est détruite après 10 s sans message valide. En RFCOMM, le veilleur de libération laisse **5 s** (le PING de veille arrive toutes les 2 s) pour ne pas relâcher un appui entre deux trames pendant une gigue Bluetooth ; la fermeture du socket libère immédiatement, et un compagnon figé (jamais de réponse aux PING) reste détecté au délai de timeout des pairs (3,5 s).
- En RFCOMM (flux continu), chaque message est précédé de sa longueur sur 2 octets. La taille maximale d'un message est de 1 200 octets.

---

## 🔐 Sécurité

Spécification de travail : [`docs/securite.md`](docs/securite.md) (proposition à valider avant implémentation).

| Menace | Protection |
|---|---|
| Inconnu sur le réseau qui injecte des touches | Appairage obligatoire par code, via J-PAKE (Bouncy Castle) |
| Écoute des frappes | AES-256-GCM, clés de session dérivées par HKDF |
| Rejeu de paquets | Numéro de séquence et nouvelles clés à chaque session |
| Essais répétés du code | Code à usage unique, 3 essais, expiration 60 s |
| Vol de clé d'appairage | Android Keystore côté téléphone, DPAPI côté PC |
| Paquets malformés | Contrôle strict des tailles et des types |

> ⚠️ **Règles d'équipe :** aucune cryptographie maison, aucune clé dans Git, aucune frappe dans les journaux.
>
> Le mode Bluetooth utilise l'appairage RRR et le chiffrement de session comme Wi-Fi et USB.

---

## ⚠️ Contraintes et risques

| Contrainte | Impact | Solution |
|---|---|---|
| Compagnon Bluetooth injoignable | Pas de session RFCOMM | Vérifier le Bluetooth et l'appairage du compagnon |
| Partage USB bloqué ou manuel | Pas de mode filaire | Guide dans l'app, repli Wi-Fi |
| Latence et pertes UDP | Saccades | Wi-Fi 5 GHz, états complets, mesure du ping |
| Pare-feu Windows | Connexion impossible | Règle entrante sur réseau privé seulement |
| VIIPER et usbip-win2 requis | Manettes sans pilote | Pont compagnon via l'API locale implémenté ; installation séparée requise |
| Fenêtres administrateur | `SendInput` refusé par Windows | Limite documentée |
| Anti-triche de certains jeux | Entrées virtuelles refusées | Limite documentée, aucun contournement |

**C++ :** aucun composant prévu à ce stade.

---

## 📁 Structure du dépôt

```text
RRR/
├── README.md
├── docs/
│   ├── protocole.md
│   ├── securite.md
│   ├── plan-rafael.md
│   └── test-vectors/          # exemples partagés Kotlin et C#
├── android/
│   └── app/src/
│       ├── main/java/com/rrr/app/
│       │   ├── ui/
│       │   ├── emulation/
│       │   ├── connection/
│       │   └── compatibility/
│       └── test/
└── windows/
    ├── Rrr.Companion/
    │   ├── Input/
    │   ├── Protocol/
    │   ├── Security/
    │   ├── UdpCompanionServer.cs
    │   └── RfcommCompanionServer.cs
    └── Rrr.Companion.Tests/
```

---

## 👥 L'équipe

| Membre | Rôle | Domaine principal | Relit le code de |
|---|---|---|---|
| 🛡️ **Rafael** | Chef de projet, sécurité, référent Android | `connection`, protocole, chiffrement | Rayan et Rivaldo |
| 🎨 **Rayan** | Développeur Android | `ui`, `emulation`, `compatibility` | Rafael |
| ⚙️ **Rivaldo** | Développeur Windows | Compagnon C#, injection | Rafael (protocole et sécurité) |

### 🛡️ Rafael

- [x] Organiser le dépôt, le tableau des tâches et les points d'équipe (suivi courant : issue [#7](https://github.com/Rin-svg/RRR/issues/7))
- [x] Rédiger `protocole.md`, `securite.md` et les vecteurs de test
- [x] Coder les transports UDP et RFCOMM sécurisés
- [x] Gérer les états, les erreurs et la reconnexion
- [x] Coder l'appairage et le chiffrement côté Android
- [x] Relire la partie `Security/` du compagnon
- [ ] Accompagner Rayan sur Android

### 🎨 Rayan

- [x] Créer les écrans du parcours et la navigation
- [x] Dessiner les interfaces manette, clavier et souris
- [x] Gérer le multitouch (deux sticks et des boutons à la fois)
- [x] Coder les émulateurs et les rapports HID
- [x] Coder la matrice de compatibilité et ses messages
- [x] Écrire les tests unitaires de ses modules

### ⚙️ Rivaldo

- [x] Prototyper VIIPER avec une manette virtuelle
- [x] Coder la réception UDP et RFCOMM
- [x] Implémenter l'appairage et le chiffrement côté C#
- [x] Injecter clavier et souris avec `SendInput`
- [x] Relier les manettes Xbox, PS4 et PS5 au backend VIIPER (installation requise séparément)
- [x] Coder le relâchement automatique
- [ ] Préparer l'installation et la règle de pare-feu

> 🤝 Le protocole est le **contrat commun**. Toute modification demande l'accord de Rafael et Rivaldo, et une mise à jour des vecteurs de test.

---

## 🏁 Jalons

Calendrier indicatif de 12 semaines à partir du 4 janvier 2027, à ajuster selon vos disponibilités.

```mermaid
gantt
    title Feuille de route RRR
    dateFormat YYYY-MM-DD
    axisFormat %d/%m
    section Fondations
    J0 Cadrage et prototypes      :j0, 2027-01-04, 2w
    section Développement
    J1 Clavier et souris Wi-Fi    :j1, after j0, 3w
    J2 Sécurité complète          :j2, after j1, 2w
    J3 Manettes                   :j3, after j2, 2w
    J4 Bluetooth et USB           :j4, after j3, 2w
    section Livraison
    J5 Stabilisation et version 1 :j5, after j4, 1w
```

| Jalon | État | Rafael | Rayan | Rivaldo | ✅ Terminé quand |
|---|---|---|---|---|---|
| **J0** (S1-S2) | ✅ Terminé | Dépôt, protocole v1 | Navigation vide | Prototype VIIPER | Une manette virtuelle apparaît sur Windows |
| **J1** (S3-S5) | ✅ Terminé | Transport UDP | Écrans clavier et souris | Réception et `SendInput` | On écrit dans le Bloc-notes depuis le téléphone, sur un réseau isolé |
| **J2** (S6-S7) | ✅ Terminé | Appairage, chiffrement Android | Écrans code et erreurs | Appairage, chiffrement C# | Un téléphone non appairé est rejeté |
| **J3** (S8-S9) | ✅ Terminé | États et reconnexion | Interfaces manettes | Injection des manettes | Les sticks et boutons répondent dans un testeur |
| **J4** (S10-S11) | 🟡 En cours | RFCOMM, USB | Compatibilité complète | RFCOMM côté PC | Chaque ✅ de la matrice est testé |
| **J5** (S12) | ⬜ À faire | Revue de sécurité | Finitions | Installation | Version 1.0 étiquetée |

**État au 26/12/2026**

- ✅ **J0** : dépôt, `protocole.md` v1, `securite.md` et vecteurs de test ; navigation ; prototype VIIPER (manette Xbox 360 virtuelle visible sous Windows).
- ✅ **J1** : transport UDP, écrans clavier et souris, `SendInput` ; saisie réelle dans le Bloc-notes depuis le Pixel 6a sur le hotspot Wi‑Fi.
- ✅ **J2** : J-PAKE et AES-256-GCM côté Android et C#, écran de code, messages d'erreur ; code erroné refusé, téléphone non appairé rejeté, refus de la permission réseau local géré.
- ✅ **J3** : états complets, heartbeat, reconnexion ; interfaces Xbox, PS4 et PS5 ; les 16 entrées et les deux sticks répondent côté XInput (Wi‑Fi et USB).
- 🟡 **J4** : USB et Wi‑Fi validés pour clavier, souris, les trois profils manette et la manette arcade (voir la matrice). Bluetooth RFCOMM : session et entrées fonctionnelles sur appareil réel (essai manette arcade du 26/12/2026), mais des états maintenus sont rejoués après relâchement (latence par rafales) ; ce point reste à stabiliser par le membre en charge du Bluetooth.
- ⬜ **J5** : revue de sécurité du protocole et du compagnon faite ; il reste l'installation, les finitions et l'étiquette `v1.0` (aucun tag pour l'instant).

### ✅ Bluetooth RFCOMM : ce qui a été fait (26/12/2026)

**Côté Android**

- **Découverte et poignée de main** : la découverte IPv4 est désactivée en Bluetooth, l'état **RFCOMM** est affiché à côté de chaque cible, le canal est libéré immédiatement avant toute reconnexion, les délais HELLO/OPEN sont portés à **8 000 ms** (le temps que VIIPER expose la manette côté PC) et le message de délai dépassé est dédié : « Délai dépassé en Bluetooth : vérifiez que RRR Compagnon est ouvert sur le PC puis réessayez. ».
- **Conflation des trames** : avant d'écrire sur le flux RFCOMM, les états analogiques en attente **fusionnent vers le plus récent** (`RrrInputConflation`) — plus de retard rejoué après une micro-coupure radio — en conservant l'ordre strict des appuis/relâchements de boutons et des touches clavier ; la souris n'est fusionnée que sur le canal stream, le UDP reste strictement inchangé.
- **Reconnexion et veille** : une perte brève du socket RFCOMM déclenche une reconnexion automatique transparente avant l'erreur (répit 200 ms, délais existants) ; au repos, un **PING léger part après 2 s** sans aucune trame (anti-veille Android/adaptateur Windows) et l'état périodique de 50 ms ne tourne que tant qu'un appui, un stick ou une touche est maintenu — les deux veilleurs (libération 250 ms côté PC, timeout 3,5 s) restent nourris pendant le jeu, et un compagnon figé reste détecté au repos.
- **Audio honnête** : en Bluetooth, les sockets UDP 45801/45802 ne sont pas lancés dans le vide — le clic micro/jeu affiche « **Audio disponible en Wi-Fi ou USB uniquement** » (notice éphémère), tandis que le bit **MUTE** de la manette continue d'être envoyé par le canal de commande.

**Côté compagnon Windows**

- **Conflation des rafales RFCOMM** : les trames reçues sont vidées en rafale sous un seul verrou (`ProcessStreamFrameBurstAsync`) ; quand plusieurs états analogiques s'accumulent pendant une micro-coupure radio, le **plus récent est appliqué directement** à l'injecteur (`RrrStateCoalescer`) au lieu de rejouer un vieux retard, en préservant chaque transition discrète de bouton ou de touche. Les trames hors de ce périmètre et tout le chemin UDP suivent l'ancien traitement, inchangé.

**Tests — tout est vert**

| Commande | Résultat |
|---|---|
| `dotnet test` | **110/110** (dont `RrrStateCoalescerTests`) |
| `dotnet build -c Release` | **0 erreur / 0 avertissement** |
| `./gradlew :app:testDebugUnitTest` | **179/179** (dont conflation, veille RFCOMM, arcade, slide-chord) |

> ✅ **Validé sur appareil réel** : essais Bluetooth RFCOMM (clavier, souris, manettes et manette arcade) et tenue du flux.

**Reste à faire**

- Valider le flux Bluetooth RFCOMM sur appareil réel (clavier, souris, manettes et manette arcade) : session et entrées OK, mais états maintenus rejoués après relâchement en RFCOMM.
- Préparer l'installation et la règle de pare-feu.
- Finir les finitions, faire la revue finale et étiqueter la version 1.0.

> 🚧 Aucune utilisation hors réseau de test avant la fin de **J2**.

---

### ✅ Glissé multi-boutons cumulatif et prise en main à l'aveugle (26/12/2026)

**Glissé multi-boutons cumulatif (slide-chord)**

- Une seule boucle `awaitPointerEvent()` partagée : le glissement multi-boutons est intégré au hit-testing existant (`GamepadControl`), sans overlay frère ni seconde boucle — **zéro allocation** de `List`/`Map` par mouvement, tableaux et masques `Int` primitifs indexés par `pointerId`.
- **Cinq groupes réutilisables** (`SlideChord.kt`, logique pure testable sans runtime Compose) :
  - **bloc action** (A/B/X/Y ou Croix/Rond/Carré/Triangle) et **menu central** (Back/Share/Create + Start/Options) : **cumul jusqu'au relâchement** — X→A donne X+A, A reste tenu ;
  - **épaules gauche/droit** (LB+LT / RB+RT, L1+L2 / R1+R2) : le bumper reste tenu et le trigger se latche ;
  - **D-pad** : remplacement du set par **secteur** (8 secteurs cardinaux + diagonaux), hors du cercle = set vide ;
  - **triggers** : contact initial = pression analogique (`triggerProgress`, seuil 0.03) ; entrée par glisse = latch **1.0** ; sortie du rect = **0**.
- **Contact initial = pression immédiate** (marge +4 dp, aucun délai), glissement = **85 % du rayon rond** (X→B sans accrocher Y ni A) ; levée d'un `pointerId` ne relâche que **ses** boutons ; claim à priorité identique à l'ancien `findHitZone` (zones de groupe élargies +4 dp, priorité max gagne).

**Prise en main à l'aveugle (toutes manettes)**

- **Boutons action** : 64–68 dp de diamètre, **12–14 dp** entre bords, **repère tactile style F/J** (barre sous le symbole) sur **A / Croix** pour localiser le bouton principal sans regarder l'écran.
- **Sticks** : base 112–120 dp, zone tactile 136–152 dp, **ancrage souple** du centre au premier contact (décalage borné à **18 dp**, `softStickAnchor`).
- **Marges anti-paume 14 dp** (bords latéral/inférieur) au **seul contact initial** : la prise démarre dans la marge → `ActiveTouch.Rejected` (consommé et ignoré jusqu'au up) ; seuls OpenKeyboard/Disconnect restent accessibles, et le glissé depuis l'extérieur reste libre.
- **Haptiques différenciés, une signature unique par ajout** (jamais en boucle) : légère (ABXY/△○✕□/menu/dpad), moyenne (`shoulderPress`, LB/RB/L1/R1), franche (`triggerSlideHit`, LT/RT/L2/R2 à l'entrée glissée).

**Tests** — `SlideChordTest` (15 cas) : glissé X→A adjacent, X→B opposé sans accrocher Y ni A, RB→RT et L1→L2 (bumper tenu + trigger 1.0), sortie/réentrée du rect trigger, D-pad 8 secteurs + hors cercle, deux doigts indépendants, claim à priorité max, ancrage souple borné ≤ 18 dp, seuil 85 %.

---

### ✅ Récapitulatif des réalisations (27/12/2026)

- **Modes de liaison** : Wi-Fi (UDP 45800), USB sans Internet (partage de connexion RNDIS/NCM, reconnaissance des sous-réseaux USB) et Bluetooth RFCOMM (conflation des trames, veille 2 s, reconnexion transparente, audio honnête), avec les mêmes profils côté compagnon.
- **Compagnon Windows** : pastille **USB « Prêt »** dès que le serveur UDP écoute (« Actif » pendant une session USB), pastilles Wi-Fi / USB / Bluetooth à largeur et police adaptatives sans jamais de libellé coupé par « … », pare-feu détaillé par profil réseau, cache de transport invalidé sur changement réseau.
- **Profils manettes natifs** : Xbox 360 (XInput), DualShock 4 et DualSense, plus la **manette arcade** (levier 8 directions + 8 boutons) avec redirection rapide **PS4 / PS5 / Clavier-Souris**.
- **Prise en main** : glissé multi-boutons cumulatif (**slide-chord**) sur les manettes natives (bloc action, menu, épaules/triggers, D-pad 8 secteurs) **et sur les 8 boutons du stick arcade**, relâchement propre par `pointerId`.
- **Personnalisation des touches** : bouton **Personnaliser** dans le dock, déplacement à 1 doigt, **pincement plein écran** pour zoomer de **0.70x à 1.50x**, cadres pointillés alignés au pixel près, **Reset** ; disponible sur Xbox, PS4, PS5 **et** manette arcade (levier + 8 boutons), sauvegarde isolée par profil (`SharedPreferences`).
- **Clavier / souris Portrait & Paysage** : clavier portrait à touches compactes (38–44 dp par rangée, sans étirement), zone tactile agrandie, boutons souris et barre supérieure responsives sans texte coupé, **bloc flèches en T inversé** (Haut/Bas/Gauche/Droite) envoyant les keycodes HID flèches (et Page↑/Page↓/Début/Fin avec Fn), pavé tactile 1:1.
- **Souris sans saut** : delta calculé uniquement depuis `change.position - change.previousPosition` du même `pointerId`, première frame de contact ignorée (delta 0), réinitialisation propre au passage 2 doigts (scroll) → 1 doigt ; cumuls 32 bits sans double addition ni inversion de signe sur toute la chaîne (`RrrStateCodec`, `RrrSessionTransport`, `RrrInputConflation`, `RrrStateCoalescer`, `RrrMouseSmoothing`, `WindowsInputInjector`).
- **Audio bidirectionnel 48 kHz** : micro du téléphone vers le PC (UDP 45801) et retour audio du PC vers le téléphone (UDP 45802), avec **VB-CABLE embarqué** (installation et démarrage automatiques côté compagnon ; indisponible en Bluetooth affiché honnêtement).
- **Tests** : `dotnet test` **118/118** (dont `UdpCumulativeMouseStatesInjectExactSuccessiveDeltasOnceWithoutJump`) ; `./gradlew :app:testDebugUnitTest` **208/208** (dont flèches HID, suivi souris 1:1 sans saut, redirection PS4/PS5/Clavier-Souris, personnalisation et slide-chord Arcade).

---

### ✅ Commandes de jeu : précision, confort et modes PC (29/12/2026)

**Manettes (Android)**

- **Boutons dédiés** : L3/R3 (PS4, PS5) et LS/RS (Xbox) répondent seuls ; le contact ou le relâchement d'un stick n'envoie plus de clic L3/R3/LS/RS (seuls les boutons dédiés déclenchent ces clics). La manette arcade reste sans clic sur le levier.
- **Sticks sans perte** : chaque échantillon de stick part immédiatement (plus de tampon qui écrase les positions intermédiaires) et le relâchement est immédiat ; un mouvement bref n'est plus remplacé par le centre.
- **D-pad sans diagonale parasite** : un glissement d'un secteur à l'autre relâche l'ancien bouton avant d'appuyer le nouveau.
- **Marge anti-palme** : elle ne rejette que les contacts dans le vide près du bord, jamais un bouton action, une gâchette ou la barre inférieure.
- **Bouton Confort** (dans Personnaliser) : zone morte 0–35 %, courbe 0,5–3,0, course des sticks 70–130 %, taille des boutons 80–125 %, seuil de glissé 60–140 %. Les valeurs sont mémorisées (`ComfortSettingsStore`) et remises à zéro par **Reset**.
- **Modes PC PlayStation / Xbox** : sur PS4 et PS5, le sélecteur **Mode PC : PlayStation** ↔ **Mode PC : Xbox** choisit la manette virtuelle demandée au compagnon (`0x11` DualShock 4, `0x12` DualSense ou `0x10` Xbox 360), mémorisé par PC (`XboxFallbackStore`). Si le pilote natif manque, le compagnon renvoie `DRIVER_MISSING` et l'application propose **Jouer en profil Xbox** (choix mémorisé) au lieu d'un repli silencieux.

**Envoi et injection (Android + Windows)**

- **Durée minimale d'appui** : `MinPressDurationFilter` retient seulement un relâchement trop rapide (40 ms côté Android, 34 ms côté Windows) ; sticks, gâchettes et souris passent sans délai, le D-pad retarde seulement le retour au neutre, et un relâchement de sécurité contourne le filtre.
- **Renvois ciblés** : nouvel appui renvoyé à 10 et 20 ms en UDP (texte Unicode : 0, 5 et 15 ms), maintien RFCOMM toutes les 250 ms, et état neutre si l'interface Android ne donne plus signe de vie depuis 500 ms.
- **Diagnostic de latence** : p50/p95 toucher → envoi côté Android (`LatencyStats`) et p50/p95 d'injection affichés dans le compagnon (« Injection p50/p95 : … ms »).
- **Fenêtres administrateur** : le compagnon détecte une fenêtre élevée qui bloque `SendInput` (clavier, souris) et affiche un bandeau avec **Relancer en administrateur**, jamais automatique.
- **Reconnexion** : la manette virtuelle reste branchée au neutre pendant 30 s ; bandeau **Reconnexion…** et bouton **Reconnecter** ; l'erreur `ERROR 0x0008` « PC déjà utilisé » de cette version est retirée le 30/12/2026 (plusieurs téléphones sont acceptés en même temps, voir la section suivante).

**Protocole et documentation**

- `docs/protocole.md` §17 : `OPEN=0x13/0x14`, `inputType=0x03` (texte Unicode), reprise sans saut souris, maintien manette 30 s, Bluetooth 250 ms / 1 s, repli manette explicite et `ERROR 0x0008` (retiré le 30/12/2026).
- Nouveau document : `docs/rapport-audit-commandes.md` (audit précision et fluidité des commandes).

**Tests (29/12/2026)**

| Commande | Résultat |
|---|---|
| `dotnet test` | **132/132** |
| `./gradlew :app:testDebugUnitTest` | **254/254** |

---

### ✅ Appairage multiple simultané (30/12/2026)

Plusieurs téléphones peuvent rester connectés au même PC en même temps.

- **Limite de 5 appareils connectés** : le compagnon accepte au plus 5 sessions actives, tous transports confondus (Wi‑Fi, USB, Bluetooth). Un sixième appareil reçoit `ERROR 0x0004` à son HELLO et le journal affiche « Limite de 5 appareils connectés atteinte : nouvel appareil refusé. ».
- **Une session par appareil** : chaque appareil a son propre Session ID, ses propres clés et son propre périphérique (clavier, souris ou manette). Deux téléphones peuvent ouvrir et envoyer des entrées en même temps ; aucun n'est refusé ni déconnecté à cause de l'autre.
- **Place libérée** : dès qu'un appareil se déconnecte (`CLOSE` ou expiration), sa place est libre. Un autre appareil peut la prendre, même s'il ne s'est jamais connecté avant. Un nouvel appairage suffit alors avec le code à 6 chiffres affiché par le compagnon.
- **Reconnexion** : un nouvel HELLO du même `PairingId` remplace l'ancienne session de cet appareil (reconnexion ou changement de transport) sans consommer une place de plus. Sa manette virtuelle parquée est reprise si le profil est le même ; celles des autres appareils sont conservées.
- **Bluetooth RFCOMM** : une nouvelle connexion ne ferme plus les connexions Bluetooth déjà ouvertes. La limite de 5 est appliquée par le serveur de sessions commun.
- **Portabilité du compagnon** : le compagnon se publie en version autonome `win-x64` (runtime .NET inclus, rien à installer sur le PC cible) avec `dotnet publish windows/Rrr.Companion -c Release -p:PublishProfile=win-x64`. Le dossier publié contient `Rrr.Companion.exe`, le runtime, `ThirdParty\VIIPER\`, `ThirdParty\VBCABLE\` et `Lancer-RRR-Compagnon.bat` ; il fonctionne sur tout PC Windows 10/11 64 bits.

**Tests (30/12/2026)**

| Commande | Résultat |
|---|---|
| `dotnet test windows/Rrr.Companion.Tests -c Release` | **133/133** (dont `TwoPhonesOpenConcurrently_EachKeepsItsOwnSession` et `FivePhonesConnectSimultaneously_SixthRejected_NewDeviceTakesFreedSlot`) |

---

## 🕹️ Manette arcade

**Fonctionnement**

- Levier numérique sur porte octogonale : 8 directions (N, NE, E, SE, S, SO, O, NO) ; le microswitch s'enclenche à 38 % de course ; une direction cardinale envoie un axe plein, une diagonale envoie (±0,707, ±0,707).
- Le levier alimente en même temps la croix directionnelle (champ `dpad`, valeurs 1 à 8) et le stick gauche.
- 8 boutons : X, Y, RB, LB, A, B, RT, LT. LT et RT sont des gâchettes numériques (0 ou 255). SELECT / SHARE = Back, START / OPTIONS = Start, AUDIO = retour du son du PC (comme Mute).
- Sélecteur **XBOX / PS4** : profil exposé au PC (Xbox 360 XInput par défaut, ou DualShock 4). Le changement coupe et rouvre la session avec le nouveau profil.
- Au repos, aucun bouton ni stick n'est envoyé ; le watchdog PC relâche tout en 250 ms maximum.
- Implémentation : `emulation/ArcadeStick.kt`, `ui/ArcadeProfile.kt`, `ui/control/gamepad/ArcadeGamepad.kt`, `ui/control/GamepadControl.kt`, `ui/TransportProvider.kt`, `ui/RrrApp.kt`.

**Corrections du 26/12/2026**

- `SlideChord.zoneHits` ne gérait pas les zones `ToggleGameAudioRect` et `ToggleProfile` : l'application ne compilait pas. Les deux branches sont ajoutées.
- La manette n'est plus vue comme une Xbox : nouveaux identifiants de protocole `0x13` (arcade, profil Xbox 360) et `0x14` (arcade, profil DualShock 4), côté Android et compagnon. Le compagnon affiche « Périphérique ouvert : Manette arcade via … ».
- Partage USB sur Pixel 6a : le téléphone expose l'interface `ncm0` (NCM), mais l'application ne reconnaissait que `rndis*` et `usb*`. `AndroidLocalNetworks` accepte maintenant `ncm0`, et le message d'aide cite `rndis0/usb0/ncm0`.
- Pastille USB du compagnon : la disponibilité des transports n'était calculée qu'au démarrage. Elle est maintenant rafraîchie toutes les 2 s : la pastille passe à « Prêt » dès que le partage USB est actif, sans redémarrer le compagnon ; la détection reconnaît aussi les interfaces NCM.

**Tests — tout est vert**

| Commande | Résultat |
|---|---|
| `dotnet test` | **114/114** |
| `./gradlew :app:testDebugUnitTest` | **181/181** (dont `ArcadeStickTest`, `GamepadEmulatorTest`, `SlideChordTest`) |
| `./gradlew assembleDebug` | **BUILD SUCCESSFUL**, APK installé sur le Pixel 6a |

**Essai réel (Pixel 6a ↔ PC Windows, Wi‑Fi, 26/12/2026)**

- Session « Xbox via Wi‑Fi » ouverte ; levier Sud → XInput `dpad bas` (`0x0002`), `lx=0, ly=-32767` ; relâchement → `0`.
- Diagonale Nord-Ouest → `0x0005` (haut+gauche), `lx=-23169, ly=+23169` ; relâchement → `0`.
- A → `0x1000` ; RT → `rt=255` puis `0` ; SELECT → `0x0020` ; relâchement propre.
- Sélecteur XBOX / PS4 : PS4 surligné, le compagnon rouvre « Ps4 via Wi‑Fi » ; retour XBOX rouvre « Xbox via Wi‑Fi ».
- USB (partage NCM `ncm0`, 26/12/2026) : session « Manette arcade via USB » ouverte ; levier Sud → `0x0002`, `lx=0, ly=-32767` ; A → `0x1000` ; relâchement propre à 0.
- Bluetooth RFCOMM : session « Xbox via Bluetooth » ouverte ; levier Nord-Ouest (`0x0005`, `lx=-23169, ly=+23169`) et A (`0x1000`) atteignent le PC, mais un état maintenu est rejoué après le relâchement (latence RFCOMM par rafales) — à stabiliser, hors périmètre de cette modification.

---

### 🕹️ MAME 0.226 sur le PC (`D:\mame32`, hors dépôt)

MAME 0.226 ne mappe pas **Pièce** et **Start** sur un pad XInput : ses entrées par défaut attendent `JOYCODE_1_SELECT` / `JOYCODE_1_START`, absents de la manette virtuelle VIIPER. Sans mapping, impossible d'insérer une pièce ou de lancer une partie.

- `D:\mame32\mame.ini` : `ctrlr rrr` charge le profil `ctrlr/rrr.cfg`.
- `D:\mame32\ctrlr\rrr.cfg` : `COIN1` et `P1_SELECT` ← `KEYCODE_5 OR JOYCODE_1_BUTTON8` (Back) ; `START1` et `P1_START` ← `KEYCODE_1 OR JOYCODE_1_BUTTON7` (Start). Les boutons A/B/X/Y et le levier suivent les défauts MAME (XInput).
- `D:\mame32\cfg\*.cfg` : retirer les entrées de jeu qui écrasent le profil (par exemple `P1_JOYSTICK_UP` = NONE dans `doubledr.cfg`). MAME réécrit ces fichiers au format « diff » par rapport au profil : ne pas refaire de mapping partiel dans Tab sans refaire le profil.
- Nécessite le focus : MAME ignore le clavier et la manette quand sa fenêtre n'est pas active.

**Vérifié le 27/12/2026** (MAME fenêtré, pad virtuel VIIPER, sonde Lua sur les ports) : `Coin 1` reçoit Back, `1 Player Start` reçoit Start, le levier et A arrivent. `doubledr` passe à l'écran de sélection des personnages, le curseur suit le levier et A valide. Les autres configs de jeu (`bnzabros`, `esckids`, `avengrgs`, `bssoccera`, `dbz`, `dbzvrvs`) n'ont pas d'override d'entrées : le profil `rrr` s'applique.

---

### 🔊 Son du jeu PC → téléphone : fin des coupures et de l'effet radio (27/12/2026)

Le retour du son du jeu (UDP 45802, bouton audio des manettes Xbox, PS4 et PS5) était haché, avec un effet de radio qui cherche la station. Deux causes dans `GameAudioReceiver.kt` :

- la vitesse de lecture changeait par `PlaybackParams` (0,99 / 1,0 / 1,01) avec `pitch = 1,0` : Android passait par le time-stretch Sonic (son métallique, effet de radio) et quittait le chemin basse latence ; de plus le niveau mesuré ignorait l'audio déjà dans le tampon AudioTrack, donc la vitesse basculait sans arrêt ;
- le pré-remplissage de 60 ms ne couvrait pas le tampon AudioTrack (40 ms au minimum) : le tampon de gigue restait sous 20 ms, sous son seuil bas, d'où des coupures et des fondus à répétition.

**Correction**

- Plus de `PlaybackParams` ni d'interpolation : lecture à vitesse fixe **1,0** (copie PCM exacte), la hauteur du son ne change jamais.
- Dérive d'horloge corrigée par trame entière avec fondu enchaîné de 2,5 ms : au-dessus de 80 ms, saute une trame (10 ms) ; sous 40 ms, répète la trame lue (10 ms). Une seule correction par 250 ms au plus (`MIN_CORRECTION_INTERVAL_FRAMES = 25`).
- Pré-remplissage = capacité réelle du tampon AudioTrack (`bufferSizeInFrames`) + marge de gigue de 60 ms.
- `AdaptiveJitterBuffer.readFrame` retourne 0 quand une trame n'est pas complète (le fondu sortant est écrit à la place), et la reprise après une coupure se fait en fondu court.
- Constantes : cible et pré-remplissage 60 ms (`JITTER_TARGET_BYTES`), seuils bas/haut 40/80 ms, gros rattrapage au-delà de 160 ms, capacité 640 ms.
- Revue du 27/12/2026 : plus de curseur fractionnaire ; `readFrame` retourne un booléen ; un seul compteur de sauts (`catchUpCount`) ; le drapeau de fondu de répétition (`rewindCrossfade`) n'est effacé que quand une trame est réellement produite.
- Reprise après un paquet perdu ou un trou (27/12/2026, v1.2.3) : la trame réelle lue après les trames de fondu sortant (ou après un gros trou) reprend en **fondu entrant court** depuis la dernière trame lue (`gapResumeFade`, `gapFramesBeforeFade`, `gapFadeFramesToSkip`). Avant ce correctif, le test JVM durci mesurait un saut sec de 4 702 entre deux échantillons voisins.
- Compteurs de diagnostic plus parlants (v1.2.3) : `RRR_DIAG` ajoute `ms=` (temps écoulé depuis le premier paquet), `min=` / `max=` (niveau min/max du tampon de gigue, en ms) et `start=` (1 pendant les 5 premières secondes). Le compagnon affiche « temps : N s • tampon min/max : X/Y ms » et un marqueur « • démarrage » pendant cette phase. Les anciens champs restent inchangés.

**Tests** : `./gradlew :app:testDebugUnitTest` → **226/226** (dont `skipsOneWholeFrameWithCrossfadeAboveHighWatermark`, `repeatsOneFrameWithCrossfadeBelowLowWatermarkAndHonoursCooldown` et `readFrameReturnsZeroUntilFrameIsComplete`) ; `dotnet test` → **118/118** ; `assembleDebug` OK (`RRR.apk`). Validé à l'oreille sur le Pixel 6a (v1.2.1 / v1.2.2).

**Test JVM de gigue et de dérive (27/12/2026, sans téléphone)** : `GameAudioReceiverTest` simule 60 s de lecture (6000 trames de 10 ms) d'un sinus 440 Hz à travers le vrai `AdaptiveJitterBuffer` et un `AudioTrack` simulé de 4 trames, avec pré-remplissage réel (4 trames + cible de 60 ms). La gigue est une file FIFO (ordre conservé) : retard uniforme 0–20 ms + rafales de +25 ms toutes les 4 s ; la dérive fait varier la période d'envoi du PC (±0,5 % = ±30 trames sur 60 s). Résultats :

| Scénario | Sauts | Répétitions | Underruns | Perdus | Plus grand saut d'échantillon | RMS |
|---|---|---|---|---|---|---|
| Gigue seule (0–20 ms + rafales 25 ms) | 10 | 11 | 0 | 0 | 465 | 5656 |
| PC rapide +0,5 % (gigue 0–10 ms) | 28 | 0 | 0 | 0 | 479 | 5656 |
| PC lent −0,5 % (gigue 0–10 ms) | 1 | 30 | 0 | 0 | 461 | 5655 |
| Gigue 0–15 ms + rafales 20 ms + PC +0,4 % | 24 | 1 | 0 | 0 | 479 | 5655 |
| Pertes isolées 1 % (1 paquet perdu / s) | 1 | 2 | 0 | 59 | 461 | 5624 |
| Réordonnancement (paire N/N+1 inversée / s) | 1 | 2 | 0 | 22 | 461 | 5650 |
| Trou de 120 ms (12 paquets perdus) | 1 | 9 | 2 | 12 | 494 | 5653 |
| Pic de 110 ms, AudioTrack 4 trames | 2 | 1 | 1 | 0 | 494 | 5655 |
| Pic de 110 ms, AudioTrack 8 trames | 1 | 1 | 0 | 0 | 494 | 5656 |

Le signal reste continu : aucune trame de silence (aucune suite de zéros), aucun underrun, aucun paquet perdu, et le plus grand écart entre deux échantillons voisins reste sous 480 (pente normale du sinus à 8000 d'amplitude ; une coupure sèche dépasserait 10 000). Les corrections sont des trames entières avec fondu de 2,5 ms : la hauteur du son ne change pas. Le scénario « PC rapide » saute 28 trames (~0,47 % du temps) et le scénario « PC lent » en répète 30 (~0,5 %), comme prévu. Durcissement du 27/12/2026 (v1.2.3) : le simulateur accepte des paquets perdus, des paquets réordonnés, un pic de gigue ponctuel et une capacité AudioTrack variable (4 ou 8 trames) ; le chemin de lecture ne met en file que des trames réelles et compte un underrun seulement quand la file est vide. Nouveaux tests : `isolatedPacketLossesAreFilledWithFadesWithoutUnderrun`, `reorderedPacketsAreRejectedAndSignalStaysContinuous`, `longBurstLossCausesUnderrunButFadesKeepSignalContinuous`, `largerAudioTrackBufferAbsorbsLongJitterSpike`, et le test de non-régression « hauteur fixe » `fixedRatePlaybackWithoutCorrectionIsBitExact` (PCM identique bit à bit sans correction : aucune correction comptée, aucune perte). Limite : c'est un modèle, pas une mesure Wi-Fi réelle.

**Essais sur le Pixel 6a et la rafale de démarrage (27/12/2026)** : le compteur « rattrapages » du compagnon est `catchUpCount` (sauts de trame seulement ; `repeatCount` n'est pas envoyé) et « underruns » compte les épisodes de tampon vide. Trois sessions PS4 montrent la même **rafale de démarrage** : elle commence à l'activation du son et dure environ 4 s (exemple PS4-b : underruns 0 → 21 et rattrapages 0 → 21 entre 0 s et 4 s, puis plus rien jusqu'à 110 s ; `perdus/hors-ordre` reste à 0). Le tampon max mesuré est de 270 ms (PS4) ou 220 ms (Xbox) : le pré-remplissage dépasse le seuil de gros rattrapage (160 ms), d'où un saut immédiat vers la cible de 60 ms puis une courte oscillation au démarrage. Ces événements ne viennent pas d'une perte de paquet. Le marqueur « • démarrage » du compagnon (5 premières secondes) les distingue du reste de la session. Essai long Xbox (12 min 28 s de flux, 748 s affichés) : `perdus/hors-ordre` = 0 ; après la rafale de démarrage (underruns 14, rattrapages 25 à 10 s), quelques corrections isolées (environ 1 par minute) puis une petite rafale en fin d'essai ; tampon min/max 0/220 ms.

---

## 🔀 Workflow

### Git

```mermaid
gitGraph
    commit id: "init"
    branch develop
    checkout develop
    commit id: "socle"
    branch feature/transport-udp
    commit id: "udp"
    checkout develop
    merge feature/transport-udp
    branch feature/ui-clavier
    commit id: "clavier"
    checkout develop
    merge feature/ui-clavier
    checkout main
    merge develop tag: "v0.1"
```

| Branche | Usage |
|---|---|
| `main` | Versions stables, une étiquette par jalon |
| `develop` | Intégration |
| `feature/<sujet>` | Une fonctionnalité |
| `fix/<sujet>` | Une correction |

### Cycle d'une tâche

```mermaid
flowchart LR
    A[📋 À faire] --> B[🛠 En cours]
    B --> C[🔍 Pull Request]
    C --> D{Relecture et tests OK ?}
    D -- Non --> B
    D -- Oui --> E[✅ Fusion dans develop]
```

### Définition de « terminé »

- [ ] Le code compile sans nouvel avertissement
- [ ] Les tests passent
- [ ] Un autre membre a relu la Pull Request
- [ ] La documentation est à jour
- [ ] Aucun secret n'est présent dans le code

**Commits :** `feat:`, `fix:`, `docs:`, `test:`, suivis d'une phrase courte.

**Rythme :** un point de 20 minutes deux fois par semaine, et une démonstration à la fin de chaque jalon.

### Tests

| Niveau | Contenu | Responsable |
|---|---|---|
| Unitaire | Émulateurs, matrice | Rayan |
| Protocole | Mêmes vecteurs en Kotlin et C# | Rafael et Rivaldo |
| Intégration | Téléphone vers PC | Toute l'équipe |
| Sécurité | Rejeu, mauvais code, paquets corrompus | Rafael |
| Latence | Objectif : aller-retour sous 20 ms pour 95 % des mesures en Wi-Fi 5 GHz | Rivaldo |

---

## 📦 Installation

Cette section installe RRR à partir de la version officielle **[RRR v1.2.8](https://github.com/Rin-svg/RRR/releases/tag/APP-RRR-v1.2.8)**.

> **Assets de la version officielle RRR v1.2.8 (30/12/2026)** : l'APK est construit en release et signé avec la même clé de signature que la v1.2.7 (`android/keystore/rrr-release.jks`, hors dépôt Git). Si la v1.2.5 ou une version antérieure est installée, la désinstaller une seule fois avant d'installer la v1.2.8. Cette version sécurise le micro UDP du compagnon : clé dédiée dérivée de la session, HMAC-SHA256 sur chaque paquet, identifiant de session et contrôle de l'IP source ; elle retire aussi `'unsafe-inline'` des scripts de la CSP du site, désactive la sauvegarde Android (`allowBackup="false"`) et raccourcit les sessions non authentifiées du compagnon (15 s). Le reste est identique à la v1.2.7 : notifications OneSignal, audio v2 chiffré, appairage multiple (jusqu'à 5 appareils), confort de jeu, modes VIIPER et compagnon portable. Le compagnon Windows est fourni en version autonome `win-x64` (runtime .NET inclus). L'exécutable `Rrr.Companion.exe` n'est pas signé numériquement (signature Authenticode absente, aucun certificat de signature de code disponible).
>
> | Asset | Taille | Contenu |
> |---|---:|---|
> | [`APP-RRR-v1.2.8.apk`](https://github.com/Rin-svg/RRR/releases/download/APP-RRR-v1.2.8/APP-RRR-v1.2.8.apk) | 17 179 468 octets (≈ 16,4 Mio) | Application Android (release signée) : notifications OneSignal, audio v2 chiffré, appairage multiple, confort de jeu, durée de pression minimale, modes VIIPER, statistiques de latence |
> | [`RRR-Compagnon-win-x64.zip`](https://github.com/Rin-svg/RRR/releases/download/APP-RRR-v1.2.8/RRR-Compagnon-win-x64.zip) | 90 205 529 octets (≈ 86,0 Mio) | Compagnon Windows portable (runtime .NET 10, VIIPER, VB-CABLE ; `Lancer-RRR-Compagnon.bat`), publication autonome `win-x64`, avec le protocole audio v2 et le correctif Bluetooth |
>
> **Empreintes SHA-256** :
>
> - `APP-RRR-v1.2.8.apk` → `87f52e65c5f90c121b890a6e3a424f0a6be4edcb767544a0668e95d3087c340c`
> - `RRR-Compagnon-win-x64.zip` → `bd16687a1ef4cf75cba16660a7ba78daf2580b6b8ba0c6a2daf9eb0911377f16`
>
> **Validation (30/12/2026)** : build release signé (`apksigner verify` OK, certificat `CN=RRR, O=RRR, C=FR`), tests unitaires Android OK, tests du compagnon OK (146/146) et archive du compagnon vérifiée (281 fichiers). La CI GitHub fonctionne (workflow `.github/workflows/tests.yml` vert).
>
> **Paquet GitHub** : [paquet `rrr` — version 1.2.8](https://github.com/Rin-svg/RRR/pkgs/container/rrr?tag=1.2.8) (`ghcr.io/rin-svg/rrr:1.2.8`, tags `1.2.8` et `latest`). Le paquet est aligné sur la release : mêmes fichiers, mêmes tailles, mêmes empreintes SHA-256. Pour télécharger les deux fichiers dans le dossier courant :
>
> ```bash
> oras pull ghcr.io/rin-svg/rrr:1.2.8
> ```
>
> Le paquet est public : aucun jeton n'est nécessaire. Le workflow `.github/workflows/publish-package.yml` republie le paquet `ghcr.io/rin-svg/rrr` (tags version et `latest`) avec `GITHUB_TOKEN`. Il compare les empreintes SHA-256 du paquet à celles de la dernière release à chaque release publiée ou modifiée, toutes les 30 minutes, et quand on le lance à la main. Il ne republie que si les empreintes diffèrent.

### 🖥️ Compagnon Windows (PC)

**Prérequis :** Windows 10 ou 11 64 bits, un réseau Wi‑Fi ou un câble USB vers le téléphone, et le Bluetooth pour le mode RFCOMM.

1. Télécharge [`RRR-Compagnon-win-x64.zip`](https://github.com/Rin-svg/RRR/releases/download/APP-RRR-v1.2.8/RRR-Compagnon-win-x64.zip) dans la release.
2. Extrais l'archive dans un dossier, par exemple `C:\RRR-Compagnon`. Elle contient `Rrr.Companion.exe`, le runtime .NET 10 autonome, `ThirdParty\VIIPER\`, `ThirdParty\VBCABLE\` et `Lancer-RRR-Compagnon.bat`.
3. Lance le compagnon avec `Lancer-RRR-Compagnon.bat`. Le compagnon écoute sur UDP `45800` et RFCOMM, et prépare le service de manettes virtuelles VIIPER.

   En PowerShell, l'extraction et le lancement se font avec :

   ```powershell
   Expand-Archive -Path .\RRR-Compagnon-win-x64.zip -DestinationPath C:\RRR-Compagnon -Force
   Start-Process -FilePath C:\RRR-Compagnon\Lancer-RRR-Compagnon.bat -WorkingDirectory C:\RRR-Compagnon
   ```

   Pour vérifier l'archive avant de l'utiliser : `Get-FileHash .\RRR-Compagnon-win-x64.zip -Algorithm SHA256` doit afficher l'empreinte SHA-256 de l'archive listée plus haut.
4. Autorise l'accès réseau privé quand le pare-feu Windows le demande (ou autorise le port UDP `45800` sur réseau privé seulement).
5. Pour les manettes : VIIPER est embarqué. Si le pilote `usbip-win2` manque, le compagnon propose de l'installer ; sans lui, les manettes sont refusées avec le message `DRIVER_MISSING`.
6. Pour le micro (audio du téléphone vers le PC) et le retour du son du jeu : le compagnon propose d'installer `VB-CABLE` (pilote audio virtuel, fourni dans `ThirdParty\VBCABLE`). Sans lui, le clavier, la souris et les manettes marchent normalement.

**Plusieurs téléphones en même temps :** jusqu'à 5 appareils peuvent être connectés au même compagnon. Chaque téléphone choisit ce PC et se connecte normalement ; un sixième appareil est refusé jusqu'à ce qu'une place se libère.

**Construire le compagnon portable :** depuis la racine du dépôt, lance `dotnet publish windows/Rrr.Companion -c Release -p:PublishProfile=win-x64`. Le dossier `windows\Rrr.Companion\bin\publish\win-x64\` contient tout ce qu'il faut (`Rrr.Companion.exe`, runtime .NET, VIIPER, VB-CABLE et `Lancer-RRR-Compagnon.bat`) pour fonctionner sur tout PC Windows 10/11 64 bits, sans rien installer d'autre.

### 📱 Application Android (téléphone)

**Prérequis :** Android 9 ou plus et le compagnon lancé sur le PC.

1. Télécharge [`APP-RRR-v1.2.8.apk`](https://github.com/Rin-svg/RRR/releases/download/APP-RRR-v1.2.8/APP-RRR-v1.2.8.apk) dans la release. Le build Gradle `./gradlew :app:assembleRelease` produit ce fichier sous le nom `RRR.apk`.
2. Sur le téléphone, autorise l'installation d'applications inconnues pour le navigateur ou le gestionnaire de fichiers, puis ouvre l'APK et installe-le. Si une version antérieure signée avec une autre clé de debug est déjà installée, la désinstaller une seule fois.
3. Ouvre RRR, choisis le périphérique (Clavier, Souris, Manette Xbox, Manette arcade, PS4 ou PS5), puis le mode :
   - **Wi‑Fi (UDP)** : le téléphone et le PC sur le même réseau (par exemple le point d'accès Wi‑Fi du téléphone).
   - **USB (partage de connexion)** : active le partage de connexion USB, puis choisis le PC détecté.
   - **Bluetooth** : associe le PC et le téléphone, puis choisis le PC (RFCOMM).
4. Choisis le PC dans **Scanner le réseau**, **Enregistrés** ou **Connecter à l'adresse** (saisie de l'adresse IP).
5. Au premier appairage, saisis le code à 6 chiffres affiché par le compagnon (valable 60 s).

### 🔏 Signature de l'APK

L'APK publié est signé avec une **clé de signature stable**, gardée hors du dépôt Git. Sans elle, chaque build produit une clé différente et Android refuse l'installation par-dessus une version existante (« Application non installée »).

- Le keystore se trouve dans `android/keystore/rrr-release.jks` (ignoré par Git, à sauvegarder).
- La configuration se trouve dans `android/keystore.properties` (ignoré par Git, modèle : `android/keystore.properties.example`).
- Sans fichier de propriétés, la configuration lit les variables `RRR_KEYSTORE_FILE`, `RRR_KEYSTORE_PASSWORD`, `RRR_KEY_ALIAS` et `RRR_KEY_PASSWORD`.
- Construire l'APK signé : `./gradlew :app:assembleRelease` (sortie `android/app/build/outputs/apk/release/RRR.apk`).
- Vérifier la signature : `apksigner verify --print-certs RRR.apk`.
- Le numéro de version est `1.2.8` (`versionCode` 6). Publier l'APK signé comme nouvel asset de release, puis pointer le site vitrine sur ce nouvel asset (`suivi.js`).
- Une version déjà installée avec une autre clé (anciens APK de debug) doit être désinstallée une seule fois ; les appairages enregistrés sont alors perdus.

### ✅ Vérification rapide

- Clavier : écris dans le Bloc-notes. Souris : le curseur bouge. Manette : la manette virtuelle répond dans un testeur Windows.
- Manette arcade : le sélecteur **XBOX / PS4** du bandeau rouvre la session avec le profil choisi.

---

## 🚀 Démarrage

> Le compagnon Windows accepte les sessions RRR v1 en UDP (Wi‑Fi et partage USB) et RFCOMM. Les essais réels Wi‑Fi et USB sont validés. Les assets publiés du 27/12/2026 incluent le correctif RFCOMM (plus d'état périodique sur RFCOMM, veilleur Bluetooth à 5 s) : testés tels quels après installation sur le Pixel 6a et le PC, un appui maintenu produit un seul front à l'appui puis un seul au relâchement, sans rejeu. Pour l'installation depuis la release, voir [Installation](#-installation).

**Prérequis :** Android Studio, un téléphone Android 9 ou plus, .NET 10 et Windows 10 ou 11. L'archive de release du compagnon embarque .NET et VIIPER.

```bash
# Application Android
cd android
./gradlew installDebug

# Tests unitaires Android
./gradlew testDebugUnitTest

# Compagnon Windows — depuis la racine du dépôt
dotnet run --project windows/Rrr.Companion
dotnet test windows/Rrr.Companion.Tests

# Compagnon portable pour n'importe quel PC Windows 10/11 64 bits
dotnet publish windows/Rrr.Companion -c Release -p:PublishProfile=win-x64
```

Le compagnon écoute sur UDP `45800`. Autorisez ce port uniquement sur un réseau privé de confiance si le pare-feu Windows le bloque. Au premier appairage, saisissez dans l'application le code affiché localement par le compagnon (valable 60 secondes). Pour les contrôles clavier/souris, sélectionnez l'adresse IP du PC dans l'application. Pour les manettes, VIIPER est embarqué dans l'archive ; le pilote `usbip-win2` reste nécessaire côté Windows.

Sous PowerShell, utiliser `.\gradlew.bat` à la place de `./gradlew`.

---

**RRR**, par Rafael, Rayan et Rivaldo
