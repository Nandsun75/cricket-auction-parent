# ADR-0015: Auction lifecycle guard (row lock on the auction) and start count providers

- Status: Accepted
- Date: 2026-12-11
- Deciders: user (product owner, approved EPIC-001 on 2026-12-11), lead/architect

## Context
EPIC-001 (final decisions of 2026-12-11): the lifecycle is DRAFT → LIVE → COMPLETED. The owner starts an auction explicitly; there is no auto-start, no HOLD and no undo. In DRAFT everything is editable. In LIVE the auction settings and teams are locked; players can still be added one by one, edited and removed while they are not sold. In COMPLETED everything is read-only.

Starting has a rule that spans modules. With T registered teams (team module) and P players not sold (player module), the auction can start when T ≥ 2 and P ≥ (T − 1) × maxPlayersPerTeam + minPlayersPerTeam. The rule is counted at the moment of Start, because teams and players change freely in DRAFT.

Two problems follow.
1. **Race between start and edits.** A team or player write that has read "DRAFT" can commit after Start has counted. That leaves a LIVE auction whose eligibility was never checked against its real rows. The `version` column protects only the auction row; ADR-0004 forbids touching other modules' tables.
2. **Dependency direction.** The intended dependencies are `team → auction` and `player → auction`. If auction called team or player services, that would create a cycle, and `ModularityTest` rejects cycles.

Options considered:
- (a) Optimistic only: writers re-read the auction status. Rejected: the check-then-write window stays open.
- (b) Auction keeps counters fed by events. Rejected: eventually consistent, so Start can see stale counts. It also needs listeners and a publication registry.
- (c) `SERIALIZABLE` isolation. Rejected: every write would need retries for serialization failures.
- (d) **Chosen:** a shared/exclusive row lock on the auction row through the auction module's public API, plus count-provider interfaces that team and player implement.

## Decision
- **Guard.** The auction public package exposes `AuctionGuard.lockForChange(auctionId, actingUserId, ChangeScope)`. Scopes: `AUCTION_SETTINGS`, `TEAMS`, `PLAYERS`, `PLAYER_BULK_UPLOAD`.
  - It runs in the caller's transaction (`Propagation.MANDATORY`) and executes `SELECT … FROM auction_auction WHERE id = ? FOR SHARE`.
  - It throws `404 AUCTION_NOT_FOUND`, `403 NOT_AUCTION_OWNER` or `409 AUCTION_LOCKED` per the matrix:

  | Scope | DRAFT | LIVE | COMPLETED |
  |---|---|---|---|
  | `AUCTION_SETTINGS` | yes | no | no |
  | `TEAMS` | yes | no | no |
  | `PLAYERS` | yes | yes | no |
  | `PLAYER_BULK_UPLOAD` | yes | no | no |

  Every team and player write calls it first.
- **Player-level rules stay in the player module.** "Not SOLD" is player data, so the player module enforces it with `… WHERE status <> 'SOLD'` and returns `409 PLAYER_SOLD`. The FEAT-007 rule for the player currently being bid on uses the same place and a reserved status (`IN_BIDDING`).
- **Count providers.** The auction public package defines `TeamCountProvider.countTeams(auctionId)` and `PlayerCountProvider.countAvailablePlayers(auctionId)` and `PlayerCountProvider.isBulkUploadRunning(auctionId)`. Team and player implement them in their `internal` packages; auction gets exactly one bean of each. Auction owns the eligibility rule (`StartEligibility`, a pure function). When players are short, the violation always carries X = R − P players to add, plus at most one adjustment that fits the current players, tried in order: min Y, then max Z, then min = max = W = ⌊P/T⌋ (EPIC-001 LLD). The compile-time dependency stays `team → auction` and `player → auction`, with no cycle.
- **Start.** One transaction:
  1. `SELECT … FOR UPDATE` on the auction row. It waits for in-flight `FOR SHARE` holders; later writers wait and then see LIVE.
  2. Refuse with `409 BULK_UPLOAD_IN_PROGRESS` if a bulk upload job for the auction is running. Otherwise count teams and players, and evaluate eligibility.
  3. `UPDATE … SET status='LIVE', started_at=clock.instant(), version=version+1 WHERE status='DRAFT'`.

  The same counts also feed the read-only `startReadiness` on GET in DRAFT, without a lock; Start always re-checks.
- **Auction settings edits** keep optimistic locking: `UPDATE … WHERE id=? AND version=? AND status='DRAFT'`. When 0 rows change, the service answers `409 AUCTION_LOCKED` (not DRAFT) or `409 CONCURRENT_UPDATE` (stale version).
- **Event.** `AuctionStarted(auctionId, scheduledStartAt, startedAt, startedEarly)` is a Spring application event, delivered after commit. There is no consumer in EPIC-001; bidding (FEAT-007) and the real-time push (Q10) subscribe later.

## Consequences
- Easier: one rule for every write in an auction ("ask the guard first"); exact start eligibility; the business formula sits in one module; the module boundaries hold.
- Harder: every team and player write takes a short shared lock on one auction row. Contention is negligible: shared locks don't block each other, and only start/complete take the exclusive lock, for milliseconds.
- The guard must run inside a transaction, which `MANDATORY` enforces. Bulk upload (DRAFT only) calls it with `PLAYER_BULK_UPLOAD` once per batch transaction. Job submission records the job as RUNNING in the same transaction as its guard call, so Start (under `FOR UPDATE`) always sees it and refuses with `BULK_UPLOAD_IN_PROGRESS`. Interrupted jobs must be marked FAILED (for example on application start), or they would block Start forever.
- Completing an auction (LIVE → COMPLETED, later story) reuses the `FOR UPDATE` pattern.
- When a consumer of `AuctionStarted` needs guaranteed delivery, that story decides on Spring Modulith's JDBC event publication registry, in its own ADR.

## Amendments
- **2026-12-11 (EPIC-001 rev2; approved by the user on 2026-12-12).** The decision above stays, with three changes:
  - [ADR-0018](0018-one-live-auction-per-owner-and-lifecycle-commands-take-the-exclusive-lock.md) adds the "one LIVE auction per owner" Start check (a partial unique index plus a pre-check, 409 `OWNER_HAS_LIVE_AUCTION`). It also makes auction delete a lifecycle command under `FOR UPDATE`, refused while a bulk upload runs.
  - [ADR-0017](0017-public-read-only-auction-access-and-opaque-auction-id.md) makes all auction reads public and writes owner-only (no city rule).
  - The opaque auction id was accepted (E1-Q24, user, 2026-12-11), so `lockForChange` takes the auction's public id and returns `AuctionRef` with the internal id.
- **2026-12-13 (EPIC-001 rev5, BA point D-8).** Adds that are capped (team add, max 100; single player add and each bulk-upload batch, max 1,000 players) call `AuctionGuard.lockForAdd(auctionId, actingUserId, scope)`, which takes `FOR UPDATE` on the auction row instead of `FOR SHARE`. Two concurrent adds would otherwise both count 99 under their shared locks and both insert. With the exclusive lock the second add waits, then counts again in a new statement (READ COMMITTED) and sees the first one. Edits and deletes keep `FOR SHARE`. The lock is held for one count and one insert, so serializing adds of one auction costs milliseconds. Rejected: an advisory lock per auction (a second lock order to reason about next to the row lock); a counter column on `auction_auction` (the auction module would track team and player counts it does not own).

- **2026-12-13 (EPIC-001 rev6, Accepted 2026-12-14).** New `ChangeScope`s, all `FOR SHARE`:
  - `TEAM_OWNER_RESPONSE`: DRAFT only, **no** auctioneer check (the team module checks that the caller owns the team); used by accept/reject (ADR-0023).
  - `LOTS`: auctioneer only, **LIVE only** (409 `AUCTION_NOT_LIVE` otherwise); used by put-up, Sold and Unsold (ADR-0022). Complete keeps `FOR UPDATE`, so a sale and a Complete are serialized.
  - Make available (UNSOLD → AVAILABLE) uses `PLAYERS` and the player module accepts it only while LIVE.
  - `TeamCountProvider` gains `ownerStatusCounts(auctionId)` (and a batch form for the list); Start adds the violation `TEAM_OWNERS_NOT_ACCEPTED { pending, rejected }`. `PlayerCountProvider.hasPlayerInBidding` now reads the real `IN_BIDDING` status.

- **2026-12-14 (EPIC-001 rev6 story answers; user decision on FEAT-004 OQ-8, architect on consistency).**
  - **Only AVAILABLE players are mutable.** Player statuses are `AVAILABLE`, `IN_BIDDING`, `SOLD`, `UNSOLD`. Edit, delete and photo upload are allowed only for an `AVAILABLE` player; the write is `… WHERE status = 'AVAILABLE'` (was `status <> 'SOLD'`). On 0 rows the re-read answers 409 `PLAYER_IN_BIDDING` (the player on the block) or 409 `PLAYER_LOCKED` (`SOLD` or `UNSOLD`, extension member `playerStatus`); `PLAYER_SOLD` is retired. An `UNSOLD` player becomes mutable again after make-available. The auction status is still checked first, so a COMPLETED auction answers 409 `AUCTION_LOCKED`.
  - **Make available uses the `LOTS` scope** (auctioneer, LIVE only) instead of `PLAYERS`, so DRAFT and COMPLETED both answer 409 `AUCTION_NOT_LIVE`. Rule for the two codes: `AUCTION_LOCKED` = a write that was allowed earlier is frozen now; `AUCTION_NOT_LIVE` = an action that exists only while LIVE (put up, bid, Sold, Unsold, make available).

- **2026-12-14 (EPIC-001 story sign-off SPI sync).** Finalized cross-module SPI details confirmed across the 18 approved EPIC-001 stories (no behaviour change):
  - **`AuctionRef`** carries `maxPlayersPerTeam` alongside `id`, `publicId`, `ownerUserId`, `status`, `minBid`, and `budgetPerTeam`, so `team` (`TeamPurses`) and `bidding` read squad caps without querying `auction_auction`.
  - **`TEAM_OWNER_RESPONSE` check order:** `AuctionGuard.lockForChange(auctionId, actingUserId, TEAM_OWNER_RESPONSE)` locks the auction row `FOR SHARE` and returns `AuctionRef` without throwing `AUCTION_LOCKED` up front, allowing `team` to enforce `TEAM_NOT_FOUND → NOT_TEAM_OWNER → AUCTION_LOCKED` (FEAT-017).
  - **Batch count providers** for paginated `actionItems` on `GET /api/v1/auctions`: `TeamCountProvider.ownerStatusCountsByAuction(auctionIds)` and `PlayerCountProvider.countAvailablePlayersByAuction(auctionIds)` (one grouped query per module per page).
