# Mint Connect

<p align="center">
  <img src="resources/mint-connect.png" alt="Logo Mint Connect — téléphone complet" width="160">
</p>

Mint Connect est une application locale, sans cloud, pour relier un téléphone Android à **Linux Mint Cinnamon**. Le projet contient deux applications indépendantes mais compatibles entre elles :

- `linux/` : application Python 3 + GTK 3, paquet DEB ;
- `android/` : application Kotlin native, APK signée avec une clé de build locale.

> **Projet open source — licence GNU GPLv3.** Le code source est disponible dans ce dépôt et le texte complet de la licence est dans [LICENSE](LICENSE). Aucun compte, serveur cloud ou télémétrie n'est requis.

> **Statut :** version de développement 0.1.4 avec DEB et APK de test construits. Le profil réseau est `mintconnect.*` (profil 1), indépendant de KDE Connect. La compatibilité filaire avec KDE Connect/GSConnect n'est pas revendiquée. Les tests sur téléphone physique et l'installation sudo restent à exécuter sur une machine avec authentification.

> **Création 100 % IA :** j’ai seulement fourni l’idée ; le code de ce projet a été créé entièrement par intelligence artificielle.

## Open source

Les deux applications sont développées sous licence libre. Vous pouvez consulter le code, le signaler et proposer des améliorations dans ce dépôt :

- code Linux : [linux/](linux/) ;
- code Android : [android/](android/) ;
- licence : [LICENSE](LICENSE) ;
- notes sur les projets de référence et leurs licences : [docs/RESEARCH.md](docs/RESEARCH.md).

## Installation rapide

```bash
sudo apt install ./dist/mint-connect.deb
# Installer l'APK sur un téléphone Android compatible :
adb install -r dist/MintConnect.apk
```

Après installation du DEB, **Mint Connect** apparaît dans le menu des applications de Linux Mint avec le logo du projet. L'APK utilise la même icône dans le lanceur Android.

Les instructions détaillées, les dépendances et les limites de test sont dans [docs/INSTALL.md](docs/INSTALL.md). Le bilan des fonctions est dans [docs/FEATURES.md](docs/FEATURES.md) et la matrice de tests dans [docs/TESTING.md](docs/TESTING.md). Les deux binaires de démonstration sont inclus dans `dist/`.

## Développement

```bash
python3 -m pytest linux/tests
cd android && ./gradlew test assembleDebug
```

Voir [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), [docs/PROTOCOL.md](docs/PROTOCOL.md), [docs/SECURITY.md](docs/SECURITY.md) et [docs/RESEARCH.md](docs/RESEARCH.md).

## Confidentialité

Aucune donnée n'est envoyée à un serveur. Les appareils, certificats et préférences restent sur le poste ou le téléphone. L'association exige une action utilisateur sur les deux appareils.
