#!/usr/bin/env bash
# L15 : portefeuille mobile (token-service, équipe B) de bout en bout, sur l'environnement commun.
# Le téléphone ne reçoit qu'un token ; chaque paiement utilise un cryptogramme à usage unique. Le switch le fait
# vérifier par le token-service AVANT l'émetteur : un QR rejoué est refusé FRAUDE_SUSPECTEE sans débit.
# Le QR est encaissé par l'acquéreur (A, canal WALLET depuis CFL-82), comme le fera le terminal du front (L20) :
# A ne voit que le token ; le PAN masqué lui revient du switch après détokenisation.
#
# Prérequis : stack commune démarrée avec les 3 services d'équipe et token-service (voir infra/e2e/README.md).
# Variables : E2E_BASE_URL, E2E_ADMIN_PHONE, E2E_ADMIN_PASSWORD (voir jalon1.sh).
set -euo pipefail
# shellcheck source=infra/e2e/lib.sh
. "$(dirname "$0")/lib.sh"

ADMIN_PHONE="${E2E_ADMIN_PHONE:-$(env_value ADMIN_PHONE)}"
ADMIN_PHONE="${ADMIN_PHONE:-0600000000}"
ADMIN_PASSWORD="${E2E_ADMIN_PASSWORD:-$(env_value ADMIN_PASSWORD)}"
[ -n "$ADMIN_PASSWORD" ] || die "E2E_ADMIN_PASSWORD non défini"

# service_token <client_id> <variable du secret dans .env> : jeton client credentials (comme ServiceTokenProvider)
service_token() {
  local secret
  secret="$(env_value "$2")"
  [ -n "$secret" ] || die "$2 absent de infra/.env"
  curl -sS --max-time 15 -X POST "$E2E_BASE_URL/api/auth/token" \
    -H 'Content-Type: application/x-www-form-urlencoded' \
    --data-urlencode grant_type=client_credentials --data-urlencode "client_id=$1" \
    --data-urlencode "client_secret=$secret" | json access_token
}

# wallet_pay <transactionId> <montant> <token> <cryptogramme> <atc> : QR scanné par le terminal du commerçant (A)
wallet_pay() {
  TOKEN="$MERCHANT_TOKEN" http POST /api/acquirer/payments \
    "{\"transactionId\":\"$1\",\"merchantId\":\"$MERCHANT_ID\",\"amount\":$2,\"currency\":\"MAD\",\"channel\":\"WALLET\",\"wallet\":{\"token\":\"$3\",\"cryptogram\":\"$4\",\"atc\":$5}}" \
    "Idempotency-Key: $1"
}

# routed_to <transactionId> : émetteur qui a décidé, lu dans le journal du switch (A ne l'expose pas)
routed_to() {
  TOKEN="$ADMIN_TOKEN" http GET "/api/switch/transactions/$1"
  field issuerId
}

# new_qr <montant> : cryptogramme demandé par l'app du porteur (QR_CRYPTOGRAM, QR_ATC)
new_qr() {
  TOKEN="$CLIENT_TOKEN" http POST "/api/token/tokens/$WALLET_TOKEN/cryptograms" "{\"amount\":$1,\"currency\":\"MAD\"}"
  expect_status 201 "cryptogramme de $1 centimes"
  QR_CRYPTOGRAM="$(field cryptogram)"
  QR_ATC="$(field atc)"
}

# ================================================================================================
prepare_world
issue_card MAIN
ISSUER_TOKEN="$(service_token issuer-service ISSUER_CLIENT_SECRET)"
ACQUIRER_TOKEN="$(service_token acquirer-service ACQUIRER_CLIENT_SECRET)"
[ -n "$ISSUER_TOKEN" ] && [ -n "$ACQUIRER_TOKEN" ] || die "jetons de service indisponibles"
TOKEN="$CLIENT_TOKEN" http GET /api/issuer/cardholders/me
CARDHOLDER_ID="$(field id)"
CLIENT_USER_ID="$NEW_USER_ID"

# ================================================================================================
section "Provisioning : la carte entre dans le portefeuille (émetteur → token-service)"
PROVISION="{\"cardId\":\"$MAIN_ID\",\"cardholderId\":\"$CARDHOLDER_ID\",\"userId\":\"$CLIENT_USER_ID\",\"deviceId\":\"e2e-phone\",\"card\":{\"pan\":\"$MAIN_PAN\",\"expiryMonth\":$MAIN_MONTH,\"expiryYear\":$MAIN_YEAR}}"
TOKEN="$CLIENT_TOKEN" http POST /api/token/tokens "$PROVISION"
check "le porteur ne peut pas provisionner lui-même" 403 "$HTTP_STATUS"
TOKEN="$ISSUER_TOKEN" http POST /api/token/tokens "$PROVISION"
check "provisioning par l'émetteur" "201 ACTIVE" "$HTTP_STATUS $(field status)"
WALLET_TOKEN="$(field token)"
check "token de la plage réservée, PAN masqué" "990000 ${MAIN_PAN:0:6}******${MAIN_PAN:12}" \
  "${WALLET_TOKEN:0:6} $(field maskedPan)"
case "$HTTP_BODY" in *"$MAIN_PAN"*) fail "le PAN complet apparaît dans la réponse" ;; *) pass "aucun PAN complet dans la réponse" ;; esac
TOKEN="$ISSUER_TOKEN" http POST /api/token/tokens "$PROVISION"
check "provisioning rejoué : même token" "$WALLET_TOKEN" "$(field token)"
TOKEN="$CLIENT_TOKEN" http GET /api/token/tokens
check "le porteur voit son token" "200 $WALLET_TOKEN" "$HTTP_STATUS $(field 0.token)"

# ================================================================================================
section "Paiement WALLET : QR → acquéreur → switch → token-service → émetteur"
BEFORE="$(available)"
new_qr 2500
check "premier cryptogramme : ATC 1" 1 "$QR_ATC"
TX="$(uuid)"
wallet_pay "$TX" 2500 "$WALLET_TOKEN" "$QR_CRYPTOGRAM" "$QR_ATC"
check "paiement autorisé par l'acquéreur, canal WALLET" "201 AUTORISEE WALLET" \
  "$HTTP_STATUS $(field status) $(field channel)"
check "PAN masqué renvoyé par le switch (A n'avait que le token)" "${MAIN_PAN:0:6}******${MAIN_PAN:12}" "$(field maskedPan)"
case "$HTTP_BODY" in *"$QR_CRYPTOGRAM"*) fail "le cryptogramme apparaît dans la réponse" ;; *) pass "aucun cryptogramme dans la réponse" ;; esac
check "routé vers BANK_C" BANK_C "$(routed_to "$TX")"
check "solde débité une fois" "$((BEFORE - 2500))" "$(available)"
wallet_pay "$TX" 2500 "$WALLET_TOKEN" "$QR_CRYPTOGRAM" "$QR_ATC"
check "même QR scanné deux fois : réponse rejouée" "201 AUTORISEE true" "$HTTP_STATUS $(field status) $(header Idempotent-Replayed)"

# ================================================================================================
section "Rejeu : le même QR pour un autre paiement est refusé par le switch"
REPLAY_TX="$(uuid)"
wallet_pay "$REPLAY_TX" 2500 "$WALLET_TOKEN" "$QR_CRYPTOGRAM" "$QR_ATC"
check "QR rejoué → FRAUDE_SUSPECTEE" "201 REFUSEE FRAUDE_SUSPECTEE" "$HTTP_STATUS $(field status) $(field refusalCode)"
check "décidé avant l'émetteur" TOKEN_SERVICE "$(routed_to "$REPLAY_TX")"
check "solde inchangé" "$((BEFORE - 2500))" "$(available)"
new_qr 1000
wallet_pay "$(uuid)" 99900 "$WALLET_TOKEN" "$QR_CRYPTOGRAM" "$QR_ATC"
check "QR d'un autre montant → FRAUDE_SUSPECTEE" "REFUSEE FRAUDE_SUSPECTEE" "$(field status) $(field refusalCode)"
NEWER_CRYPTOGRAM="$QR_CRYPTOGRAM"; NEWER_ATC="$QR_ATC"
new_qr 1000
OLDER_CRYPTOGRAM="$NEWER_CRYPTOGRAM"; OLDER_ATC="$NEWER_ATC"
wallet_pay "$(uuid)" 1000 "$WALLET_TOKEN" "$QR_CRYPTOGRAM" "$QR_ATC"
check "QR le plus récent (ATC $QR_ATC) accepté" "AUTORISEE" "$(field status)"
wallet_pay "$(uuid)" 1000 "$WALLET_TOKEN" "$OLDER_CRYPTOGRAM" "$OLDER_ATC"
check "QR plus ancien (ATC $OLDER_ATC) après un plus récent → FRAUDE_SUSPECTEE" "REFUSEE FRAUDE_SUSPECTEE" \
  "$(field status) $(field refusalCode)"
check "solde : deux débits seulement" "$((BEFORE - 3500))" "$(available)"

# ================================================================================================
section "Cloisonnement : détokenisation interne, token suspendu"
TOKEN="$ACQUIRER_TOKEN" http POST /api/token/detokenize "{}"
check "détokenisation absente de la gateway" 404 "$HTTP_STATUS"
TOKEN="$CLIENT_TOKEN" http DELETE "/api/token/tokens/$WALLET_TOKEN"
check "le porteur retire la carte du portefeuille" 204 "$HTTP_STATUS"
TOKEN="$CLIENT_TOKEN" http POST "/api/token/tokens/$WALLET_TOKEN/cryptograms" '{"amount":1000}'
check "plus de cryptogramme pour un token suspendu" "409 TOKEN_INACTIF" "$HTTP_STATUS $(field code)"

summary
