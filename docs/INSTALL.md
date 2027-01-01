# Installation et compilation

## Prérequis Linux Mint

```bash
sudo apt install python3 python3-gi python3-cryptography python3-openssl openssl \
  gir1.2-gtk-3.0 gir1.2-ayatanaappindicator3-0.1 xdotool pulseaudio-utils
```

`playerctl` est facultatif ; l'adaptateur MPRIS utilise le D-Bus lorsque disponible. Les commandes `xdotool` et `pactl` sont facultatives et leurs erreurs sont remontées à l'interface.

Compilation du DEB :

```bash
./scripts/build-deb.sh
sudo apt install ./dist/mint-connect.deb
```

L'entrée **Mint Connect** et son logo sont alors disponibles dans le menu des
applications de Cinnamon.

## Prérequis Android

Installer JDK 17 et le Android SDK (plateforme 35, build-tools 35.0.0). Le script utilise `ANDROID_HOME` ou `ANDROID_SDK_ROOT`.

```bash
cd android
./gradlew test assembleDebug
cp app/build/outputs/apk/debug/app-debug.apk ../dist/MintConnect.apk
```

Pour un APK de test installable sans signature de release, utiliser `assembleDebug` et le renommer `MintConnect.apk`. Une clé de release réelle doit être fournie par le distributeur ; aucune clé privée n'est commitée.

## Tests matériel

Les tests unitaires et d'intégration locale ne prouvent pas l'installation sur un téléphone physique. Pour les tests réels, connecter le téléphone avec `adb`, installer les deux paquets, activer les permissions demandées et suivre [docs/TESTING.md](docs/TESTING.md).
