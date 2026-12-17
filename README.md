# CricketAuction

Backend REST service for running cricket player auctions: auctions, teams, players (with Excel bulk upload), live bidding with a squad-aware bid cap. Java 25 · Spring Boot 4.2 · modular monolith (Spring Modulith) · PostgreSQL with Spring JDBC · MinIO · Prometheus/Loki/Grafana · Kubernetes (Kustomize) · GitHub Actions.

Built by a small team of AI agents (BA, developer, functional tester) with enforced guardrails. See [`CLAUDE.md`](CLAUDE.md) and [`docs/architecture.md`](docs/architecture.md).

## Quick start
Prerequisites: JDK 25, Docker Desktop (with WSL2 on Windows), kubectl (optional).

```bash
./mvnw verify                       # build + unit, component, modularity and functional tests
docker compose -f docker/docker-compose.yml up -d --build   # whole stack, app on the "local" profile
curl localhost:8080/actuator/health
```

Run from the IDE instead: start only the infrastructure, then run `CricketAuctionApplication` (profile `local` is the default, so no settings are needed):
```bash
docker compose -f docker/docker-compose.yml up -d postgres minio
```

| Service | URL |
|---|---|
| API / Swagger UI | http://localhost:8080/swagger-ui.html |
| Grafana (dashboards "CricketAuction app activity" and "CricketAuction overview") | http://localhost:3000 |
| Prometheus | http://localhost:9090 |
| MinIO console | http://localhost:9001 |

These are the local stack's addresses. The UAT stack (`docker/docker-compose.uat.yml`) runs next to it on its own ports: API http://127.0.0.1:8180, Grafana http://127.0.0.1:3001 (login `admin`), Prometheus http://127.0.0.1:9091. See [`docker/UAT.md`](docker/UAT.md).

Kubernetes: `kubectl kustomize k8s/overlays/dev` (create the `cricket-auction-secrets` Secret first; see `k8s/base/secret.template.yaml`).

## Repository layout
```
cricket-auction-parent/
├── cricket-auction/       the modular monolith (developer)
│   └── src/test/java/com/cricketauction/functional/   functional tests (functional tester)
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
- The developer cannot change the functional tests; the tester cannot read or change application code; each agent has private memory.
- Enforced locally by `.claude/hooks/guard.py` (rules in `.claude/hooks/ownership.json`) and in CI by `scripts/ci/check_ownership.py` on every agent commit (`Agent:` trailer).
