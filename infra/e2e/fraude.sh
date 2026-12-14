#!/usr/bin/env bash
# L11 : anti-fraude du switch sur l'environnement commun. Chaque règle (montant inhabituel, pays incohérent,
# vélocité) refuse FRAUDE_SUSPECTEE sans appeler l'émetteur : aucun débit, aucune provision.
#
# Prérequis : stack commune démarrée avec les 3 services d'équipe (voir infra/e2e/README.md).
# Variables : E2E_BASE_URL, E2E_ADMIN_PHONE, E2E_ADMIN_PASSWORD (voir jalon1.sh).
# Seuils supposés : défauts du switch (10 000,00 MAD, 20 demandes par carte et par minute, 1 h entre pays).
set -euo pipefail
# shellcheck source=infra/e2e/lib.sh
. "$(dirname "$0")/lib.sh"

ADMIN_PHONE="${E2E_ADMIN_PHONE:-$(env_value ADMIN_PHONE)}"
ADMIN_PHONE="${ADMIN_PHONE:-0600000000}"
ADMIN_PASSWORD="${E2E_ADMIN_PASSWORD:-$(env_value ADMIN_PASSWORD)}"
[ -n "$ADMIN_PASSWORD" ] || die "E2E_ADMIN_PASSWORD non défini"

journal() {
  TOKEN="$ADMIN_TOKEN" http GET "/api/switch/transactions/$1"
  printf '%s %s' "$(field status)" "$(field refusalCode)"
}

# ================================================================================================
prepare_world
issue_card MAIN 2000000 5000000
issue_card TRAVEL 2000000 5000000
issue_card VELO 2000000 5000000
MA_MERCHANT_ID="$MERCHANT_ID"; MA_MERCHANT_TOKEN="$MERCHANT_TOKEN"

section "Préparation : second commerçant, en France"
create_user MERCHANT
FR_MERCHANT_TOKEN="$NEW_USER_TOKEN"
TOKEN="$ADMIN_TOKEN" http POST /api/acquirer/merchants \
  "{\"userId\":\"$NEW_USER_ID\",\"name\":\"Boutique Paris E2E\",\"country\":\"FR\",\"categoryCode\":\"5411\"}"
expect_status 201 "création du commerçant français"
FR_MERCHANT_ID="$(field merchantId)"
info "commerçants $MA_MERCHANT_ID (MA) et $FR_MERCHANT_ID (FR)"
as_merchant() { MERCHANT_ID="$1"; MERCHANT_TOKEN="$2"; }

# ================================================================================================
section "Montant inhabituel (> 10 000,00 MAD)"
before="$(available)"
card_pay MAIN 1000001 POS
check "refus sans appel à l'émetteur" "201 REFUSEE FRAUDE_SUSPECTEE" "$HTTP_STATUS $(field status) $(field refusalCode)"
check "journal du switch" "REFUSEE FRAUDE_SUSPECTEE" "$(journal "$TX")"
check "solde intact" "$before" "$(available)"
card_pay MAIN 1000 POS
check "montant normal sur la même carte" "AUTORISEE" "$(field status)"

# ================================================================================================
section "Pays incohérent : même carte au Maroc puis en France dans l'heure"
card_pay TRAVEL 500 POS
check "paiement au Maroc" "AUTORISEE" "$(field status)"
before="$(available)"
as_merchant "$FR_MERCHANT_ID" "$FR_MERCHANT_TOKEN"
card_pay TRAVEL 500 POS
check "paiement en France 1 min après" "201 REFUSEE FRAUDE_SUSPECTEE" "$HTTP_STATUS $(field status) $(field refusalCode)"
check "solde intact" "$before" "$(available)"
card_pay MAIN 600 POS
check "MAIN, vue au Maroc elle aussi, est refusée en France" "REFUSEE FRAUDE_SUSPECTEE" "$(field status) $(field refusalCode)"
as_merchant "$MA_MERCHANT_ID" "$MA_MERCHANT_TOKEN"
card_pay TRAVEL 500 POS
check "le refus n'a pas déplacé la carte : le porteur paie toujours au Maroc" "AUTORISEE" "$(field status)"

# ================================================================================================
section "Vélocité : plus de 20 demandes par minute sur une carte (rafale concurrente)"
# Rafale de 21 paiements CONCURRENTS sur la même carte : la fenêtre (1 min, fixe) ne peut pas expirer pendant le
# test, et le compteur Redis (INCR atomique) doit laisser passer exactement 20 demandes, quel que soit l'ordre.
# Sur une machine chargée, un paiement peut rester EN_ATTENTE (émetteur au-delà de 5 s) : il compte aussi, et son
# reversal le termine ANNULEE sans débit.
before="$(available)"
burst="$E2E_TMP/burst"; mkdir -p "$burst"
for i in $(seq 1 21); do
  tx="$(uuid)"
  body="{\"transactionId\":\"$tx\",\"merchantId\":\"$MERCHANT_ID\",\"amount\":100,\"currency\":\"MAD\",\"channel\":\"POS\",\"card\":{\"pan\":\"$VELO_PAN\",\"expiryMonth\":$VELO_MONTH,\"expiryYear\":$VELO_YEAR,\"cvv\":\"$VELO_CVV\"}}"
  curl -sS --max-time 30 -o "$burst/$i.json" -X POST "$E2E_BASE_URL/api/acquirer/payments" \
    -H "Authorization: Bearer $MERCHANT_TOKEN" -H 'Content-Type: application/json' \
    -H "Idempotency-Key: $tx" --data-binary "$body" 2> /dev/null &
done
wait
authorized=0; fraud=0; pending=()
for f in "$burst"/*.json; do
  outcome="$(json status < "$f") $(json refusalCode < "$f")"
  case "$outcome" in
    "AUTORISEE ") authorized=$((authorized + 1)) ;;
    "REFUSEE FRAUDE_SUSPECTEE") fraud=$((fraud + 1)) ;;
    "EN_ATTENTE "*) pending+=("$(json transactionId < "$f")") ;;
    *) info "issue inattendue : $outcome $(cat "$f")" ;;
  esac
done
info "rafale : $authorized AUTORISEE, ${#pending[@]} EN_ATTENTE, $fraud FRAUDE_SUSPECTEE"
check "exactement une demande refusée par la vélocité" 1 "$fraud"
check "les 20 autres passent (autorisées ou en attente)" 20 $((authorized + ${#pending[@]}))
card_pay VELO 100 POS
check "22e demande dans la minute : refusée aussi" "REFUSEE FRAUDE_SUSPECTEE" "$(field status) $(field refusalCode)"
for tx in "${pending[@]}"; do
  for _ in $(seq 1 45); do
    TOKEN="$MERCHANT_TOKEN" http GET "/api/acquirer/payments/$tx"
    [ "$(field status)" != EN_ATTENTE ] && break
    sleep 2
  done
  check "paiement resté EN_ATTENTE terminé par le reversal" ANNULEE "$(field status)"
done
check "débit des seuls paiements autorisés ($authorized)" $((before - authorized * 100)) "$(available)"
card_pay MAIN 100 POS
check "les autres cartes ne sont pas touchées" "AUTORISEE" "$(field status)"

# ================================================================================================
section "Journaux et Redis : jamais de PAN complet"
leaks="$(compose logs --no-color --since 30m acquirer-service switch-service issuer-service 2> /dev/null \
  | grep -c -e "$MAIN_PAN" -e "$TRAVEL_PAN" -e "$VELO_PAN" || true)"
check "occurrences des PAN de test dans les journaux" 0 "$leaks"
redis_password="$(env_value REDIS_PASSWORD)"
keys="$(compose exec -T redis redis-cli --no-auth-warning -a "$redis_password" --scan --pattern 'cartati:switch:fraud:*' 2> /dev/null || true)"
if [ -n "$keys" ]; then pass "compteurs anti-fraude présents dans Redis"; else fail "aucun compteur anti-fraude dans Redis"; fi
check "PAN dans les clés Redis" 0 "$(printf '%s\n' "$keys" | grep -c -e "$MAIN_PAN" -e "$TRAVEL_PAN" -e "$VELO_PAN" || true)"

summary
