#!/usr/bin/env bash
# Jalon 1 (L09) : premier paiement de bout en bout A → B → C sur l'environnement commun, sans front.
# Paiement accepté, chaque code de refus, OTP 3D Secure, doublon, contrôles d'entrée.
#
# Prérequis : stack commune démarrée avec les 3 services d'équipe (voir infra/e2e/README.md).
# Variables :
#   E2E_BASE_URL        défaut http://127.0.0.1:8080 (Nginx)
#   E2E_ADMIN_PHONE     défaut ADMIN_PHONE de infra/.env, sinon 0600000000
#   E2E_ADMIN_PASSWORD  défaut ADMIN_PASSWORD de infra/.env (mot de passe ACTUEL de l'admin)
#   E2E_SKIP_OUTAGE=1   ne pas arrêter issuer-service (scénario BANQUE_INDISPONIBLE, ~1 min)
set -euo pipefail
# shellcheck source=infra/e2e/lib.sh
. "$(dirname "$0")/lib.sh"

ADMIN_PHONE="${E2E_ADMIN_PHONE:-$(env_value ADMIN_PHONE)}"
ADMIN_PHONE="${ADMIN_PHONE:-0600000000}"
ADMIN_PASSWORD="${E2E_ADMIN_PASSWORD:-$(env_value ADMIN_PASSWORD)}"
[ -n "$ADMIN_PASSWORD" ] || die "E2E_ADMIN_PASSWORD non défini"

# ================================================================================================
prepare_world
issue_card MAIN 2000000 5000000            # plafonds maximaux de la banque : seul le solde limite
issue_card BLOCKED
issue_card EXPIRED
issue_card LIMITED 5000 20000               # 50,00 MAD par jour
info "compte $ACCOUNT_ID crédité de 100000 centimes, 4 cartes émises (BIN ${MAIN_PAN:0:6})"

# ================================================================================================
section "Paiement accepté (POS) : A → B → C, débit unique, même transactionId partout"
before="$(available)"
card_pay MAIN 12550 POS
check "201 Created" 201 "$HTTP_STATUS"
check "statut" AUTORISEE "$(field status)"
if [ -n "$(field authorizationCode)" ]; then pass "code d'autorisation $(field authorizationCode)"
else fail "code d'autorisation absent"; fi
check "PAN masqué dans la réponse" "${MAIN_PAN:0:6}******${MAIN_PAN: -4}" "$(field maskedPan)"
case "$HTTP_BODY" in *"$MAIN_PAN"*) fail "PAN complet dans la réponse de A";; *) pass "pas de PAN complet dans la réponse";; esac
AUTH_TX="$TX"; AUTH_BODY="$HTTP_BODY"; AUTH_REQUEST="$PAY_BODY"
check "solde disponible débité de 125,50 MAD" $((before - 12550)) "$(available)"

TOKEN="$MERCHANT_TOKEN" http GET "/api/acquirer/payments/$AUTH_TX"
check "statut relu chez A" AUTORISEE "$(field status)"
TOKEN="$ADMIN_TOKEN" http GET "/api/switch/transactions/$AUTH_TX"
check "journal du switch (B), même transactionId" "$AUTH_TX/AUTORISEE" "$(field transactionId)/$(field status)"

section "Doublon : même requête deux fois → une seule décision, un seul débit, même réponse"
before="$(available)"
TOKEN="$MERCHANT_TOKEN" http POST /api/acquirer/payments "$AUTH_REQUEST" "Idempotency-Key: $AUTH_TX"
check "statut HTTP rejoué" 201 "$HTTP_STATUS"
check "en-tête Idempotent-Replayed" true "$(header Idempotent-Replayed)"
check "corps identique à la première réponse" "$AUTH_BODY" "$HTTP_BODY"
check "aucun second débit" "$before" "$(available)"
pay "$AUTH_TX" "$MAIN_PAN" "$MAIN_MONTH" "$MAIN_YEAR" "$MAIN_CVV" 99999 POS
check "même transactionId, autre demande → 409" "409 IDEMPOTENCY_CONFLICT" "$HTTP_STATUS $(field code)"

# ================================================================================================
section "Refus : chaque code de refus de l'émetteur"
balance="$(available)"
card_pay MAIN $((balance + 100)) POS
check "SOLDE_INSUFFISANT (montant > disponible)" "201 REFUSEE SOLDE_INSUFFISANT" "$HTTP_STATUS $(field status) $(field refusalCode)"
check "solde inchangé après un refus" "$balance" "$(available)"

TOKEN="$ADMIN_TOKEN" http POST "/api/issuer/cards/$BLOCKED_ID/block" '{"reason":"TEMPORARY"}'
expect_status 200 "opposition temporaire"
card_pay BLOCKED 1000 POS
check "CARTE_BLOQUEE (opposition temporaire)" "201 REFUSEE CARTE_BLOQUEE" "$HTTP_STATUS $(field status) $(field refusalCode)"

# Une carte ne s'émet pas expirée : la date d'expiration est reculée en base (donnée de test uniquement),
# puis le paiement présente cette date, comme le ferait le porteur d'une vieille carte.
past="$(node -e 'const d=new Date();d.setUTCMonth(d.getUTCMonth()-1);process.stdout.write((d.getUTCMonth()+1)+" "+d.getUTCFullYear())')"
EXPIRED_MONTH="${past% *}"; EXPIRED_YEAR="${past#* }"
compose exec -T postgres-issuer psql -q -U cartati -d cartati_issuer -c \
  "UPDATE cards SET expiry_month = $EXPIRED_MONTH, expiry_year = $EXPIRED_YEAR WHERE id = '$EXPIRED_ID'" > /dev/null
card_pay EXPIRED 1000 POS
check "CARTE_EXPIREE (expirée le mois dernier)" "201 REFUSEE CARTE_EXPIREE" "$HTTP_STATUS $(field status) $(field refusalCode)"

card_pay LIMITED 6000 POS
check "PLAFOND_DEPASSE (60,00 > plafond jour 50,00)" "201 REFUSEE PLAFOND_DEPASSE" "$HTTP_STATUS $(field status) $(field refusalCode)"

pay "$(uuid)" "$MAIN_PAN" "$MAIN_MONTH" "$MAIN_YEAR" "$( [ "$MAIN_CVV" = 000 ] && echo 001 || echo 000 )" 1000 POS
check "FRAUDE_SUSPECTEE (CVV faux)" "201 REFUSEE FRAUDE_SUSPECTEE" "$HTTP_STATUS $(field status) $(field refusalCode)"

# ================================================================================================
section "OTP 3D Secure (ECOMMERCE)"
before="$(available)"
card_pay MAIN 4200 ECOMMERCE
OTP_TX="$TX"
check "demande d'OTP" "201 EN_ATTENTE OTP_REQUIRED" "$HTTP_STATUS $(field status) $(field pendingReason)"
check "pas de provision avant l'OTP" "$before" "$(available)"
code="$(otp_of "$OTP_TX")"
if [ -n "$code" ]; then pass "SMS reçu par le porteur (boîte simulée de C)"
else fail "aucun SMS d'OTP pour $OTP_TX"; fi
TOKEN="$MERCHANT_TOKEN" http POST "/api/acquirer/payments/$OTP_TX/otp" "{\"otp\":\"$code\"}"
check "bon code → AUTORISEE" AUTORISEE "$(field status)"
check "débit après l'OTP" $((before - 4200)) "$(available)"

card_pay MAIN 4200 ECOMMERCE
OTP_TX="$TX"
code="$(otp_of "$OTP_TX")"
wrong="$( [ "$code" = 000000 ] && echo 111111 || echo 000000 )"
for _ in 1 2 3; do
  TOKEN="$MERCHANT_TOKEN" http POST "/api/acquirer/payments/$OTP_TX/otp" "{\"otp\":\"$wrong\"}"
done
check "OTP_INVALIDE après 3 mauvais codes" "REFUSEE OTP_INVALIDE" "$(field status) $(field refusalCode)"
TOKEN="$MERCHANT_TOKEN" http POST "/api/acquirer/payments/$OTP_TX/otp" "{\"otp\":\"$code\"}"
check "le bon code arrive trop tard : décision inchangée" "REFUSEE OTP_INVALIDE" "$(field status) $(field refusalCode)"

# ================================================================================================
section "Contrôles d'entrée (A)"
pay "$(uuid)" 4111111111111111 12 2030 123 1000 POS
check "BIN inconnu du switch → 422 BIN_INCONNU" "422 BIN_INCONNU" "$HTTP_STATUS $(field code)"
pay "$(uuid)" 4532100000000011 12 2030 123 1000 POS
check "PAN invalide (Luhn) → 422 CARTE_INVALIDE" "422 CARTE_INVALIDE" "$HTTP_STATUS $(field code)"
TX="$(uuid)"
TOKEN="$MERCHANT_TOKEN" http POST /api/acquirer/payments \
  "{\"transactionId\":\"$TX\",\"merchantId\":\"$MERCHANT_ID\",\"amount\":12.5,\"channel\":\"POS\",\"card\":{\"pan\":\"$MAIN_PAN\",\"expiryMonth\":$MAIN_MONTH,\"expiryYear\":$MAIN_YEAR,\"cvv\":\"$MAIN_CVV\"}}" \
  "Idempotency-Key: $TX"
check "montant décimal 12.5 → 400" 400 "$HTTP_STATUS"
pay "$(uuid)" "$MAIN_PAN" "$MAIN_MONTH" "$MAIN_YEAR" "$MAIN_CVV" 1000 POS "$(uuid)"
check "Idempotency-Key ≠ transactionId → 400" 400 "$HTTP_STATUS"
TOKEN="" http POST /api/acquirer/payments "{}"
check "sans jeton → 401" 401 "$HTTP_STATUS"

# ================================================================================================
if [ "${E2E_SKIP_OUTAGE:-0}" = 1 ]; then
  section "BANQUE_INDISPONIBLE : ignoré (E2E_SKIP_OUTAGE=1)"
else
  section "BANQUE_INDISPONIBLE : émetteur arrêté"
  compose stop issuer-service > /dev/null 2>&1
  before_tx="$(uuid)"
  pay "$before_tx" "$MAIN_PAN" "$MAIN_MONTH" "$MAIN_YEAR" "$MAIN_CVV" 1000 POS
  check "émetteur injoignable → refus immédiat" "201 REFUSEE BANQUE_INDISPONIBLE" "$HTTP_STATUS $(field status) $(field refusalCode)"
  compose start issuer-service > /dev/null 2>&1
  info "redémarrage de issuer-service..."
  compose up -d --no-build --wait --wait-timeout 240 issuer-service > /dev/null 2>&1 || die "issuer-service ne redevient pas healthy"
  # Le switch retrouve l'émetteur (cache Eureka, circuit breaker) : on réessaie jusqu'à 90 s
  ok=""
  for _ in $(seq 1 30); do
    card_pay MAIN 100 POS
    if [ "$(field status)" = AUTORISEE ]; then ok=1; break; fi
    sleep 3
  done
  if [ -n "$ok" ]; then pass "émetteur revenu : paiement de nouveau AUTORISEE"
  else fail "le paiement n'est pas revenu à AUTORISEE en 90 s"; fi
fi

# ================================================================================================
section "Journaux : jamais de PAN complet (Nginx, gateway, A, B, C)"
leaks="$(compose logs --no-color --since 30m nginx gateway-service acquirer-service switch-service issuer-service \
  2> /dev/null | grep -c -e "$MAIN_PAN" -e "$BLOCKED_PAN" -e "$EXPIRED_PAN" -e "$LIMITED_PAN" || true)"
check "occurrences des PAN de test dans les journaux" 0 "$leaks"

summary
