# Environnement d'intégration commun

Docker Compose de l'environnement commun, géré par la cellule DevOps (un référent par équipe).

```bash
cd cartati-socle/infra
cp .env.example .env              # remplir chaque mot de passe (Compose refuse de démarrer sinon)
scripts/gen-jwt-key.sh >> .env    # clé de signature des JWT (puis retirer la ligne JWT_PRIVATE_KEY= vide)
for v in ACQUIRER SWITCH TOKEN ISSUER; do echo "${v}_CLIENT_SECRET=$(openssl rand -hex 24)"; done  # à reporter
for v in PAN_ENCRYPTION_KEY PAN_HMAC_KEY SWITCH_CARD_HASH_KEY; do echo "$v=$(openssl rand -base64 32)"; done  # idem
docker compose up -d --build      # construit les images du socle et démarre tout
docker compose ps                 # tous les conteneurs doivent être « healthy »
docker compose down               # arrêt (les volumes sont conservés ; -v pour tout effacer)
```

## Contenu

| Conteneur | Image | Port hôte | Rôle |
|---|---|---|---|
| `nginx` | nginx:1.28-alpine | **8080** | Seul point d'entrée HTTP : répartit entre les répliques de la gateway |
| `gateway-service` ×2 | build `../gateway-service` | – | `deploy.replicas: 2`, jamais exposée directement |
| `discovery-service` | build `../discovery-service` | 127.0.0.1:8761 | Eureka (publié pour les services lancés sur l'hôte) |
| `user-service` | build `../user-service` | – | Utilisateurs, base `postgres-users` |
| `acquirer-service` | `cartati/acquirer-service` (profil `equipe-a`) | – | Équipe A, base `postgres-acquirer` |
| `switch-service`, `token-service` | (profil `equipe-b`) | – | Équipe B, bases `postgres-switch`, `postgres-token` |
| `issuer-service` | (profil `equipe-c`) | – | Équipe C, base `postgres-issuer` |
| `postgres-*` ×5 | postgres:16-alpine | – | **Une base par service**, aucune partagée |
| `kafka` | apache/kafka:3.9.1 | 127.0.0.1:9092 | KRaft un nœud ; conteneurs : `kafka:19092`, hôte : `localhost:9092` |
| `redis` | redis:7.4-alpine | 127.0.0.1:6379 | Rate limiting, cache BIN, compteurs de vélocité (mot de passe) |
| `jaeger` | jaegertracing/all-in-one:1.62.0 | 127.0.0.1:16686, 4317, 4318 | Traces (OTLP) |
| `prometheus` | prom/prometheus:v2.55.1 | 127.0.0.1:9090 | Découvre les cibles **par Eureka** (toutes les répliques) |
| `grafana` | grafana/grafana:11.3.0 | 127.0.0.1:3000 | Sources Prometheus et Jaeger provisionnées (dashboards : L16) |
| `autoheal` | willfarrell/autoheal:1.2.0 | – | Relance les conteneurs `unhealthy` étiquetés `autoheal=true` |
| `swagger-ui` | swaggerapi/swagger-ui:v5.17.14 (profil `demo`) | – (Nginx `/swagger/`) | Contrats de `contracts/`, « Try it out » via la gateway |

Seul Nginx écoute sur toutes les interfaces ; les autres ports sont liés à `127.0.0.1`.

## Choix de robustesse
- **Healthchecks partout** : sonde Actuator `/actuator/health/readiness` (dans le Dockerfile des services
  Spring), `pg_isready`, `redis-cli ping`, port Kafka (`nc -z`), `/-/healthy`, `/api/health`.
  Une sonde doit rester **légère** : une sonde trop lente (ex. une JVM lancée à chaque fois) produit de faux
  « unhealthy » et autoheal relance un service sain.
- **`depends_on: condition: service_healthy`** : user-service attend sa base et Eureka, la gateway attend
  Eureka, Nginx attend la gateway, les services d'équipe attendent Eureka, Kafka et Redis.
- **`restart: unless-stopped`** relance un conteneur dont le processus **s'arrête** (crash, OOM :
  `-XX:+ExitOnOutOfMemoryError`). **autoheal** relance un conteneur **vivant mais malade** (processus figé,
  pool épuisé) : Docker le marque `unhealthy` mais ne fait rien de plus, d'où ce conteneur.
- **Limites mémoire** (`deploy.resources.limits`) : une fuite dans un service ne fait pas tomber les autres ;
  la JVM dimensionne son tas à 75 % de la limite.
- **Réseaux** : `backend` est `internal` (aucune sortie vers l'extérieur : bases, user-service, services
  d'équipe) ; `edge` contient les conteneurs qui publient un port, plus la gateway, qui doit pouvoir joindre
  un service d'équipe lancé sur l'hôte (voir ci-dessous).
- **Nginx** : `resolve` relit le DNS Docker toutes les 10 s (répliques ajoutées ou relancées prises en compte),
  bascule vers l'autre gateway sur erreur/timeout, **ne rejoue jamais un POST** (pas de double débit),
  corps limité à 64 Ko, `/actuator` non exposé.
- **Arrêt gracieux** (`server.shutdown: graceful`) : `docker stop` laisse finir les requêtes en cours.

## Montée en charge
```bash
docker compose up -d --scale gateway-service=3     # Nginx voit la 3e réplique en ≤ 10 s
docker compose up -d --scale switch-service=2      # Eureka + Spring Cloud LoadBalancer répartissent
```
Possible uniquement pour un service **sans état** : aucune session en mémoire (JWT), tout l'état en base,
dans Kafka ou dans Redis. Deux répliques qui reçoivent la même requête produisent un seul effet grâce à la
contrainte unique sur `transaction_id` (idempotence), pas grâce à un verrou en mémoire.

## Services des équipes
Ils sont déclarés par **profil** et démarrent dès que leur image existe :
```bash
COMPOSE_PROFILES=equipe-c docker compose up -d --build       # ou dans .env
```
- Image par défaut `${REGISTRY}/<service>:${EQUIPE_X_TAG}` (publiée par la CI de l'équipe, lot L09).
- Build local : contexte `../../cartati-equipe-X`, fichier `<service>/Dockerfile`. Le contexte nommé
  **`socle`** (= ce dépôt) donne accès à `cartati-commons` pendant le build, sans copie dans le dépôt d'équipe :
  ```dockerfile
  COPY --from=socle pom.xml /socle/pom.xml
  COPY --from=socle cartati-commons /socle/cartati-commons
  RUN --mount=type=cache,target=/root/.m2 mvn -q -B -N -f /socle/pom.xml install \
   && mvn -q -B -f /socle/cartati-commons/pom.xml install -DskipTests
  ```
- Variables fournies : `EUREKA_URL`, `EUREKA_INSTANCE_PREFER_IP_ADDRESS`, `DB_URL`/`DB_USERNAME`/`DB_PASSWORD`,
  `SPRING_KAFKA_BOOTSTRAP_SERVERS=kafka:19092`, `SPRING_DATA_REDIS_HOST/PASSWORD`, `MANAGEMENT_OTLP_TRACING_ENDPOINT` (traces vers Jaeger).

## Observabilité (lot L16)
- **Jaeger** http://localhost:16686 : une trace par paiement (gateway → acquirer → switch → issuer, plus les
  événements Kafka). Recherche par tag `transactionId=<uuid>` ; le `trace=<traceId>` des logs ouvre
  `/trace/<traceId>`. Export par `MANAGEMENT_OTLP_TRACING_ENDPOINT` (`x-spring-env`), 20 000 traces en mémoire.
- **Grafana** http://localhost:3000 (admin / `GRAFANA_ADMIN_PASSWORD`) : dashboard provisionné
  `grafana/dashboards/cartati-overview.json` (dossier CARTATI, page d'accueil) : débit, erreurs 5xx, latence
  p95/p99 (entrante et appels sortants), issues des autorisations, refus par code et par règle anti-fraude, EN_ATTENTE
  par motif, état et taux d'échec des circuit breakers, bulkheads et timeouts, lag des consommateurs Kafka, outbox,
  lettres mortes (DLT), JVM et pool JDBC. Filtre « Service » (tag `application`). Modifié dans l'interface, il n'est
  pas sauvegardé : exporter le JSON et le remplacer dans le dépôt.
- **Prometheus** http://localhost:9090 : services découverts par Eureka (y compris répliques après `--scale`).

## Déploiement et scénarios e2e
- `scripts/deploy.sh <socle|equipe-a|equipe-b|equipe-c> <tag>` : écrit le tag dans `.env`, `docker compose pull`
  puis `up -d --wait`, retour arrière automatique si le service ne devient pas « healthy » (appelé en SSH par la
  CI, voir le README du dépôt). Images construites localement : `DEPLOY_PULL=0 scripts/deploy.sh equipe-c latest`.
- `e2e/run-all.sh` : scénarios HTTP de bout en bout (jalon 1 : paiement accepté, chaque refus, OTP, doublon,
  panne de l'émetteur) ; voir `e2e/README.md`.
- `k6/run.sh` : test de charge des autorisations (k6 en conteneur, montée jusqu'à 300/s) puis requêtes
  d'invariant « 0 double débit » sur les bases de A et C ; voir `k6/README.md`.
- Démonstration des contrats : `docker compose --profile demo up -d swagger-ui` → http://localhost:8080/swagger/.

## Développement d'une équipe contre l'environnement commun
Une équipe lance son service sur l'hôte (`mvn spring-boot:run`) avec ses dépendances locales
(`infra/docker-compose.local.yml` de son dépôt : sa base + stubs WireMock des autres équipes). Pour que la
gateway du socle le joigne, le service s'enregistre dans Eureka sous le nom `host.docker.internal` :
```bash
export EUREKA_INSTANCE_HOSTNAME=host.docker.internal EUREKA_INSTANCE_PREFER_IP_ADDRESS=false
```
Ne pas activer en même temps le profil Compose du même service (deux instances dans Eureka).

## Vérifications rapides
```bash
curl -s localhost:8080/nginx-health                                    # Nginx
curl -s -H 'Accept: application/json' localhost:8761/eureka/apps       # 2 GATEWAY-SERVICE + USER-SERVICE
curl -s localhost:9090/api/v1/targets                                  # cibles Prometheus « up »
docker compose logs nginx | grep -o 'upstream=[0-9.:]*' | sort | uniq -c   # répartition entre gateways
# Résilience
docker exec cartati-user-service-1 kill 1                              # crash → restart (RestartCount +1)
docker kill --signal=SIGSTOP cartati-gateway-service-1                 # figé → unhealthy → autoheal (~1 min)
docker compose logs autoheal
# Traçage : services qui ont envoyé des spans, puis traces d'un paiement (tag transactionId)
curl -s localhost:16686/api/services
curl -s 'localhost:16686/api/traces?service=acquirer-service&tags=%7B%22transactionId%22%3A%22<uuid>%22%7D'
```
Au tout premier démarrage, la gateway peut répondre 503 pendant ~30 s : le temps que son cache Eureka
voie user-service.
