# ADR-0023: Auction participants: team owners and players are linked registered users

- Status: Accepted (EPIC-001 rev6 design approved; ADR accepted by the user on 2026-12-14)
- Date: 2026-12-13
- Deciders: user (product owner), architect

## Context
EPIC-001 rev6 (user decisions, 2026-12-13):
- every team has an owner (name and Indian mobile number); in v1 the owner must already be a registered user; the auction then appears in the owner's auctions list with Accept / Reject; a team takes part only after its owner accepts, and the auction can start only when every owner has accepted;
- only the team's owner can bid for that team;
- players can be added by the phone number of a registered user (linked to that user); a linked player sees the auction in their list;
- SMS invites to unregistered numbers need DLT registration in India, so they are v2.

Until now every account had the role `AUCTIONEER` and ownership was per auction (ADR-0016, ADR-0019); the auction list showed only the caller's own auctions (ADR-0017, rev5).

### Options considered
- (a) **JWT roles** such as `TEAM_OWNER` / `PLAYER`. Rejected: the roles are per auction, not per account; a token would be stale for up to 15 minutes after an accept; it changes the auth module and the token for no gain.
- (b) **Owner data typed on the team** (name + phone) without an account. Rejected for v1: the owner must log in to bid, so an account is needed anyway; this is what v2 SMS invites add.
- (c) **Chosen:** participation lives in the data of the module that owns it. `team_team.owner_user_id` with `owner_status` (`PENDING`, `ACCEPTED`, `REJECTED`); `player_player.user_id` (nullable). Users are found through a new read-only public API of the auth module.

## Decision
1. **`auth` public API `UserDirectory`**: `findByPhone(phoneE164)` and `findById(userId)` → `UserSummary(id, firstName, lastName)`. Used by team and player (`team → auth`, `player → auth`; auth depends only on common, so no cycle). A logged-in lookup `GET /api/v1/users/lookup?phone=` lets the app show the name before saving (404 `PHONE_NOT_REGISTERED`, the same fact the login endpoint already reveals).
2. **Team owner.** `ownerPhone` (10 digits) is required on team create and edit. Not registered → 404 `OWNER_NOT_REGISTERED`; the auctioneer → 409 `AUCTIONEER_CANNOT_OWN_TEAM`; one owner per team and one team per owner per auction (unique `(auction_id, owner_user_id)`) → 409 `OWNER_ALREADY_HAS_TEAM`. A new team, or a changed owner, starts `PENDING`. The team stores only the user id; the name comes from the account.
3. **Accept / reject** (`POST …/teams/{teamId}/accept|reject`): only the team's owner (403 `NOT_TEAM_OWNER`), only in DRAFT (409 `AUCTION_LOCKED`), idempotent, and changeable while DRAFT. The auction guard gets a scope `TEAM_OWNER_RESPONSE` that locks the auction row `FOR SHARE` and checks DRAFT without the auctioneer check; the team module checks the owner.
4. **Start** adds the violation `TEAM_OWNERS_NOT_ACCEPTED { pending, rejected }` through a new `TeamCountProvider.ownerStatusCounts(auctionId)`.
5. **Players.** A player whose phone matches a registered user (`+91` + a 10-digit mobile number) is linked (`user_id`) on add, edit and bulk upload, and when that user registers later (`UserRegistered` event from auth, handled by player after commit). A player is a duplicate only when the phone matches (user, E1-Q96): the same phone twice in one auction → 409 `PLAYER_ALREADY_IN_AUCTION` (a row error in bulk), whether or not the number is registered; players without a phone are never duplicates, even with the same first and last name (no name check, E1-Q59).
6. **Auction list.** `GET /api/v1/auctions` shows the auctions where the caller is the auctioneer, a team owner (PENDING or ACCEPTED invitation) or a linked player. The auction module defines an SPI `ParticipationProvider` (implemented by team and player) and queries `owner_user_id = :me OR id = ANY(:participantAuctionIds)`. Each item carries `myRoles`, `myTeam { id, name, ownerStatus }` and, for the auctioneer's DRAFT auctions, `actionItems`.
7. **Bidding** identifies the caller's team from the owner → team map of the live state (ADR-0022); there is no team id in the bid body.

## Consequences
- No token change, no new JWT role; every account keeps `AUCTIONEER`, and per-auction rights are checked in services.
- The owner's and player's view of an auction is the public read view (ADR-0017); owners get no write rights beyond accept/reject and bids.
- Owner phone numbers are shown masked to the auctioneer and the owner, and never to public viewers.
- v2: SMS invite links for unregistered numbers (DLT), which add an `INVITED` state with a token; nothing in v1 blocks that.

## Amendment 2026-12-14 (user, EPIC-001 Q41)
- Point 6: the team module's `ParticipationProvider` returns teams with owner status `PENDING`, `ACCEPTED` **or `REJECTED`**. A declined auction stays in the owner's list marked "Declined" (`myTeam.ownerStatus = REJECTED`), so the owner can still accept while DRAFT. See the ADR-0017 amendment of the same date.

## Clarification 2026-12-14 (EPIC-001 story sign-off SPI sync)
Finalized cross-module SPI details confirmed across the approved EPIC-001 stories (FEAT-002, FEAT-003, FEAT-004, FEAT-006, FEAT-017, FEAT-021, FEAT-022, FEAT-023):
- **`UserDirectory` / `UserSummary` (`auth` public API):** `UserSummary(id, firstName, lastName, phoneMasked)` carries `phoneMasked` derived inside `auth`, and `UserDirectory` exposes `findByPhone`, `findById`, and batch `findByIds`. Because `team_team` stores only `owner_user_id`, `team` reads `owner.phoneMasked` from `UserSummary` without ever receiving raw E.164 phone numbers.
- **`TeamDirectory` (`team` public API):** exposes `ownerStatus` per team (alongside `id`, `name`, `logoUrl`, `ownerUserId`) so `bidding` enforces `403 NOT_TEAM_OWNER` for `PENDING`/`REJECTED` owners on DRAFT/COMPLETED auctions (ADR-0022).
- **`UserRegistered` listener (`player`):** calls `AuctionDirectory.findStatusesByIds(auctionIds)` (ADR-0017) to link unlinked rows only in `DRAFT` and `LIVE` auctions (excluding `COMPLETED`) without querying `auction_auction`.
- **Related SPI clarifications:** `AuctionRef.maxPlayersPerTeam` and batch count providers (ADR-0015), `AuctionDirectory.findById`/`findStatusesByIds` (ADR-0017), and `PlayerLots` (`availableBasePrices`, `statusCounts`, `findById`) + `bidding_lot.lot_id` (ADR-0022).
