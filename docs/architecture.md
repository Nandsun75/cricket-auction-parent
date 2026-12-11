# CricketAuction architecture

Stories, acceptance criteria and LLDs live in Notion (see `CLAUDE.md`). This page describes the system shape; decisions are in [`decisions/`](decisions/).

## Context
An **Auctioneer** creates an auction (budget, squad limits, bid increment), adds teams and players (one by one or via Excel), then runs the live auction: picks the next player (random or manual), raises bids on a team's behalf and confirms the sale. A **bid cap** stops a team from bidding so high that it can no longer complete its minimum squad.

```mermaid
flowchart LR
    A[Auctioneer client] -->|HTTPS + JWT| I[Ingress / API gateway]
    I --> APP[cricket-auction pods<br/>stateless, HPA]
    APP --> PG[(PostgreSQL)]
    APP --> S3[(MinIO / S3<br/>player photos)]
    APP -->|stdout JSON| L[Alloy -> Loki]
    P[Prometheus] -->|/actuator/prometheus| APP
    G[Grafana] --> P
    G --> L
```

## Modules (Spring Modulith)
```mermaid
flowchart TB
    auth --> common
    auction --> common
    team --> auction
    player --> auction
    player --> media
    bidding --> auction
    bidding --> team
    bidding --> player
    media --> common
```
The arrows are the intended dependencies (to be confirmed story by story). `ModularityTest` rejects cycles and access to another module's internals. Each module owns its tables (prefixed) and Flyway scripts.

`team` and `player` depend on `auction` in two ways (ADR-0015, EPIC-001): they call `AuctionGuard.lockForChange(...)` before every write, and they implement the `TeamCountProvider` / `PlayerCountProvider` interfaces that `auction` uses to check start eligibility. So `auction` never calls them directly. `auction` publishes `AuctionStarted` (after commit) for `bidding` and the later real-time push.

| Module | Owns |
|---|---|
| auth | users, login, JWT issuing, roles |
| auction | auction settings and lifecycle (DRAFT → LIVE → COMPLETED) |
| team | teams, budgets, squad counts |
| player | players, bulk upload jobs, sale status |
| bidding | current lot, bids, bid cap rule, sale (atomic with team budget/squad) |
| media | `BlobStorage` interface, photo storage |
| common | final_log, errors (RFC 7807), security config, executors |

## Cross-cutting
- **Requests:** `/api/v1`, JWT bearer, RFC 7807 errors with `errorCode` + `requestId`.
- **final_log:** one JSON event per API request (`FinalLogFilter`), with lifecycle events and masked bodies; see ADR-0007.
- **Concurrency:** optimistic locking (`version`) on bid/sale and on auction edits; bulk upload runs on a bounded executor as an async job with a status endpoint.
- **Auction lifecycle guard (ADR-0015):** the auction is started only by its owner (`POST /api/v1/auctions/{id}/start`), never by the clock. Writes in an auction take `FOR SHARE` on the auction row through `AuctionGuard`; start/complete take `FOR UPDATE`. Lifecycle DRAFT → LIVE → COMPLETED, with no hold and no undo. Edit matrix:
  - DRAFT: everything.
  - LIVE: only single-add, edit and remove of players that are not sold.
  - COMPLETED: nothing.

  Start needs at least 2 teams and enough unsold players: (teams − 1) × max + min, counted at Start. The delay before the start is derived from `scheduled_start_at` and an injected `Clock`; it is not stored.
- **Design per feature:** `docs/design/<EPIC-ID>/` holds the HLD and sequence diagram sources (ADR-0013).
- **Config:** `application.yml` + `-dev/-uat/-prod`; secrets only from env vars / K8s Secrets.
- **Delivery:** multi-stage Docker image (non-root), Kustomize overlays, GitHub Actions CI.

## Testing pyramid and ownership
| Level | Where | Owner |
|---|---|---|
| Unit + Spring component tests, modularity test | `cricket-auction/src/test` (all packages except `functional`) | developer |
| Functional (whole app on a random port + real PostgreSQL, RestAssured over HTTP, one+ test per AC) | `cricket-auction/src/test/java/com/cricketauction/functional` | functional-tester |
