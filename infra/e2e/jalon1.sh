#!/usr/bin/env bash
# Jalon 1 (L09) : premier paiement de bout en bout A → B → C sur l'environnement commun, sans front.
# Paiement accepté, chaque code de refus, OTP 3D Secure, doublon, contrôles d'entrée.
#
# Prérequis : stack commune démarrée avec les 3 services d'équipe (voir infra/e2e/README.md).
# Variables :
#   E2E_BASE_URL        défaut http://localhost:8080 (Nginx)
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

# pay <transactionId> <pan> <mois> <année> <cvv|""> <montant en centimes> <canal> [Idempotency-Key]
pay() {
  local cvv=""
  [ -n "$5" ] && cvv=",\"cvv\":\"$5\""
  PAY_BODY="{\"transactionId\":\"$1\",\"merchantId\":\"$MERCHANT_ID\",\"amount\":$6,\"currency\":\"MAD\",\"channel\":\"$7\",\"card\":{\"pan\":\"$2\",\"expiryMonth\":$3,\"expiryYear\":$4$cvv},\"orderReference\":\"E2E-$(digits 6)\"}"
  TOKEN="$MERCHANT_TOKEN" http POST /api/acquirer/payments "$PAY_BODY" "Idempotency-Key: ${8:-$1}"
}

# card_pay <variable de carte> <montant> <canal> : paiement avec les vraies données d'une carte émise
card_pay() {
  local prefix="$1"
  local pan="${prefix}_PAN" month="${prefix}_MONTH" year="${prefix}_YEAR" cvv="${prefix}_CVV"
  TX="$(uuid)"
  pay "$TX" "${!pan}" "${!month}" "${!year}" "${!cvv}" "$2" "$3"
}

available() {
  TOKEN="$ADMIN_TOKEN" http GET "/api/issuer/accounts/$ACCOUNT_ID"
  field available
}

# issue_card <préfixe> [plafond jour] [plafond mois] : émet une carte, garde PAN/CVV en mémoire seulement
issue_card() {
  local limits=""
  [ -n "${2:-}" ] && limits=",\"dailyLimit\":$2,\"monthlyLimit\":$3"
  TOKEN="$ADMIN_TOKEN" http POST /api/issuer/cards "{\"accountId\":\"$ACCOUNT_ID\"$limits}"
  expect_status 201 "émission de la carte $1"
  printf -v "${1}_ID" '%s' "$(field card.id)"
  printf -v "${1}_PAN" '%s' "$(field pan)"
  printf -v "${1}_CVV" '%s' "$(field cvv)"
  printf -v "${1}_MONTH" '%s' "$(field card.expiryMonth)"
  printf -v "${1}_YEAR" '%s' "$(field card.expiryYear)"
}

otp_of() {
  TOKEN="$CLIENT_TOKEN" http GET "/api/issuer/notifications?size=50"
  printf '%s' "$HTTP_BODY" | node -e '
    let s=""; process.stdin.on("data",d=>s+=d).on("end",()=>{
      const n=(JSON.parse(s).content||[]).find(x=>x.transactionId===process.argv[1]);
      const m=n && /(\d{6})/.exec(n.message); if (m) process.stdout.write(m[1]); });' "$1"
}

# ================================================================================================
section "Préparation : admin, commerçant (A), porteur, compte et cartes (C)"
http GET /nginx-health
[ "$HTTP_STATUS" = 200 ] || die "environnement commun injoignable sur $E2E_BASE_URL"
ADMIN_TOKEN="$(login "$ADMIN_PHONE" "$ADMIN_PASSWORD")"
info "admin connecté, préchauffage des services..."
TOKEN="$ADMIN_TOKEN" warmup /api/users/me /api/acquirer/merchants/me /api/issuer/cardholders/me \
  "/api/switch/transactions/$(uuid)"

create_user MERCHANT
MERCHANT_USER_ID="$NEW_USER_ID"; MERCHANT_TOKEN="$NEW_USER_TOKEN"
TOKEN="$ADMIN_TOKEN" http POST /api/acquirer/merchants \
  "{\"userId\":\"$MERCHANT_USER_ID\",\"name\":\"Boutique E2E\",\"country\":\"MA\",\"categoryCode\":\"5411\"}"
expect_status 201 "création du commerçant"
MERCHANT_ID="$(field merchantId)"
info "commerçant $MERCHANT_ID (utilisateur MERCHANT $MERCHANT_USER_ID)"

# Paiements « sonde » avec une carte inconnue du BIN de C : chauffent A → B → C (jetons de service, clients
# HTTP) sans toucher à aucun solde. C répond 404 CARTE_INCONNUE, que le switch traduit en FRAUDE_SUSPECTEE.
# Une sonde trop lente reste EN_ATTENTE (202) : c'est le comportement attendu, on recommence.
for _ in 1 2 3 4 5 6; do
  pay "$(uuid)" "$(luhn_pan 453210)" 12 2030 123 100 POS
  [ "$HTTP_STATUS" = 201 ] && break
done
check "sonde : carte inconnue de l'émetteur" "201 REFUSEE FRAUDE_SUSPECTEE" "$HTTP_STATUS $(field status) $(field refusalCode)"
pay "$(uuid)" "$(luhn_pan 453210)" 12 2030 123 100 POS

create_user CLIENT
CLIENT_TOKEN="$NEW_USER_TOKEN"
TOKEN="$ADMIN_TOKEN" http POST /api/issuer/cardholders \
  "{\"userId\":\"$NEW_USER_ID\",\"firstName\":\"Porteur\",\"lastName\":\"E2E\",\"phoneNumber\":\"$NEW_USER_PHONE\"}"
expect_status 201 "création du porteur"
ACCOUNT_ID="$(field accounts.0.id)"
TOKEN="$ADMIN_TOKEN" http POST "/api/issuer/accounts/$ACCOUNT_ID/deposits" "{\"depositId\":\"$(uuid)\",\"amount\":100000}"
expect_status 201 "versement de 1 000,00 MAD"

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
