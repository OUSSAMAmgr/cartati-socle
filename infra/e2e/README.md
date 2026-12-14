# Scénarios de bout en bout (environnement commun)

Démonstration des jalons **sans front** : de vrais appels HTTP à travers Nginx (8080) → gateway → A → B → C,
sur la stack Compose commune avec les images des 3 équipes. Dépendances : `bash`, `curl`, `node`, `docker`.

```bash
cd cartati-socle/infra
docker compose up -d --wait                          # socle
for c in equipe-c equipe-b equipe-a; do               # services d'équipe (images locales : DEPLOY_PULL=0)
  DEPLOY_PULL=0 scripts/deploy.sh "$c" latest
done
E2E_ADMIN_PASSWORD='<mot de passe actuel de l admin>' e2e/run-all.sh            # jalon1, reversal, fraude
E2E_ADMIN_PASSWORD='<mot de passe actuel de l admin>' e2e/run-all.sh --faults   # + mode panne et matrice (~15 min de plus)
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

## `fraude.sh` : anti-fraude du switch (lot L11)
Seuils supposés : défauts du switch (10 000,00 MAD, 20 demandes par carte et par minute, 1 h entre deux pays).

| Règle | Vérifié |
|---|---|
| Montant inhabituel | 10 000,01 MAD → 201 `REFUSEE FRAUDE_SUSPECTEE`, journal du switch idem, solde intact ; montant normal ensuite accepté |
| Pays incohérent | carte payée au Maroc puis chez un commerçant français → refus, solde intact ; le refus ne « déplace » pas la carte (paiement au Maroc toujours accepté) |
| Vélocité | 20 paiements autorisés, le 21e refusé ; seuls les autorisés sont débités ; une autre carte n'est pas touchée |
| Données | aucun PAN dans les logs de A, B, C ni dans les clés Redis `cartati:switch:fraud:*` (empreinte HMAC) |

## `faults.sh` : mode panne du switch (lot L11, `run-all.sh --faults`)
Un utilisateur RESILIENCE_TESTER est créé ; les pannes sont toujours levées en fin de script (`trap`). Après chaque panne,
2 s d'attente (les répliques du switch relisent les pannes chaque seconde).

| Panne | Vérifié |
|---|---|
| Accès | MERCHANT et ADMIN : 403 `FORBIDDEN_OPERATION` à l'injection ; ADMIN lit (200) ; SLOW_BANK sans délai ou émetteur inconnu : 400 `MODE_PANNE_INVALIDE` |
| `SLOW_BANK` 1,5 s | 201 `AUTORISEE` en ≥ 1,5 s, débit unique |
| `SLOW_BANK` 8 s | 202 `EN_ATTENTE ISSUER_TIMEOUT` en ≤ 12 s ; la demande n'est jamais partie : reversal → pierre tombale chez C → ANNULEE chez A, journal `ANNULEE ACKNOWLEDGED`, solde et provision intacts |
| `LOST_RESPONSE` | C provisionne mais la réponse se perd : 202 `EN_ATTENTE`, reversal → provision libérée, ANNULEE, solde et provision intacts |
| `DUPLICATE_MESSAGE` | POS : AUTORISEE, débité une fois ; e-commerce : un seul SMS d'OTP, OTP validé, débité une fois ; journal du switch : « même décision rejouée », aucune décision divergente |
| `durationSeconds` | panne listée avec `expiresAt`, plus listée après l'échéance |
| `BANK_DOWN` | 12 refus `BANQUE_INDISPONIBLE`, circuit ouvert (journal du switch), solde intact ; `ALL`/`NONE` puis 10 s : paiements de nouveau AUTORISEE |

Les lots suivants ajoutent leurs scénarios à `run-all.sh` (remboursements, réconciliation), chacun rejoué avec
chaque mode panne au lot L17.

## Démonstration Swagger UI
```bash
docker compose --profile demo up -d swagger-ui     # http://localhost:8080/swagger/
```
Les 4 contrats de `contracts/` (source de vérité, montés en lecture seule), servis par Nginx sur la même
origine que l'API : « Try it out » passe par la gateway sans ouvrir de CORS. Choisir le serveur
`http://localhost:8080`, puis « Authorize » avec un `accessToken` (`POST /api/auth/login`). Parcours de
démonstration : `POST /api/acquirer/payments` (commerçant) puis `GET /api/switch/transactions/{id}` (admin).

## `capture.sh` : capture, annulation, remboursements et relevé (lot L13)
Capture partielle (le reste de la provision est libéré), capture rejouée sans second débit et 409 pour un autre
montant ; remboursements partiels jusqu'au total (REMBOURSEE), rejoués sans second crédit, 422 au-delà ;
annulation d'un paiement autorisé (provision libérée) et 409 sur les transitions interdites. Critère du lot :
6 remboursements de 30,00 MAD lancés en même temps sur 100,00 MAD capturés → exactement 3 acceptés. Relevé du
jour en JSON (totaux, remboursé, net) et en CSV (une ligne par paiement, PAN masqué). Journaux sans PAN complet.

## `reconciliation.sh` : compensation et réconciliation (lot L14)
Trois paiements capturés (dont un remboursé en partie) via A → B → C, puis trois écarts fabriqués dans le journal
du switch (`postgres-switch`, données de test) : une capture inconnue de C, un remboursement retiré, un montant
capturé modifié. La console (ADMIN) produit le fichier de la journée en cours (`POST /api/switch/clearing/files`) ;
le script vérifie le CSV (empreinte SHA-256, lignes, pas de PAN complet), attend la réconciliation de C (annonce
Kafka `clearing.file.ready`, au plus 60 s) et vérifie le critère du lot : `MANQUANT_CHEZ_EMETTEUR`,
`MANQUANT_DANS_FICHIER` et `MONTANT_DIFFERENT` détectés, aucun écart sur le paiement intact, fichier redemandé →
réconciliation rejouée. Rejouable : chaque exécution ajoute son propre fichier (`sequence` + 1).

## `wallet.sh` : portefeuille mobile et anti-rejeu (lot L15)
Prérequis en plus : `token-service` démarré (profil `equipe-b`, clés `TOKEN_*_KEY` dans `.env`). L'émetteur
(jeton de service `issuer-service`) provisionne une carte émise ; le porteur (CLIENT) obtient un token puis des
cryptogrammes ; le QR est encaissé par l'acquéreur (`POST /api/acquirer/payments`, canal WALLET, depuis CFL-82),
comme le fera le terminal du front. Vérifié : provisioning réservé à l'émetteur et idempotent, aucun PAN
complet renvoyé, paiement autorisé et débité une fois, PAN masqué renvoyé à A par le switch, aucun cryptogramme
dans la réponse, double scan rejoué, **même QR pour un autre paiement →
REFUSEE / FRAUDE_SUSPECTEE décidé par le switch (émetteur `TOKEN_SERVICE`), solde inchangé**, QR d'un autre
montant ou plus ancien qu'un QR déjà payé refusé, détokenisation absente de la gateway (404), token suspendu
→ 409 `TOKEN_INACTIF`. Rejouable (nouveaux utilisateurs et carte à chaque passage).

## `front-api.sh` : l'API telle que le front la consomme (lot L17B)
Prérequis : ceux de `wallet.sh`. Durée ~2 à 3 min (dont une attente pour vieillir le jeton du porteur au-delà de
120 s). Vérifié, par Nginx et la gateway comme un navigateur ou l'app mobile :
- **CORS** : preflight de l'app porteur (`http://localhost:8100`) et de la boutique (`http://localhost:4200`)
  acceptés, origine inconnue → 403 ; `X-Trace-Id` (32 hexadécimaux) présent et exposé au navigateur.
- **Boutique par session de paiement** : clé publiable `pk_…` du commerçant, session ouverte sans aucun JWT
  (`no-store`), clé inconnue → 401 `CLE_MARCHAND_INVALIDE`, session illisible sans `X-Checkout-Token`, montant
  envoyé par le client ignoré (celui de la session), double clic sur « Payer » → même paiement rejoué, OTP saisi
  sur la page, statut final relu par la session, **un seul débit**.
- **Espace commerçant** : liste filtrée par statut et montant minimal, historique
  `EN_ATTENTE, EN_ATTENTE:OTP_REQUIRED, AUTORISEE`, liste fermée au porteur.
- **Console du switch** : recherche par `transactionId`, par commerçant et statut, fermée au commerçant ;
  circuit vers BANK_C `CLOSED`.
- **App porteur** : opérations du compte (commerçant, statut, montant), ajout de la carte au portefeuille
  (idempotent, sans PAN), paiement par QR via A, **PAN complet refusé avec un jeton de plus de 120 s
  (`REAUTHENTIFICATION_REQUISE`), accepté juste après la saisie du mot de passe (`no-store`)**, refusé au back-office.

## `matrix.sh` : chaque opération sous chaque mode panne (lot L17, `run-all.sh --faults`)
Matrice 5 pannes × 5 opérations : SLOW_BANK 1,5 s, DUPLICATE_MESSAGE, SLOW_BANK 8 s, LOST_RESPONSE, BANK_DOWN ×
autorisation POS, OTP e-commerce, capture, annulation, remboursement. La panne n'est active que pendant
l'opération ; après chaque opération, le solde du porteur (disponible ET provision) doit être EXACTEMENT celui
qu'impose l'état final du paiement. Comportements vérifiés :

| Opération | Panne laissant passer la décision (SLOW 1,5 s, DUPLICATE) | Décision perdue (SLOW 8 s, LOST_RESPONSE, BANK_DOWN) |
|---|---|---|
| Autorisation POS | 201 AUTORISEE, un débit | 202 EN_ATTENTE puis ANNULEE (reversal) ; BANK_DOWN : 201 REFUSEE BANQUE_INDISPONIBLE |
| OTP | 200 AUTORISEE, un débit | EN_ATTENTE puis ANNULEE (reversal), le nouvel envoi du code ne débite pas ; BANK_DOWN : REFUSEE |
| Capture | 200 CAPTUREE | 503, paiement inchangé ; même capture rejouée → CAPTUREE, provision consommée une fois |
| Annulation | 200 ANNULEE | 503, paiement inchangé ; rejouée → ANNULEE, provision libérée une fois |
| Remboursement | 201, crédit unique | 503 ; même `refundId` rejoué → 201, crédit unique (LOST_RESPONSE : C avait crédité, rejeu sans 2e crédit) |

Fin : invariants I1 à I3 du ledger de l'émetteur (`infra/k6/check-ledger.sh`) et aucun PAN complet dans les
journaux. Durée ~6 à 10 min (attentes de reversal et de refermeture du circuit).
