# CricketAuction

Backend REST service for running cricket player auctions: auctions, teams, players (with Excel bulk upload), live bidding with a squad-aware bid cap. Java 25 · Spring Boot 4.2 · modular monolith (Spring Modulith) · PostgreSQL with Spring JDBC · MinIO · Prometheus/Loki/Grafana · Kubernetes (Kustomize) · GitHub Actions.

Built by a small team of AI agents (BA, developer, functional tester) with enforced guardrails. See [`CLAUDE.md`](CLAUDE.md) and [`docs/architecture.md`](docs/architecture.md).

## Quick start
Prerequisites: JDK 25, Docker Desktop (with WSL2 on Windows), kubectl (optional).

```bash
./mvnw verify                       # build + unit, component, modularity and integration tests
cp .env.example .env                # then set APP_JWT_SECRET (Base64, >= 32 bytes) and passwords
docker compose --env-file .env -f docker/docker-compose.yml up -d --build
curl localhost:8080/actuator/health
./mvnw -pl functional-tests verify -Pfunctional
```

| Service | URL |
|---|---|
| API / Swagger UI | http://localhost:8080/swagger-ui.html |
| Grafana (dashboard "CricketAuction overview") | http://localhost:3000 |
| Prometheus | http://localhost:9090 |
| MinIO console | http://localhost:9001 |

Kubernetes: `kubectl kustomize k8s/overlays/dev` (create the `cricket-auction-secrets` Secret first; see `k8s/base/secret.template.yaml`).

## Repository layout
```
cricket-auction-parent/
├── cricket-auction/       the modular monolith (developer)
├── integration-tests/     black-box tests with Testcontainers (functional tester)
├── functional-tests/      black-box tests against a running env (functional tester)
├── docker/                Dockerfile, docker-compose, Prometheus/Loki/Alloy/Grafana config
├── k8s/                   Kustomize base + overlays (dev, uat, prod)
├── docs/                  architecture, ADRs, templates
├── .claude/               agents, guardrail hook, commands, agent memory
├── .github/workflows/     CI
└── scripts/ci/            guardrail checks used by CI
```

## GitHub access for agents
Agents use the GitHub CLI: `gh auth login` (or `GH_TOKEN` env var). Required token scopes: `repo` (PRs, comments) and `workflow` (pushing `.github/workflows/`). Agents can create, read, comment on and update PRs; they cannot merge.

## Guardrails
- The developer cannot change functional/integration tests; the tester cannot read or change application code; each agent has private memory.
- Enforced locally by `.claude/hooks/guard.py` (rules in `.claude/hooks/ownership.json`) and in CI by `scripts/ci/check_ownership.py` on every agent commit (`Agent:` trailer).
