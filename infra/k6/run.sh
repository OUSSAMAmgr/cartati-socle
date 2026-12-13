#!/usr/bin/env bash
# Lance authorization.js avec k6 en conteneur (image grafana/k6, rien à installer) sur le réseau de la stack,
# puis vérifie les invariants du ledger (check-ledger.sh) une fois les paiements EN_ATTENTE résolus.
#
# Usage : infra/k6/run.sh [arguments k6...]        ex. K6_RATE=100 K6_HOLD=2m infra/k6/run.sh
# Variables : celles de authorization.js (K6_*), plus
#   ADMIN_PASSWORD   mot de passe ACTUEL de l'admin (défaut : E2E_ADMIN_PASSWORD, puis ADMIN_PASSWORD de infra/.env)
#   K6_IMAGE         grafana/k6:latest      K6_NETWORK  cartati_edge (réseau de Nginx)
#   K6_SETTLE        attente maximale de la résolution des EN_ATTENTE avant le contrôle, en secondes (120)
# Résultats : infra/k6/results/<date>-<RUN_ID>.{log,json} (ignorés par Git).
set -uo pipefail
k6_dir="$(cd "$(dirname "$0")" && pwd)"
infra_dir="$(cd "$k6_dir/.." && pwd)"

env_value() { [ -f "$infra_dir/.env" ] && grep "^$1=" "$infra_dir/.env" | tail -1 | cut -d= -f2- | sed -e 's/^"//' -e 's/"$//'; }
ADMIN_PASSWORD="${ADMIN_PASSWORD:-${E2E_ADMIN_PASSWORD:-$(env_value ADMIN_PASSWORD)}}"
ADMIN_PHONE="${ADMIN_PHONE:-${E2E_ADMIN_PHONE:-$(env_value ADMIN_PHONE)}}"
[ -n "$ADMIN_PASSWORD" ] || { echo "ADMIN_PASSWORD non défini" >&2; exit 2; }

mkdir -p "$k6_dir/results"
stamp="$(date -u +%Y%m%dT%H%M%SZ)"
log="$k6_dir/results/$stamp.log"
# Git Bash (Windows) : chemin Windows pour le volume Docker, sans conversion automatique des arguments
mount_dir="$(cd "$k6_dir" && (pwd -W 2>/dev/null || pwd))"

env_args=(-e BASE_URL="${BASE_URL:-http://nginx:80}" -e ADMIN_PHONE="${ADMIN_PHONE:-0600000000}" -e ADMIN_PASSWORD)
for v in $(compgen -e | grep '^K6_' | grep -v -e '^K6_IMAGE$' -e '^K6_NETWORK$' -e '^K6_SETTLE$'); do env_args+=(-e "$v"); done

MSYS_NO_PATHCONV=1 docker run --rm -i --network "${K6_NETWORK:-cartati_edge}" \
  -v "$mount_dir:/scripts" -w /scripts "${env_args[@]}" "${K6_IMAGE:-grafana/k6:latest}" \
  run --quiet --summary-export "results/$stamp.json" "$@" authorization.js 2>&1 | tee "$log"
k6_status="${PIPESTATUS[0]}"

run_id="$(grep -o 'RUN_ID=[0-9a-f]\{8\}' "$log" | head -1 | cut -d= -f2)"
[ -n "$run_id" ] || { echo "RUN_ID introuvable dans $log (préparation échouée ?)" >&2; exit 2; }
mv "$log" "$k6_dir/results/$stamp-$run_id.log"
[ -f "$k6_dir/results/$stamp.json" ] && mv "$k6_dir/results/$stamp.json" "$k6_dir/results/$stamp-$run_id.json"

grep -q 'préparation terminée' "$k6_dir/results/$stamp-$run_id.log" \
  || { echo "préparation du test échouée : pas de contrôle du ledger" >&2; exit 2; }

# Les paiements restés EN_ATTENTE (timeout) se résolvent par le reversal ou la récupération de A : on attend
echo
deadline=$((SECONDS + ${K6_SETTLE:-120}))
while :; do
  if "$k6_dir/check-ledger.sh" "$run_id" > /dev/null 2>&1; then break; fi
  [ "$SECONDS" -lt "$deadline" ] || break
  echo "paiements encore en cours de résolution, nouveau contrôle dans 10 s..."
  sleep 10
done
"$k6_dir/check-ledger.sh" "$run_id"
ledger_status=$?

echo
echo "k6 : sortie $k6_status (seuils : 0 = respectés) · ledger : sortie $ledger_status · journal : results/$stamp-$run_id.log"
[ "$k6_status" = 0 ] && [ "$ledger_status" = 0 ]
