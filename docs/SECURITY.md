# Sécurité et confidentialité

- Communication exclusivement sur le réseau local ; aucune telemetry et aucun endpoint distant.
- TLS 1.2+ avec certificats mutuels.
- TOFU uniquement pour découvrir l'identité initiale ; association explicite requise avant les fonctions.
- Après association, pinning de l'empreinte SHA-256 du certificat à chaque connexion.
- Registre local en mode `0600`, clé privée dans le stockage interne Android ou le profil utilisateur Linux.
- Validation des identifiants, noms, tailles, types et destinations.
- Refus des paquets fonctionnels non associés et des transferts vers des chemins arbitraires.
- Les permissions Android de notifications et d'entrée distante restent désactivables.
- Le certificat client est obligatoire côté serveur Linux (`VERIFY_FAIL_IF_NO_PEER_CERT`) et Android (`needClientAuth`).
- Le trust manager Android personnalisé vérifie la signature auto-signée, le CN et le pinning ; son avertissement lint est intentionnel et couvert par les tests croisés.
- Une erreur d'envoi ou de réception d'un payload ferme la session pour éviter de lire des octets de fichier comme un nouvel en-tête.
- Le demandeur confirme aussi visuellement le code ; une réponse précoce est conservée sans association.

## Menaces restantes

Le réseau local peut encore être utilisé pour des tentatives de déni de service. Les limites de paquets, les timeouts et les files de connexion sont donc nécessaires. Le pinning ne remplace pas une validation utilisateur lors du premier contact. Les adaptateurs de commandes et d'entrée distante doivent rester désactivés par défaut lorsque ce n'est pas nécessaire.
