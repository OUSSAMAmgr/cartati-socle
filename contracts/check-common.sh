#!/usr/bin/env bash
# Vérifie que le bloc « Types communs » (Amount, TransactionStatus, RefusalCode, Problem...) est identique
# dans les 5 contrats (dont events.yaml). Ajouter un code de refus = le modifier dans les 5 fichiers, même commit.
# Usage : contracts/check-common.sh   (code retour 1 si un contrat diverge)
set -euo pipefail
cd "$(dirname "$0")"

extract() {
  awk '/# ---- Types communs/{on=1} /# ---- Types propres/{on=0} on' "$1"
}

reference=issuer.yaml
status=0
for spec in acquirer.yaml switch.yaml token.yaml events.yaml; do
  if ! diff <(extract "$reference") <(extract "$spec") > /dev/null; then
    echo "ERREUR : les types communs de $spec diffèrent de $reference" >&2
    diff <(extract "$reference") <(extract "$spec") >&2 || true
    status=1
  fi
done
[ "$status" -eq 0 ] && echo "Types communs identiques dans les 5 contrats."
exit "$status"
