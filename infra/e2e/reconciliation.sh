#!/usr/bin/env bash
# L14 : compensation (B) et réconciliation (C) de bout en bout, sur l'environnement commun.
# Des paiements capturés et remboursés via A → B → C, puis trois écarts fabriqués dans le journal du switch
# (base postgres-switch, données de test uniquement) :
#   - une capture inconnue de l'émetteur          → MANQUANT_CHEZ_EMETTEUR
#   - un remboursement retiré du journal          → MANQUANT_DANS_FICHIER
#   - un montant capturé modifié                  → MONTANT_DIFFERENT
# Le fichier de la journée en cours est produit par la console (ADMIN), annoncé sur Kafka (clearing.file.ready),
# téléchargé et réconcilié par C sans autre intervention. Critère du lot : chaque écart est détecté.
#
# Prérequis : stack commune démarrée avec les 3 services d'équipe (voir infra/e2e/README.md).
# Variables : E2E_BASE_URL, E2E_ADMIN_PHONE, E2E_ADMIN_PASSWORD (voir jalon1.sh).
set -euo pipefail
# shellcheck source=infra/e2e/lib.sh
. "$(dirname "$0")/lib.sh"

ADMIN_PHONE="${E2E_ADMIN_PHONE:-$(env_value ADMIN_PHONE)}"
ADMIN_PHONE="${ADMIN_PHONE:-0600000000}"
ADMIN_PASSWORD="${E2E_ADMIN_PASSWORD:-$(env_value ADMIN_PASSWORD)}"
[ -n "$ADMIN_PASSWORD" ] || die "E2E_ADMIN_PASSWORD non défini"

switch_sql() {
  compose exec -T postgres-switch psql -q -t -A -U cartati -d cartati_switch -c "$1"
}

# captured_payment <montant> : paiement autorisé puis capturé en totalité (TX = transactionId)
captured_payment() {
  card_pay MAIN "$1" POS
  [ "$(field status)" = AUTORISEE ] || die "paiement de $1 centimes non autorisé : $HTTP_STATUS $HTTP_BODY"
  TOKEN="$MERCHANT_TOKEN" http POST "/api/acquirer/payments/$TX/capture"
  [ "$HTTP_STATUS" = 200 ] || die "capture de $TX : $HTTP_STATUS $HTTP_BODY"
}

# ================================================================================================
prepare_world
issue_card MAIN 2000000 5000000

# ================================================================================================
section "Opérations de la journée : captures et remboursement (A → B → C)"
captured_payment 10000; MATCHED="$TX"
captured_payment 5000;  CHANGED="$TX"
captured_payment 3000;  REFUNDED="$TX"
REFUND_ID="$(uuid)"
TOKEN="$MERCHANT_TOKEN" http POST "/api/acquirer/payments/$REFUNDED/refunds" \
  "{\"refundId\":\"$REFUND_ID\",\"amount\":1000}" "Idempotency-Key: $REFUND_ID"
check "remboursement partiel de 10,00 MAD" "201 1000" "$HTTP_STATUS $(field refundedTotal)"

# ================================================================================================
section "Écarts fabriqués dans le journal du switch"
GHOST="$(uuid)"
switch_sql "INSERT INTO transactions (transaction_id, acquirer_id, merchant_id, merchant_country, channel, amount,
    currency, masked_pan, issuer_id, request_hash, status, authorization_code, captured_amount, refunded_amount,
    reversal_status, requested_at, created_at, updated_at, version, captured_at)
  VALUES ('$GHOST', 'BANK_A', '$MERCHANT_ID', 'MA', 'POS', 7700, 'MAD', '453210******0000', 'BANK_C', 'e2e',
    'CAPTUREE', 'E2E000', 7700, 0, 'NONE', now(), now(), now(), 0, now())" > /dev/null
check "capture inconnue de l'émetteur ajoutée" 1 "$(switch_sql "SELECT count(*) FROM transactions WHERE transaction_id = '$GHOST'")"
switch_sql "UPDATE transactions SET refunded_amount = 0 WHERE transaction_id = '$REFUNDED';
            DELETE FROM refunds WHERE refund_id = '$REFUND_ID'" > /dev/null
check "remboursement retiré du journal" 0 "$(switch_sql "SELECT count(*) FROM refunds WHERE refund_id = '$REFUND_ID'")"
switch_sql "UPDATE transactions SET captured_amount = 4900 WHERE transaction_id = '$CHANGED'" > /dev/null
check "montant capturé modifié" 4900 "$(switch_sql "SELECT captured_amount FROM transactions WHERE transaction_id = '$CHANGED'")"

# ================================================================================================
section "Compensation : fichier de la journée en cours (console, ADMIN)"
TOKEN="$ADMIN_TOKEN" http POST /api/switch/clearing/files '{"issuerId":"BANK_C"}'
check "fichier produit" "201 1" "$HTTP_STATUS $(printf '%s' "$HTTP_BODY" | json length)"
FILE_ID="$(field 0.fileId)"
DAY="$(field 0.businessDate)"
CHECKSUM="$(field 0.checksum)"
info "fichier $FILE_ID (journée $DAY, n°$(field 0.sequence), $(field 0.lineCount) ligne(s), net $(field 0.netAmount) centimes)"
# Empreinte calculée sur le fichier téléchargé, octet pour octet ($(...) retirerait le saut de ligne final)
curl -sS --max-time 30 -o "$E2E_TMP/clearing.csv" "$E2E_BASE_URL/api/switch/clearing/files/$FILE_ID/content" \
  -H "Authorization: Bearer $ADMIN_TOKEN" -H 'Accept: text/csv'
csv="$(cat "$E2E_TMP/clearing.csv")"
check "empreinte SHA-256 du contenu" "$CHECKSUM" "$(node -e '
  process.stdout.write(require("crypto").createHash("sha256")
    .update(require("fs").readFileSync(process.argv[1])).digest("hex"))' "$E2E_TMP/clearing.csv")"
check "capture fantôme dans le fichier" 1 "$(printf '%s\n' "$csv" | grep -c "^D;CAPTURE;$GHOST;" || true)"
check "montant modifié dans le fichier" 1 "$(printf '%s\n' "$csv" | grep -c "^D;CAPTURE;$CHANGED;.*;4900;MAD;" || true)"
check "remboursement absent du fichier" 0 "$(printf '%s\n' "$csv" | grep -c "$REFUND_ID" || true)"
check "PAN complet dans le fichier" 0 "$(printf '%s\n' "$csv" | grep -c "$MAIN_PAN" || true)"

# ================================================================================================
section "Réconciliation chez l'émetteur (Kafka clearing.file.ready → téléchargement → batch)"
RECONCILIATION_ID=""
for _ in $(seq 1 30); do
  TOKEN="$ADMIN_TOKEN" http GET "/api/issuer/reconciliations?businessDate=$DAY"
  RECONCILIATION_ID="$(printf '%s' "$HTTP_BODY" | node -e '
    let s="";process.stdin.on("data",d=>s+=d).on("end",()=>{ try {
      const r=JSON.parse(s).find(x=>x.fileId===process.argv[1]); if (r) process.stdout.write(r.reconciliationId);
    } catch {} });' "$FILE_ID")"
  [ -n "$RECONCILIATION_ID" ] && break
  sleep 2
done
[ -n "$RECONCILIATION_ID" ] || die "aucune réconciliation du fichier $FILE_ID après 60 s (Kafka, switch joignable ?)"
TOKEN="$ADMIN_TOKEN" http GET "/api/issuer/reconciliations/$RECONCILIATION_ID"
check "réconciliation terminée" "200 COMPLETED" "$HTTP_STATUS $(field status)"
found="$(printf '%s' "$HTTP_BODY" | node -e '
  let s="";process.stdin.on("data",d=>s+=d).on("end",()=>{ const r=JSON.parse(s);
    const [ghost,refund,changed,matched]=process.argv.slice(1);
    const of=(pred)=>r.discrepancies.filter(pred).map(d=>[d.type,d.fileAmount??"-",d.issuerAmount??"-"].join(":")).join(",")||"aucun";
    process.stdout.write([of(d=>d.transactionId===ghost), of(d=>d.refundId===refund),
      of(d=>d.transactionId===changed && d.lineType==="CAPTURE"), of(d=>d.transactionId===matched)].join(" ")); });' \
  "$GHOST" "$REFUND_ID" "$CHANGED" "$MATCHED")"
# shellcheck disable=SC2086 # découpage voulu : 4 résultats séparés par des espaces
set -- $found
check "transaction manquante chez l'émetteur" "MANQUANT_CHEZ_EMETTEUR:7700:-" "$1"
check "remboursement manquant dans le fichier" "MANQUANT_DANS_FICHIER:-:1000" "$2"
check "montant différent" "MONTANT_DIFFERENT:4900:5000" "$3"
check "paiement intact : aucun écart" "aucun" "$4"
info "$(field discrepancyCount) écart(s) au total sur la journée, $(field matchedCount) opération(s) concordante(s)"

TOKEN="$ADMIN_TOKEN" http POST /api/issuer/reconciliations "{\"fileId\":\"$FILE_ID\"}"
check "même fichier redemandé : réconciliation rejouée" "200 true $RECONCILIATION_ID" \
  "$HTTP_STATUS $(header Idempotent-Replayed) $(field reconciliationId)"

summary
