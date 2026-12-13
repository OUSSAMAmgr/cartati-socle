# Tests de charge (k6) · L17

Paiements POS de bout en bout (Nginx → gateway → acquéreur A → switch B → émetteur C), en montée progressive
jusqu'à `K6_RATE` autorisations par seconde (300 par défaut), puis contrôle en base du « 0 double débit ».

| Fichier | Rôle |
|---|---|
| `authorization.js` | scénario k6 : préparation (commerçants, porteurs, comptes, cartes), charge, seuils |
| `lib.js` | préparation des données par l'API publique (rejeu sur 429 / 5xx) |
| `run.sh` | k6 en conteneur (`grafana/k6`, rien à installer) sur le réseau de Nginx, puis `check-ledger.sh` |
| `check-ledger.sh` | requêtes d'invariant sur les bases de A et C (voir ci-dessous) |

## Lancer

```bash
# Stack commune démarrée avec les 3 équipes (infra/README.md). Mot de passe ACTUEL de l'administrateur :
ADMIN_PASSWORD='...' infra/k6/run.sh                          # profil complet : 300/s, ~5 min
ADMIN_PASSWORD='...' K6_RATE=50 K6_HOLD=1m infra/k6/run.sh    # profil réduit (poste de développement)
k6 run -e ADMIN_PASSWORD='...' infra/k6/authorization.js      # k6 installé : sans le contrôle du ledger
infra/k6/check-ledger.sh <RUN_ID>                             # contrôle seul, RUN_ID affiché par le test
```

Deux répliques par service : `docker compose --profile equipe-a --profile equipe-b --profile equipe-c up -d
--no-build --scale acquirer-service=2 --scale switch-service=2 --scale issuer-service=2` (Eureka répartit).

Variables : voir l'en-tête de `authorization.js` (`K6_RATE`, `K6_RAMP`, `K6_HOLD`, `K6_AMOUNT`, `K6_DUP_RATIO`,
`K6_MERCHANTS`, `K6_HOLDERS`, `K6_CARDS`, `K6_P95`) et de `run.sh` (`K6_IMAGE`, `K6_NETWORK`, `K6_SETTLE`).
Résultats : `infra/k6/results/<date>-<RUN_ID>.{log,json}` (ignorés par Git).

## Ce que le test mesure

- **Seuils k6** : p95 des autorisations < 500 ms, ≥ 99 % de paiements `AUTORISEE`, < 1 % d'échecs HTTP,
  0 incohérence sur les doublons.
- **Doublons sous charge** : 5 % des paiements sont envoyés deux fois **en même temps** avec le même
  `transactionId` (double clic, retry réseau). Le perdant relit le paiement du gagnant (201 rejoué ou 202).
- **Données réalistes** : plusieurs commerçants (la gateway limite chaque utilisateur à 100 req/s), 20 porteurs
  (pas une seule ligne `accounts` chaude), `K6_RATE × 4` cartes en tourniquet (15 paiements par carte et par
  minute : l'anti-fraude du switch refuse au-delà de 20).

## Invariants (`check-ledger.sh`)

| | Contrôle | Base |
|---|---|---|
| I1 | aucun mouvement en double (même opération, même type) | C, tous les comptes |
| I2 | provision = Σ HOLD − Σ RELEASE − Σ CAPTURE | C, tous les comptes |
| I3 | disponible + provision = Σ crédits − Σ CAPTURE − Σ TRANSFER_OUT | C, tous les comptes |
| I4 | une autorisation AUTORISEE a une seule provision non libérée, une autre n'en garde aucune | C, test |
| I5 | même ensemble de transactions AUTORISEE chez A et chez C | A ↔ C, test |
| I6 | aucune autorisation chez C sans paiement chez A | A ↔ C, test |
| I7 | plus aucun paiement EN_ATTENTE chez A (reversal ou récupération terminés) | A, test |

`run.sh` attend jusqu'à `K6_SETTLE` secondes (120) que les EN_ATTENTE se résolvent avant le contrôle final.

## Machine de développement

Le profil complet (300/s, 2 répliques) vise une machine d'au moins 8 vCPU et 16 Go pour Docker. Sur un poste
à 4 vCPU et 4 Go de VM Docker, la stack complète swappe : arrêter ce qui n'est pas sur le chemin d'une
autorisation pendant la mesure (`docker compose --profile equipe-b stop grafana jaeger token-service`) et
utiliser le profil réduit. Les résultats mesurés sont consignés dans `docs/plan/lots/L17-charge-robustesse.md`.
