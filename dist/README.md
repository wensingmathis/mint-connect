# Artefacts de build

Les binaires sont générés localement et ne sont pas versionnés dans Git :

- `mint-connect.deb` : paquet Debian/Ubuntu/Mint, architecture all.
- `MintConnect.apk` : APK de développement signée avec la clé de debug.

Commandes :

```bash
./scripts/build-all.sh
sudo apt install ./dist/mint-connect.deb
adb install -r ./dist/MintConnect.apk
```

Les artefacts ne constituent pas une publication GitHub ni une signature de
release. Voir [../docs/BUILD.md](../docs/BUILD.md).
