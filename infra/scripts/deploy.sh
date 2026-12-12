#!/usr/bin/env bash
# Déploie une composante de l'environnement commun sur la machine qui l'héberge (appelé par la CI en SSH,
# workflow .github/workflows/deploy.yml, ou à la main).
#
# Usage : infra/scripts/deploy.sh <socle|equipe-a|equipe-b|equipe-c> <tag>
#   tag : SHA Git de l'image (7 à 40 caractères hexadécimaux), latest ou sprint-N
# Variables :
#   DEPLOY_PULL=0      ne pas tirer les images (images construites localement : REGISTRY=cartati)
#   DEPLOY_GIT_PULL=0  socle : ne pas mettre à jour le dépôt (git pull --ff-only) avant de déployer
#   DEPLOY_WAIT=300    secondes laissées aux conteneurs pour devenir « healthy »
#
# Le tag déployé est écrit dans infra/.env (SOCLE_TAG, EQUIPE_X_TAG) : le déploiement suivant d'une autre
# équipe ne ramène pas ce service à une ancienne version. Si les conteneurs ne deviennent pas « healthy »
# dans le délai, l'ancien tag est remis et redéployé (retour arrière), et le script échoue.
set -euo pipefail

component="${1:-}"
tag="${2:-}"
infra_dir="$(cd "$(dirname "$0")/.." && pwd)"
env_file="$infra_dir/.env"
wait_seconds="${DEPLOY_WAIT:-300}"

usage() { echo "Usage : $0 <socle|equipe-a|equipe-b|equipe-c> <tag>" >&2; exit 2; }

case "$component" in
  socle)    var=SOCLE_TAG;   services="discovery-service user-service gateway-service nginx" ;;
  equipe-a) var=EQUIPE_A_TAG; services="acquirer-service" ;;
  # token-service s'ajoute ici au lot L15 (son image n'existe pas encore)
  equipe-b) var=EQUIPE_B_TAG; services="switch-service" ;;
  equipe-c) var=EQUIPE_C_TAG; services="issuer-service" ;;
  *) usage ;;
esac
# Le tag arrive d'un événement externe (repository_dispatch) : liste blanche stricte, jamais interprété.
[[ "$tag" =~ ^([0-9a-f]{7,40}|latest|sprint-[0-9]+)$ ]] || { echo "ERREUR : tag invalide : $tag" >&2; usage; }
[ -f "$env_file" ] || { echo "ERREUR : $env_file absent (cp .env.example .env)" >&2; exit 1; }

# Écrit KEY=VALUE dans .env (remplace la ligne existante ou l'ajoute), sans toucher au reste du fichier.
set_env() {
  local key="$1" value="$2" tmp
  tmp="$(mktemp)"
  if grep -q "^${key}=" "$env_file"; then
    sed "s|^${key}=.*|${key}=${value}|" "$env_file" > "$tmp"
  else
    cat "$env_file" > "$tmp"
    printf '%s=%s\n' "$key" "$value" >> "$tmp"
  fi
  cat "$tmp" > "$env_file"   # garde les droits du fichier (secrets : chmod 600)
  rm -f "$tmp"
}

cd "$infra_dir"
if [ "$component" = socle ] && [ "${DEPLOY_GIT_PULL:-1}" != 0 ]; then
  git -C "$infra_dir/.." pull --ff-only --quiet
fi

previous="$(grep "^${var}=" "$env_file" | cut -d= -f2- || true)"
previous="${previous:-latest}"
echo "Déploiement de $component : $services ($var $previous -> $tag)"

deploy() {
  set_env "$var" "$1"
  if [ "${DEPLOY_PULL:-1}" != 0 ]; then
    # shellcheck disable=SC2086 # liste de services volontairement découpée
    docker compose pull --quiet $services
  fi
  # Nommer les services active leur profil (equipe-x) ; --wait attend l'état « healthy » (HEALTHCHECK)
  # shellcheck disable=SC2086
  docker compose up -d --no-build --wait --wait-timeout "$wait_seconds" $services
}

if deploy "$tag"; then
  echo "OK : $component en $tag"
  exit 0
fi

echo "ERREUR : $component en $tag ne devient pas healthy, retour à $previous" >&2
# shellcheck disable=SC2086
docker compose logs --tail 50 $services >&2 || true
if [ "$previous" != "$tag" ]; then
  deploy "$previous" || echo "ERREUR : le retour arrière vers $previous a aussi échoué" >&2
fi
exit 1
