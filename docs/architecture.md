# CricketAuction architecture

Stories, acceptance criteria and LLDs live in Notion (see `CLAUDE.md`). This page describes the system shape; decisions are in [`decisions/`](decisions/).

## Context
An **Auctioneer** creates an auction (budget, squad limits, bid increment), adds teams, each with a **team owner** who is a registered user and must accept, and players (one by one, by a registered user's phone, or via Excel). The auctioneer then runs the live auction: puts up the next player (random in v1), the **team owners bid from their own phones** (three raise options), and the auctioneer closes each player with Sold or Unsold. A **max bid** stops a team from bidding so high that it can no longer complete its minimum squad. Everyone, including anonymous viewers with the link, follows the auction live over SSE (EPIC-001 rev6).

```mermaid
flowchart LR
    A[Android app<br/>auctioneer and team owners, ADR-0024] -->|HTTPS + JWT, bids, SSE /live| I[Ingress<br/>trusted proxy, X-Forwarded-For, SSE unbuffered]
    W[Web app<br/>viewers with a link, projector] -->|HTTPS, GETs + SSE /live, same-origin proxy| I
    I --> APP[cricket-auction<br/>one pod in v1: live lot in memory, ADR-0022]
    APP --> PG[(PostgreSQL)]
    APP --> S3[(MinIO / S3<br/>player photos, team logos)]
    APP -->|OTP via OtpSender port| SMS[SMS provider<br/>fake in local/test]
    APP -->|stdout JSON| L[Alloy -> Loki]
    APP -.->|push, phase B, ADR-0025| FCM[Firebase Cloud Messaging] -.-> A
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
    team --> auth
    team --> media
    player --> auction
    player --> auth
    player --> team
    player --> media
    bidding --> auction
    bidding --> team
    bidding --> player
    media --> common
    notification -.->|EPIC-003 phase B| auth
    notification -.-> auction
    notification -.-> team
```
The arrows are the intended dependencies (to be confirmed story by story). `ModularityTest` rejects cycles and access to another module's internals. Each module owns its tables (prefixed) and Flyway scripts.

`team` and `player` depend on `auction` in two ways (ADR-0015, EPIC-001): they call `AuctionGuard.lockForChange(...)` before every write, and they implement the `TeamCountProvider` / `PlayerCountProvider` interfaces that `auction` uses to check start eligibility. So `auction` never calls them directly. `auction` publishes `AuctionStarted` (after commit) for `bidding` and the later real-time push.

| Module | Owns |
|---|---|
| auth | `UserDirectory` (find a user by phone, rev6), users identified by phone number, OTP login and registration, OTP send limits, refresh-token sessions per device, JWT issuing |
| auction | auction settings and lifecycle (DRAFT → LIVE → COMPLETED) |
| team | teams, owner (registered user) and invitation status, purse (spent, squad size) |
| player | players (optionally linked to a registered user), bulk upload jobs, status AVAILABLE / IN_BIDDING / SOLD / UNSOLD, sale columns |
| bidding | the current lot in memory (ADR-0022), bids, the SSE live hub, the sale transaction (player + team purse + `bidding_lot` + `bidding_bid`), the player card |
| media | `BlobStorage` interface, player photos and team logos |
| common | final_log, errors (RFC 7807), security config, executors; client version config (ADR-0025, proposed) |
| notification (proposed, EPIC-003 phase B, ADR-0025) | push tokens (one per user), FCM sender, listeners for `TeamOwnerInvited` and `AuctionStarted` |

**Clients.** The Android app (Kotlin + Jetpack Compose, own repository, ADR-0024) is the main client for auctioneers and team owners. The web app (React, own repository) serves viewers with a shared link and the projector view. Both use only the public REST + SSE contract above.

## Cross-cutting
- **Requests:** `/api/v1`, JWT bearer, RFC 7807 errors with `errorCode` + `requestId`.
- **final_log:** one JSON event per API request (`FinalLogFilter`), with lifecycle events and masked bodies; see ADR-0007.
- **Concurrency:** optimistic locking (`version`) on bid/sale and on auction edits; bulk upload runs on a bounded executor as an async job with a status endpoint.
- **Auction lifecycle guard (ADR-0015):** the auction is started only by its owner (`POST /api/v1/auctions/{id}/start`), never by the clock. Writes in an auction take `FOR SHARE` on the auction row through `AuctionGuard`; start/complete take `FOR UPDATE`. Lifecycle DRAFT → LIVE → COMPLETED, with no hold and no undo. Edit matrix:
  - DRAFT: everything.
  - LIVE: only single-add, edit and remove of players that are not sold.
  - COMPLETED: nothing.

  Completing is manual only: the owner calls `POST /api/v1/auctions/{id}/complete` (LIVE → COMPLETED, final; refused while a player is in bidding). There is no automatic completion (EPIC-001 rev4). At completion every player not sold becomes UNSOLD (rev5). A COMPLETED auction has public results views: MVP (sold players by sold price) and all players with sold price and team; sold price and team are written by the sale (bidding, FEAT-007) through the player module.

  Start needs at least 2 teams and enough unsold players: (teams − 1) × max + min, counted at Start. The delay before the start is derived from `scheduled_start_at` and an injected `Clock`; it is not stored.
- **Accounts and OTP login (ADR-0019, feature EPIC-002):** an account is identified by its mobile number (E.164); there is no username or password. Registration takes `firstName` (required), `lastName` (optional) and the number.
  - Separate flows: `POST /auth/register` and `POST /auth/login` send a code, then `/register/verify` or `/login/verify` checks it. Login with an unregistered number gets 404 `PHONE_NOT_REGISTERED` before any SMS. Registering a known number sends a code anyway and logs the person in after verification.
  - Twilio Verify generates, sends and checks the codes (6 digits, 5 minutes); the app stores no code. Tries and sends are limited per number, per client IP and by a daily SMS cap, counted in PostgreSQL across pods.
  - Verify sits behind the `OtpProvider` port inside `auth`. The fake provider runs only in `local` and `test`, and fixed-code test numbers only in `dev` (startup checks); tests read codes in-process; Twilio credentials come from env vars.
  - Every account has the role `AUCTIONEER`, and ownership is per auction.
- **Sessions (ADR-0016):** a verified OTP returns a 15-minute access JWT (`sub` = user id, never the phone; `roles`; no city) and an opaque refresh token. A bad token gets 401 `UNAUTHENTICATED`, also on public GETs.
  - The refresh token is stored hashed, one row per device. It rotates on every refresh and expires after 90 days without use. Logout ends one device's session.
  - The client IP comes from the ingress via Tomcat's `RemoteIpValve` (trusted proxies only).
- **Access (ADR-0017):**
  - Reading an auction, its teams and players needs no login.
  - Only the owner sees player phone numbers.
  - Every write is owner-only (403 `NOT_AUCTION_OWNER`).
  - The auction list needs login and shows only the caller's own auctions: LIVE, then DRAFT (earliest start first), then COMPLETED (most recently completed first). There is no city anywhere (EPIC-001 rev5, 2026-12-13); other people's auctions are reached only through a shared link.
  - Auctions are addressed by an opaque random 12-character id in every link and API path, so links can't be enumerated; the bigint stays internal.
- **One LIVE auction per owner (ADR-0018):** a partial unique index plus a check at Start (409 `OWNER_HAS_LIVE_AUCTION`). Start and delete take `FOR UPDATE`.
- **Round amounts (ADR-0021):** min bid, bid increment and player base price must be round numbers (one digit then zeros: 1,000, 2,000, 5,000), checked by one helper in `common` and by CHECK constraints. Team budget is 1,000..1,000,000,000 points. Bids themselves are not restricted.
- **Min bid, base price and bid slabs (ADR-0021 amendment, EPIC-001 rev5):** min bid is the minimum base price; a player's base price is optional and, when set, lies between min bid and the team budget. Bidding opens at the base price, or at min bid without one. The raise is `bidIncrement`, overridden by up to 10 optional bid slabs per auction (`auction_bid_slab`, owned by the auction module, locked once LIVE). Live bidding gets every amount from the pure `BidRules` (`openingBid`, `currentRaise`, `nextBid`) in the auction module's public API; the auctioneer taps the bidding team, the app shows current price, current raise and leading team.
- **One session per user (ADR-0016 amendment, 2026-12-13):** a login on a new phone revokes the user's other session; the old phone's refresh gets 401 `SESSION_REPLACED`, and its access token lapses within 15 minutes.
- **Team owners and linked players (ADR-0023, EPIC-001 rev6):** every team has an owner who is a registered user (found through the auth module's `UserDirectory`); the owner accepts or rejects in DRAFT, and Start needs every owner to have accepted. Players whose phone matches a registered user are linked. The auction list shows the caller's auctions as auctioneer, team owner or player. No new JWT roles: per-auction rights are checked in services.
- **Live bidding (ADR-0022, EPIC-001 rev6):** the current lot of a LIVE auction lives in memory under one lock per auction; a bid is `{ lotId, version, amount }` and never touches the database; the first bid for a version wins, others get 409 with the state. Lot open, Sold and Unsold are short transactions (Sold writes the player sale, team purse, lot and the batch of bids). Live events go to every device over SSE (`/auctions/{id}/live`). **v1 runs one application pod**; multi-instance (Redis or LISTEN/NOTIFY) is v2. A restart restarts bidding on the current player.
- **Design per feature:** `docs/design/<EPIC-ID>/` holds the HLD and sequence diagram sources (ADR-0013).
- **Config:** `application.yml` + `-dev/-uat/-prod`; secrets only from env vars / K8s Secrets.
- **Delivery:** multi-stage Docker image (non-root), Kustomize overlays, GitHub Actions CI.

## Testing pyramid and ownership
| Level | Where | Owner |
|---|---|---|
| Unit + Spring component tests, modularity test | `cricket-auction/src/test` (all packages except `functional`) | developer |
| Functional (whole app on a random port + real PostgreSQL, RestAssured over HTTP, one+ test per AC) | `cricket-auction/src/test/java/com/cricketauction/functional` | functional-tester |
