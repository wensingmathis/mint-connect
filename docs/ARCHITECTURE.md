# Architecture Mint Connect

## Principes

- Aucun compte, serveur cloud ou service externe.
- Découverte UDP sur le réseau local et transport TCP chiffré.
- Identité et clé privée propres à chaque installation.
- TLS avec authentification mutuelle ; trust-on-first-use puis pinning du certificat après association.
- Seuls les paquets d'identité et d'association sont acceptés avant validation utilisateur.
- Les fonctions desktop sont des adaptateurs optionnels, jamais des dépendances KDE.

## Composants

```text
Android Kotlin                 Linux Mint Python/GTK 3
<application>                  <application>
       |                              |
       +------ UDP discovery --------+
       |                              |
       +------ TCP + TLS mutuel ------+
                      |
              Paquets JSON / fichiers
```

Le profil initial est **Mint Connect 1**. Il reuse les concepts des paquets KDE Connect (identité, association, presse-papiers, notifications, multimédia, entrée distante), mais utilise des types `mintconnect.*` et une connexion TLS dès l'acceptation TCP. Il n'est donc pas compatible filaire avec KDE Connect/GSConnect dans cette version.

## Organisation Linux

- `protocol.py` : codec JSON, validation et limitation des paquets.
- `crypto.py` : identité X.509, empreintes et code de vérification.
- `transport.py` : TLS mutuel, pinning et flux de paquets.
- `discovery.py` : annonce et écoute UDP.
- `store.py` : registry local des appareils et permissions.
- `manager.py` : cycle de vie des connexions et dispatch des plugins.
- `desktop.py` : presse-papiers, notifications, MPRIS, entrée et volume.
- `gui.py` : interface GTK 3 native pour Cinnamon.

## Organisation Android

- `MainActivity` : interface native et association.
- `ConnectService` : découverte, connexions et reconnexion.
- `IdentityManager` : génération et stockage privé de l'identité.
- `TlsTransport` : TLS mutuel et pinning.
- `NotificationRelayService` : permission Notification Listener Android.
- Les fichiers sont choisis avec SAF ; aucune permission de stockage large n'est demandée.

## Sécurité des fichiers

Les fichiers voyagent dans le flux TLS déjà authentifié. Le nom est réduit à un basename, les chemins de traversal sont refusés, la taille est limitée et les fichiers reçus sont écrits dans un dossier de téléchargements avec un nom non écrasant. Chaque transfert possède un identifiant, une taille et un SHA-256.
