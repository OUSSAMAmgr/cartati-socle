#!/usr/bin/env bash
# L17B : l'API telle que le front (L18 à L23) va la consommer, de bout en bout par Nginx et la gateway.
#   CORS (app Android Capacitor, front A), X-Trace-Id, boutique par session de paiement (sans jeton dans le
#   navigateur du client), espace commerçant (liste, historique), console du switch (journal, circuits),
#   app porteur (opérations, portefeuille, PAN après ré-authentification).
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

APP_ORIGIN="http://localhost:8100"

# has_tx <transactionId> : « oui » si la page JSON courante (content[]) contient ce paiement
has_tx() {
  printf '%s' "$HTTP_BODY" | node -e '
    let s=""; process.stdin.on("data",d=>s+=d).on("end",()=>{
      const c=(JSON.parse(s).content||[]); process.stdout.write(c.some(x=>x.transactionId===process.argv[1])?"oui":"non"); });' "$1"
}

# statuses : suite de statusHistory, motif d'attente compris (ex. EN_ATTENTE,EN_ATTENTE:OTP_REQUIRED,AUTORISEE)
statuses() {
  printf '%s' "$HTTP_BODY" | node -e '
    let s=""; process.stdin.on("data",d=>s+=d).on("end",()=>{
      process.stdout.write((JSON.parse(s).statusHistory||[]).map(x=>x.status+(x.pendingReason?":"+x.pendingReason:"")).join(",")); });'
}

# token_age <jwt> : secondes écoulées depuis le claim iat
token_age() {
  node -e '
    const p=JSON.parse(Buffer.from(process.argv[1].split(".")[1],"base64url").toString());
    process.stdout.write(String(Math.floor(Date.now()/1000)-p.iat));' "$1"
}

# ================================================================================================
prepare_world
issue_card MAIN
CLIENT_SINCE_LOGIN_TOKEN="$CLIENT_TOKEN"

# ================================================================================================
section "CORS et traçage : ce que le navigateur et l'app mobile exigent"
TOKEN="" http OPTIONS /api/issuer/cardholders/me "" "Origin: $APP_ORIGIN" "Access-Control-Request-Method: POST" \
  "Access-Control-Request-Headers: authorization,content-type,idempotency-key"
check "preflight de l'app porteur accepté" "200 $APP_ORIGIN" "$HTTP_STATUS $(header Access-Control-Allow-Origin)"
TOKEN="" http OPTIONS /api/acquirer/checkout/sessions "" "Origin: http://localhost:4200" \
  "Access-Control-Request-Method: POST" "Access-Control-Request-Headers: content-type,x-merchant-key"
check "preflight de la boutique (front A) accepté" "200 http://localhost:4200" \
  "$HTTP_STATUS $(header Access-Control-Allow-Origin)"
TOKEN="" http OPTIONS /api/issuer/cardholders/me "" "Origin: http://site-pirate.example" \
  "Access-Control-Request-Method: POST"
check "preflight d'une origine inconnue refusé" 403 "$HTTP_STATUS"
TOKEN="$CLIENT_TOKEN" http GET /api/issuer/cardholders/me "" "Origin: $APP_ORIGIN"
TRACE_ID="$(header X-Trace-Id)"
if printf '%s' "$TRACE_ID" | grep -qE '^[0-9a-f]{32}$'; then pass "X-Trace-Id dans la réponse ($TRACE_ID)"
else fail "X-Trace-Id absent ou invalide : « $TRACE_ID »"; fi
case "$(header Access-Control-Expose-Headers)" in
  *X-Trace-Id*) pass "X-Trace-Id lisible par le navigateur (Access-Control-Expose-Headers)" ;;
  *) fail "X-Trace-Id absent de Access-Control-Expose-Headers : $(header Access-Control-Expose-Headers)" ;;
esac

# ================================================================================================
section "Boutique : session de paiement (aucun jeton commerçant dans le navigateur du client)"
TOKEN="$MERCHANT_TOKEN" http GET /api/acquirer/merchants/me
PK="$(field publishableKey)"
check "clé publiable du commerçant" pk_ "${PK:0:3}"
TOKEN="" http POST /api/acquirer/checkout/sessions '{"amount":4200,"currency":"MAD","orderReference":"CMD-E2E"}' \
  "X-Merchant-Key: pk_0000000000000000000000000000dead"
check "clé publiable inconnue refusée" "401 CLE_MARCHAND_INVALIDE" "$HTTP_STATUS $(field code)"
TOKEN="" http POST /api/acquirer/checkout/sessions '{"amount":4200,"currency":"MAD","orderReference":"CMD-E2E"}' \
  "X-Merchant-Key: $PK"
check "session ouverte avec la clé publiable, jamais en cache" "201 no-store" "$HTTP_STATUS $(header Cache-Control)"
SESSION_ID="$(field sessionId)"; CHECKOUT_TOKEN="$(field checkoutToken)"; SESSION_TX="$(field transactionId)"
check "transactionId généré par l'acquéreur" 36 "${#SESSION_TX}"
TOKEN="" http GET "/api/acquirer/checkout/sessions/$SESSION_ID"
check "session illisible sans son jeton" "401 JETON_SESSION_INVALIDE" "$HTTP_STATUS $(field code)"
CARD_JSON="{\"pan\":\"$MAIN_PAN\",\"expiryMonth\":$MAIN_MONTH,\"expiryYear\":$MAIN_YEAR,\"cvv\":\"$MAIN_CVV\"}"
BEFORE="$(available)"
TOKEN="" http POST "/api/acquirer/checkout/sessions/$SESSION_ID/pay" "{\"amount\":1,\"card\":$CARD_JSON}" \
  "X-Checkout-Token: $CHECKOUT_TOKEN"
check "paiement de la session : OTP demandé" "201 EN_ATTENTE OTP_REQUIRED" \
  "$HTTP_STATUS $(field status) $(field pendingReason)"
check "montant modifié par le client ignoré : celui de la session" "$SESSION_TX 4200" \
  "$(field transactionId) $(field amount)"
TOKEN="" http POST "/api/acquirer/checkout/sessions/$SESSION_ID/pay" "{\"card\":$CARD_JSON}" \
  "X-Checkout-Token: $CHECKOUT_TOKEN"
check "double clic sur « Payer » : même paiement rejoué" "$SESSION_TX true" \
  "$(field transactionId) $(header Idempotent-Replayed)"
code="$(otp_of "$SESSION_TX")"
[ -n "$code" ] || die "OTP de la session introuvable dans la boîte SMS du porteur"
TOKEN="" http POST "/api/acquirer/checkout/sessions/$SESSION_ID/otp" "{\"otp\":\"$code\"}" \
  "X-Checkout-Token: $CHECKOUT_TOKEN"
check "OTP saisi sur la page de paiement" "200 AUTORISEE" "$HTTP_STATUS $(field status)"
TOKEN="" http GET "/api/acquirer/checkout/sessions/$SESSION_ID" "" "X-Checkout-Token: $CHECKOUT_TOKEN"
check "écran « en attente » : statut final lu par la session" "AUTORISEE" "$(field payment.status)"
check "un seul débit malgré le double clic" "$((BEFORE - 4200))" "$(available)"

# ================================================================================================
section "Espace commerçant : liste filtrable et historique des statuts"
TOKEN="$MERCHANT_TOKEN" http GET "/api/acquirer/payments?status=AUTORISEE&size=100"
check "le paiement de la boutique apparaît (AUTORISEE)" "200 oui" "$HTTP_STATUS $(has_tx "$SESSION_TX")"
TOKEN="$MERCHANT_TOKEN" http GET "/api/acquirer/payments?minAmount=5000&size=100"
check "filtre montant minimal 50,00 : absent" non "$(has_tx "$SESSION_TX")"
TOKEN="$MERCHANT_TOKEN" http GET "/api/acquirer/payments/$SESSION_TX"
check "historique : reçu, OTP demandé, autorisé" "EN_ATTENTE,EN_ATTENTE:OTP_REQUIRED,AUTORISEE" "$(statuses)"
TOKEN="$CLIENT_TOKEN" http GET /api/acquirer/payments
check "un porteur n'a pas accès à la liste" 403 "$HTTP_STATUS"

# ================================================================================================
section "Console du switch : journal et circuits"
TOKEN="$ADMIN_TOKEN" http GET "/api/switch/transactions?transactionId=$SESSION_TX"
check "recherche par transactionId" "200 AUTORISEE BANK_C" \
  "$HTTP_STATUS $(field content.0.status) $(field content.0.issuerId)"
TOKEN="$ADMIN_TOKEN" http GET "/api/switch/transactions?merchantId=$MERCHANT_ID&status=AUTORISEE&size=100"
check "recherche par commerçant et statut" oui "$(has_tx "$SESSION_TX")"
TOKEN="$MERCHANT_TOKEN" http GET /api/switch/transactions
check "journal fermé au commerçant" 403 "$HTTP_STATUS"
TOKEN="$ADMIN_TOKEN" http GET /api/switch/admin/circuits
BANK_C_STATE="$(printf '%s' "$HTTP_BODY" | node -e '
  let s="";process.stdin.on("data",d=>s+=d).on("end",()=>{const c=JSON.parse(s).find(x=>x.issuerId==="BANK_C");
  process.stdout.write(c?c.state:"");});')"
check "état du circuit vers BANK_C" "200 CLOSED" "$HTTP_STATUS $BANK_C_STATE"

# ================================================================================================
section "App porteur : opérations, portefeuille, PAN après ré-authentification"
TOKEN="$CLIENT_TOKEN" http GET "/api/issuer/accounts/$ACCOUNT_ID/operations"
check "dernière opération : le paiement de la boutique" "200 $SESSION_TX AUTORISEE 4200" \
  "$HTTP_STATUS $(field content.0.transactionId) $(field content.0.status) $(field content.0.amount)"
check "avec le commerçant" "Boutique E2E" "$(field content.0.merchantName)"

TOKEN="$CLIENT_TOKEN" http POST "/api/issuer/cards/$MAIN_ID/wallet" '{"deviceId":"e2e-front-phone"}'
check "carte ajoutée au portefeuille" "201 ACTIVE" "$HTTP_STATUS $(field status)"
WALLET_TOKEN="$(field token)"
case "$HTTP_BODY" in *"$MAIN_PAN"*) fail "le PAN complet apparaît dans la réponse" ;; *) pass "aucun PAN complet dans la réponse" ;; esac
TOKEN="$CLIENT_TOKEN" http POST "/api/issuer/cards/$MAIN_ID/wallet" '{"deviceId":"e2e-front-phone"}'
check "ajout répété : même token" "$WALLET_TOKEN" "$(field token)"
TOKEN="$CLIENT_TOKEN" http POST "/api/token/tokens/$WALLET_TOKEN/cryptograms" '{"amount":1500,"currency":"MAD"}'
expect_status 201 "cryptogramme du QR"
QR="{\"token\":\"$WALLET_TOKEN\",\"cryptogram\":\"$(field cryptogram)\",\"atc\":$(field atc)}"
QR_TX="$(uuid)"
TOKEN="$MERCHANT_TOKEN" http POST /api/acquirer/payments \
  "{\"transactionId\":\"$QR_TX\",\"merchantId\":\"$MERCHANT_ID\",\"amount\":1500,\"currency\":\"MAD\",\"channel\":\"WALLET\",\"wallet\":$QR}" \
  "Idempotency-Key: $QR_TX"
check "QR scanné par le terminal du commerçant" "201 AUTORISEE ${MAIN_PAN:0:6}******${MAIN_PAN:12}" \
  "$HTTP_STATUS $(field status) $(field maskedPan)"

AGE="$(token_age "$CLIENT_SINCE_LOGIN_TOKEN")"
if [ "$AGE" -le 125 ]; then
  info "attente de $((126 - AGE)) s : le jeton du porteur doit dater de plus de 120 s"
  sleep $((126 - AGE))
fi
TOKEN="$CLIENT_SINCE_LOGIN_TOKEN" http POST "/api/issuer/cards/$MAIN_ID/reveal"
check "PAN refusé avec un jeton de plus de 120 s" "403 REAUTHENTIFICATION_REQUISE" "$HTTP_STATUS $(field code)"
FRESH_TOKEN="$(login "$CLIENT_PHONE" "$CLIENT_PASSWORD")"
TOKEN="$FRESH_TOKEN" http POST "/api/issuer/cards/$MAIN_ID/reveal"
check "PAN affiché juste après la saisie du mot de passe" "200 no-store" "$HTTP_STATUS $(header Cache-Control)"
check "c'est bien le PAN de la carte" ok "$([ "$(field pan)" = "$MAIN_PAN" ] && echo ok || echo différent)"
TOKEN="$ADMIN_TOKEN" http POST "/api/issuer/cards/$MAIN_ID/reveal"
check "réservé au porteur (pas au back-office)" 403 "$HTTP_STATUS"

summary
