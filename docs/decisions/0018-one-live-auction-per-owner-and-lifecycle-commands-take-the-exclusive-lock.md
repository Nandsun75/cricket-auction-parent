# ADR-0018: One LIVE auction per owner; lifecycle commands (start, delete) take the exclusive lock

- Status: Accepted (EPIC-001 design approved by the user on 2026-12-12). Amends ADR-0015.
- Date: 2026-12-11
- Deciders: user (product owner), lead/architect

## Context
The user, on FEAT-002 OQ-5 (2026-12-11): "If one auction has started, he can't start another until he completes the live one." This is a Start rule that spans auctions of one owner.

Two Starts of **different** auctions by the same owner can run at the same time on different pods. The ADR-0015 lock is on each auction's own row, so it doesn't serialize them.

FEAT-005 OQ-5 asks a related question: may the owner delete a DRAFT auction while one of its bulk upload jobs is running? With ADR-0015, delete took the shared `FOR SHARE` lock like any settings edit. A running job's later batches would then fail with 404 halfway through.

### Options considered
- (a) **Chosen:** a partial unique index (`owner_user_id WHERE status = 'LIVE'`), plus an explicit pre-check in the Start transaction for a clear error.
  - It is declarative: every path that sets LIVE, today and later, is covered.
  - The database settles the race.
- (b) `pg_advisory_xact_lock(owner_user_id)` around the check. It works, but only if every code path remembers to take the lock. Rejected as the primary mechanism.
- (c) Lock all of the owner's auction rows `FOR UPDATE` before checking. Rejected: lock ordering across rows invites deadlocks, and it blocks edits of the owner's other DRAFT auctions.
- (d) `SERIALIZABLE` isolation. Rejected: retries on every serialization failure (same reason as ADR-0015).

## Decision
1. **Index.** It goes in the auction migration:
   ```sql
   CREATE UNIQUE INDEX auction_one_live_per_owner ON auction_auction (owner_user_id) WHERE status = 'LIVE';
   ```
2. **Start.** This extends ADR-0015's Start transaction:
   1. `SELECT … FROM auction_auction WHERE id = ? FOR UPDATE`
      - 404 `AUCTION_NOT_FOUND`
      - 403 `NOT_AUCTION_OWNER`
      - 409 `AUCTION_NOT_STARTABLE` (not DRAFT)
   2. `SELECT public_id FROM auction_auction WHERE owner_user_id = :owner AND status = 'LIVE' LIMIT 1`. A row → 409 `OWNER_HAS_LIVE_AUCTION`, with extension member `liveAuctionId` so the client can link to it.
   3. 409 `BULK_UPLOAD_IN_PROGRESS`, then the counts and `StartEligibility` → 409 `START_PRECONDITIONS_NOT_MET` (unchanged).
   4. `UPDATE … SET status = 'LIVE' …`. A concurrent Start of another auction by the same owner passes step 2 too. Its `UPDATE` then waits on the unique-index entry until the first commits, and fails with SQLSTATE 23505 on `auction_one_live_per_owner`. The lifecycle service translates that one constraint into 409 `OWNER_HAS_LIVE_AUCTION`. Other integrity errors keep their generic mapping. If the first Start rolls back, the second succeeds.

   **Check order on Start:**
   1. 401
   2. 403 `FORBIDDEN`
   3. 404 `AUCTION_NOT_FOUND`
   4. 403 `NOT_AUCTION_OWNER`
   5. 409 `AUCTION_NOT_STARTABLE`
   6. 409 `OWNER_HAS_LIVE_AUCTION`
   7. 409 `BULK_UPLOAD_IN_PROGRESS`
   8. 409 `START_PRECONDITIONS_NOT_MET`

   `startReadiness` on GET keeps answering only the team/player rule (`eligible`). The one-LIVE rule is reported by Start.
3. **Delete is a lifecycle command.** `DELETE /auctions/{id}` (DRAFT only) takes `FOR UPDATE` on the auction row instead of the guard's `FOR SHARE`:
   - It refuses with 409 `BULK_UPLOAD_IN_PROGRESS` while a job runs. This answers FEAT-005 OQ-5; the user accepted it (E1-Q28, 2026-12-11).
   - In the same transaction it publishes `AuctionDeleting(auctionId)`. Team and player handle it with a synchronous `@EventListener` that deletes their rows before commit. Photo blobs are removed after commit.
   - Waiting writers then find no row and get 404.
4. **Unchanged.** The `ChangeScope` matrix of ADR-0015 is unchanged: delete is still allowed only in DRAFT.

## Consequences
- **Correctness.** At most one LIVE auction per owner, guaranteed by the database even under concurrent Starts on different pods.
- **Until FEAT-010 (Complete auction) exists, a LIVE auction can never leave LIVE.** So an owner who has started one auction can **never start a second**: every later Start gets 409 `OWNER_HAS_LIVE_AUCTION`. FEAT-010 should be delivered before the product is used for more than one auction per account The user decided (E1-Q27, 2026-12-11) that FEAT-010 is built right after FEAT-008.
- **Testing.** Functional tests must use a fresh owner (self-registration, ADR-0016) for every test that starts an auction. Otherwise one test's LIVE auction blocks the next. The race "two Starts of two auctions by one owner" gets one functional AC (exactly one 200) and a developer component test on real PostgreSQL.
- **Bulk upload.** Delete and Start now behave the same way towards a running bulk upload.
