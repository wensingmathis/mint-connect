# Protocole Mint Connect 1

## Transport

1. Chaque installation génère un identifiant alphanumérique de 32 caractères et une paire RSA 2048 auto-signée dont le CN est cet identifiant.
2. L'annonce UDP est envoyée au port 1716 avec `type=mintconnect.identity`, `deviceId`, `protocolVersion`, `tcpPort`, `deviceName` et `deviceType`.
3. Le transport TCP utilise TLS 1.2 ou supérieur dès la connexion, avec certificats des deux côtés.
4. Avant association, le trust manager accepte TOFU mais aucun paquet fonctionnel n'est exécuté. Après association, l'empreinte SHA-256 du certificat du pair doit correspondre exactement au registre local.
5. Les paquets sont des objets JSON UTF-8 terminés par `\n`. La taille d'un en-tête est limitée à 1 Mio. Les champs sont `id`, `type`, `body` et éventuellement `payloadSize`.

## Association

`mintconnect.pair` avec `pair=true` et `timestamp` demande l'association. Le destinataire affiche le nom, le type et un code de vérification de 8 caractères calculés avec les deux clés publiques et le timestamp. L'utilisateur doit valider des deux côtés : le destinataire accepte la demande, puis le demandeur confirme visuellement le code dans sa propre interface. La réponse d'acceptation contient `pair=true`, le même `timestamp` et `response=true` ; elle ne redevient pas une nouvelle demande. Le demandeur renvoie ensuite `confirmed=true` après sa validation visuelle. Si la réponse arrive avant cette confirmation, elle est conservée sans associer le pair ; le destinataire ne marque l'association qu'à réception de la confirmation finale. Le refus ou l'expiration renvoie `pair=false`. L'annulation d'association utilise `pair=false`.

## Paquets fonctionnels

Les types sont préfixés par `mintconnect.` :

- `ping`, `battery`, `clipboard`, `notification` ;
- `media` et `media.request` ;
- `remote` pour la souris et le clavier ;
- `file` pour les métadonnées et le payload binaire suivant sur le même flux TLS ;
- `find_phone`, `volume`, `command` et `command.result`.

Les champs sont validés avant exécution. Le CN du certificat doit correspondre à `deviceId`. Les autorisations globales et les autorisations désactivées par appareil sont vérifiées avant chaque plugin. Les commandes shell ne sont pas exécutées arbitrairement : seules les commandes explicitement configurées par l'utilisateur sont autorisées. Les transferts refusent les noms contenant `/`, `\\`, `..` ou des caractères de contrôle.

## Reconnexion

Les appareils associés sont persistés avec leur empreinte. La découverte périodique et les tentatives de reconnexion avec backoff restaurent la session après une coupure réseau, sans redemander l'association si le certificat est inchangé.
