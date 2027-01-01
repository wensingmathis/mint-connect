# Recherche préalable — projets et licences

Sources consultées le 1er janvier 2027 (horloge de l'environnement) :

| Projet | Technologie / apport étudié | Licence constatée | Réutilisation retenue |
|---|---|---|---|
| [KDE/kdeconnect-kde](https://github.com/KDE/kdeconnect-kde) | Architecture core/devices/plugins, découverte LAN, TLS, paquets JSON | GPL-2.0-or-later | Concepts et documentation publique uniquement ; aucun code copié |
| [KDE/kdeconnect-android](https://github.com/KDE/kdeconnect-android) | Application Android native, plugins et permissions | GPL-2.0-or-later | concepts uniquement |
| [GSConnect/gnome-shell-extension-gsconnect](https://github.com/GSConnect/gnome-shell-extension-gsconnect) | Intégration GNOME, adaptateurs desktop | GPL-2.0-or-later | concepts uniquement ; pas d'extension GNOME requis pour Cinnamon |
| [KDE/kdeconnect-meta](https://github.com/KDE/kdeconnect-meta) | Référence des paquets, UDP 1716, TCP, TLS et pairing | documentation du projet KDE | schémas conceptuels ; le profil livré est indépendant |

## Choix techniques

- **Python 3 + GTK 3** sur Linux : présent nativement sur Linux Mint/Cinnamon, interface légère, pas de Qt.
- **Kotlin + APIs Android natives** sur Android : pas de framework d'interface externe nécessaire.
- **UDP** pour la découverte locale, **TCP/TLS 1.2+** pour les échanges.
- **X.509 auto-signé + empreintes SHA-256** pour l'identité et le pinning.
- **Bouncy Castle** côté Android uniquement pour la création du certificat auto-signé.
- **pyOpenSSL/cryptography** côté Linux pour le callback de vérification TOFU/pinning.

## Limites et non-réutilisation

Aucun fichier source des projets GPL n'a été copié. Le protocole livré est un profil indépendant `mintconnect.*`, et non une promesse de compatibilité avec le protocole KDE Connect. Les noms de plugins et les concepts fonctionnels sont réutilisés comme idées, pas comme code.
