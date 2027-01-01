# Mint Connect

Mint Connect est une application locale, sans cloud, pour relier un téléphone Android à **Linux Mint Cinnamon**. Le projet contient deux applications indépendantes mais compatibles entre elles :

- `linux/` : application Python 3 + GTK 3, paquetage DEB ;
- `android/` : application Kotlin native, APK signée avec une clé de build locale.

> **Statut :** version de développement 0.1.0 avec DEB et APK de test construits. Le profil réseau est `mintconnect.*` (profil 1), indépendant de KDE Connect. La compatibilité filaire avec KDE Connect/GSConnect n'est pas revendiquée. Les tests sur téléphone physique et l'installation sudo restent à exécuter sur une machine avec authentification.

## Installation rapide

```bash
sudo apt install ./dist/mint-connect.deb
# Installer l'APK sur un téléphone Android compatible :
adb install -r dist/MintConnect.apk
```

Les instructions détaillées, les dépendances et les limites de test sont dans [docs/INSTALL.md](docs/INSTALL.md). Le bilan des fonctions est dans [docs/FEATURES.md](docs/FEATURES.md) et la matrice de tests dans [docs/TESTING.md](docs/TESTING.md). Les deux binaires de démonstration sont inclus dans `dist/`.

## Développement

```bash
python3 -m pytest linux/tests
cd android && ./gradlew test assembleDebug
```

Voir [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), [docs/PROTOCOL.md](docs/PROTOCOL.md), [docs/SECURITY.md](docs/SECURITY.md) et [docs/RESEARCH.md](docs/RESEARCH.md).

## Confidentialité

Aucune donnée n'est envoyée à un serveur. Les appareils, certificats et préférences restent sur le poste ou le téléphone. L'association exige une action utilisateur sur les deux appareils.
