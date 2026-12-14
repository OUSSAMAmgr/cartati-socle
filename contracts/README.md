# Contrats d'API CARTATI (source de vérité unique)

Les contrats OpenAPI 3 des trois équipes et du socle vivent ici, et seulement ici :

| Fichier | Propriétaire | Appelé par | Préfixe |
|---|---|---|---|
| `user.yaml` | Socle | tous les fronts (connexion, mot de passe), back-office, services (jeton de service) | `/api/auth`, `/api/users` |
| `acquirer.yaml` | Équipe A | front (boutique via sessions de paiement, terminal, espace commerçant) | `/api/acquirer` |
| `switch.yaml` | Équipe B | Équipe A et C (JWT de service), console du switch (journal, pannes, circuits) | `/api/switch` |
| `token.yaml` | Équipe B | Équipe C (provisioning), app porteur, switch (détokenisation) | `/api/token` |
| `issuer.yaml` | Équipe C | Équipe B (JWT de service), app porteur (comptes, cartes, opérations, portefeuille, boîte SMS), back-office (porteurs, émission, écarts) | `/api/issuer` |
| `events.yaml` | Équipes B et C | B, C, A (Kafka) | topics `payment.reversal`, `payment.status`, `clearing.file.ready` |

Parcours d'une autorisation : front → `POST /api/acquirer/payments` → `POST /api/switch/authorizations`
→ `POST /api/issuer/authorizations` (puis `/otp/verify` pour un paiement en ligne).

## Règles portées par tous les contrats
- **Montants** : `integer` / `int64` en centimes (schéma `Amount`). Jamais `number`. `12.5` → 400.
- **`transactionId`** : UUID généré par A, dans le corps et dans `X-Transaction-Id`, inchangé jusqu'à C.
- **Idempotence** : `Idempotency-Key` (= `transactionId`, ou `refundId` pour un remboursement) ; doublon →
  même réponse + `Idempotent-Replayed: true` ; même clé, corps différent → 409 `IDEMPOTENCY_CONFLICT`.
- **Statuts** (`TransactionStatus`) et **codes de refus** (`RefusalCode`) : mêmes valeurs que `cartati-commons`.
  Un refus métier est un 200/201 avec `status: REFUSEE`, pas une erreur HTTP.
  `EN_ATTENTE` est précisé par `pendingReason` : `OTP_REQUIRED` ou `ISSUER_TIMEOUT`.
- **Dates** : `date-time` ISO 8601 UTC. **Erreurs** : `application/problem+json` avec `code` stable.
- **Budget de timeouts** (extension `x-timeout-ms` sur chaque opération) :
  Front→A **15 s** · A→B **10 s** · B→C **5 s** · switch→token-service **1 s**.
  Un timeout B→C déclenche un reversal (`POST /api/issuer/reversals` ou Kafka `payment.reversal`), jamais
  un second débit ; la transaction reste EN_ATTENTE, jamais AUTORISEE par défaut.
- **Événements Kafka** (`events.yaml`) : chaque topic est une pseudo-opération `POST /events/<topic>` dont le
  corps est la valeur du message (mêmes outils : lint, openapi-diff, validation dans les tests). Clé =
  `transactionId`, en-têtes `eventId`/`eventType`/`X-Transaction-Id`, outbox + `acks=all`, consommateurs
  idempotents, `<topic>.DLT`. Seul `clearing.file.ready` a pour clé le `fileId` (un fichier, pas une transaction).
- **Compensation** : la journée `D` couvre `[D-1 23:00Z, D 23:00Z)` ; captures et remboursements horodatés par
  l'émetteur (qui fait foi), donc rapprochés sur les mêmes instants des deux côtés.

## Types communs
Le bloc `# ---- Types communs` (Amount, Currency, TransactionId, TransactionStatus, RefusalCode,
PendingReason, Channel, MaskedPan, Pan, CardData, Problem) est **identique** dans les 5 contrats de paiement, pour que
chaque contrat reste autonome (génération de clients, validation). Le modifier dans les 5, même commit
(`user.yaml` ne porte pas de paiement : il n'a que `Problem`, hors de ce contrôle) :
```bash
contracts/check-common.sh          # échoue si un contrat diverge
```

## Vérification (depuis la racine du socle)
```bash
npx @redocly/cli@1 lint contracts/*.yaml   # configuration : redocly.yaml
contracts/check-common.sh
```

## Versions et changements
- Contrats définis ensemble au Sprint 0, validés par l'encadrant avant toute ligne de code.
- Toute modification = Pull Request sur ce dépôt, approuvée par les équipes concernées ; `info.version`
  suit le semver (ajout compatible → mineure, changement cassant → majeure, refusé par `openapi-diff` en CI).
- Chaque version validée est taguée `contracts-vX.Y.Z` (actuelle : **contracts-v2.0.0**).
- Les équipes épinglent ce tag : `scripts/fetch-contracts.sh` (dépôts A, B, C) copie les specs du tag dans
  `target/contracts/` (non versionné), d'où partent les tests de contrat et la génération des clients du front.

## Historique
- **contracts-v2.0.0** (CFL-88) : le rôle `TEACHER` devient `RESILIENCE_TESTER` (testeur de résilience, seul
  rôle qui injecte ou lève le mode panne du switch). `user.yaml` 2.0.0 : valeur retirée de l'enum `Role`
  (**cassant** : un client qui envoie `TEACHER` est refusé). `switch.yaml` 1.5.1 : rôles des descriptions mis à
  jour, aucun schéma modifié. Les comptes existants sont renommés par la migration V3 de user-service.
- **contracts-v1.6.0** (L17B) : contrats complets pour le front (clients générés, aucun appel écrit à la main).
  Nouveau `user.yaml` 1.0.0 (connexion, refresh, déconnexion, changement de mot de passe, jeton de service,
  utilisateurs, JWKS). Émetteur 1.5.0 : API porteur déjà implémentée et désormais décrite (porteurs, comptes,
  ledger, dépôts, KYC, cartes classiques, prépayées et virtuelles, recharges, clôture, opposition, plafonds),
  plus `GET /accounts/{id}/operations`, `POST /cards/{id}/wallet`, `POST /cards/{id}/reveal`. Acquéreur 1.4.0 :
  sessions de paiement de la boutique (`/checkout/sessions`, clé publiable `X-Merchant-Key`, jeton
  `X-Checkout-Token`), filtres de montant de la liste, `statusHistory`, `Merchant.publishableKey`, canal WALLET.
  Switch 1.5.0 : filtres `transactionId` et `merchantId` du journal, `GET /admin/circuits`. Ajouts seulement.
- **contracts-v1.5.0** (L15) : token-service (`token.yaml` 1.1.0). `ProvisioningRequest.userId` facultatif
  (claim `sub` du porteur, qui liste et utilise ainsi ses tokens) ; appelants précisés (provisioning par
  `issuer-service`, détokenisation par `switch-service` seulement, absente de la gateway) ; suppression
  idempotente ; détokenisation idempotente pour un même `transactionId`. Ajouts seulement (mineure).
- **contracts-v1.4.0** (L14) : compensation et réconciliation. Switch : `POST|GET /api/switch/clearing/files`,
  `GET /api/switch/clearing/files/{fileId}` et `/content` (CSV `H`/`D`/`T`, empreinte SHA-256, journée de
  compensation coupée à 23h00 UTC). Événements : topic `clearing.file.ready` (`ClearingFileReady`, clé `fileId`).
  Émetteur : `GET|POST /api/issuer/reconciliations`, `GET /api/issuer/reconciliations/{id}` (écarts
  `MANQUANT_CHEZ_EMETTEUR`, `MANQUANT_DANS_FICHIER`, `MONTANT_DIFFERENT`). Ajouts seulement (mineure).
- **contracts-v1.3.0** (L13) : cycle de vie après l'autorisation. Switch : 503 `BANQUE_INDISPONIBLE` sur
  l'annulation (émetteur injoignable), idempotence de la capture (même montant rejoué, autre montant 409) et
  des remboursements (le `refundedTotal` de l'émetteur fait foi). Acquéreur : issues de l'annulation, de la
  capture et des remboursements, 403 sur la liste des remboursements, définition du relevé journalier
  (statuts à zéro, remboursements du jour, CSV). Émetteur : ledger de la capture, carte devenue inutilisable
  toujours capturable, compte crédité d'un remboursement (virtuelle, prépayée close).
- **contracts-v1.2.0** (L10) : nouveau contrat `events.yaml` (topics `payment.reversal` et `payment.status`,
  messages `PaymentReversalRequested` et `PaymentStatusChanged`). Émetteur : `NOTHING_TO_RELEASE` couvre aussi
  une transaction qui attendait un OTP, `TOMBSTONED` répond `ANNULEE`, accusé Kafka identique pour les voies HTTP
  et Kafka du reversal.
- **contracts-v1.1.0** (L08) : `MerchantRequest.userId` / `Merchant.userId` deviennent des UUID (claim `sub`
  des JWT ; changement de type accepté en mineure, aucun client ne l'utilisait encore). Acquéreur : issues du
  paiement précisées (switch injoignable, BIN inconnu, doublon en vol), OTP avec 403 et 503, rôles du statut.
  Switch : traduction des issues de l'émetteur (dont 404 `CARTE_INCONNUE` → `FRAUDE_SUSPECTEE`). Émetteur :
  code de la pierre tombale (`BANQUE_INDISPONIBLE`), données de carte fausses (`FRAUDE_SUSPECTEE`), 400 en-tête
  ≠ corps, renvois d'OTP sans essai rendu.
- **contracts-v1.0.0** (L02) : version initiale des 4 contrats.
