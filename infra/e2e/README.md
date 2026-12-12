# Scénarios de bout en bout (environnement commun)

Démonstration des jalons **sans front** : de vrais appels HTTP à travers Nginx (8080) → gateway → A → B → C,
sur la stack Compose commune avec les images des 3 équipes. Dépendances : `bash`, `curl`, `node`, `docker`.

```bash
cd cartati-socle/infra
docker compose up -d --wait                          # socle
for c in equipe-c equipe-b equipe-a; do               # services d'équipe (images locales : DEPLOY_PULL=0)
  DEPLOY_PULL=0 scripts/deploy.sh "$c" latest
done
E2E_ADMIN_PASSWORD='<mot de passe actuel de l admin>' e2e/run-all.sh
```

| Variable | Défaut | Rôle |
|---|---|---|
| `E2E_BASE_URL` | `http://127.0.0.1:8080` | Point d'entrée (Nginx) |
| `E2E_ADMIN_PHONE` | `ADMIN_PHONE` de `infra/.env`, sinon `0600000000` | Compte administrateur |
| `E2E_ADMIN_PASSWORD` | `ADMIN_PASSWORD` de `infra/.env` | Mot de passe **actuel** (après le changement obligatoire du premier login) |
| `E2E_SKIP_OUTAGE` | `0` | `1` : ne pas arrêter issuer-service (scénario `BANQUE_INDISPONIBLE`, ~1 min) |

Code retour 0 si tout est vert, 1 si un contrôle échoue (liste des écarts en fin de sortie), 2 si la
préparation échoue (stack absente, admin refusé...).

## `jalon1.sh` : premier paiement A → C (lot L09)
Préparation (données neuves à chaque exécution, aucun nettoyage nécessaire) : un utilisateur MERCHANT et son
commerçant chez A, un utilisateur CLIENT, son porteur et son compte crédité de 1 000,00 MAD chez C, 4 cartes
classiques. Les PAN et CVV ne sont connus qu'en mémoire du script (réponse d'émission, `no-store`).

| Scénario | Vérifié |
|---|---|
| Préchauffage | GET répétés sur chaque service et paiements « sonde » sur une carte inconnue : une JVM froide ne doit pas transformer un POST en 504 |
| Accepté (POS) | 201 `AUTORISEE`, code d'autorisation, PAN masqué, solde débité **une fois**, statut relu chez A, même `transactionId` dans le journal du switch |
| Doublon | même requête : même statut, même corps, `Idempotent-Replayed: true`, aucun second débit ; même id pour une autre demande : 409 `IDEMPOTENCY_CONFLICT` |
| Refus | `SOLDE_INSUFFISANT` (solde inchangé), `CARTE_BLOQUEE` (opposition temporaire), `CARTE_EXPIREE` (expiration reculée en base, donnée de test), `PLAFOND_DEPASSE` (plafond jour 50,00), `FRAUDE_SUSPECTEE` (CVV faux) |
| OTP (ECOMMERCE) | `EN_ATTENTE OTP_REQUIRED` sans provision, SMS dans la boîte du porteur, bon code → `AUTORISEE` et débit ; 3 mauvais codes → `OTP_INVALIDE`, le bon code ensuite ne change rien |
| Entrées | BIN inconnu → 422 `BIN_INCONNU`, Luhn faux → 422 `CARTE_INVALIDE`, montant `12.5` → 400, `Idempotency-Key` ≠ `transactionId` → 400, sans jeton → 401 |
| `BANQUE_INDISPONIBLE` | issuer-service arrêté → refus immédiat ; relancé → paiements de nouveau autorisés (≤ 90 s) |
| Journaux | aucun PAN complet dans les logs de Nginx, de la gateway, de A, B et C |

## `reversal.sh` : timeout et reversal automatique (lot L10)
Fonctions de paiement et préparation partagées avec `jalon1.sh` (`lib.sh`, `prepare_world`).

| Étape | Vérifié |
|---|---|
| Panne | `docker compose pause issuer-service` (et `autoheal`, qui redémarrerait aussitôt le conteneur figé, donc annulerait la panne) pendant un paiement POS : 202 `EN_ATTENTE ISSUER_TIMEOUT` en moins de 12 s, pas de code d'autorisation ; journal du switch `EN_ATTENTE`, `reversalStatus: PENDING` |
| Reprise | issuer-service relancé : la demande retardée et le reversal (Kafka) lui parviennent dans un ordre quelconque (verrou du `transactionId`) ; le paiement passe ANNULEE chez A (≤ `E2E_REVERSAL_WAIT`, 90 s), journal du switch `ANNULEE ACKNOWLEDGED` |
| Argent | disponible et provision du compte identiques à avant le paiement |
| Doublon | même requête après coup : première réponse rejouée (202), statut ANNULEE, aucun débit |
| Normal | nouveau paiement AUTORISEE, débit unique ; aucun PAN complet dans les logs de A, B, C |

Les lots suivants ajoutent leurs scénarios à `run-all.sh` (mode panne, remboursements, réconciliation),
chacun rejoué avec chaque mode panne au lot L17.

## Démonstration Swagger UI
```bash
docker compose --profile demo up -d swagger-ui     # http://localhost:8080/swagger/
```
Les 4 contrats de `contracts/` (source de vérité, montés en lecture seule), servis par Nginx sur la même
origine que l'API : « Try it out » passe par la gateway sans ouvrir de CORS. Choisir le serveur
`http://localhost:8080`, puis « Authorize » avec un `accessToken` (`POST /api/auth/login`). Parcours de
démonstration : `POST /api/acquirer/payments` (commerçant) puis `GET /api/switch/transactions/{id}` (admin).
