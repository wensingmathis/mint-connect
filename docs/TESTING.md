# Matrice de tests — résultat du 1er janvier 2027 (UTC)

Environnement : Linux Mint 27, Python 3.14 avec cryptography/pyOpenSSL dans un
venv de test, OpenJDK 17, Android SDK 35, Gradle 8.11.1. Les résultats ci-dessous
distinguent les tests exécutés des validations matériel encore nécessaires.

## Exécuté avec succès

| Scénario | Preuve obtenue |
|---|---|
| Codec JSON, validation, Unicode, payload et traversal | tests Python et tests unitaires Kotlin |
| Découverte UDP locale et rejet des identifiants invalides | test Python UDP sur loopback |
| TLS mutuel, TOFU et refus d'un certificat renouvelé après pinning | tests Python avec sockets TLS réels |
| Association avec double confirmation et réponse précoce conservée | tests d'intégration Linux |
| Refus des plugins avant association et permissions par appareil | tests Linux ; persistance Android testée |
| Presse-papiers, notifications, batterie, média, volume, entrée et commandes | adaptateurs factices dans les tests Linux ; pas un test des services desktop réels |
| Fichiers multiples, aller-retour, SHA-256 et nom invalide sans désynchronisation | tests Linux et test croisé Python ↔ Kotlin |
| Reconnexion après perte de canal | test d'intégration Linux |
| Interopérabilité du transport Python ↔ Java/Kotlin | `CrossLanguageTest`, `skipped=0`, TLS + identité + pairing + ping + clipboard + fichier |
| Interface GTK | smoke test X11, capture `resources/gui-smoke.png`, aucun `Gtk-CRITICAL` après correction de l'appindicator |
| DEB | construction, inspection `dpkg-deb`, extraction isolée et smoke test headless |
| APK | `test`, `assembleDebug`, `assembleRelease`, `lintDebug`, `aapt`, signature APK v2 avec `apksigner` |

Commandes principales :

```bash
PYTHONPATH=linux /chemin/vers/python-avec-crypto -m pytest -q linux/tests
cd android && ./gradlew test assembleDebug lintDebug assembleRelease
```

Le test croisé est optionnel et activé avec `MINT_CONNECT_CROSS_LANGUAGE=1` ;
voir [BUILD.md](BUILD.md). Il ne remplace pas le test de l'application Android
sur le système Android.

## Non exécuté / encore requis

- Installation réelle avec `sudo apt install ./dist/mint-connect.deb` : le sudo
  de cette session demande une authentification interactive. L'extraction isolée
  ne prouve pas l'installation système.
- Installation de `MintConnect.apk` sur un téléphone : aucun appareil `adb` n'est
  connecté. La signature et la structure sont vérifiées, pas l'exécution Android.
- Découverte et association entre un vrai téléphone et le PC sur le même Wi-Fi.
- Notification Listener Android, SAF Android, sonnerie/vibration, volume Android,
  presse-papiers Android et pavé tactile sur appareil physique.
- Contrôle d'un lecteur MPRIS réellement lancé, notification libnotify réelle et
  installation du DEB avec ses dépendances via apt.
- Reconnexion après un changement Wi-Fi réel et test d'un attaquant avec une
  identité falsifiée sur le réseau.

Une case non exécutée ne doit pas être présentée comme validée.
