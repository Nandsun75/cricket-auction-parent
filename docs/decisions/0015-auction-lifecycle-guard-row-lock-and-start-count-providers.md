# ADR-0015: Auction lifecycle guard (row lock on the auction) and start count providers

- Status: Proposed
- Date: 2026-12-11
- Deciders: lead/architect (pending user approval of EPIC-001)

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
- **Count providers.** The auction public package defines `TeamCountProvider.countTeams(auctionId)` and `PlayerCountProvider.countAvailablePlayers(auctionId)`. Team and player implement them in their `internal` packages; auction gets exactly one bean of each. Auction owns the eligibility rule (`StartEligibility`, a pure function) and the suggestion numbers X/Y/Z. The compile-time dependency stays `team → auction` and `player → auction`, with no cycle.
- **Start.** One transaction:
  1. `SELECT … FOR UPDATE` on the auction row. It waits for in-flight `FOR SHARE` holders; later writers wait and then see LIVE.
  2. Count teams and players, and evaluate eligibility.
  3. `UPDATE … SET status='LIVE', started_at=clock.instant(), version=version+1 WHERE status='DRAFT'`.

  The same counts also feed the read-only `startReadiness` on GET in DRAFT, without a lock; Start always re-checks.
- **Auction settings edits** keep optimistic locking: `UPDATE … WHERE id=? AND version=? AND status='DRAFT'`. When 0 rows change, the service answers `409 AUCTION_LOCKED` (not DRAFT) or `409 CONCURRENT_UPDATE` (stale version).
- **Event.** `AuctionStarted(auctionId, scheduledStartAt, startedAt, startedEarly)` is a Spring application event, delivered after commit. There is no consumer in EPIC-001; bidding (FEAT-007) and the real-time push (Q10) subscribe later.

## Consequences
- Easier: one rule for every write in an auction ("ask the guard first"); exact start eligibility; the business formula sits in one module; the module boundaries hold.
- Harder: every team and player write takes a short shared lock on one auction row. Contention is negligible: shared locks don't block each other, and only start/complete take the exclusive lock, for milliseconds.
- The guard must run inside a transaction, which `MANDATORY` enforces. Bulk upload (DRAFT only) calls it with `PLAYER_BULK_UPLOAD` once per batch transaction. After Start, its remaining batches are rejected with `AUCTION_LOCKED`; whether Start should instead wait for or refuse a running upload is an open question (EPIC-001 E1-Q21).
- Completing an auction (LIVE → COMPLETED, later story) reuses the `FOR UPDATE` pattern.
- When a consumer of `AuctionStarted` needs guaranteed delivery, that story decides on Spring Modulith's JDBC event publication registry, in its own ADR.
