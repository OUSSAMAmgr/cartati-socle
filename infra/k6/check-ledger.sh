#!/usr/bin/env bash
# Requêtes d'invariant après un test de charge (L17) : « 0 double débit », prouvé en base et non par le client.
# Usage : infra/k6/check-ledger.sh [RUN_ID]   (RUN_ID : affiché par authorization.js ; sans lui, seulement le global)
#
# Émetteur (C), sur TOUS les comptes :
#   I1  aucun mouvement en double (même opération, même type) dans ledger_entries
#   I2  provision du compte  = Σ HOLD − Σ RELEASE − Σ CAPTURE
#   I3  disponible + provision = Σ crédits (DEPOSIT, TOPUP, REFUND, TRANSFER_IN) − Σ débits (CAPTURE, TRANSFER_OUT)
# Paiements du test RUN_ID (commerçants « Charge k6 RUN_ID #n » de A) :
#   I4  chez C, une autorisation AUTORISEE a exactement une provision (HOLD) non libérée ; une autre n'en garde aucune
#   I5  A et C donnent la même décision AUTORISEE pour chaque transactionId (pas de débit sans paiement accepté)
#   I6  aucune autorisation chez C sans paiement chez A
#   I7  plus aucun paiement EN_ATTENTE chez A (tous résolus : décision ou reversal) : relancer plus tard sinon
# Sortie 0 si tous les compteurs sont nuls.
set -euo pipefail
infra_dir="$(cd "$(dirname "$0")/.." && pwd)"
run_id="${1:-}"
[[ -z "$run_id" || "$run_id" =~ ^[0-9a-f]{8}$ ]] || { echo "RUN_ID invalide : $run_id" >&2; exit 2; }

compose() { docker compose --project-directory "$infra_dir" "$@"; }
issuer_psql() { compose exec -T postgres-issuer psql -q -t -A -F '|' -v ON_ERROR_STOP=1 -U cartati -d cartati_issuer "$@"; }
acquirer_psql() { compose exec -T postgres-acquirer psql -q -t -A -v ON_ERROR_STOP=1 -U cartati -d cartati_acquirer "$@"; }

global_sql="
WITH sums AS (
  SELECT a.id, a.available, a.held,
    COALESCE(SUM(l.amount) FILTER (WHERE l.entry_type = 'HOLD'), 0)    AS hold,
    COALESCE(SUM(l.amount) FILTER (WHERE l.entry_type = 'RELEASE'), 0) AS rel,
    COALESCE(SUM(l.amount) FILTER (WHERE l.entry_type = 'CAPTURE'), 0) AS cap,
    COALESCE(SUM(l.amount) FILTER (WHERE l.entry_type IN ('DEPOSIT','TOPUP','REFUND','TRANSFER_IN')), 0) AS credit,
    COALESCE(SUM(l.amount) FILTER (WHERE l.entry_type = 'TRANSFER_OUT'), 0) AS tout
  FROM accounts a LEFT JOIN ledger_entries l ON l.account_id = a.id
  GROUP BY a.id, a.available, a.held)
SELECT 'I1', (SELECT count(*) FROM (SELECT 1 FROM ledger_entries GROUP BY operation_id, entry_type
                                    HAVING count(*) > 1) d)
UNION ALL SELECT 'I2', (SELECT count(*) FROM sums WHERE held <> hold - rel - cap)
UNION ALL SELECT 'I3', (SELECT count(*) FROM sums WHERE available + held <> credit - cap - tout)
UNION ALL SELECT 'comptes', (SELECT count(*) FROM accounts)
UNION ALL SELECT 'mouvements', (SELECT count(*) FROM ledger_entries);"

declare -A label=(
  [I1]="mouvements en double dans le ledger"
  [I2]="comptes dont la provision ne correspond pas au ledger"
  [I3]="comptes dont le solde ne correspond pas au ledger"
  [I4]="autorisations dont la provision ne correspond pas à la décision"
  [I5]="transactions AUTORISEE d'un côté seulement (A ≠ C)"
  [I6]="autorisations chez C sans paiement chez A"
  [I7]="paiements encore EN_ATTENTE chez A"
)
failed=0
report() {
  local key="$1" value="$2"
  if [ -n "${label[$key]:-}" ]; then
    if [ "$value" = 0 ]; then printf '   \033[32mOK\033[0m   %s %s : 0\n' "$key" "${label[$key]}"
    else printf '   \033[31mKO\033[0m   %s %s : %s\n' "$key" "${label[$key]}" "$value"; failed=1; fi
  else
    printf '        %s : %s\n' "$key" "$value"
  fi
}

printf '\033[1m== Invariants du ledger de l'"'"'émetteur (tous les comptes)\033[0m\n'
while IFS='|' read -r key value; do report "$key" "$value"; done < <(issuer_psql -c "$global_sql")

if [ -n "$run_id" ]; then
  printf '\n\033[1m== Paiements du test %s : A ↔ C\033[0m\n' "$run_id"
  payments="$(acquirer_psql -F ',' -c "
    SELECT p.transaction_id, p.status FROM payments p JOIN merchants m ON m.merchant_id = p.merchant_id
    WHERE m.name LIKE 'Charge k6 $run_id #%'")"
  merchants="$(acquirer_psql -c "SELECT merchant_id FROM merchants WHERE name LIKE 'Charge k6 $run_id #%'")"
  [ -n "$merchants" ] || { echo "aucun commerçant pour le test $run_id" >&2; exit 2; }
  flag="$(mktemp)"; trap 'rm -f "$flag"' EXIT
  {
    echo "CREATE TEMP TABLE a_payments (tx UUID PRIMARY KEY, status VARCHAR(20));"
    echo "CREATE TEMP TABLE a_merchants (id VARCHAR(64) PRIMARY KEY);"
    echo "COPY a_payments FROM STDIN WITH (FORMAT csv);"
    [ -n "$payments" ] && printf '%s\n' "$payments"
    echo '\.'
    echo "COPY a_merchants FROM STDIN;"
    printf '%s\n' "$merchants"
    echo '\.'
    cat <<'SQL'
WITH run AS (
  SELECT z.transaction_id, z.status,
    COUNT(*) FILTER (WHERE l.entry_type = 'HOLD')    AS holds,
    COUNT(*) FILTER (WHERE l.entry_type = 'RELEASE') AS releases
  FROM authorizations z LEFT JOIN ledger_entries l ON l.transaction_id = z.transaction_id
  WHERE z.merchant_id IN (SELECT id FROM a_merchants)
  GROUP BY z.transaction_id, z.status)
SELECT 'I4', (SELECT count(*) FROM run
              WHERE (status = 'AUTORISEE' AND (holds <> 1 OR releases <> 0))
                 OR (status <> 'AUTORISEE' AND holds <> releases))
UNION ALL SELECT 'I5', (SELECT count(*) FROM (
                 (SELECT tx FROM a_payments WHERE status = 'AUTORISEE'
                  EXCEPT SELECT transaction_id FROM run WHERE status = 'AUTORISEE')
                 UNION ALL
                 (SELECT transaction_id FROM run WHERE status = 'AUTORISEE'
                  EXCEPT SELECT tx FROM a_payments WHERE status = 'AUTORISEE')) d)
UNION ALL SELECT 'I6', (SELECT count(*) FROM run WHERE transaction_id NOT IN (SELECT tx FROM a_payments))
UNION ALL SELECT 'I7', (SELECT count(*) FROM a_payments WHERE status = 'EN_ATTENTE')
UNION ALL SELECT 'paiements chez A', (SELECT count(*) FROM a_payments)
UNION ALL SELECT 'dont AUTORISEE', (SELECT count(*) FROM a_payments WHERE status = 'AUTORISEE')
UNION ALL SELECT 'autorisations chez C', (SELECT count(*) FROM run)
UNION ALL SELECT 'provisions (HOLD) chez C', (SELECT COALESCE(SUM(holds), 0) FROM run);
SQL
  } | issuer_psql | while IFS='|' read -r key value; do
    if [ -n "$key" ]; then report "$key" "$value"; fi
    if [[ "$key" =~ ^I[0-9]$ && "$value" != 0 ]]; then echo KO > "$flag"; fi
  done
  [ -s "$flag" ] && failed=1
fi

[ "$failed" = 0 ] && printf '\n\033[32mInvariants respectés : 0 double débit\033[0m\n' \
  || printf '\n\033[31mInvariant violé (voir KO ci-dessus)\033[0m\n'
exit "$failed"
