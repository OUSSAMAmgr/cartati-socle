#!/usr/bin/env bash
# Lance tous les scénarios e2e sur l'environnement commun et échoue si un seul échoue.
# Usage : infra/e2e/run-all.sh [--faults] [scénario...]   (défaut : tous, dans l'ordre ci-dessous)
#   --faults  ajoute le mode panne du switch (faults.sh, ~3 min) et la matrice opérations × pannes (matrix.sh, ~8 min)
# Variables : voir chaque scénario (E2E_BASE_URL, E2E_ADMIN_PASSWORD, E2E_SKIP_OUTAGE...).
set -uo pipefail
cd "$(dirname "$0")" || exit 2

# Un scénario par jalon ou lot ; les lots suivants ajoutent les leurs (L13, L14...).
scenarios=(jalon1.sh reversal.sh fraude.sh capture.sh reconciliation.sh wallet.sh front-api.sh)
faults=""
if [ "${1:-}" = "--faults" ]; then faults=1; shift; fi
[ "$#" -gt 0 ] && scenarios=("$@")
[ -n "$faults" ] && scenarios+=(faults.sh matrix.sh)

status=0
results=()
for scenario in "${scenarios[@]}"; do
  [ -x "$scenario" ] || { echo "Scénario introuvable : $scenario" >&2; exit 2; }
  start=$SECONDS
  if ./"$scenario"; then
    results+=("OK   $scenario ($((SECONDS - start)) s)")
  else
    results+=("KO   $scenario ($((SECONDS - start)) s)")
    status=1
  fi
done

printf '\n\033[1mScénarios e2e\033[0m\n'
printf '   %s\n' "${results[@]}"
exit "$status"
