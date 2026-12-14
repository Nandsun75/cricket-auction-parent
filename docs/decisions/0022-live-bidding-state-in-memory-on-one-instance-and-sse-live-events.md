# ADR-0022: Live bidding state in memory on one instance, and SSE for live events

- Status: Accepted (EPIC-001 rev6 design approved; ADR accepted by the user on 2026-12-14)
- Date: 2026-12-13
- Deciders: user (product owner), architect

## Context
EPIC-001 rev6 (user decisions, 2026-12-13): team owners bid from their own phones, with no timer. The auctioneer closes each player with Sold or Unsold. Every device (auctioneer, owners, anonymous viewers by link) must see each bid at once. The user asked:
- "the live bidding state of the current player is kept in memory (cache), not written to the database on every bid";
- the first bid for a version wins, and the others get 409 with the current state; a double tap or retry never raises twice;
- losing the cache on a restart only restarts bidding for the current player, which is acceptable;
- Sold is written synchronously in one transaction (player, price, team, budget, bid history); the next player can be put up only after that write succeeds;
- one app instance per auction in v1; multi-instance is v2.

The current deployment description says "stateless pods, HPA" (architecture.md), and ADR-0015 locks the auction row for writes.

### Options considered
- (a) **Every bid in PostgreSQL** with optimistic locking on the player row. Survives restarts and works on many pods, but one write per bid, row contention during bursts of bids, and a poll or a notification channel would still be needed for live updates. Rejected by the user.
- (b) **Redis** for the lot and pub/sub. Multi-instance ready, but new infrastructure to run, secure and monitor for a single-instance v1. Deferred to v2.
- (c) **Chosen:** the lot in the JVM of one instance, guarded by one lock per auction; PostgreSQL only for lot open, Sold and Unsold.
- Live push: (d) polling (load grows with viewers, seconds of delay); (e) WebSocket/STOMP (two-way channel not needed, since bids are ordinary authenticated REST calls; more ingress and client complexity); (f) **chosen: Server-Sent Events**, one way server → client, plain HTTP, auto-reconnect in every browser and mobile HTTP client; (g) PostgreSQL LISTEN/NOTIFY to fan out between pods: not needed with one instance, kept as the v2 path.

## Decision
1. **In-memory live state (bidding module, `internal`).** Per LIVE auction: the `BidRules`, each team's purse (remaining budget, squad size) and owner → team map, and the current lot `{ lotId (random UUID), playerId, openingPrice, currentPrice, leadingTeamId, version, state OPEN|CLOSING, openedAt, bids[] }` with each team's `maxBid` for that lot (ADR-0021 amendment (b)). Loaded lazily from PostgreSQL on first use, dropped on `AuctionCompleted`. Every mutation runs under one `ReentrantLock` per auction.
2. **Bids never touch the database.** A bid is `{ lotId, version, amount }` from the owner of an ACCEPTED team. Under the lock: wrong lot → 409 `NO_OPEN_LOT`; the caller already leads → 200 unchanged (the user's earlier rule, which also makes a retry or double tap harmless); `CLOSING` → 409 `LOT_CLOSING`; stale version → 409 `BID_OUTDATED`; amount not one of the three offered options → 400 `INVALID_BID_AMOUNT`; squad full → 409 `SQUAD_FULL`; above the team's max bid → 409 `BID_ABOVE_MAX_BID`. Every 409 carries the current state. Accepted: append the bid, version + 1.
3. **Database writes per lot, not per bid.** Opening a lot picks a random `AVAILABLE` player (v1 is random only; choosing a player is v2, E1-Q83) and sets it `IN_BIDDING` (one short transaction; a partial unique index allows one per auction). Sold: the lot goes `CLOSING` under the lock, then one transaction writes the player sale, the team purchase, the lot row and a batch insert of the bids; on commit the lot is cleared, on failure it reopens unchanged (503 `SALE_NOT_SAVED`, the auctioneer taps Sold again). Unsold works the same way without bids.
4. **Restart recovery.** With no lot in memory and a player `IN_BIDDING` in the database, the first live call creates a new lot (new `lotId`) for that player at the opening price with no bids and pushes `lot-restarted`.
5. **SSE.** `GET /api/v1/auctions/{id}/live` (public, `text/event-stream`). The first event is always a full `snapshot` (current lot with all bids, team purses); then `lot-opened`, `bid`, `sold`, `unsold`, `lot-restarted`, `player-available`, `auction-completed`, each with a per-auction `seq`. A heartbeat comment every 15 s. Reconnects get a fresh snapshot (no replay by `Last-Event-ID`). Events are queued per auction in `seq` order and sent outside the bidding lock. `GET /api/v1/auctions/{id}/live/state` returns the same snapshot as JSON.
6. **One instance in v1.** The live state is correct only if every request of an auction reaches the same JVM, so v1 runs **one application pod** (no HPA, `replicas: 1`, rolling updates avoided during a live auction).

## Consequences
- Bids cost microseconds and never wait on the database; a burst of bids cannot contend on a row.
- A restart or deployment during a live auction loses the current player's bids (accepted by the user); the player restarts at the opening price. Deploy between auctions.
- **Follow-up for the developer/lead (not architect-owned files):** set the prod (and uat) overlays to one replica without autoscaling; configure the ingress for SSE (`proxy-buffering off` for `text/event-stream`, read timeout of at least 1 hour); check that `FinalLogFilter` writes one `final_log` when an async SSE request ends; add `/live` and `/live/state` to the public GET matchers in `SecurityConfig`.
- SSE connections are limited per auction and per instance (configuration, defaults 1,000 and 5,000) → 503 `LIVE_CONNECTIONS_FULL`; the app then polls `/live/state`.
- Metrics: live connections, bids accepted/refused, sale latency.
- **v2, multi-instance:** move the lot to Redis (or keep it in one pod and route by auction id) and fan out events with Redis pub/sub or PostgreSQL LISTEN/NOTIFY. The REST and SSE contracts stay the same.

## Clarification 2026-12-14 (EPIC-001 story sign-off SPI sync)
Finalized cross-module SPI and schema details confirmed across the approved EPIC-001 stories (FEAT-004, FEAT-007, FEAT-018, FEAT-020, FEAT-023):
- **`PlayerLots` (player public API):** alongside `putUpRandom`, `recordSale`, `markUnsold`, and `findInBidding`, exposes:
  - `availableBasePrices(auctionId)` — returns raw nullable `base_price` values so `bidding` maps them through `BidRules.openingBid` (keeping `BidRules` the sole source of opening amounts per ADR-0021);
  - `statusCounts(auctionId)` — returns `{ available, inBidding, sold, unsold }` so live-state `counts` stay exact after LIVE player adds, deletes, and make-available;
  - `findById(auctionId, playerId)` — used by the `COMPLETED` player card endpoint (`bidding`, FEAT-020) without reading `player_player`.
- **`Sold` safe retry (`lot_id` tracking):** `bidding_lot` stores `lot_id uuid NOT NULL UNIQUE` alongside `(auction_id, player_id)` (and the in-memory auction state keeps a `soldByLotId` map), so a retried `POST …/lots/current/sold` with an already-sold `lotId` deterministically returns `200` with the recorded sale instead of `409 NO_OPEN_LOT`.
- **`TeamDirectory` (`ownerStatus`):** `TeamDirectory` exposes `ownerStatus` per team (ADR-0023) so `bidding` can enforce `403 NOT_TEAM_OWNER` before `409 AUCTION_NOT_LIVE` on DRAFT/COMPLETED auctions when the caller is not an `ACCEPTED` team owner.
- **`FinalLogFilter` SSE note:** `FinalLogFilter` must bypass `ContentCachingResponseWrapper` for `GET …/live` SSE responses (buffering breaks streaming) and emit the single `final_log` event via `AsyncListener` when the stream ends (FEAT-018).
