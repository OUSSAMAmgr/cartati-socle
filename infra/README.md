# Environnement d'intégration commun

Docker Compose de l'environnement commun, géré par la cellule DevOps (un référent par équipe) :
socle (discovery, gateway ×2 derrière Nginx, user-service), services des 3 équipes (images publiées par leurs CI),
une base PostgreSQL par service, Kafka, Redis, Jaeger, Prometheus, Grafana, autoheal, scripts e2e et k6.

Contenu rempli au lot L03.
