# Commandes personnalisées

Les commandes sont désactivées par défaut. Pour les autoriser, créer
`~/.config/mint-connect/commands.json` avec un objet dont les clés sont des
identifiants stables et les valeurs des commandes choisies par l'utilisateur :

```json
{
  "documentation": "xdg-open https://example.org",
  "mute-test": "pactl set-sink-mute @DEFAULT_SINK@ toggle"
}
```

Puis activer **Autoriser les commandes configurées** dans les paramètres Linux
et **Commandes configurées (opt-in)** dans les paramètres Android.
Le téléphone ne peut envoyer que l'identifiant d'une entrée de ce fichier ;
il ne fournit pas de shell arbitraire. Les commandes sont exécutées avec les
privilèges de l'utilisateur/session, jamais avec root. Éviter les commandes
destructrices et limiter leur durée (30 secondes dans l'adaptateur).
