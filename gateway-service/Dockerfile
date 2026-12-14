# syntax=docker/dockerfile:1.7
# Image de gateway-service (port 8080). Contexte de build = racine de cartati-socle :
#   docker build -f gateway-service/Dockerfile -t cartati/gateway-service .
# Étape 1 : compilation avec Maven (le cache ~/.m2 est conservé entre deux builds grâce à BuildKit).
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /src
COPY . .
# -am : compile aussi les modules dont gateway-service dépend. Les tests tournent en CI (mvn verify), pas ici.
RUN --mount=type=cache,target=/root/.m2 \
    mvn -q -B -pl gateway-service -am package -DskipTests \
 && cp gateway-service/target/gateway-service-*.jar /app.jar \
 && java -Djarmode=layertools -jar /app.jar extract --destination /layers

# Étape 2 : image d'exécution minimale (JRE seul, pas de Maven ni de sources).
FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S cartati && adduser -S -G cartati cartati
WORKDIR /app
# Couches de la moins à la plus souvent modifiée : un changement de code ne recopie pas les dépendances.
COPY --from=build /layers/dependencies/ ./
COPY --from=build /layers/spring-boot-loader/ ./
COPY --from=build /layers/snapshot-dependencies/ ./
COPY --from=build /layers/application/ ./
# Jamais root dans le conteneur.
USER cartati
EXPOSE 8080
# Le tas suit la limite mémoire du conteneur ; en cas d'OutOfMemoryError le processus s'arrête et Docker le relance.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
# Sonde de disponibilité Actuator : utilisée par depends_on (service_healthy) et par autoheal.
HEALTHCHECK --interval=10s --timeout=3s --start-period=90s --retries=5 \
  CMD wget -qO- http://localhost:8080/actuator/health/readiness > /dev/null || exit 1
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
