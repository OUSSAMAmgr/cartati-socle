# Contrats d'API CARTATI (source de vérité unique)

Les contrats OpenAPI 3 des trois équipes vivent ici, et seulement ici :

| Fichier | Propriétaire | Consommateurs |
|---|---|---|
| `acquirer.yaml` | Équipe A | frontend |
| `switch.yaml` | Équipe B | Équipe A, frontend (console) |
| `token.yaml` | Équipe B | Équipe B (switch), frontend (portefeuille) |
| `issuer.yaml` | Équipe C | Équipe B, frontend (app porteur) |

Règles :
- Contrats définis ensemble au Sprint 0, validés par l'encadrant avant toute ligne de code.
- Toute modification = Pull Request sur ce dépôt, approuvée par les équipes concernées.
- Chaque version validée est taguée `contracts-vX.Y.Z`. Les équipes épinglent ce tag (`scripts/fetch-contracts.sh`).

Contenu rempli au lot L02.
