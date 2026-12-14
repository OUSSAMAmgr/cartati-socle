#!/usr/bin/env bash
# Génère la clé privée RSA 2048 de signature des JWT (user-service) au format attendu par JWT_PRIVATE_KEY :
# PKCS#8 DER encodé en base64 sur une seule ligne (pratique dans un .env ou un GitHub Secret).
#   infra/scripts/gen-jwt-key.sh >> infra/.env
# La clé publique n'est jamais à distribuer à la main : user-service la publie dans /.well-known/jwks.json.
set -euo pipefail
key=$(openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 2>/dev/null \
  | openssl pkcs8 -topk8 -nocrypt -outform DER | base64 | tr -d '\n\r')
echo "JWT_PRIVATE_KEY=${key}"
