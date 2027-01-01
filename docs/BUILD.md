# Compilation reproductible

## Linux

```bash
sudo apt install python3 python3-gi python3-cryptography python3-openssl \
  openssl gir1.2-gtk-3.0 gir1.2-ayatanaappindicator3-0.1 xdotool pulseaudio-utils \
  dpkg-dev
./scripts/build-deb.sh
sudo apt install ./dist/mint-connect.deb
```

Le paquet n'installe aucun composant KDE. L'entrée de menu et les icônes SVG/PNG
du logo Mint Connect sont installées dans les répertoires XDG standards. Le
démarrage automatique est contrôlé dans les paramètres de l'application.

## Android

Prérequis : JDK 17, Android SDK Platform 35 et Build Tools 35.0.0. Le script
utilise le wrapper Gradle 8.11.1 inclus dans le projet, compatible avec AGP 8.10.1.

```bash
./scripts/build-apk.sh
# ou :
cd android && ./gradlew test assembleDebug
```

`dist/MintConnect.apk` est l'APK **debug** signée avec la clé de debug Android
locale. Elle est installable avec `adb install -r dist/MintConnect.apk`.
Pour une distribution publique, générer une clé de release hors du dépôt et
signer `app-release.apk` avec `apksigner` ; ne jamais committer de keystore ou
de mot de passe. Le build release n'est pas présenté comme signé tant que cette
étape n'a pas été exécutée.

## Vérification

```bash
./scripts/verify-packages.sh
```

Cette commande contrôle la structure du DEB et, si `aapt`/`apksigner` sont
disponibles, les métadonnées et la signature de l'APK. Elle ne remplace pas les
tests d'installation sur Mint et sur téléphone.

## Tests croisés Python ↔ Kotlin

Le test optionnel utilise un pair Java/Kotlin et le pair Python Linux sur des
sockets locaux. Il couvre TLS mutuel, CN/identités, pairing, ping, presse-papiers
et transfert binaire SHA-256 :

```bash
MINT_CONNECT_CROSS_LANGUAGE=1 \
MINT_CONNECT_ROOT="$PWD" \
MINT_CONNECT_PYTHON=/chemin/vers/python-avec-crypto \
PYTHONPATH=/chemin/vers/site-packages \
  android/gradlew -p android testDebugUnitTest --tests com.mintconnect.app.CrossLanguageTest
```

Sans `MINT_CONNECT_CROSS_LANGUAGE=1`, ce test est explicitement ignoré. Les
commandes `lintDebug` et `assembleRelease` sont également disponibles.
