#!/usr/bin/env bash
# L11 : mode panne du switch (rôle RESILIENCE_TESTER) sur l'environnement commun. Chaque panne simulée vers l'émetteur
# produit le comportement documenté, de bout en bout (A → B → C), sans jamais de double débit :
#   SLOW_BANK ≤ 5 s → décision normale ; SLOW_BANK > 5 s → EN_ATTENTE puis ANNULEE (reversal) ;
#   LOST_RESPONSE → EN_ATTENTE puis ANNULEE (reversal, provision libérée) ;
#   DUPLICATE_MESSAGE → AUTORISEE, un seul débit ; BANK_DOWN → BANQUE_INDISPONIBLE, circuit ouvert, puis reprise.
#
# Prérequis : stack commune démarrée avec les 3 services d'équipe (voir infra/e2e/README.md), Docker CLI.
# Variables : E2E_BASE_URL, E2E_ADMIN_PHONE, E2E_ADMIN_PASSWORD (voir jalon1.sh) ;
#   E2E_REVERSAL_WAIT  attente maximale d'un état final, en secondes (défaut 90)
set -euo pipefail
# shellcheck source=infra/e2e/lib.sh
. "$(dirname "$0")/lib.sh"

ADMIN_PHONE="${E2E_ADMIN_PHONE:-$(env_value ADMIN_PHONE)}"
ADMIN_PHONE="${ADMIN_PHONE:-0600000000}"
ADMIN_PASSWORD="${E2E_ADMIN_PASSWORD:-$(env_value ADMIN_PASSWORD)}"
[ -n "$ADMIN_PASSWORD" ] || die "E2E_ADMIN_PASSWORD non défini"
WAIT="${E2E_REVERSAL_WAIT:-90}"
FAULT_PATH=/api/switch/admin/fault-mode

now_ms() { node -e 'process.stdout.write(String(Date.now()))'; }

held() {
  TOKEN="$ADMIN_TOKEN" http GET "/api/issuer/accounts/$ACCOUNT_ID"
  field held
}

wait_payment() {
  local deadline=$((SECONDS + WAIT))
  while [ "$SECONDS" -lt "$deadline" ]; do
    TOKEN="$MERCHANT_TOKEN" http GET "/api/acquirer/payments/$1"
    [ "$(field status)" = "$2" ] && return 0
    sleep 2
  done
  return 1
}

# fault <corps JSON> : panne appliquée par le testeur de résilience. Les autres répliques du switch relisent les pannes
# au plus chaque seconde : on attend 2 s avant de payer.
fault() {
  TOKEN="$TESTER_TOKEN" http POST "$FAULT_PATH" "$1"
  expect_status 200 "mode panne $1"
  sleep 2
}

clear_faults() {
  [ -n "${TESTER_TOKEN:-}" ] || return 0
  TOKEN="$TESTER_TOKEN" http DELETE "$FAULT_PATH" || true
}
# Toujours lever les pannes, même si le scénario s'arrête en route
trap 'clear_faults; rm -rf "$E2E_TMP"' EXIT

since="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
switch_logs() { compose logs --no-color --since "$since" switch-service 2> /dev/null; }

# ================================================================================================
prepare_world
issue_card MAIN 2000000 5000000
issue_card DOWN 2000000 5000000
create_user RESILIENCE_TESTER
TESTER_TOKEN="$NEW_USER_TOKEN"

section "Accès : seul le testeur de résilience (RESILIENCE_TESTER) injecte une panne"
body='{"issuerId":"BANK_C","mode":"BANK_DOWN"}'
TOKEN="$MERCHANT_TOKEN" http POST "$FAULT_PATH" "$body"
check "commerçant" "403 FORBIDDEN_OPERATION" "$HTTP_STATUS $(field code)"
TOKEN="$ADMIN_TOKEN" http POST "$FAULT_PATH" "$body"
check "administrateur (injection)" "403 FORBIDDEN_OPERATION" "$HTTP_STATUS $(field code)"
TOKEN="$ADMIN_TOKEN" http GET "$FAULT_PATH"
check "administrateur (lecture)" 200 "$HTTP_STATUS"
TOKEN="$TESTER_TOKEN" http DELETE "$FAULT_PATH"
check "testeur de résilience : levée de toutes les pannes" 204 "$HTTP_STATUS"
TOKEN="$TESTER_TOKEN" http POST "$FAULT_PATH" '{"issuerId":"BANK_C","mode":"SLOW_BANK"}'
check "SLOW_BANK sans délai" "400 MODE_PANNE_INVALIDE" "$HTTP_STATUS $(field code)"
TOKEN="$TESTER_TOKEN" http POST "$FAULT_PATH" '{"issuerId":"BANK_Z","mode":"BANK_DOWN"}'
check "émetteur inconnu" "400 MODE_PANNE_INVALIDE" "$HTTP_STATUS $(field code)"

card_pay MAIN 100 POS
check "carte opérationnelle sans panne" "AUTORISEE" "$(field status)"
# Une autorisation provisionne (disponible ↓, provision ↑) : les références sont relevées avant chaque panne
baseline() { before_available="$(available)"; before_held="$(held)"; }
baseline

# ================================================================================================
section "SLOW_BANK 1,5 s : la décision arrive, plus tard"
fault '{"issuerId":"BANK_C","mode":"SLOW_BANK","delayMs":1500}'
start="$(now_ms)"
card_pay MAIN 300 POS
elapsed=$(( $(now_ms) - start ))
check "décision normale" "201 AUTORISEE" "$HTTP_STATUS $(field status)"
if [ "$elapsed" -ge 1500 ]; then pass "réponse retardée (${elapsed} ms ≥ 1500 ms)"; else fail "réponse trop rapide : ${elapsed} ms"; fi
before_available=$((before_available - 300))
check "débit unique" "$before_available" "$(available)"

# ================================================================================================
section "SLOW_BANK 8 s : timeout du switch (5 s), reversal, ANNULEE"
baseline
fault '{"issuerId":"BANK_C","mode":"SLOW_BANK","delayMs":8000}'
start=$SECONDS
card_pay MAIN 4000 POS
SLOW_TX="$TX"
check "pas de décision dans le budget" "202 EN_ATTENTE ISSUER_TIMEOUT" "$HTTP_STATUS $(field status) $(field pendingReason)"
check "jamais AUTORISEE par défaut" "" "$(field authorizationCode)"
if [ $((SECONDS - start)) -le 12 ]; then pass "réponse en $((SECONDS - start)) s (≤ 12 s)"; else fail "réponse en $((SECONDS - start)) s"; fi
fault '{"issuerId":"BANK_C","mode":"NONE"}'
if wait_payment "$SLOW_TX" ANNULEE; then pass "paiement ANNULEE (reversal accusé par l'émetteur)"
else fail "paiement toujours $(field status) après ${WAIT} s"; fi
TOKEN="$ADMIN_TOKEN" http GET "/api/switch/transactions/$SLOW_TX"
check "journal du switch" "ANNULEE ACKNOWLEDGED" "$(field status) $(field reversalStatus)"
check "solde disponible intact" "$before_available" "$(available)"
check "aucune provision" "$before_held" "$(held)"

# ================================================================================================
section "LOST_RESPONSE : l'émetteur provisionne, la réponse se perd, le reversal libère"
baseline
fault '{"issuerId":"BANK_C","mode":"LOST_RESPONSE"}'
card_pay MAIN 2500 POS
LOST_TX="$TX"
check "réponse perdue → EN_ATTENTE" "202 EN_ATTENTE ISSUER_TIMEOUT" "$HTTP_STATUS $(field status) $(field pendingReason)"
check "jamais AUTORISEE par défaut" "" "$(field authorizationCode)"
fault '{"issuerId":"BANK_C","mode":"NONE"}'
if wait_payment "$LOST_TX" ANNULEE; then pass "paiement ANNULEE (provision libérée par le reversal)"
else fail "paiement toujours $(field status) après ${WAIT} s"; fi
TOKEN="$ADMIN_TOKEN" http GET "/api/switch/transactions/$LOST_TX"
check "journal du switch" "ANNULEE ACKNOWLEDGED" "$(field status) $(field reversalStatus)"
check "solde disponible intact" "$before_available" "$(available)"
check "aucune provision restante" "$before_held" "$(held)"

# ================================================================================================
section "DUPLICATE_MESSAGE : chaque demande part deux fois, un seul débit"
fault '{"issuerId":"BANK_C","mode":"DUPLICATE_MESSAGE"}'
card_pay MAIN 700 POS
check "décision normale" "201 AUTORISEE" "$HTTP_STATUS $(field status)"
before_available=$((before_available - 700))
check "débité une seule fois" "$before_available" "$(available)"
card_pay MAIN 800 ECOMMERCE
check "OTP demandé une fois (e-commerce)" "201 EN_ATTENTE OTP_REQUIRED" "$HTTP_STATUS $(field status) $(field pendingReason)"
OTP_TX="$TX"
TOKEN="$CLIENT_TOKEN" http GET "/api/issuer/notifications?size=50"
check "un seul SMS d'OTP pour la transaction" 1 \
  "$(printf '%s' "$HTTP_BODY" | node -e 'let s="";process.stdin.on("data",d=>s+=d).on("end",()=>process.stdout.write(String((JSON.parse(s).content||[]).filter(n=>n.transactionId===process.argv[1]).length)))' "$OTP_TX")"
TOKEN="$MERCHANT_TOKEN" http POST "/api/acquirer/payments/$OTP_TX/otp" "{\"otp\":\"$(otp_of "$OTP_TX")\"}"
check "OTP validé" "AUTORISEE" "$(field status)"
before_available=$((before_available - 800))
check "débité une seule fois" "$before_available" "$(available)"
replayed="$(switch_logs | grep -c "DUPLICATE_MESSAGE : même décision rejouée" || true)"
if [ "$replayed" -ge 1 ]; then pass "doublons rejoués à l'identique par l'émetteur ($replayed dans le journal du switch)"
else fail "aucun doublon rejoué dans le journal du switch"; fi
check "aucune décision divergente" 0 "$(switch_logs | grep -c "deux décisions différentes" || true)"

# ================================================================================================
section "Levée automatique (durationSeconds)"
# Sans l'attente de fault() : la panne ne dure que 3 s
TOKEN="$TESTER_TOKEN" http POST "$FAULT_PATH" '{"issuerId":"BANK_C","mode":"SLOW_BANK","delayMs":100,"durationSeconds":3}'
check "échéance annoncée" 1 "$([ -n "$(field expiresAt)" ] && echo 1 || echo 0)"
TOKEN="$ADMIN_TOKEN" http GET "$FAULT_PATH"
check "panne listée" "SLOW_BANK" "$(field 0.mode)"
sleep 4
TOKEN="$ADMIN_TOKEN" http GET "$FAULT_PATH"
check "plus aucune panne après l'échéance" "[]" "$HTTP_BODY"

# ================================================================================================
section "BANK_DOWN : refus BANQUE_INDISPONIBLE, puis circuit ouvert (réponse immédiate)"
fault '{"issuerId":"BANK_C","mode":"BANK_DOWN"}'
refused=0
for _ in $(seq 1 12); do
  card_pay DOWN 100 POS
  [ "$HTTP_STATUS $(field status) $(field refusalCode)" = "201 REFUSEE BANQUE_INDISPONIBLE" ] && refused=$((refused + 1))
done
check "12 paiements refusés BANQUE_INDISPONIBLE" 12 "$refused"
opened="$(switch_logs | grep -c "BANK_C : Unavailable\[reason=circuit ouvert\]" || true)"
if [ "$opened" -ge 1 ]; then pass "circuit ouvert : $opened demandes refusées sans appeler l'émetteur"
else fail "le circuit ne s'est pas ouvert"; fi
check "solde intact" "$before_available" "$(available)"

section "Retour à la normale : NONE, puis le circuit se referme (10 s + appels d'essai)"
fault '{"issuerId":"ALL","mode":"NONE"}'
TOKEN="$ADMIN_TOKEN" http GET "$FAULT_PATH"
check "aucune panne active" "[]" "$HTTP_BODY"
sleep 10
ok=""
for _ in $(seq 1 20); do
  card_pay MAIN 100 POS
  if [ "$(field status)" = AUTORISEE ]; then ok=1; break; fi
  sleep 3
done
if [ -n "$ok" ]; then pass "paiement de nouveau AUTORISEE"; else fail "l'émetteur n'autorise plus"; fi
check "débit unique du nouveau paiement" $((before_available - 100)) "$(available)"

section "Journaux : jamais de PAN complet (A, B, C)"
leaks="$(compose logs --no-color --since 30m acquirer-service switch-service issuer-service 2> /dev/null \
  | grep -c -e "$MAIN_PAN" -e "$DOWN_PAN" || true)"
check "occurrences des PAN de test dans les journaux" 0 "$leaks"

summary
