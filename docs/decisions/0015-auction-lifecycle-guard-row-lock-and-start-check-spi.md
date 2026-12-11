# ADR-0015: Auction lifecycle guard (row lock on the auction) and start-check SPI

- Status: Proposed
- Date: 2026-12-11
- Deciders: lead/architect (pending user approval of EPIC-001)

## Context
EPIC-001: the auctioneer starts an auction explicitly (DRAFT → LIVE). From then on, auction settings and teams are locked, and players can still be added and edited (Q4, Q14). Starting has preconditions that live in other modules: the registered teams (team module) and the minimum number of players (player module, Q9).

Two problems follow.
1. **Race between start and edits.** A team insert that has read "DRAFT" can commit after the start has counted the teams, which leaves a LIVE auction with an unchecked team list. The `version` column on the auction row protects edits *of the auction row*. It cannot protect rows owned by other modules (ADR-0004: no module touches another's tables).
2. **Dependency direction.** The intended dependencies are `team → auction` and `player → auction`. If the auction module asked team and player for counts, that would create a cycle, and `ModularityTest` rejects cycles.

Options considered:
- (a) Optimistic only: team/player writes re-read the auction status. Rejected because the check-then-write window stays open.
- (b) Auction keeps team/player counters fed by events. Rejected: eventually consistent, so a start can see stale counts. It also needs more moving parts (listeners, a publication registry).
- (c) `SERIALIZABLE` isolation for these transactions. Rejected: the app must retry serialization failures everywhere, and team/player code must know about it.
- (d) **Chosen:** a shared/exclusive row lock on the auction row through the auction module's public API, plus a start-check SPI that team and player implement.

## Decision
- The auction module's public package exposes `AuctionGuard.lockForChange(auctionId, actingUserId, ChangeScope)` (`ChangeScope` = `AUCTION_SETTINGS`, `TEAMS`, `PLAYERS`). It runs in the caller's transaction (`Propagation.MANDATORY`) and executes `SELECT … FROM auction_auction WHERE id = ? FOR SHARE`. It returns `404 AUCTION_NOT_FOUND`, `403 NOT_AUCTION_OWNER` or `409 AUCTION_LOCKED` according to the edit matrix (DRAFT: all; LIVE: players only; COMPLETED: none). Every team and player write calls it first.
- Starting runs in one transaction. It takes `SELECT … FOR UPDATE` on the auction row first, then runs every `AuctionStartCheck` bean, then sets `status = 'LIVE'`, `started_at = clock.instant()`, `version = version + 1` with a `WHERE status = 'DRAFT'` condition. `FOR UPDATE` waits for in-flight `FOR SHARE` holders, and later writers wait and then see LIVE. Neither side can slip in.
- `AuctionStartCheck` (interface in the auction public package) is implemented by `team` and `player` in their `internal` packages and found by Spring as beans. The compile-time dependency stays `team → auction` and `player → auction`, with no cycle.
- Edits of the auction row itself keep optimistic locking: `UPDATE … WHERE id = ? AND version = ? AND status = 'DRAFT'`. When 0 rows change, the service returns `409 AUCTION_LOCKED` (not DRAFT) or `409 CONCURRENT_UPDATE` (stale version).
- `AuctionStarted` is published as a Spring application event and delivered after commit. It has no consumer in EPIC-001; bidding (FEAT-007) and the real-time push (Q10) subscribe later.

## Consequences
- Easier: one clear rule for every write in an auction ("ask the guard first"); the start preconditions are exact; the module boundaries hold.
- Harder: every team/player write takes a short shared lock on one auction row. Contention is negligible: shared locks don't block each other, and only start/complete take the exclusive lock, for milliseconds.
- The guard must be called inside a transaction, which `MANDATORY` enforces. Developers must not call it from non-transactional code. Bulk upload (FEAT-005) calls it once per batch transaction.
- Completing an auction (LIVE → COMPLETED, later) reuses the same `FOR UPDATE` pattern.
- When a consumer of `AuctionStarted` needs guaranteed delivery (FEAT-007 or real-time push), that story decides on Spring Modulith's JDBC event publication registry. That choice needs its own ADR.
