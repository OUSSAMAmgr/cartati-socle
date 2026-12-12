#!/usr/bin/env bash
# Refuse un changement cassant des contrats : compare chaque spec de contracts/ à celle du dernier tag
# contracts-vX.Y.Z avec openapi-diff (image Docker openapitools/openapi-diff). Un changement incompatible
# (endpoint retiré, champ requis ajouté, type changé...) n'est accepté que si contracts/VERSION change de
# version MAJEURE par rapport au tag.
# Usage : contracts/check-compat.sh [tag de référence]   (défaut : le plus récent contracts-v*)
#   CONTRACTS_VERSION : version comparée (défaut : contenu de contracts/VERSION). La CI d'une équipe qui change
#   son épinglage extrait le nouveau tag puis compare à l'ancien : CONTRACTS_VERSION=1.2.0 check-compat.sh contracts-v1.1.0
#   CONTRACTS_SPECS : specs comparées (défaut : toutes), ex. « acquirer.yaml switch.yaml » pour l'équipe A
# Code retour : 0 compatible (ou majeure annoncée), 1 changement cassant, 2 erreur d'usage.
set -euo pipefail
cd "$(dirname "$0")"

image="openapitools/openapi-diff:2.1.0"
version="${CONTRACTS_VERSION:-$(tr -d '[:space:]' < VERSION)}"
[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "ERREUR : contracts/VERSION invalide : $version" >&2; exit 2; }

base="${1:-$(git tag --list 'contracts-v*' --sort=-v:refname | head -1)}"
if [ -z "$base" ]; then
  echo "Aucun tag contracts-v* : première version, rien à comparer."
  exit 0
fi
base_version="${base#contracts-v}"

work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/old" "$work/new"
# Chemin Windows pour Docker Desktop sous Git Bash ; inchangé ailleurs
mount="$work"
command -v cygpath > /dev/null && mount="$(cygpath -w "$work")"

breaking=()
changed=()
# shellcheck disable=SC2086 # liste de fichiers volontairement découpée
for spec in ${CONTRACTS_SPECS:-*.yaml}; do
  [ -f "$spec" ] || { echo "ERREUR : contrat inconnu : $spec" >&2; exit 2; }
  cp "$spec" "$work/new/$spec"
  if ! git show "$base:contracts/$spec" > "$work/old/$spec" 2> /dev/null; then
    echo "  $spec : nouveau contrat (absent de $base)"
    changed+=("$spec")
    continue
  fi
  if cmp -s "$work/old/$spec" "$spec"; then
    echo "  $spec : identique à $base"
    continue
  fi
  changed+=("$spec")
  if MSYS_NO_PATHCONV=1 docker run --rm -v "$mount:/specs:ro" "$image" \
       "/specs/old/$spec" "/specs/new/$spec" --fail-on-incompatible > "$work/$spec.txt" 2>&1; then
    echo "  $spec : compatible avec $base"
  else
    if grep -q "broke backward compatibility" "$work/$spec.txt"; then
      breaking+=("$spec")
      echo "  $spec : CHANGEMENT CASSANT par rapport à $base"
      sed -n '/What.s Changed/,$p' "$work/$spec.txt" | sed 's/^/      /'
    else
      echo "ERREUR : openapi-diff n'a pas pu comparer $spec" >&2
      cat "$work/$spec.txt" >&2
      exit 2
    fi
  fi
done

# Un contrat modifié doit annoncer une nouvelle version : la CI de main pose alors le tag contracts-v<VERSION>,
# que les équipes épinglent. Sans cela, le changement ne serait publié sous aucun tag.
if [ "${#changed[@]}" -gt 0 ] && [ "$version" = "$base_version" ]; then
  echo "REFUSÉ : ${changed[*]} modifié(s) depuis $base, mais contracts/VERSION vaut toujours $version." >&2
  exit 1
fi

if [ "${#breaking[@]}" -eq 0 ]; then
  echo "Contrats compatibles avec $base (VERSION $version)."
  exit 0
fi
if [ "${version%%.*}" -gt "${base_version%%.*}" ]; then
  echo "Changement cassant accepté : version majeure annoncée ($base_version -> $version)."
  exit 0
fi
echo "REFUSÉ : changement cassant (${breaking[*]}) sans nouvelle version majeure dans contracts/VERSION" \
     "($base_version -> $version). Rendre le changement compatible, ou passer en $((${base_version%%.*} + 1)).0.0." >&2
exit 1
