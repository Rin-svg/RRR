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
13. [Démarrage](#-démarrage)

---

## 🎯 Vision

**RRR** se compose de deux programmes :

| Programme | Technologie | Rôle |
|---|---|---|
| 📱 Application | Kotlin, Jetpack Compose | Capte les gestes et produit les états d'entrée |
| 🖥️ Compagnon | C# (.NET) | Reçoit les états et les injecte dans Windows |

**Périphériques :** Xbox, PS4, PS5, clavier, souris.
**Hors périmètre :** la PS3, faute de solution fiable et prête à l'emploi identifiée.

---

## 🧩 Compatibilité cible

| Périphérique | 🔵 Bluetooth | 📶 Wi-Fi (UDP) | 🔌 USB (partage de connexion) |
|---|:---:|:---:|:---:|
| ⌨️ Clavier | ⚠️ RFCOMM (en cours) | ✅ | ✅ |
| 🖱️ Souris | ⚠️ RFCOMM (en cours) | ✅ | ✅ |
| 🎮 Xbox | ⚠️ RFCOMM (en cours) | ✅ | ✅ |
| 🎮 PS4 | ⚠️ RFCOMM (en cours) | ✅ | ✅ |
| 🎮 PS5 | ⚠️ RFCOMM (en cours) | ✅ | ✅ |
| 🎮 PS3 | ❌ | ❌ | ❌ |

> **Essais matériels (Pixel 6a ↔ PC Windows, 25/12/2026) :** en Wi‑Fi (hotspot du Pixel) et en USB (partage de connexion NCM), les sessions sécurisées HELLO/PAIR/OPEN/READY aboutissent pour clavier/souris et pour les profils Xbox, PS4 et PS5. Le clavier écrit réellement dans Notepad, la souris déplace le curseur et le clic change la fenêtre active. Pour les manettes, les 16 entrées (A/B/X/Y, croix, LB/RB, LT/RT analogiques, Back, Start, L3, R3) et les deux sticks analogiques atteignent la manette XInput virtuelle VIIPER. Sur coupure brutale de l'app, les entrées sont relâchées côté PC en moins de 250 ms (clavier 95 ms en USB et 152 ms en Wi‑Fi, clic souris 119 ms en USB, manette 216 ms en USB). Après un arrêt de l'app ou du compagnon, la reconnexion crée une nouvelle session et les entrées reprennent. Les appareils enregistrés persistent après redémarrage et leur adresse se met à jour après un scan réseau ; le scan détecte aussi le compagnon en partage USB. Pour les manettes, rien n'est envoyé au PC si le pilote virtuel VIIPER n'est pas lancé (`DRIVER_MISSING`). En Bluetooth RFCOMM, PAIR/OPEN/READY aboutissent mais le flux réel reste instable : cette colonne est en cours de stabilisation par un autre membre. Le bouton Guide est visible sur le téléphone mais n'est pas exposé par XInput ; les boutons Touchpad et Mute n'ont pas d'équivalent XInput. Coupures réelles rejouées en bloquant temporairement l'UDP 45800 côté PC : 2,1 s de perte → session maintenue sans reconnexion (entrée relâchée puis réappliquée) ; 5,7 s de perte → timeout heartbeat puis reconnexion automatique réussie au premier essai. Le refus de `ACCESS_LOCAL_NETWORK` affiche le message du scan puis l'écran « Connexion impossible » ; sur Android 17, la permission est accordée sans boîte de dialogue si une autre permission du groupe « Appareils à proximité » (Bluetooth) est déjà accordée. Si l'app passe en arrière-plan pendant une session, Android 17 bloque les envois réseau local (`EPERM`) : le transport termine en erreur et il faut se reconnecter.

- **Bluetooth RFCOMM, Wi-Fi, USB** : session RRR sécurisée ; le compagnon est obligatoire.
- **Cible** : PC Windows uniquement.

L'écran de sélection propose **Scanner le réseau** pour détecter les compagnons RRR sur les réseaux IPv4 locaux et **Enregistrés** pour retrouver les PC déjà connectés. La découverte ne détecte pas les périphériques d'entrée eux-mêmes ; elle annonce des métadonnées de compagnon sur le réseau local. Sur Android 17 (API 37), l'accès au réseau local est demandé au lancement du scan.

### Messages d'incompatibilité

| Code | Message affiché |
|---|---|
| `PS3_UNSUPPORTED` | « La manette PS3 n'est pas prise en charge. Choisissez PS4 ou PS5. » |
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
enum class Device { KEYBOARD, MOUSE, XBOX, PS3, PS4, PS5 }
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
- L'état est renvoyé au moins toutes les 50 ms.
- Après **250 ms** de silence, le compagnon **relâche tous les contrôles**. Une session authentifiée peut reprendre si le transport récupère ; elle est détruite après 10 s sans message valide.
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

**État au 25/12/2026**

- ✅ **J0** : dépôt, `protocole.md` v1, `securite.md` et vecteurs de test ; navigation ; prototype VIIPER (manette Xbox 360 virtuelle visible sous Windows).
- ✅ **J1** : transport UDP, écrans clavier et souris, `SendInput` ; saisie réelle dans le Bloc-notes depuis le Pixel 6a sur le hotspot Wi‑Fi.
- ✅ **J2** : J-PAKE et AES-256-GCM côté Android et C#, écran de code, messages d'erreur ; code erroné refusé, téléphone non appairé rejeté, refus de la permission réseau local géré.
- ✅ **J3** : états complets, heartbeat, reconnexion ; interfaces Xbox, PS4 et PS5 ; les 16 entrées et les deux sticks répondent côté XInput (Wi‑Fi et USB).
- 🟡 **J4** : USB et Wi‑Fi validés pour clavier, souris et les trois profils manette (voir la matrice). Bluetooth RFCOMM : PAIR/OPEN/READY atteint, mais le flux reste instable ; la matrice n'est pas encore entièrement testée.
- ⬜ **J5** : revue de sécurité du protocole et du compagnon faite ; il reste l'installation, les finitions et l'étiquette `v1.0` (aucun tag pour l'instant).

**Reste à faire**

- Stabiliser le flux Bluetooth RFCOMM et tester les manettes en Bluetooth.
- Préparer l'installation et la règle de pare-feu.
- Finir les finitions, faire la revue finale et étiqueter la version 1.0.

> 🚧 Aucune utilisation hors réseau de test avant la fin de **J2**.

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

## 🚀 Démarrage

> Le compagnon Windows accepte les sessions RRR v1 en UDP (Wi‑Fi et partage USB) et RFCOMM. Les essais réels Wi‑Fi et USB sont validés ; l'interopérabilité Bluetooth atteint OPEN/READY, mais la stabilité du flux RFCOMM reste en cours.

**Prérequis :** Android Studio, un téléphone Android 9 ou plus, .NET 10 et Windows 10 ou 11. Les manettes nécessitent encore un pilote/backend virtuel qui n'est pas fourni.

```bash
# Application Android
cd android
./gradlew installDebug

# Tests unitaires Android
./gradlew testDebugUnitTest

# Compagnon Windows — depuis la racine du dépôt
dotnet run --project windows/Rrr.Companion
dotnet test windows/Rrr.Companion.Tests
```

Le compagnon écoute sur UDP `45800`. Autorisez ce port uniquement sur un réseau privé de confiance si le pare-feu Windows le bloque. Au premier appairage, saisissez dans l'application le code affiché localement par le compagnon (valable 60 secondes). Pour les contrôles clavier/souris, sélectionnez l'adresse IP du PC dans l'application. Les manettes seront refusées tant qu'un backend de pilote n'est pas installé.

Sous PowerShell, utiliser `.\gradlew.bat` à la place de `./gradlew`.

---

**RRR**, par Rafael, Rayan et Rivaldo
