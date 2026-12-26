# cartati-socle : plateforme commune CARTATI

Socle backend commun aux trois équipes (cellule DevOps). Il est issu du socle Bankati fourni.

| Module | Port | Rôle |
|---|---|---|
| `discovery-service` | 8761 | Annuaire Eureka : chaque service s'y enregistre |
| `gateway-service` | 8080 | Point d'entrée unique (Spring Cloud Gateway) : validation JWT, suppression des en-têtes d'identité forgés, routage `lb://`, identifiant de corrélation |
| `user-service` | 8081 | Utilisateurs (ADMIN, AGENT, CLIENT, MERCHANT, RESILIENCE_TESTER), connexion, JWT RS256 + JWKS, blocage après 5 échecs |
| `cartati-commons` | – | Bibliothèque partagée par les 3 équipes (voir ci-dessous) |
| `contracts/` | – | Contrats OpenAPI des 4 APIs, source de vérité unique, tag `contracts-vX.Y.Z` (voir `contracts/README.md`) |
| `infra/` | – | Environnement commun Docker Compose (Nginx + 2 gateways, une base par service, Kafka, Redis, Jaeger, Prometheus, Grafana, autoheal) : voir `infra/README.md` |

## Prérequis
- Java 21, Maven 3.9+
- Docker Desktop (pour PostgreSQL)
- Windows : Git Bash pour les commandes ci-dessous

## Configuration (`.env`)
```bash
cp .env.example .env    # puis remplir DB_PASSWORD et ADMIN_PASSWORD
```
| Variable | Défaut | Usage |
|---|---|---|
| `DB_NAME` | `bankati_users` | base créée par le conteneur PostgreSQL |
| `DB_USERNAME` | `cardflow` | même défaut dans `docker-compose.yml` et `user-service/application.yml` |
| `DB_PASSWORD` | (obligatoire) | Compose refuse de démarrer sans (`${DB_PASSWORD:?...}`) |
| `DB_PORT` | `5432` | port publié sur l'hôte ; à changer si un PostgreSQL local occupe déjà 5432 |
| `ADMIN_PHONE` / `ADMIN_PASSWORD` | – | administrateur créé au premier démarrage (mot de passe à changer à la 1re connexion) |
| `JWT_PRIVATE_KEY` | (vide : clé éphémère) | clé privée RSA de signature des JWT, une ligne : `infra/scripts/gen-jwt-key.sh` ; **obligatoire** dans `infra/` (toutes les répliques signent avec la même clé) |

`.env` n'est jamais commité (voir `.gitignore`).

> **Piège :** Docker Compose donne priorité aux variables du shell sur `.env`. Si `DB_PASSWORD` existe déjà
> dans l'environnement Windows, c'est cette valeur que reçoit le conteneur. Vérifier avec `echo $DB_PASSWORD`.

## Lancement en local
```bash
# 1. Base de données
docker compose up -d postgres            # attendre l'état "healthy" : docker compose ps

# 2. Compilation, tests, installation locale (publie aussi cartati-commons à partir du lot L02)
mvn -q install

# 3. Services, dans cet ordre (un terminal chacun) ; charger d'abord .env : set -a; . ./.env; set +a
mvn -pl discovery-service spring-boot:run
mvn -pl user-service spring-boot:run     # Flyway applique les migrations puis crée l'administrateur
mvn -pl gateway-service spring-boot:run
```
Si `DB_PORT` ≠ 5432 : `export DB_URL=jdbc:postgresql://localhost:$DB_PORT/bankati_users`.
Pour lancer user-service sans Eureka : `export EUREKA_CLIENT_ENABLED=false`.

- Eureka : http://localhost:8761
- Swagger UI de user-service : http://localhost:8081/swagger-ui.html
- Santé : http://localhost:8081/actuator/health · métriques : `/actuator/prometheus`

Toute la plateforme en conteneurs (sans Maven) : `cd infra && docker compose up -d --build` (voir `infra/README.md`).

## Images Docker
Un `Dockerfile` multi-stage par service (`discovery-service/`, `gateway-service/`, `user-service/`), contexte = racine du dépôt :
```bash
docker build -f user-service/Dockerfile -t cartati/user-service .
```
- Étape 1 `maven:3.9-eclipse-temurin-21` : `mvn -pl <service> -am package` (cache `~/.m2` BuildKit), puis
  découpage du jar en couches Spring Boot (dépendances / loader / snapshots / application).
- Étape 2 `eclipse-temurin:21-jre-alpine` : JRE seul, utilisateur **non-root** `cartati`,
  `-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError` (le tas suit la limite mémoire du conteneur).
- `HEALTHCHECK` sur `/actuator/health/readiness` (sondes liveness/readiness activées) : utilisé par
  `depends_on: service_healthy` et par autoheal. Arrêt gracieux (`server.shutdown: graceful`).
- Les tests ne tournent pas dans l'image (`-DskipTests`) : c'est le rôle de `mvn verify` en CI.

## Base de données
Le schéma est versionné par **Flyway** (`user-service/src/main/resources/db/migration`) et Hibernate est en
`ddl-auto: validate`. Toute évolution du schéma = un nouveau fichier `V<n>__<description>.sql`, jamais la
modification d'une migration déjà appliquée. Les tests rejouent les mêmes migrations sur H2 (mode PostgreSQL).

## Parcours de test (via la gateway, port 8080)
```bash
GW=http://localhost:8080
login() { curl -s -X POST $GW/api/auth/login -H 'Content-Type: application/json' \
  -d "{\"phoneNumber\":\"$1\",\"password\":\"$2\"}" | sed -E 's/.*"accessToken":"([^"]+)".*/\1/'; }

# 1. Première connexion de l'administrateur : passwordChangeRequired=true, jeton SANS rôle
TOKEN=$(login 0600000000 '<ADMIN_PASSWORD>')
curl -s $GW/api/users/me -H "Authorization: Bearer $TOKEN"        # 403 PASSWORD_CHANGE_REQUIRED

# 2. Changement de mot de passe obligatoire (seul endpoint ouvert avec ce jeton), puis reconnexion
curl -s -X POST $GW/api/auth/change-password -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"currentPassword":"<ADMIN_PASSWORD>","newPassword":"Admin-Nouveau-2026"}'
ADMIN=$(login 0600000000 Admin-Nouveau-2026)

# 3. Création d'un agent (le serveur renvoie un mot de passe provisoire)
curl -s -X POST $GW/api/users -H "Authorization: Bearer $ADMIN" -H 'Content-Type: application/json' \
  -d '{"phoneNumber":"0612345678","firstName":"Sara","lastName":"Alaoui","nationalId":"AB123456","role":"AGENT"}'

# Sans jeton → 401 UNAUTHENTICATED ; un X-User-Id forgé est supprimé par la gateway et ignoré partout
curl -s -i $GW/api/users -H "X-User-Id: <uuid de l'admin>"

# 4. Un agent ne peut créer que des CLIENT : role=AGENT → 403 FORBIDDEN_OPERATION

# 5. Blocage : 5 mauvais mots de passe → les 4 premiers 401 INVALID_CREDENTIALS, le 5e 403 ACCOUNT_BLOCKED
for i in 1 2 3 4 5; do curl -s -X POST $GW/api/auth/login -H 'Content-Type: application/json' \
  -d '{"phoneNumber":"0612345678","password":"mauvais"}'; echo; done
```

## Jetons (JWT RS256)
`POST /api/auth/login` renvoie `accessToken` (JWT RS256, **15 min**), `refreshToken` (opaque, **8 h**),
`tokenType=Bearer`, `expiresIn` (s), plus `userId`, `role`, `passwordChangeRequired`.

| Claim | Contenu |
|---|---|
| `iss` / `aud` | `cartati-user-service` / `cartati` (vérifiés par la gateway et les services) |
| `sub` | id (UUID) de l'utilisateur |
| `roles` | `["MERCHANT"]`… ; **vide** tant que le mot de passe provisoire n'est pas changé |
| `pwd_change_required` | `true`, présent seulement avec un mot de passe provisoire |
| `iat`, `exp`, `jti` | émission, expiration, identifiant unique |

- **RS256** : seul user-service a la clé privée (`JWT_PRIVATE_KEY`) ; tout le monde vérifie avec la clé
  publique de `GET /.well-known/jwks.json` (`kid` = empreinte RFC 7638, cache 5 min). Un service qui vérifie ne
  peut pas fabriquer de jeton, contrairement à HS256 (secret partagé).
- **Refresh token** : `POST /api/auth/refresh {"refreshToken":…}` → nouvelle paire ; le jeton présenté est
  **consommé** (UPDATE atomique, une seule session sort de 10 requêtes simultanées). Rejouer un jeton déjà
  consommé révoque **toutes** les sessions de l'utilisateur (vol probable). Stocké en base sous forme
  d'empreinte SHA-256 uniquement. `POST /api/auth/logout` le révoque ; bloquer un compte révoque ses sessions
  (l'access token en cours expire au plus tard 15 min après).

## Routes de la gateway (`gateway-service/application.yml`, vérifiées par `GatewayRoutesTest`)
| Préfixe | Service (Eureka) | Usage |
|---|---|---|
| `/api/auth/**`, `/api/users/**`, `/.well-known/jwks.json` | `user-service` | connexion, utilisateurs, clés publiques |
| `/api/acquirer/**` | `acquirer-service` (équipe A) | boutique, terminal, espace commerçant (paiements, OTP, statut) |
| `/api/switch/**` | `switch-service` (équipe B) | console du switch (journal, mode panne) |
| `/api/issuer/**` | `issuer-service` (équipe C) | back-office émetteur, app porteur (cartes, SMS simulés) |

Les appels entre services (A→B, B→C) ne passent pas par la gateway (réseau interne, jeton de service) ; chaque
service revérifie les rôles. Ajouter une route = un commit dans ce dépôt.

## Règles de sécurité
- **Identité = JWT uniquement** (lot L04). L'ancien en-tête `X-User-Id` (déclaré par l'appelant, donc
  falsifiable) n'est plus lu. La **gateway** valide le jeton (401/403 avant tout service), **supprime** tout
  en-tête `X-User-*` / `X-Auth-*` reçu du client, puis ajoute `X-User-Id` (sub) et `X-User-Roles` tirés du jeton
  (informatifs : logs, traces). Chaque **service revalide** le JWT transmis dans `Authorization` (défense en
  profondeur : un appel qui contourne la gateway n'obtient rien).
- **Rate limiting** (gateway, Redis, seau à jetons partagé par les répliques) : par `sub` du JWT (utilisateur,
  commerçant, service) 100 req/s, rafale 200 ; sur `/api/auth/**` par IP (`X-Real-IP` posé par Nginx) 5 req/s,
  rafale 20. Dépassement : **429** ProblemDetail `RATE_LIMITED` + `Retry-After`, en-têtes `X-RateLimit-*`.
  Redis en panne : on laisse passer (fail-open). Réglable par `RATE_LIMIT_API_*` / `RATE_LIMIT_AUTH_*`.
- **Jetons de service** (appels entre services) : `POST /api/auth/token` (formulaire OAuth 2.0
  `grant_type=client_credentials&client_id=…&client_secret=…`) → JWT de 5 min, `sub` = service,
  `roles: ["SERVICE"]`. Secrets (≥ 32 caractères) par `ACQUIRER|SWITCH|TOKEN|ISSUER_CLIENT_SECRET`, comparés en
  temps constant. Côté appelant, cartati-commons fournit `ServiceTokenProvider` (cache, un seul
  renouvellement à la fois) et `ServiceTokenInterceptor` à poser sur le `RestClient`, activés par
  `CARTATI_SERVICEAUTH_CLIENTID` / `CLIENTSECRET` / `TOKENURI`.
- La gateway exige un jeton portant au moins un rôle ; publics : `/api/auth/login|refresh|logout|token`,
  `/.well-known/jwks.json`, santé. Le JWKS est gardé en mémoire : user-service peut tomber sans que la
  validation s'arrête (relu seulement si un `kid` inconnu apparaît, lors d'une rotation de clé).
- Blocage après 5 échecs consécutifs (`failed_login_attempts`, UPDATE atomique, remise à zéro au succès).
  Numéro inconnu et mauvais mot de passe renvoient la même erreur ; un compte bloqué n'est révélé
  (`ACCOUNT_BLOCKED`) qu'à la tentative qui le bloque ou avec le bon mot de passe.
- Aucun mot de passe, CIN ou secret dans les logs ; secrets uniquement dans l'environnement.

## cartati-commons (bibliothèque partagée)
Publiée par `mvn install` (dépôt Maven local), puis par la CI (GitHub Packages). Les équipes la déclarent
avec `com.cardflow:cartati-commons:${cartati-commons.version}` ; il n'en existe qu'une copie.

| Élément | Rôle |
|---|---|
| `money.Money` | `BigDecimal` à 2 décimales ; `ofCents(long)` / `toCents()` ; refuse 12.345 (jamais d'arrondi silencieux) |
| `transaction.TransactionStatus` | Machine à états : `canTransitionTo`, `transitionTo` (409 `TRANSITION_INTERDITE`) |
| `transaction.RefusalCode` | Les 7 codes de refus communs |
| `card.Luhn`, `card.PanMasker` | Clé de Luhn ; masquage `411111******1111`, BIN, 4 derniers chiffres |
| `logging.PanMaskingConverter` | `%mask(...)` Logback : PAN 13-19 chiffres et champs `cvv`/`otp`/`pin`/`password` masqués |
| `logback-spring.xml` (fourni) | Tout service qui dépend de commons masque ses logs sans config (UUID et id de trace jamais masqués) ; horodatage UTC, `tx=`, `corr=` et `trace=` |
| `web.TransactionIdFilter` | `X-Transaction-Id` (UUID, à défaut le baggage `transactionId`) → MDC `transactionId`, tag du span serveur, baggage sortant + en-tête de réponse (auto-configuré) |
| `tracing.TransactionTracing` | Traçage (L16) : `TransactionContext.open(id)` tague le span courant `transactionId=<id>` et met l'id en baggage W3C, transmis par les `RestClient.Builder` de Spring et par Kafka |
| `web.TransactionIdPropagationInterceptor` | À poser sur les `RestClient` : MDC → `X-Transaction-Id` sortant |
| `error.BusinessException`, `CartatiExceptionHandler` | Base des erreurs ; ProblemDetail avec `code`, `timestamp`, `transactionId` |
| `config.CartatiJackson` | Auto-configuré : `12.5` ou `"1250"` vers un `long` → 400, `null` ≠ 0, dates ISO 8601 UTC |
| `security.CartatiSecurityAutoConfiguration` | Auto-configuré : Resource Server JWT RS256 (JWKS de user-service), sans état, **jeton + au moins un rôle exigés partout** sauf santé/métriques/Swagger ; 401 `UNAUTHENTICATED`, 403 `FORBIDDEN_OPERATION` / `PASSWORD_CHANGE_REQUIRED` en ProblemDetail ; `@PreAuthorize` actif |
| `security.CartatiPrincipal` | `CartatiPrincipal.current()` : `subject`, `roles`, `userId()`, `isService()` tirés du JWT (jamais de `X-User-Id`) |
| `security.CartatiJwt`, `CartatiRoles` | Règles de validation partagées avec la gateway (RS256, `exp`, `iss`, `aud`), noms des claims et des rôles |

Côté service : `@RestControllerAdvice class GlobalExceptionHandler extends CartatiExceptionHandler {}`,
montants en `Long` + `@NotNull @Positive` dans les DTO, règles de rôle par `@PreAuthorize("hasRole('MERCHANT')")`.

| Propriété (`cartati.security.*`) | Défaut | Usage |
|---|---|---|
| `jwt.jwk-set-uri` (env `CARTATI_SECURITY_JWT_JWKSETURI`) | `http://localhost:8080/.well-known/jwks.json` (via la gateway, service lancé sur l'hôte) | Compose : `http://user-service:8081/.well-known/jwks.json` |
| `jwt.public-key` | – | clé publique fixe (base64 X.509) à la place du JWKS : tests |
| `jwt.issuer` / `jwt.audience` | `cartati-user-service` / `cartati` | claims exigés |
| `public-paths` / `authenticated-paths` | – | chemins sans jeton / avec jeton mais sans rôle exigé |

Tests d'un service : `spring-security-test`, `mockMvc.perform(get(...).with(jwt().authorities(new SimpleGrantedAuthority("ROLE_MERCHANT"))))`.

### Kafka : outbox, consommateurs idempotents, DLT (`com.cartati.commons.kafka`, lot L10)
Actif dès que le service dépend de `spring-kafka` (dépendance optionnelle de commons) ; l'outbox en plus s'il a
une base (`JdbcTemplate`). Messages et topics : contrat `contracts/events.yaml`.

| Élément | Rôle |
|---|---|
| `CartatiKafkaAutoConfiguration` | Producteur **`acks=all` + `enable.idempotence=true` imposés** ; consommateur `auto.offset.reset=earliest`, offsets validés après traitement ; `DefaultErrorHandler` : `retry.attempts` reprises puis `<topic>.DLT`, `InvalidEventException` → DLT sans reprise |
| `OutboxWriter.enqueue(topic, event)` | INSERT dans `outbox_events` **dans la transaction métier** (`MANDATORY`) : état et événement validés ou annulés ensemble |
| `OutboxRelay` | Publie les lignes non publiées dans l'ordre (`FOR UPDATE SKIP LOCKED`, sûr à plusieurs répliques), attend l'accusé, marque `published_at` ; en échec : `attempts`, `last_error`, reprise au tour suivant ; purge après `retention` |
| `ProcessedEvents.firstDelivery(eventId, consumer)` | `INSERT ... ON CONFLICT DO NOTHING` dans la transaction du traitement : un doublon (livraison « au moins une fois ») ne refait rien |
| `CartatiEvent`, `CartatiTopics`, `KafkaHeaders` | Contrat d'un événement (`eventId`, `eventType`, `transactionId` = clé du message) ; noms des topics et `declare(...)` (topic + DLT, le broker refuse l'auto-création) ; en-têtes `eventId`, `eventType`, `X-Transaction-Id` |

| Propriété (`cartati.kafka.*`) | Défaut | Usage |
|---|---|---|
| `outbox.relay-enabled` | `true` | `false` dans les tests sans Kafka (les événements restent en base, vérifiables) |
| `outbox.poll-interval` / `batch-size` / `send-timeout` / `retention` | `500ms` / `100` / `10s` / `7d` | relais |
| `topics.partitions` / `topics.replicas` | `6` / `1` | topics déclarés par `CartatiTopics.declare` |
| `retry.attempts` / `retry.backoff` | `3` / `1s` | reprises avant le DLT |

Tables à créer par la migration Flyway du service (même DDL partout) :
```sql
CREATE TABLE outbox_events (
    id UUID PRIMARY KEY, topic VARCHAR(100) NOT NULL, message_key VARCHAR(100) NOT NULL,
    event_type VARCHAR(60) NOT NULL, transaction_id UUID NOT NULL, payload TEXT NOT NULL,
    created_at TIMESTAMP WITH TIME ZONE NOT NULL, published_at TIMESTAMP WITH TIME ZONE,
    attempts INTEGER NOT NULL, last_error VARCHAR(500));
CREATE INDEX ix_outbox_events_pending ON outbox_events (created_at) WHERE published_at IS NULL;
CREATE TABLE processed_events (
    event_id UUID NOT NULL, consumer VARCHAR(64) NOT NULL, processed_at TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (event_id, consumer));
```
Consommateur type : `@KafkaListener` → lecture du JSON (`InvalidEventException` si illisible) → service
`@Transactional` qui appelle `processedEvents.firstDelivery(...)` puis applique l'effet métier (et publie ses
propres événements par `OutboxWriter`), avec `TransactionContext.open(transactionId)` pour le MDC.

### Traçage distribué (`com.cartati.commons.tracing`, lot L16)
Dépendances apportées par commons : `micrometer-tracing-bridge-otel` + `opentelemetry-exporter-otlp` ;
l'auto-configuration est celle de spring-boot-actuator (présent dans chaque service). Valeurs par défaut posées
par `CartatiObservabilityDefaults` (priorité la plus basse, remplaçables par le service) :

| Propriété | Défaut commons | Effet |
|---|---|---|
| `management.tracing.sampling.probability` | `1.0` | chaque paiement est tracé |
| `management.tracing.baggage.remote-fields` | `transactionId` | id propagé en baggage (`baggage: transactionId=...`) |
| `spring.kafka.template/listener.observation-enabled` | `true` | spans producteur/consommateur, contexte dans les en-têtes Kafka |
| `management.metrics.distribution.percentiles-histogram.http.server.requests` (et `client`) | `true` | p95/p99 dans Grafana |
| `management.metrics.tags.application` | `${spring.application.name}` | tag `application` sur chaque métrique |
| `management.otlp.tracing.endpoint` (env `MANAGEMENT_OTLP_TRACING_ENDPOINT`) | – (aucun export) | Compose : `http://jaeger:4318/v1/traces` ; hôte : `http://localhost:4318/v1/traces` |

Appel sortant dans un autre thread (TimeLimiter) : soumettre à `TracingExecutors.propagating(executor)`, sinon
l'appel démarre une nouvelle trace. Le relais de l'outbox ouvre une observation `cartati.outbox.publish` (span tagué `transactionId`) : la trace va du
relais au consommateur de l'autre équipe. Un `@SpringBootTest` n'exporte rien (Spring Boot coupe le traçage dans les
tests, sauf `@AutoConfigureObservability`). Retrouver un paiement : Jaeger http://localhost:16686, recherche par
tag `transactionId=<uuid>`, ou `trace=<traceId>` d'une ligne de log → `/trace/<traceId>`.

### Métriques de l'outbox (lot L16)
`OutboxMetrics` (auto-configuré si actuator + base) : `cartati_outbox_pending_events` (événements non publiés)
et `cartati_outbox_oldest_pending_age_seconds` (âge du plus ancien : un âge qui grandit = relais bloqué, voir
`last_error`) ; `cartati_outbox_publish_seconds{topic,outcome}` (observation du relais).

## Tests
```bash
mvn -q verify
```
- `cartati-commons` : tests unitaires (Money, machine à états, Luhn, masquage) et
  `CartatiCommonsAutoConfigurationTest` (montant `12.5` → 400, `X-Transaction-Id` → MDC, logs sans PAN ni CVV) ;
  `OutboxKafkaIntegrationTest` (PostgreSQL + Kafka Testcontainers : outbox validée/annulée, en-têtes, doublon
  traité une fois, message illisible → DLT, broker absent → événement repris).
- `UserServiceTest`, `AuthServiceTest` : unitaires (Mockito).
- `AuthFlowIntegrationTest` : parcours complet admin → agent → client.
- `LoginLockoutIntegrationTest` : 5 échecs → blocage, remise à zéro, piège `@Transactional`
  (le compteur survit à l'exception grâce à `noRollbackFor`), 10 tentatives concurrentes → compteur = 10.

- `GatewayRateLimitTest` : seaux Redis réels ; chaque requête coûte 100 jetons pour 1 jeton/s regagné, et la
  recharge est simulée en reculant l'horodatage du seau : aucun résultat ne dépend de la vitesse de la machine.

## CI/CD (GitHub Actions)
`.github/workflows/ci.yml` (PR, push sur `develop` et `main`) :

| Job | Quand | Rôle |
|---|---|---|
| `build` | toujours | `mvn verify` (Testcontainers sur le Docker du runner) |
| `lint` | toujours | `actionlint` (workflows) et `shellcheck` (scripts) |
| `contracts` | toujours | lint Redocly, types communs (`check-common.sh`), **compatibilité** (`check-compat.sh`) |
| `publish-commons` | push | `cartati-commons` (et le pom parent) sur GitHub Packages |
| `images` | push | discovery, gateway, user → `ghcr.io/<owner>/<service>:<sha>` + `develop` ou `latest` |
| `tag-contracts` | push `main` | pose `contracts-v<contracts/VERSION>` si ce tag n'existe pas |
| `deploy` | push `main` | appelle `deploy.yml` (composante `socle`, tag = SHA) |

**Compatibilité des contrats** (`contracts/check-compat.sh`, bloquant) : chaque spec est comparée à celle du
dernier tag `contracts-v*` par `openapi-diff`. Refusé : un contrat modifié sans changer `contracts/VERSION`,
ou un changement cassant (endpoint retiré, champ requis ajouté, type changé...) sans nouvelle version
**majeure**. Exemple : `contracts/check-compat.sh contracts-v1.0.0` refuse la v1.1 (le type de `userId`
a changé, accepté en mineure au L08, avant la CI).
La CI d'une équipe rejoue ce contrôle quand elle change `contracts.version` : nouveau tag extrait, puis
`CONTRACTS_VERSION=<nouvelle> CONTRACTS_SPECS="<ses specs>" contracts/check-compat.sh <ancien tag>` (seules
les specs qu'elle fournit ou consomme peuvent la bloquer).

**Déploiement** (`.github/workflows/deploy.yml`) : SSH vers le serveur de l'environnement commun puis
`infra/scripts/deploy.sh <socle|equipe-a|equipe-b|equipe-c> <tag>` : écrit le tag dans `infra/.env`
(`SOCLE_TAG`, `EQUIPE_X_TAG`), `docker compose pull` puis `up -d --wait` ; si les conteneurs ne deviennent
pas « healthy », l'ancien tag est remis et redéployé (retour arrière), et le job échoue. Déclenché par la CI du
socle, par celle des équipes (`repository_dispatch` de type `deploy`) ou à la main (`workflow_dispatch`).
Un seul déploiement à la fois (`concurrency`). Environnement GitHub `commun` :

| Secret / variable | Rôle |
|---|---|
| `DEPLOY_HOST`, `DEPLOY_USER`, `DEPLOY_SSH_KEY` | Connexion SSH (sans `DEPLOY_HOST` : déploiement ignoré) |
| `DEPLOY_KNOWN_HOSTS` | Empreinte du serveur (`ssh-keyscan`), pas de `StrictHostKeyChecking=no` |
| `GHCR_READ_TOKEN` | Jeton `read:packages` : le serveur tire les images privées |
| variable `DEPLOY_DIR` | Clone de `cartati-socle` sur le serveur (défaut `/opt/cartati/cartati-socle`) |

Sur le serveur, `infra/.env` contient `REGISTRY=ghcr.io/<owner>` et les secrets de la stack. En local :
`DEPLOY_PULL=0 infra/scripts/deploy.sh equipe-c latest` démarre l'image construite localement.
Vérifier les workflows avant un push :
`docker run --rm -v "$PWD:/repo" -w /repo rhysd/actionlint:1.7.7` (sous Git Bash : `MSYS_NO_PATHCONV=1`).

## Workflow Git
`main` (fin de sprint, tag `sprint-N`) · `develop` (intégration) · une fonctionnalité = une branche
`feature/CFL-<n>-<slug>` = un commit `CFL-<n> <description>`, fusionnée en `--no-ff` dans `develop`.
__
