#!/usr/bin/env bash
# L10 : timeout B→C et reversal automatique sur l'environnement commun. issuer-service est figé
# (docker pause) pendant une autorisation : le switch abandonne au bout de 5 s, publie un reversal (outbox →
# Kafka), l'émetteur libère la provision (ou pose une pierre tombale) dès qu'il repart, et l'acquéreur finit
# ANNULEE. Jamais AUTORISEE sans décision, jamais de second débit, solde intact.
#
# Prérequis : stack commune démarrée avec les 3 services d'équipe (voir infra/e2e/README.md), Docker CLI.
# Variables : E2E_BASE_URL, E2E_ADMIN_PHONE, E2E_ADMIN_PASSWORD (voir jalon1.sh) ;
#   E2E_REVERSAL_WAIT  attente maximale de l'état final, en secondes (défaut 90)
set -euo pipefail
# shellcheck source=infra/e2e/lib.sh
. "$(dirname "$0")/lib.sh"

ADMIN_PHONE="${E2E_ADMIN_PHONE:-$(env_value ADMIN_PHONE)}"
ADMIN_PHONE="${ADMIN_PHONE:-0600000000}"
ADMIN_PASSWORD="${E2E_ADMIN_PASSWORD:-$(env_value ADMIN_PASSWORD)}"
[ -n "$ADMIN_PASSWORD" ] || die "E2E_ADMIN_PASSWORD non défini"
WAIT="${E2E_REVERSAL_WAIT:-90}"

held() {
  TOKEN="$ADMIN_TOKEN" http GET "/api/issuer/accounts/$ACCOUNT_ID"
  field held
}

# wait_payment <transactionId> <statut> : interroge le statut (écran « en attente ») jusqu'au statut voulu
wait_payment() {
  local deadline=$((SECONDS + WAIT))
  while [ "$SECONDS" -lt "$deadline" ]; do
    TOKEN="$MERCHANT_TOKEN" http GET "/api/acquirer/payments/$1"
    [ "$(field status)" = "$2" ] && return 0
    sleep 2
  done
  return 1
}

# Un conteneur figé est vu « unhealthy » dès sa première sonde, et autoheal le redémarrerait aussitôt (ce qui
# annulerait la panne simulée) : autoheal est figé lui aussi, puis relancé une fois l'émetteur redevenu sain.
unpause_issuer() { compose unpause issuer-service > /dev/null 2>&1 || true; }
unpause_autoheal() { compose unpause autoheal > /dev/null 2>&1 || true; }
issuer_health() { docker inspect --format '{{.State.Health.Status}}' "$(compose ps -q issuer-service)" 2> /dev/null; }
# Toujours relancer l'émetteur et autoheal, même si le scénario s'arrête en route
trap 'unpause_issuer; unpause_autoheal; rm -rf "$E2E_TMP"' EXIT

# ================================================================================================
prepare_world
issue_card MAIN 2000000 5000000
card_pay MAIN 100 POS
check "carte opérationnelle avant la panne" "AUTORISEE" "$(field status)"
before_available="$(available)"
before_held="$(held)"
info "compte $ACCOUNT_ID : disponible $before_available, provision $before_held"

# ================================================================================================
section "Timeout : émetteur figé pendant l'autorisation"
compose pause autoheal > /dev/null
compose pause issuer-service > /dev/null
start=$SECONDS
card_pay MAIN 4000 POS
TIMEOUT_TX="$TX"; TIMEOUT_BODY="$PAY_BODY"
elapsed=$((SECONDS - start))
check "réponse sans décision de l'émetteur" "202 EN_ATTENTE ISSUER_TIMEOUT" \
  "$HTTP_STATUS $(field status) $(field pendingReason)"
check "jamais AUTORISEE par défaut" "" "$(field authorizationCode)"
if [ "$elapsed" -le 12 ]; then pass "réponse dans le budget du switch (${elapsed} s ≤ 12 s)"
else fail "réponse trop lente : ${elapsed} s"; fi
TOKEN="$ADMIN_TOKEN" http GET "/api/switch/transactions/$TIMEOUT_TX"
check "journal du switch : reversal publié" "EN_ATTENTE PENDING" "$(field status) $(field reversalStatus)"
sleep 3
unpause_issuer
info "issuer-service relancé : la demande retardée et le reversal lui parviennent"
for _ in $(seq 1 30); do
  [ "$(issuer_health)" = healthy ] && break
  sleep 2
done
unpause_autoheal
check "issuer-service sain après la panne, sans redémarrage" healthy "$(issuer_health)"

# ================================================================================================
section "Reversal : provision libérée, paiement ANNULEE"
if wait_payment "$TIMEOUT_TX" ANNULEE; then pass "paiement ANNULEE chez l'acquéreur"
else fail "paiement toujours $(field status) après ${WAIT} s"; fi
TOKEN="$ADMIN_TOKEN" http GET "/api/switch/transactions/$TIMEOUT_TX"
check "journal du switch : accusé de l'émetteur" "ANNULEE ACKNOWLEDGED" "$(field status) $(field reversalStatus)"
check "solde disponible intact" "$before_available" "$(available)"
check "aucune provision restante" "$before_held" "$(held)"

section "Doublon après le reversal : la première réponse est rejouée, aucun débit"
TOKEN="$MERCHANT_TOKEN" http POST /api/acquirer/payments "$TIMEOUT_BODY" "Idempotency-Key: $TIMEOUT_TX"
check "réponse stockée rejouée" "202 true" "$HTTP_STATUS $(header Idempotent-Replayed)"
TOKEN="$MERCHANT_TOKEN" http GET "/api/acquirer/payments/$TIMEOUT_TX"
check "statut toujours ANNULEE" "ANNULEE" "$(field status)"
check "solde toujours intact" "$before_available" "$(available)"

# ================================================================================================
section "Retour à la normale"
ok=""
for _ in $(seq 1 20); do
  card_pay MAIN 100 POS
  if [ "$(field status)" = AUTORISEE ]; then ok=1; break; fi
  sleep 3
done
if [ -n "$ok" ]; then pass "nouveau paiement AUTORISEE"; else fail "l'émetteur n'autorise plus"; fi
check "débit unique du nouveau paiement" $((before_available - 100)) "$(available)"

section "Journaux : jamais de PAN complet (A, B, C)"
leaks="$(compose logs --no-color --since 30m acquirer-service switch-service issuer-service 2> /dev/null \
  | grep -c -e "$MAIN_PAN" || true)"
check "occurrences du PAN de test dans les journaux" 0 "$leaks"

summary
