# ADR-0026: Guest auctioneer sessions without a phone number

- Status: Proposed (EPIC-004, awaiting the user's approval)
- Date: 2026-12-18
- Deciders: user (product owner), architect

## Context
The user wants an auctioneer to create and run an auction before registering, and to keep that auction when they register later.
Today every user is an Indian mobile number verified by OTP (ADR-0019), every token comes from an OTP-verified session (ADR-0016),
and every auction write needs a logged-in `AUCTIONEER`. `auth_user.phone_e164` is `NOT NULL`. Team owners and players are linked
registered users found by phone (ADR-0023), so they are not affected.

Options considered:
- (a) **Guest user row with no phone, upgraded in place. Chosen.** `POST /api/v1/auth/guest` creates an `auth_user` with
  `kind = GUEST` and no phone and returns a normal session (access + refresh token, ADR-0016). When the guest later registers
  or logs in with OTP while holding the guest token, the same user id becomes the registered user (register) or the guest's
  auctions move to the existing account (login). Every module keeps working with a user id; nothing else changes shape.
- (b) Anonymous auctions owned by a secret "edit key" in the link. Every auction write path would need a second auth model;
  a leaked link hands over the auction. Rejected.
- (c) Device id without a session. Spoofable, no refresh, no logout. Rejected.
- (d) Require OTP first (status quo). The user asked for the opposite. Rejected.

## Decision
1. **Guest users.** `auth_user` gets `kind text NOT NULL DEFAULT 'REGISTERED' CHECK (kind IN ('REGISTERED','GUEST'))`;
   `phone_e164` becomes nullable with `CHECK ((kind = 'GUEST') = (phone_e164 IS NULL))`; the unique phone constraint stays
   (NULLs do not clash). A guest gives a first name (and optional last name) so team owners see who invited them.
2. **Guest session.** `POST /api/v1/auth/guest { firstName, lastName? }` (public) → 201 with the same body as login verify,
   plus `user.guest = true`. Access token claims: `roles = [AUCTIONEER]`, `guest = true`. Refresh rotation and reuse detection
   are unchanged (ADR-0016). One active session per user applies (FEAT-016).
3. **Limits.** At most `app.auth.guest.max-per-ip-per-day` (default 5) guest sessions per client IP per day → 429 `GUEST_RATE_LIMITED`
   with `Retry-After`. A guest owns at most one auction that is not `COMPLETED` → 409 `GUEST_AUCTION_LIMIT` (auction module
   reads `guest` from the token). A guest cannot be a team owner or a player (they have no phone, so lookups never find them).
   User lookup by phone (FEAT-022) for guests is limited to `app.auth.guest.lookups-per-day` (default 50) → 429 `LOOKUP_RATE_LIMITED`.
4. **Upgrade.** `POST /api/v1/auth/register` and `/login` accept an optional guest bearer token. On a successful OTP verify:
   - register (new phone): the guest row is updated in place (`kind = REGISTERED`, phone, names). Same user id, so nothing moves.
   - login (existing account): `auth` publishes `GuestMerged(guestUserId, userId)` after commit; `auction` moves the guest's
     auctions to `userId` (`owner_user_id`); the guest row and its sessions are deleted. If both own a `LIVE` auction
     (one live auction per owner, ADR-0018), verify fails with 409 `GUEST_MERGE_LIVE_CONFLICT` before anything changes.
   The guest session is revoked; the response carries the registered session.
5. **Clean-up.** Guest users with no auction and no activity for 30 days are deleted by a daily job (auth module). Guest auctions
   are kept like any other auction.

## Consequences
- Easier: a new auctioneer can try the product in one tap; registration later keeps their work.
- Harder: `auth_user.phone_e164` is nullable, so every reader of `UserSummary.phoneE164` must cope with null (only lookups by phone,
  which never match a guest). A new public endpoint that creates rows: protected by the per-IP limit and the one-auction limit.
- Risk: a guest token on a lost phone loses the auction; the app should prompt to register once the auction has teams.
- Amends ADR-0016 (sessions without OTP for guests) and ADR-0019 (identity is a phone number, except guests).
