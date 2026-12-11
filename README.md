# cartati-socle : plateforme commune CARTATI

Socle backend commun aux trois équipes (cellule DevOps). Il est issu du socle Bankati fourni.

| Module | Port | Rôle |
|---|---|---|
| `discovery-service` | 8761 | Annuaire Eureka : chaque service s'y enregistre |
| `gateway-service` | 8080 | Point d'entrée unique (Spring Cloud Gateway) : routage `lb://`, identifiant de corrélation |
| `user-service` | 8081 | Utilisateurs (ADMIN, AGENT, CLIENT, MERCHANT, TEACHER), connexion, JWT RS256 + JWKS, blocage après 5 échecs |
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
# 1. Première connexion de l'administrateur : passwordChangeRequired=true
curl -s -X POST $GW/api/auth/login -H 'Content-Type: application/json' \
  -d '{"phoneNumber":"0600000000","password":"<ADMIN_PASSWORD>"}'
ADMIN=<userId renvoyé>

# 2. Changement de mot de passe obligatoire
curl -s -X POST $GW/api/auth/change-password -H "X-User-Id: $ADMIN" -H 'Content-Type: application/json' \
  -d '{"currentPassword":"<ADMIN_PASSWORD>","newPassword":"Admin-Nouveau-2026"}'

# 3. Création d'un agent (le serveur renvoie un mot de passe provisoire)
curl -s -X POST $GW/api/users -H "X-User-Id: $ADMIN" -H 'Content-Type: application/json' \
  -d '{"phoneNumber":"0612345678","firstName":"Sara","lastName":"Alaoui","nationalId":"AB123456","role":"AGENT"}'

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

## Règles de sécurité de la version 0
- **`X-User-Id` n'est pas sûr** : l'identité est déclarée par l'appelant et la gateway ne supprime pas cet
  en-tête. Il suffit de connaître l'UUID d'un admin pour agir en son nom. Le lot L04 le remplace par un
  JWT RS256 émis par user-service et validé par la gateway et chaque service.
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
| `logback-spring.xml` (fourni) | Tout service qui dépend de commons masque ses logs sans config ; horodatage UTC, `tx=` et `corr=` |
| `web.TransactionIdFilter` | `X-Transaction-Id` (UUID) → MDC `transactionId` + en-tête de réponse (auto-configuré) |
| `web.TransactionIdPropagationInterceptor` | À poser sur les `RestClient` : MDC → `X-Transaction-Id` sortant |
| `error.BusinessException`, `CartatiExceptionHandler` | Base des erreurs ; ProblemDetail avec `code`, `timestamp`, `transactionId` |
| `config.CartatiJackson` | Auto-configuré : `12.5` ou `"1250"` vers un `long` → 400, `null` ≠ 0, dates ISO 8601 UTC |

Côté service : `@RestControllerAdvice class GlobalExceptionHandler extends CartatiExceptionHandler {}`,
montants en `Long` + `@NotNull @Positive` dans les DTO.

## Tests
```bash
mvn -q verify
```
- `cartati-commons` : tests unitaires (Money, machine à états, Luhn, masquage) et
  `CartatiCommonsAutoConfigurationTest` (montant `12.5` → 400, `X-Transaction-Id` → MDC, logs sans PAN ni CVV).
- `UserServiceTest`, `AuthServiceTest` : unitaires (Mockito).
- `AuthFlowIntegrationTest` : parcours complet admin → agent → client.
- `LoginLockoutIntegrationTest` : 5 échecs → blocage, remise à zéro, piège `@Transactional`
  (le compteur survit à l'exception grâce à `noRollbackFor`), 10 tentatives concurrentes → compteur = 10.

## Workflow Git
`main` (fin de sprint, tag `sprint-N`) · `develop` (intégration) · une fonctionnalité = une branche
`feature/CFL-<n>-<slug>` = un commit `CFL-<n> <description>`, fusionnée en `--no-ff` dans `develop`.
