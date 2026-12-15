#!/usr/bin/env bash
# L17 (CFL-51) : chaque opération de paiement sous chaque mode panne du switch, de bout en bout (A → B → C).
#   Opérations : autorisation POS, OTP e-commerce, capture, annulation, remboursement.
#   Pannes    : SLOW_BANK 1,5 s, SLOW_BANK 8 s, LOST_RESPONSE, DUPLICATE_MESSAGE, BANK_DOWN.
# Règle vérifiée partout : la panne ne produit jamais de double effet. Une opération non confirmée sous panne
# (EN_ATTENTE, 503) converge une fois la panne levée, par le reversal (autorisation) ou par le rejeu de la
# même demande (même clé) ; le solde du porteur correspond EXACTEMENT à l'état final du paiement.
# Fin : invariants globaux du ledger de l'émetteur (infra/k6/check-ledger.sh).
#
# Prérequis : stack commune avec les 3 équipes (voir infra/e2e/README.md), Docker CLI. Durée : ~6 à 10 min.
# Variables : E2E_BASE_URL, E2E_ADMIN_PHONE, E2E_ADMIN_PASSWORD (voir jalon1.sh) ;
#   E2E_REVERSAL_WAIT  attente maximale d'une convergence, en secondes (défaut 90)
set -euo pipefail
# shellcheck source=infra/e2e/lib.sh
. "$(dirname "$0")/lib.sh"

ADMIN_PHONE="${E2E_ADMIN_PHONE:-$(env_value ADMIN_PHONE)}"
ADMIN_PHONE="${ADMIN_PHONE:-0600000000}"
ADMIN_PASSWORD="${E2E_ADMIN_PASSWORD:-$(env_value ADMIN_PASSWORD)}"
[ -n "$ADMIN_PASSWORD" ] || die "E2E_ADMIN_PASSWORD non défini"
WAIT="${E2E_REVERSAL_WAIT:-90}"
FAULT_PATH=/api/switch/admin/fault-mode

held() { TOKEN="$ADMIN_TOKEN" http GET "/api/issuer/accounts/$ACCOUNT_ID"; field held; }
snapshot() { SNAP_AVAILABLE="$(available)"; SNAP_HELD="$(held)"; }
# expect_balance <contexte> <Δ disponible> <Δ provision> : écart exact depuis le dernier snapshot
expect_balance() {
  check "$1 : disponible / provision" "$((SNAP_AVAILABLE + $2)) / $((SNAP_HELD + $3))" "$(available) / $(held)"
}
payment_status() { TOKEN="$MERCHANT_TOKEN" http GET "/api/acquirer/payments/$1"; field status; }

# wait_final <transactionId> <statuts acceptés...> : attend un état final, l'affiche dans FINAL
wait_final() {
  local tx="$1" deadline=$((SECONDS + WAIT)) s
  shift
  while [ "$SECONDS" -lt "$deadline" ]; do
    s="$(payment_status "$tx")"
    for want in "$@"; do [ "$s" = "$want" ] && { FINAL="$s"; return 0; }; done
    sleep 2
  done
  FINAL="$s"
  return 1
}

# Les répliques du switch relisent les pannes chaque seconde : 2 s d'attente après chaque changement
fault() {
  TOKEN="$TESTER_TOKEN" http POST "$FAULT_PATH" "$1"
  expect_status 200 "mode panne $1"
  sleep 2
}
lift() { fault '{"issuerId":"BANK_C","mode":"NONE"}'; }
clear_faults() {
  [ -n "${TESTER_TOKEN:-}" ] || return 0
  TOKEN="$TESTER_TOKEN" http DELETE "$FAULT_PATH" || true
}
trap 'clear_faults; rm -rf "$E2E_TMP"' EXIT

# retry <description> <commande...> : rejoue la même demande (même clé) jusqu'à une réponse 2xx, panne levée.
# Après BANK_DOWN, le circuit du switch reste ouvert ~10 s : d'où les essais espacés.
retry() {
  local what="$1" deadline=$((SECONDS + WAIT))
  shift
  while :; do
    "$@"
    [ "${HTTP_STATUS:0:1}" = 2 ] && return 0
    [ "$SECONDS" -lt "$deadline" ] || { fail "$what : toujours HTTP $HTTP_STATUS après ${WAIT} s"; return 1; }
    sleep 3
  done
}

# Circuit refermé et émetteur joignable : un petit paiement autorisé (puis annulé, sans effet sur le solde)
recover() {
  local deadline=$((SECONDS + WAIT))
  while :; do
    card_pay PROBE 100 POS
    if [ "$(field status)" = AUTORISEE ]; then
      TOKEN="$MERCHANT_TOKEN" http POST "/api/acquirer/payments/$TX/cancel"
      return 0
    fi
    [ "$SECONDS" -lt "$deadline" ] || die "l'émetteur ne répond plus normalement après ${WAIT} s"
    sleep 3
  done
}

do_capture() { TOKEN="$MERCHANT_TOKEN" http POST "/api/acquirer/payments/$1/capture" ""; }
do_cancel() { TOKEN="$MERCHANT_TOKEN" http POST "/api/acquirer/payments/$1/cancel"; }
do_refund() {
  TOKEN="$MERCHANT_TOKEN" http POST "/api/acquirer/payments/$1/refunds" \
    "{\"refundId\":\"$2\",\"amount\":$3,\"reason\":\"Matrice E2E\"}" "Idempotency-Key: $2"
}
do_otp() { TOKEN="$MERCHANT_TOKEN" http POST "/api/acquirer/payments/$1/otp" "{\"otp\":\"$2\"}"; }

authorized() {   # authorized <montant> : paiement POS autorisé hors panne, dans AUTH_TX
  card_pay MAIN "$1" POS
  [ "$HTTP_STATUS $(field status)" = "201 AUTORISEE" ] || die "préparation : paiement non autorisé ($HTTP_STATUS $HTTP_BODY)"
  AUTH_TX="$TX"
}

# ================================================================================================
# run_mode <libellé> <panne JSON> <ok|unconfirmed>
#   ok          : la panne laisse passer la décision (SLOW_BANK court, DUPLICATE_MESSAGE) : effet normal, unique
#   unconfirmed : la décision ne revient pas (SLOW_BANK long, LOST_RESPONSE, BANK_DOWN) : convergence ensuite
run_mode() {
  local label="$1" body="$2" kind="$3" code otp_tx refund_id
  section "$label · autorisation POS"
  snapshot
  fault "$body"
  card_pay MAIN 1100 POS
  local tx="$TX" first
  first="$HTTP_STATUS $(field status)"
  lift
  if [ "$kind" = ok ]; then
    check "décision normale" "201 AUTORISEE" "$first"
    expect_balance "un seul débit" -1100 1100
  else
    case "$first" in
      "202 EN_ATTENTE"|"201 REFUSEE") pass "pas de décision sous panne ($first)" ;;
      *) fail "réponse sous panne : $first" ;;
    esac
    check "jamais AUTORISEE sous panne" "" "$( [ "$first" = "201 AUTORISEE" ] && echo AUTORISEE )"
    if wait_final "$tx" ANNULEE REFUSEE; then pass "état final $FINAL (reversal ou refus)"; else fail "état final : $FINAL"; fi
    expect_balance "aucun débit restant" 0 0
  fi

  section "$label · OTP e-commerce"
  card_pay MAIN 1200 ECOMMERCE
  otp_tx="$TX"
  check "OTP demandé (hors panne)" "201 EN_ATTENTE OTP_REQUIRED" "$HTTP_STATUS $(field status) $(field pendingReason)"
  code="$(otp_of "$otp_tx")"
  snapshot
  fault "$body"
  do_otp "$otp_tx" "$code"
  first="$HTTP_STATUS $(field status)"
  lift
  if [ "$kind" = ok ]; then
    check "OTP validé sous panne" "200 AUTORISEE" "$first"
  else
    if [ "${first:0:1}" = 2 ] && [ "${first#* }" = AUTORISEE ]; then fail "OTP confirmé sous panne : $first"
    else pass "OTP non confirmé sous panne ($first)"; fi
    # Le porteur ressaisit le même code une fois la banque revenue
    retry "nouvel envoi de l'OTP" do_otp "$otp_tx" "$code" || true
  fi
  if wait_final "$otp_tx" AUTORISEE ANNULEE REFUSEE; then pass "état final $FINAL"; else fail "état final : $FINAL"; fi
  case "$FINAL" in
    AUTORISEE) expect_balance "débit unique de l'OTP" -1200 1200 ;;
    *) expect_balance "aucun débit ($FINAL)" 0 0 ;;
  esac
  [ "$kind" = ok ] && check "décision attendue" AUTORISEE "$FINAL"

  section "$label · capture"
  authorized 1300
  snapshot
  fault "$body"
  do_capture "$AUTH_TX"
  first="$HTTP_STATUS $(field status)"
  lift
  if [ "$kind" = ok ]; then
    check "capture confirmée" "200 CAPTUREE" "$first"
  else
    check "capture non confirmée : 503, paiement inchangé" "503 AUTORISEE" "${first%% *} $(payment_status "$AUTH_TX")"
    retry "capture rejouée" do_capture "$AUTH_TX" || true
    check "capture rejouée" "200 CAPTUREE" "$HTTP_STATUS $(field status)"
  fi
  expect_balance "provision consommée une seule fois" 0 -1300

  section "$label · annulation"
  authorized 1400
  snapshot
  fault "$body"
  do_cancel "$AUTH_TX"
  first="$HTTP_STATUS $(field status)"
  lift
  if [ "$kind" = ok ]; then
    check "annulation confirmée" "200 ANNULEE" "$first"
  else
    check "annulation non confirmée : 503, paiement inchangé" "503 AUTORISEE" "${first%% *} $(payment_status "$AUTH_TX")"
    retry "annulation rejouée" do_cancel "$AUTH_TX" || true
    check "annulation rejouée" "200 ANNULEE" "$HTTP_STATUS $(field status)"
  fi
  expect_balance "provision libérée une seule fois" 1400 -1400

  section "$label · remboursement"
  authorized 1500
  do_capture "$AUTH_TX"
  expect_status 200 "préparation : capture"
  refund_id="$(uuid)"
  snapshot
  fault "$body"
  do_refund "$AUTH_TX" "$refund_id" 600
  first="$HTTP_STATUS $(field refundedTotal)"
  lift
  if [ "$kind" = ok ]; then
    check "remboursement confirmé" "201 600" "$first"
  else
    check "remboursement non confirmé : 503" 503 "${first%% *}"
    retry "remboursement rejoué (même refundId)" do_refund "$AUTH_TX" "$refund_id" 600 || true
    check "remboursement rejoué" "201 600" "$HTTP_STATUS $(field refundedTotal)"
  fi
  expect_balance "un seul crédit" 600 0
  TOKEN="$MERCHANT_TOKEN" http GET "/api/acquirer/payments/$AUTH_TX"
  check "cumul remboursé chez A" "CAPTUREE 600" "$(field status) $(field refundedAmount)"

  recover
}

# ================================================================================================
prepare_world
issue_card MAIN 2000000 5000000
issue_card PROBE 2000000 5000000
create_user RESILIENCE_TESTER
TESTER_TOKEN="$NEW_USER_TOKEN"
clear_faults
recover

run_mode "SLOW_BANK 1,5 s"   '{"issuerId":"BANK_C","mode":"SLOW_BANK","delayMs":1500}' ok
run_mode "DUPLICATE_MESSAGE" '{"issuerId":"BANK_C","mode":"DUPLICATE_MESSAGE"}' ok
run_mode "SLOW_BANK 8 s"     '{"issuerId":"BANK_C","mode":"SLOW_BANK","delayMs":8000}' unconfirmed
run_mode "LOST_RESPONSE"     '{"issuerId":"BANK_C","mode":"LOST_RESPONSE"}' unconfirmed
run_mode "BANK_DOWN"         '{"issuerId":"BANK_C","mode":"BANK_DOWN"}' unconfirmed

# ================================================================================================
section "Invariants du ledger de l'émetteur (tous les comptes)"
if "$E2E_INFRA_DIR/k6/check-ledger.sh" > "$E2E_TMP/ledger" 2>&1; then pass "I1 à I3 : 0 double débit, soldes = ledger"
else fail "invariant du ledger violé"; cat "$E2E_TMP/ledger"; fi

section "Journaux : jamais de PAN complet (A, B, C)"
leaks="$(compose logs --no-color --since 30m acquirer-service switch-service issuer-service 2> /dev/null \
  | grep -c -e "$MAIN_PAN" -e "$PROBE_PAN" || true)"
check "occurrences des PAN de test dans les journaux" 0 "$leaks"

summary
