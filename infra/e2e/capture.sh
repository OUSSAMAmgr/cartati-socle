#!/usr/bin/env bash
# L13 : capture, annulation, remboursements et relevé de bout en bout (A → B → C), sur l'environnement commun.
# Vérifie les transitions autorisées (AUTORISEE → CAPTUREE → REMBOURSEE, AUTORISEE → ANNULEE), l'idempotence
# (capture et remboursement rejoués sans second mouvement), et le critère du lot : des remboursements partiels
# concurrents ne dépassent jamais le montant capturé (l'émetteur contrôle la somme sous verrou).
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

journal() {
  TOKEN="$ADMIN_TOKEN" http GET "/api/switch/transactions/$1"
  printf '%s %s %s' "$(field status)" "$(field capturedAmount)" "$(field refundedAmount)"
}

capture() {
  local body=""
  [ -n "${2:-}" ] && body="{\"amount\":$2}"
  TOKEN="$MERCHANT_TOKEN" http POST "/api/acquirer/payments/$1/capture" "$body"
}

# refund <transactionId> <refundId> <montant>
refund() {
  TOKEN="$MERCHANT_TOKEN" http POST "/api/acquirer/payments/$1/refunds" \
    "{\"refundId\":\"$2\",\"amount\":$3,\"reason\":\"Retour E2E\"}" "Idempotency-Key: $2"
}

authorized_payment() {
  card_pay MAIN "$1" POS
  [ "$(field status)" = AUTORISEE ] || die "paiement de $1 centimes non autorisé : $HTTP_STATUS $HTTP_BODY"
}

# ================================================================================================
prepare_world
issue_card MAIN 2000000 5000000

# ================================================================================================
section "Capture partielle : la provision devient un débit, le reste est libéré"
start="$(available)"
authorized_payment 30000
PAID="$TX"
check "provision de 300,00 MAD" $((start - 30000)) "$(available)"
capture "$PAID" 20000
check "capture de 200,00 MAD" "200 CAPTUREE 20000" "$HTTP_STATUS $(field status) $(field capturedAmount)"
check "100,00 MAD libérés" $((start - 20000)) "$(available)"
check "journal du switch" "CAPTUREE 20000 0" "$(journal "$PAID")"
capture "$PAID" 20000
check "même capture rejouée, sans second débit" "200 CAPTUREE" "$HTTP_STATUS $(field status)"
check "solde inchangé" $((start - 20000)) "$(available)"
capture "$PAID" 25000
check "autre montant sur une capture faite" "409 IDEMPOTENCY_CONFLICT" "$HTTP_STATUS $(field code)"

# ================================================================================================
section "Remboursements partiels jusqu'au total, jamais au-delà"
R1="$(uuid)"
refund "$PAID" "$R1" 5000
check "remboursement de 50,00 MAD" "201 5000 CAPTUREE" "$HTTP_STATUS $(field refundedTotal) $(field paymentStatus)"
check "porteur recrédité" $((start - 15000)) "$(available)"
refund "$PAID" "$R1" 5000
check "même refundId rejoué" "201 true" "$HTTP_STATUS $(header Idempotent-Replayed)"
check "pas de second crédit" $((start - 15000)) "$(available)"
refund "$PAID" "$R1" 6000
check "même refundId, autre montant" "409 IDEMPOTENCY_CONFLICT" "$HTTP_STATUS $(field code)"
refund "$PAID" "$(uuid)" 15001
check "au-delà du capturé" "422 REMBOURSEMENT_EXCESSIF" "$HTTP_STATUS $(field code)"
refund "$PAID" "$(uuid)" 15000
check "solde du remboursement" "201 20000 REMBOURSEE" "$HTTP_STATUS $(field refundedTotal) $(field paymentStatus)"
check "porteur entièrement recrédité" "$start" "$(available)"
check "journal du switch" "REMBOURSEE 20000 20000" "$(journal "$PAID")"
TOKEN="$MERCHANT_TOKEN" http GET "/api/acquirer/payments/$PAID/refunds"
check "liste des remboursements" "200 2" "$HTTP_STATUS $(printf '%s' "$HTTP_BODY" | json length)"
refund "$PAID" "$(uuid)" 1
check "plus rien à rembourser" 422 "$HTTP_STATUS"

# ================================================================================================
section "Annulation : seul un paiement autorisé s'annule"
before="$(available)"
authorized_payment 10000
CANCELLED="$TX"
TOKEN="$MERCHANT_TOKEN" http POST "/api/acquirer/payments/$CANCELLED/cancel"
check "annulation" "200 ANNULEE" "$HTTP_STATUS $(field status)"
check "provision libérée" "$before" "$(available)"
check "journal du switch" "ANNULEE 0 0" "$(journal "$CANCELLED")"
capture "$CANCELLED"
check "capture d'un paiement annulé" "409 TRANSITION_INTERDITE" "$HTTP_STATUS $(field code)"
TOKEN="$MERCHANT_TOKEN" http POST "/api/acquirer/payments/$PAID/cancel"
check "annulation d'un paiement remboursé" "409 TRANSITION_INTERDITE" "$HTTP_STATUS $(field code)"

# ================================================================================================
section "Critère du lot : 6 remboursements partiels CONCURRENTS de 30,00 MAD sur 100,00 MAD capturés"
authorized_payment 10000
RACED="$TX"
capture "$RACED"
check "capture totale" "200 CAPTUREE 10000" "$HTTP_STATUS $(field status) $(field capturedAmount)"
before="$(available)"
burst="$E2E_TMP/refunds"; mkdir -p "$burst"
for i in $(seq 1 6); do
  rid="$(uuid)"
  curl -sS --max-time 30 -o /dev/null -w '%{http_code}\n' -X POST "$E2E_BASE_URL/api/acquirer/payments/$RACED/refunds" \
    -H "Authorization: Bearer $MERCHANT_TOKEN" -H 'Content-Type: application/json' -H "Idempotency-Key: $rid" \
    --data-binary "{\"refundId\":\"$rid\",\"amount\":3000}" > "$burst/$i" 2> /dev/null &
done
wait
accepted="$(cat "$burst"/* | grep -o 201 | wc -l | tr -d ' ')"
refused="$(cat "$burst"/* | grep -o 422 | wc -l | tr -d ' ')"
info "rafale : $accepted acceptés, $refused refusés ($(cat "$burst"/* | tr '\n' ' '))"
check "exactement 3 remboursements acceptés" 3 "$accepted"
check "les 3 autres refusés (REMBOURSEMENT_EXCESSIF)" 3 "$refused"
check "crédit de 90,00 MAD seulement" $((before + 9000)) "$(available)"
TOKEN="$MERCHANT_TOKEN" http GET "/api/acquirer/payments/$RACED"
check "cumul remboursé chez l'acquéreur" "CAPTUREE 9000" "$(field status) $(field refundedAmount)"
check "journal du switch" "CAPTUREE 10000 9000" "$(journal "$RACED")"

# ================================================================================================
section "Relevé journalier du commerçant"
TODAY="$(date -u +%F)"
TOKEN="$MERCHANT_TOKEN" http GET "/api/acquirer/statements/daily?date=$TODAY"
statement="$(printf '%s' "$HTTP_BODY" | node -e '
  let s=""; process.stdin.on("data",d=>s+=d).on("end",()=>{ const r=JSON.parse(s);
    const t=Object.fromEntries(r.totals.map(x=>[x.status,x.count]));
    process.stdout.write([r.totals.length,t.CAPTUREE,t.REMBOURSEE,r.refundedAmount,r.netAmount].join(" "));
    process.stderr.write(String(r.totals.reduce((a,x)=>a+x.count,0))); });' 2> "$E2E_TMP/count")"
# Paiements du jour : PAID (REMBOURSEE, 200,00 capturés), RACED (CAPTUREE, 100,00 capturés), CANCELLED, sondes
check "6 statuts, 1 capturé, 1 remboursé, 290,00 remboursés, net 10,00" "200 6 1 1 29000 1000" "$HTTP_STATUS $statement"
day_count="$(cat "$E2E_TMP/count")"
csv="$(curl -sS --max-time 30 "$E2E_BASE_URL/api/acquirer/statements/daily?date=$TODAY" \
  -H "Authorization: Bearer $MERCHANT_TOKEN" -H 'Accept: text/csv')"
check "en-tête du CSV" "transactionId;createdAt;status;amount;refundedAmount;maskedPan" "$(printf '%s\n' "$csv" | head -1)"
check "une ligne par paiement compté au relevé" "$day_count" "$(printf '%s\n' "$csv" | tail -n +2 | grep -c ';' || true)"
check "lignes CSV de PAID et RACED" 2 "$(printf '%s\n' "$csv" | grep -c -e "^$PAID;" -e "^$RACED;" || true)"
check "PAN complet dans le CSV" 0 "$(printf '%s\n' "$csv" | grep -c "$MAIN_PAN" || true)"

# ================================================================================================
section "Journaux : jamais de PAN complet"
leaks="$(compose logs --no-color --since 30m acquirer-service switch-service issuer-service 2> /dev/null \
  | grep -c -e "$MAIN_PAN" || true)"
check "occurrences du PAN de test dans les journaux" 0 "$leaks"

summary
