# CricketAuction

Backend REST service to run cricket player auctions. Java 25, Spring Boot 4.2, modular monolith, PostgreSQL.
Repo: `Nandsun75/cricket-auction-parent` (private, GitHub). **Notion is the single source of truth for stories,
LLDs, defects and story status**; this repo holds code, ADRs and this file, never copies of stories.

## Layout
| Path | What | Owner (enforced) |
|---|---|---|
| `cricket-auction/` | The modular monolith (Spring Boot app) + its unit/component tests | `developer` |
| `cricket-auction/src/test/java/com/cricketauction/functional/` (+ `src/test/resources/functional/`) | Functional tests: whole app on a random port + real PostgreSQL, RestAssured over HTTP (`*FT.java`) | `functional-tester` |
| `docker/` | Dockerfile, docker-compose (app, postgres, minio, prometheus, loki, alloy, grafana) | `developer` |
| `k8s/` | Kustomize `base/` + `overlays/{dev,uat,prod}` | `developer` |
| `docs/` | `architecture.md`, ADRs in `decisions/`, `templates/adr.md` | lead |
| `.claude/` | agents, hooks, commands, settings, agent memory | lead |
| `.github/`, `scripts/`, root `pom.xml` | CI and build | lead |

Future microservices become new sibling Maven modules next to `cricket-auction/`, each with its own `functional` test package.

## Modules (package `com.cricketauction.<module>`)
`auth` · `auction` · `team` · `player` · `bidding` · `media` · `common` (shared infrastructure, OPEN module).
- A module's public API is its top-level package; `internal` sub-packages are private. `ModularityTest` fails the build otherwise.
- No module touches another module's tables or repositories. Cross-module calls go through public services or events.
- Each module owns its migrations: `cricket-auction/src/main/resources/db/migration/<module>/V<yyyyMMddHHmm>__<module>_<desc>.sql`, tables prefixed with the module name (`auction_auction`, `team_team`, ...).

## Commands (from the repo root)
```bash
./mvnw verify                                        # everything: unit, component, modularity + functional tests (Docker must run)
./mvnw -pl cricket-auction test                      # unit/component tests only (surefire)
./mvnw -pl cricket-auction verify -DskipUnitTests    # functional tests only (failsafe, *FT)
docker compose -f docker/docker-compose.yml up -d --build          # whole local stack, app in a container
docker compose -f docker/docker-compose.yml up -d postgres minio   # only infra; run CricketAuctionApplication in the IDE
kubectl kustomize k8s/overlays/dev
python scripts/ci/test_guard.py                      # guardrail self-test
```
URLs: app :8080 (`/actuator/health`, `/swagger-ui.html`), Grafana :3000, Prometheus :9090, MinIO console :9001.

## Coding conventions
- **No JPA/Hibernate.** Spring JDBC (`JdbcClient`/`NamedParameterJdbcTemplate`); batch inserts for bulk work. Optimistic locking with a `version` column on bid/sale updates (`OptimisticLockingFailureException` → 409 `CONCURRENT_UPDATE`).
- REST under `/api/v1`, OpenAPI via springdoc. Errors: throw `ApiException(status, "ERROR_CODE", message)`; `GlobalExceptionHandler` renders RFC 7807 with `errorCode` and `requestId`.
- Security: JWT bearer on everything except `POST /api/v1/auth/login`, health, metrics, docs. Roles from the `roles` claim; check with `@PreAuthorize("hasRole('AUCTIONEER')")`. Passwords with BCrypt (`PasswordEncoder` bean).
- Amounts: integer types until Open Question Q7 is answered. Times: `Instant`/`timestamptz`.
- Background work: inject `@Qualifier(ExecutorConfig.BULK_UPLOAD_EXECUTOR)`; it propagates the request context.
- Profiles: `local` (default; laptop/IDE + docker compose, fixed local-only values, PostgreSQL on localhost:5432 db `cricket_auction` user/password `cricket`), `dev` (shared K8s dev), `uat`, `prod`. Tests: `test` (unit/component) and the functional base sets its own DB.
- Config: no real secrets in the repo; `dev`/`uat`/`prod` get everything sensitive from env vars (K8s Secrets, Actions secrets).

## Logging rules
- All logs are JSON on stdout. `FinalLogFilter` writes exactly **one `final_log` event per `/api/**` request** (timings, user, masked request/response, lifecycle events, error, threads) and echoes `X-Request-Id`.
- Add lifecycle events: `FinalLog.timed("db", "auction.insert", () -> ...)`, `FinalLog.event("blob", "photo.upload")`, `FinalLog.event("async", "bulk-upload.started")`.
- Never log passwords, tokens or phone numbers; use `LogMasker` for any free text you log.

## Git
- Branches: `main` (released), `develop` (integration), `feature/<FEAT-ID>-<short-name>` (developer), `test/<FEAT-ID>-<short-name>` (tester, merged into the feature branch).
- Conventional Commits. Branch names and PR titles start with the Story ID (`FEAT-002: Auction CRUD`).
- Agent commits carry the trailer `Agent: <agent-name>`; CI rejects agent commits that touch files the agent does not own.
- PRs: `gh pr create --base develop`. Agents never merge, never push to `main`/`develop`, never force-push. The user reviews and merges.
- PR comments are for code review only; defects live in Notion.

## Notion (via the claude.ai Notion connector, tools `mcp__claude_ai_Notion__*`)
| Item | ID / URL |
|---|---|
| Project page "CricketAuction" | `4325d7bfea048147bb88e4001eb97853` · https://app.notion.com/p/4325d7bfea048147bb88e4001eb97853 |
| Stories database | `4325d7bfea0481f5a46cd96141ffeb4f` · data source `collection://4325d7bf-ea04-810a-9621-000b0bdb5209` |
| Story template (Stories) | `4325d7bfea0481a88a0cc09fe6704aba` |
| Defects database | `4325d7bfea0481e0b4bcc6b6f5e33074` · data source `collection://4325d7bf-ea04-81c7-b2a1-000b4daeab6a` |
| Open Questions page | `4325d7bfea0481fc8e2df5f13437151b` |
| Architecture page | `4325d7bfea048151af22e7cc05676df4` |

Stories: `Title`, `Story ID` (FEAT-001…), `Status`, `Dev Done`, `Tests Passed`, `Priority`, `Module`, `Branch`, `PR Link`, `Acceptance Criteria Count`, `Defects`.
Defects: `Title`, `Defect ID` (DEF-n, auto), `Story`, `AC Ref`, `Severity`, `Status` (Open → Fixed → Verified / Disputed / Closed), `Steps`, `Expected`, `Actual`, `Fix Commit`; discussion in page comments.

## Agent team and workflow
| Agent | Model | Does | Must not (enforced by `.claude/hooks/guard.py` + CI) |
|---|---|---|---|
| `ba-analyst` | opus | Writes the Notion story (rules, ACs, API contract, Mermaid LLD), raises questions, Backlog → In Analysis → Awaiting Approval; Ready for Dev after the user approves | write any repo file; tick boxes; Ready for Dev without approval |
| `developer` | sonnet | Implements from Notion, unit/component tests, PR, fixes defects, ticks **Dev Done** | touch the `functional` test package, `.claude/`, `.github/`, `scripts/`, `docs/`; edit story content; tick Tests Passed |
| `functional-tester` | sonnet | Functional tests per AC in the `functional` package (real HTTP to the controllers), logs/verifies defects, ticks **Tests Passed** | read or edit anything else in `cricket-auction/` (code, unit tests, pom); edit story content; tick Dev Done |

Each agent has its own context window and its own memory (`.claude/agent-memory/<agent>/`, `memory: project`); agents cannot read each other's memory.

**Feature flow** (the main session is the orchestrator; run `/new-feature <FEAT-ID> <request>`):
1. `ba-analyst` writes the story → `Awaiting Approval` → **the user approves** → `ba-analyst` sets `Ready for Dev`.
2. `developer` and `functional-tester` work **in parallel** (separate branches/worktrees).
3. Defect loop **through Notion only**: tester creates DEF-n (Open) → developer comments + `Fixed` (or `Disputed` → BA clarifies the story) → tester `Verified` / `Open`.
4. Both boxes ticked + PR raised + no `Open`/`Fixed` defect → `Completed` → the user reviews and merges.

**Status rules**
- `In Progress → In Testing`: developer, once the first build is ready for testing.
- `In Testing → Completed`: only when `Dev Done` and `Tests Passed` are both ticked, the PR is raised and no linked defect is `Open` or `Fixed`. Whoever ticks the second box completes it and logs date, PR link, test summary.
- Reopened story: tester sets `In Testing` and clears `Tests Passed`.
- Every status change appends one Change Log line: date, agent, change, why.
