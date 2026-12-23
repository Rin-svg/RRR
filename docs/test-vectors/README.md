# Vecteurs de test RRR

Ces fixtures sont des données de test publiques, jamais des secrets de production. Les chaînes hexadécimales sont en minuscules, sans séparateur ; les nombres multioctets suivent le big-endian.

- [`protocol-v1.json`](protocol-v1.json) couvre les trames HELLO/HELLO_ACK, le préfixe RFCOMM et les payloads STATE.
- [`crypto-v1.json`](crypto-v1.json) contient le vecteur HKDF de RFC 5869 et un vecteur RRR de dérivation de clé puis AES-GCM.
- [`jpake-v1.json`](jpake-v1.json) contient un échange J-PAKE P-256 complet (trois passes, code de test) avec les trames PAIR 0x01 à 0x05, le transcript, la dérivation de clés, les confirmations et un cas de mauvais code. Il a été généré avec BouncyCastle.Cryptography 2.7.0 côté C# (`windows/Rrr.Companion`) et revérifié par une implémentation Python indépendante.

Les vecteurs RRR doivent être chargés sans modification par les tests Kotlin et C#. Une modification du format ou de la suite cryptographique doit mettre à jour ces fixtures et les tests des deux côtés dans le même changement. Les vecteurs actuels ne remplacent pas les tests d'intégration J-PAKE avec les bibliothèques retenues.
