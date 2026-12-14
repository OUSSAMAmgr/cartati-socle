#!/usr/bin/env bash
# Fonctions communes des scénarios e2e (sourcé par les scripts de infra/e2e/). Dépendances : bash, curl, node.
# Les appels passent tous par Nginx (point d'entrée public), donc par la gateway, comme un vrai client.
# shellcheck disable=SC2034 # variables lues par les scripts qui sourcent ce fichier

# 127.0.0.1 plutôt que localhost : pas de tentative IPv6 (::1), que Docker Desktop laisse parfois sans réponse
E2E_BASE_URL="${E2E_BASE_URL:-http://127.0.0.1:8080}"
E2E_INFRA_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"

PASSED=0
FAILED=0
FAILURES=()

# --- Affichage et assertions ---------------------------------------------------------------------
section() { printf '\n\033[1m== %s\033[0m\n' "$*"; }
info()    { printf '   %s\n' "$*"; }
pass()    { PASSED=$((PASSED + 1)); printf '   \033[32mOK\033[0m   %s\n' "$*"; }
fail()    { FAILED=$((FAILED + 1)); FAILURES+=("$*"); printf '   \033[31mKO\033[0m   %s\n' "$*"; }
die()     { printf '\033[31mERREUR : %s\033[0m\n' "$*" >&2; exit 2; }

# check <description> <attendu> <obtenu>
check() {
  if [ "$2" = "$3" ]; then pass "$1 ($3)"; else fail "$1 : attendu « $2 », obtenu « $3 »"; fi
}

summary() {
  printf '\n\033[1mRésultat : %d OK, %d KO\033[0m\n' "$PASSED" "$FAILED"
  for f in "${FAILURES[@]}"; do printf '   - %s\n' "$f"; done
  [ "$FAILED" -eq 0 ]
}

# --- JSON (node : présent sur les postes et les runners GitHub ; jq ne l'est pas partout) ---------
# json <chemin> : lit un JSON sur l'entrée standard et affiche la valeur (chemin : a.b.0.c) ; vide si absente
json() {
  node -e '
    let s = ""; process.stdin.on("data", d => s += d).on("end", () => {
      let v; try { v = JSON.parse(s); } catch { process.exit(0); }
      for (const k of process.argv[1].split(".").filter(Boolean)) { v = v == null ? undefined : v[k]; }
      if (v === undefined || v === null) process.exit(0);
      process.stdout.write(typeof v === "object" ? JSON.stringify(v) : String(v));
    });' "$1"
}

uuid() { node -e 'process.stdout.write(require("crypto").randomUUID())'; }
digits() { node -e 'const n=+process.argv[1];let s="";for(let i=0;i<n;i++)s+=Math.floor(Math.random()*10);process.stdout.write(s)' "$1"; }

# --- HTTP ----------------------------------------------------------------------------------------
# http <MÉTHODE> <chemin> [corps JSON] [en-têtes supplémentaires "Nom: valeur"...]
# Remplit HTTP_STATUS, HTTP_BODY et HTTP_HEADERS ; le jeton courant est $TOKEN (vide : pas d'Authorization).
http() {
  local method="$1" path="$2" body="${3:-}"
  shift 3 2>/dev/null || shift $#
  local args=(-sS -X "$method" "$E2E_BASE_URL$path" -D "$E2E_TMP/headers" -o "$E2E_TMP/body" -w '%{http_code}'
              --max-time 30 -H 'Accept: application/json, application/problem+json')
  [ -n "${TOKEN:-}" ] && args+=(-H "Authorization: Bearer $TOKEN")
  [ -n "$body" ] && args+=(-H 'Content-Type: application/json' --data-binary "$body")
  local h
  for h in "$@"; do args+=(-H "$h"); done
  # Fichiers vidés avant l'appel : un échec réseau ne doit pas montrer la réponse de la requête précédente.
  rm -f "$E2E_TMP/body" "$E2E_TMP/headers"
  # Échec réseau (refus, délai) : curl écrit lui-même 000 pour %{http_code} et sort en erreur.
  HTTP_STATUS="$(curl "${args[@]}")" || true
  HTTP_STATUS="${HTTP_STATUS:-000}"
  HTTP_BODY="$(cat "$E2E_TMP/body" 2>/dev/null || true)"
  HTTP_HEADERS="$(tr -d '\r' < "$E2E_TMP/headers" 2>/dev/null || true)"
}

# header <nom> : valeur d'un en-tête de la dernière réponse (insensible à la casse)
header() { printf '%s\n' "$HTTP_HEADERS" | grep -i "^$1:" | tail -1 | cut -d: -f2- | sed 's/^ *//'; }

field() { printf '%s' "$HTTP_BODY" | json "$1"; }

# expect_status <code> <contexte> : arrête le script si une étape de préparation échoue
expect_status() {
  [ "$HTTP_STATUS" = "$1" ] || die "$2 : HTTP $HTTP_STATUS (attendu $1) : $HTTP_BODY"
}

# warmup <chemin>... : GET répétés (jeton $TOKEN) jusqu'à 4 réponses non 5xx d'affilée, donc sur chaque réplique
# de la gateway. Sur une stack fraîche, la première requête vers un service (JVM froide, JWKS, pools) peut
# dépasser le délai de Nginx : on ne doit pas le découvrir sur un POST, qui n'est jamais rejoué.
warmup() {
  local path deadline ok
  for path in "$@"; do
    deadline=$((SECONDS + 180)); ok=0
    while [ "$ok" -lt 4 ]; do
      http GET "$path"
      case "$HTTP_STATUS" in 000|5*) ok=0 ;; *) ok=$((ok + 1)) ;; esac
      [ "$SECONDS" -lt "$deadline" ] || die "$path ne répond pas (HTTP $HTTP_STATUS) après 180 s"
    done
  done
}

# luhn_pan <préfixe> : PAN de 16 chiffres valide au sens de Luhn (préfixe complété au hasard)
luhn_pan() {
  node -e '
    let p = process.argv[1]; while (p.length < 15) p += Math.floor(Math.random() * 10);
    let sum = 0;
    for (let i = 0; i < 15; i++) { let d = +p[14 - i]; if (i % 2 === 0) { d *= 2; if (d > 9) d -= 9; } sum += d; }
    process.stdout.write(p + ((10 - sum % 10) % 10));' "$1"
}

# --- Comptes -------------------------------------------------------------------------------------
# login <téléphone> <mot de passe> : affiche l'accessToken (vide si refusé)
# Relancé sur 5xx : au premier appel d'une stack fraîche, une JVM froide peut dépasser le délai de Nginx.
login() {
  local attempt
  for attempt in 1 2 3; do
    TOKEN="" http POST /api/auth/login "{\"phoneNumber\":\"$1\",\"password\":\"$2\"}"
    [ "${HTTP_STATUS:0:1}" = 5 ] || break
    sleep 2
  done
  expect_status 200 "connexion de $1"
  [ "$(field passwordChangeRequired)" = "false" ] \
    || die "le compte $1 doit changer son mot de passe provisoire avant le test"
  field accessToken
}

# create_user <rôle> : crée un utilisateur avec le jeton $ADMIN_TOKEN, remplace son mot de passe provisoire
# et remplit NEW_USER_ID, NEW_USER_PHONE, NEW_USER_PASSWORD, NEW_USER_TOKEN.
create_user() {
  local role="$1" phone national temp password
  phone="06$(digits 8)"
  national="E2E$(digits 8)"
  password="E2e-$(digits 6)-Mdp"
  TOKEN="$ADMIN_TOKEN" http POST /api/users "{\"phoneNumber\":\"$phone\",\"firstName\":\"E2E\",\"lastName\":\"$role\",\"nationalId\":\"$national\",\"role\":\"$role\"}"
  expect_status 201 "création d'un utilisateur $role"
  NEW_USER_ID="$(field user.id)"
  temp="$(field temporaryPassword)"
  # Premier login : jeton sans rôle, seul le changement de mot de passe est permis
  TOKEN="" http POST /api/auth/login "{\"phoneNumber\":\"$phone\",\"password\":\"$temp\"}"
  expect_status 200 "premier login $role"
  TOKEN="$(field accessToken)" http POST /api/auth/change-password \
    "{\"currentPassword\":\"$temp\",\"newPassword\":\"$password\"}"
  [ "${HTTP_STATUS:0:1}" = 2 ] || die "changement du mot de passe $role : HTTP $HTTP_STATUS $HTTP_BODY"
  NEW_USER_PHONE="$phone"
  NEW_USER_PASSWORD="$password"
  NEW_USER_TOKEN="$(login "$phone" "$password")"
}

# --- Données de l'environnement ------------------------------------------------------------------
# env_value <CLÉ> : valeur dans infra/.env (vide si absente)
env_value() {
  [ -f "$E2E_INFRA_DIR/.env" ] || return 0
  grep "^$1=" "$E2E_INFRA_DIR/.env" | tail -1 | cut -d= -f2- | sed -e 's/^"//' -e 's/"$//'
}

compose() { docker compose --project-directory "$E2E_INFRA_DIR" "$@"; }

E2E_TMP="$(mktemp -d)"
trap 'rm -rf "$E2E_TMP"' EXIT

# --- Paiements (A) et banque émettrice (C) : partagés par les scénarios ------------------------------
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

# prepare_world : admin connecté (ADMIN_TOKEN), services préchauffés, commerçant (MERCHANT_ID, MERCHANT_TOKEN),
# porteur (CLIENT_TOKEN, CLIENT_PHONE, CLIENT_PASSWORD) et compte crédité de 1 000,00 MAD (ACCOUNT_ID). Les cartes sont émises par le scénario.
prepare_world() {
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
  CLIENT_TOKEN="$NEW_USER_TOKEN"; CLIENT_PHONE="$NEW_USER_PHONE"; CLIENT_PASSWORD="$NEW_USER_PASSWORD"
  TOKEN="$ADMIN_TOKEN" http POST /api/issuer/cardholders \
    "{\"userId\":\"$NEW_USER_ID\",\"firstName\":\"Porteur\",\"lastName\":\"E2E\",\"phoneNumber\":\"$NEW_USER_PHONE\"}"
  expect_status 201 "création du porteur"
  ACCOUNT_ID="$(field accounts.0.id)"
  TOKEN="$ADMIN_TOKEN" http POST "/api/issuer/accounts/$ACCOUNT_ID/deposits" "{\"depositId\":\"$(uuid)\",\"amount\":100000}"
  expect_status 201 "versement de 1 000,00 MAD"
}
