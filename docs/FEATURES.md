# Bilan des fonctionnalités — version 0.1.1

## Opérationnel et testé localement

| Fonction | Niveau de preuve |
|---|---|
| Profil `mintconnect.*`, paquets JSON et validation | tests Python et Kotlin |
| Découverte UDP locale | test loopback Python |
| TCP/TLS 1.2+, certificats mutuels, CN et pinning SHA-256 | tests Python et test croisé Java/Kotlin |
| Association avec confirmation des deux côtés | tests Linux et échange croisé ; interfaces physiquement non testées |
| Refus des fonctions avant association | tests Linux |
| Transferts de fichiers multiples, payload TLS, SHA-256 et progression | tests Linux et test croisé Python ↔ Kotlin |
| Reconnexion après perte de canal | test Linux ; backoff après échec implémenté des deux côtés |
| Autorisations globales et par appareil | tests de registre et de dispatch Linux/Android |
| Interface GTK 3 / Cinnamon | smoke test X11 et capture visuelle |
| DEB et APK de développement | construction, inspection et signature vérifiées |

## Implémenté mais non validé sur matériel réel

Ces fonctions ont du code et des tests d’adaptateur ou de compilation, mais ne
sont pas déclarées opérationnelles sur un téléphone ou un lecteur réel :

- notifications Android via Notification Listener et affichage Linux ;
- presse-papiers GTK et Android dans les deux sens ;
- contrôle d’un lecteur MPRIS réellement lancé et affichage du titre ;
- pavé tactile, clavier `xdotool` et volume `pactl` sur le bureau ;
- SAF Android, sonnerie/vibration et volume Android ;
- installation des deux paquets sur leurs systèmes cibles ;
- reconnexion après un vrai changement Wi-Fi.

## Hors périmètre de cette version

- Compatibilité filaire avec KDE Connect/GSConnect : le profil est volontairement
  indépendant (`mintconnect.*`).
- Compte utilisateur, cloud, telemetry ou serveur central.
- Exécution de commandes shell arbitraires depuis le réseau.
- Signature de release publique : seule l’APK debug signée localement est fournie.

## Travail restant prioritaire

1. Tester sur un téléphone Android et sur le PC sur le même Wi-Fi, avec les
   permissions Notification Listener et SAF.
2. Exécuter `sudo apt install ./dist/mint-connect.deb` avec authentification.
3. Tester un lecteur MPRIS réel, les notifications desktop et le pavé tactile.
4. Produire une APK release signée avec une clé hors du dépôt.
5. Obtenir l’accord explicite avant de rendre le dépôt GitHub public.
6. Migrer l’appindicator vers l’API GLib recommandée et internationaliser les
   chaînes Android restantes (avertissements lint non bloquants).
