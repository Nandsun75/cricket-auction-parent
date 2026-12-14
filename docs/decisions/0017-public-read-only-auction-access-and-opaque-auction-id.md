# ADR-0017: Public read-only access to auctions, owner-only writes, and an opaque auction id

- Status: Accepted (EPIC-001 design approved by the user on 2026-12-12, including the city change of the same day). The opaque id was decided by the user on 2026-12-11 (E1-Q24: "ok with this proposal").
- Date: 2026-12-11
- **Amendment 2026-12-13 (EPIC-001 rev5, user: "remove the city option completely. we dont fetch or use city anywhere. we only show user auctions as of now, sorted by live -> draft -> completed"):** the auction has no `city` column and no request carries a city. Decision 4 changes: `GET /api/v1/auctions?status=&page=&size=` (login) lists **only the caller's own auctions**, LIVE first, then DRAFT (by `scheduled_start_at`, then id), then COMPLETED (most recently completed first, then id). The `?city=` parameter, the "same city" group and the `lower(city)` index are gone. Decisions 1-3 (public read of one auction and its teams and players by the opaque id, owner-only writes) stay: other people still reach an auction only through its shared link. Text below that mentions the city is historical.
- Deciders: user (product owner), lead/architect

## Context
The approved EPIC-001 design (2026-12-11) gave access as follows:
- the owner could read and write
- an auctioneer whose JWT `city` matched could read only
- everyone else got 404

The user's answers on FEAT-001 (FQ-6, FQ-7) and FEAT-002 (OQ-1, OQ-2, OQ-4, OQ-6) replace that rule:
- **Public view.** "If I share the auction link with my friend… he can see the live auction, live bidding, player name, base price, current price, teams, team players, team remaining balance, sold players, unsold, yet to participate. Everything without login or location. It is read only."
- **Phone numbers** are not in that list, so they stay private.
- **Writes** are for the owner only, whatever the city.
- **The list** ("my auctions, then auctions in my city, earliest first, status filter") needs login. The city comes from the phone. ~~It was a token claim.~~ **Changed 2026-12-12 (user):** the app reads it from the OS location SDKs after login and sends it as the `city` query parameter of the list; login sends no city. It is free text, compared case-insensitively and **not trimmed** (user's decision).

FEAT-001 FQ-10 points out a problem. If the link carries the numeric auction id (`/auctions/42`), anyone can walk the ids and read every auction of every city: names, teams, players and prices. Self-registration doesn't help, because login is not needed to read.

## Decision
1. **Reads are public.** These GETs need no token and no city:
   - the auction
   - its teams (list and one team)
   - its players (list, one player, photo)
   - later: team balances and the bidding state (FEAT-006/007)

   `SecurityConfig` permits exactly these GET paths:
   - `GET /api/v1/auctions/{id}`
   - `GET /api/v1/auctions/{id}/teams/**`
   - `GET /api/v1/auctions/{id}/players/**`, except `/players/bulk/**`

   `GET /api/v1/auctions` (the list) stays authenticated. A bearer token sent to a public GET is still validated: an invalid or expired token gets 401 `UNAUTHENTICATED`, so the app refreshes it. A valid token is used only for `canManage` and owner-only fields. These GETs have no `@PreAuthorize`.
2. **Owner-only data.**
   - A player's `phone` is returned only to the auction owner; for everyone else the field is omitted.
   - Bulk upload jobs (`/players/bulk/**`) are owner-only reads (FEAT-005 OQ-7).
3. **Writes are owner-only.**
   - Every write needs a token with role `AUCTIONEER` (every account has it, ADR-0016).
   - Any account that isn't the owner gets 403 `NOT_AUCTION_OWNER`. An unknown auction gets 404 `AUCTION_NOT_FOUND`.
   - City plays **no** part in access control; `AuctionGuard` (ADR-0015) already implements exactly this.
4. **The list needs login.** `GET /api/v1/auctions?city=&status=&page=&size=`:
   ```sql
   SELECT …, (owner_user_id = :me) AS mine
     FROM auction_auction
    WHERE (owner_user_id = :me OR (:city IS NOT NULL AND lower(city) = lower(:city)))
      AND (cardinality(:statuses) = 0 OR status = ANY(:statuses))
    ORDER BY mine DESC, (status = 'COMPLETED'), scheduled_start_at, id   -- COMPLETED last in each group
    LIMIT :size OFFSET :offset;
   ```
   - Indexes: `(owner_user_id, scheduled_start_at)` and `(lower(city), scheduled_start_at)`.
   - `city` is optional, up to 100 characters (like the auction's city), otherwise 400 `VALIDATION_FAILED`. Missing or empty (`?city=`): own auctions only, e.g. when the phone has no location permission.
   - The app sends the phone's current city on every list call, so a user who travels sees the new city at once; nothing about the city is stored per user or in the token.
   - **Create:** with no token claim to default from, `city` is required in the create body (1 to 100 characters, stored as sent). The app pre-fills it from the OS location and the user may change it while the auction is in DRAFT (FEAT-002 OQ-1). This replaces "by default fetched from the user's token".
   - Within each group (own, then same city), COMPLETED auctions come last (user's FEAT-002 rule, 2026-12-11); the rest stay earliest first.
   - `lower()` follows the database's UTF-8 ctype. The value is stored and compared untrimmed, as the user decided.
   - The `city` parameter is asserted by the phone, not verified. That is acceptable: it only sorts and filters a list of auctions that are public anyway.
5. **Opaque auction id (decided, E1-Q24).** The auction's external id is a random, immutable `public_id`:
   - 12 characters base62 (~71 bits) from `SecureRandom`, generated on create, `UNIQUE`
   - it is the `{id}` in every `/api/v1/auctions/{id}/…` path and the `id` / `auctionId` field in responses (a JSON string)
   - the `bigint` primary key stays internal; team and player tables keep storing it (plain id, no FK)
   - `AuctionGuard.lockForChange` and a read-side `AuctionDirectory.find(publicId)` take the public id and return `AuctionRef(id, publicId, ownerUserId, status)`, so team and player never parse or guess ids

### Options considered for the link
- (a) Numeric id in public URLs. Rejected: simplest, but enumerable, so every auction in every city can be scraped by counting.
- (b) **Chosen (user, E1-Q24):** an opaque random id used everywhere. One identifier for the client, nothing to enumerate, no extra endpoints.
- (c) A separate share code beside the numeric id (`/public/auctions/{code}` for anonymous reads, `/auctions/{id}` for logged-in reads). Rejected: two ids per auction in the client and two sets of read endpoints. Logged-in reads by numeric id would still be enumerable, because anyone can register.
- (d) Signed, expiring share links. Rejected: the user wants a plain link that keeps working.

## Consequences
- **Easier.**
  - One rule: read is public, write is owner. The city disappears from access control, along with the "same city" 403/404 cases in every story.
  - Viewers need no account.
- **Harder.**
  - Anonymous traffic reaches the API. During a live auction many viewers may poll the auction and player lists. Caching or push is decided with live bidding (FEAT-007, Q10). Until then the reads are plain indexed queries.
  - A leaked link can't be revoked. A "regenerate link" action can be added later (new `public_id`).
- **Logging.** final_log records anonymous requests with no user. Player `phone` stays masked in final_log for everyone (`LogMasker`), including the owner's own responses.
- **Story follow-ups.**
  - FEAT-002 delivers the public-read matchers in `SecurityConfig` (in `common`) for all three read paths, so FEAT-003 and FEAT-004 don't touch it.
  - FEAT-003, FEAT-004 and FEAT-005 replace their "same city read-only / other city 404" ACs with "public read / non-owner write 403".
- This ADR replaces the access paragraph of the EPIC-001 design approved on 2026-12-11. The `AuctionGuard` contract in ADR-0015 is unchanged, apart from the id type in point 5 (E1-Q24).

## Amendment 2026-12-13 (EPIC-001 rev6, Accepted 2026-12-14; ADR-0023)
- **The list** shows the auctions where the caller is the auctioneer, a team owner (invitation PENDING or ACCEPTED; REJECTED is hidden) or a linked player, still LIVE → DRAFT → COMPLETED. Items carry `myRoles`, `myTeam` and, for the auctioneer's DRAFT auctions, `actionItems`.
- **Public reads** add the live stream `GET /auctions/{id}/live` (SSE) and `GET /auctions/{id}/live/state` (ADR-0022), team purses (remaining budget, squad size, max bid) and the player card of a completed auction.
- **Phone numbers:** a team owner's phone is returned masked (e.g. `98******10`) only to the auctioneer and to that owner; public viewers see the owner's name only. Player phones stay auctioneer-only.
- **New non-auctioneer writes:** accept/reject by the team owner and bids by the team owner; everything else stays auctioneer-only.

## Amendment 2026-12-14 (user, EPIC-001 Q41)
- **Declined invitations stay in the list.** A team owner who rejected an invitation still sees the auction in their list, marked "Declined" (`myTeam.ownerStatus = REJECTED`), so they can switch to accept while the auction is DRAFT (E1-Q69). This replaces "REJECTED is hidden" in the rev6 amendment above. Only an owner change by the auctioneer or a team removal takes the auction out of the old owner's list.

## Clarification 2026-12-14 (EPIC-001 story sign-off SPI sync)
- **`AuctionDirectory`** (auction public API) exposes:
  - `find(publicId)` → `AuctionRef` (public id lookup for HTTP controllers)
  - `findById(auctionId)` → `AuctionRef` (internal id lookup, used by `team` for purse/budget reads in FEAT-006)
  - `findStatusesByIds(auctionIds)` → `Map<Long, AuctionStatus>` (used by `player`'s `UserRegistered` listener in FEAT-021 to link players only in `DRAFT` and `LIVE` auctions without touching `auction_auction`)
  - `bidRules(auctionId)` → `BidRules` (ADR-0021)
- **`AuctionRef`** includes `minBid`, `budgetPerTeam`, and `maxPlayersPerTeam` alongside `id`, `publicId`, `ownerUserId`, and `status` (ADR-0015).
