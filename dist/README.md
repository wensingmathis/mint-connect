# Artefacts de build

Les deux fichiers sont inclus dans ce dépôt pour faciliter les tests :

- `mint-connect.deb` : paquet Debian/Ubuntu/Mint, architecture all ;
- `MintConnect.apk` : APK Android de développement signée avec la clé de debug
  locale (pas une signature de release publique).

Commandes :

```bash
sudo apt install ./dist/mint-connect.deb
adb install -r ./dist/MintConnect.apk
```

Pour reconstruire les artefacts :

```bash
./scripts/build-all.sh
```

Les tests sur téléphone physique et l’installation sudo restent à exécuter sur
une machine avec authentification. Voir [../docs/TESTING.md](../docs/TESTING.md)
et [../docs/BUILD.md](../docs/BUILD.md).
