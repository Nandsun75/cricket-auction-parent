# ADR-0016: Auth sessions with rotating refresh tokens in PostgreSQL

- Status: Accepted (EPIC-001 design approved by the user on 2026-12-12)
- Date: 2026-12-11 (revised the same day for rev3: OTP login)
- Deciders: user (product owner), lead/architect

## Context
The user's answers on FEAT-001 (2026-12-11):
- **Sessions.** "Log in once and stay logged in until I log out" (FEAT-001 OQ-2, FQ-11). Logout ends only that phone's session (FQ-5). Accepted proposal:
  - a short-lived access token (JWT)
  - an opaque refresh token, rotated on every refresh, that expires after 90 days without use (the window restarts on each use)
- **Roles.** Every account has the role `AUCTIONEER`; ownership is per auction.
- **City.** ~~The `city` claim comes from the phone at login and refresh.~~ **Changed 2026-12-12 (user):** tokens carry no city. The app reads the city from the OS location SDKs after login and sends it with the requests that use it (ADR-0017). It is not an account attribute.
- **Multiple pods.** The app runs on 2–6 pods (HPA), so session state must be shared, and the client IP must come from a trusted proxy.

**Rev3 (2026-12-11).** The user replaced username/password with phone number + OTP. How an account is created and proven is now in **ADR-0019**, which moved to its own feature **EPIC-002** (OTP registration and login, 2026-12-12: separate register and login flows). This ADR keeps only the session part, which both login flows end in, and the client-IP rule that ADR-0019's per-IP limit relies on. The rev2 parts are removed from this ADR:
- the password column and BCrypt
- `auth_login_failure` and its per-username lock
- `TOO_MANY_LOGIN_ATTEMPTS`
- `POST /auth/login`

ADR-0006 (HS256 JWT through Spring's resource server) stays. This ADR adds how tokens are issued, renewed and revoked.

### Options considered (session model)
- (a) A long-lived access JWT (e.g. 90 days). Rejected: logout cannot revoke one device's token, and a leaked token stays valid for months.
- (b) Stateless JWT refresh tokens. Rejected: rotation and per-device logout need server-side state anyway.
- (c) Spring Authorization Server or an external IdP. Rejected for now: full OAuth2 flows that we don't need. ADR-0006 keeps that door open.
- (d) Server-side HTTP sessions (Spring Session JDBC, cookies). Rejected: cookie sessions are awkward for a mobile API and make every request stateful.
- (e) Redis for sessions. Rejected: new stateful infrastructure for a few writes per minute.
- (f) **Chosen:** a short-lived HS256 access JWT, plus an opaque refresh token stored only as a hash, one row per device session, in PostgreSQL.

## Decision

### Table (auth module, `db/migration/auth/`)
```sql
CREATE TABLE auth_refresh_token (            -- one row per device session
  id                  bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  user_id             bigint      NOT NULL REFERENCES auth_user (id) ON DELETE CASCADE,  -- same module (ADR-0019)
  token_hash          bytea       NOT NULL,  -- SHA-256 of the current refresh token
  previous_token_hash bytea       NULL,      -- SHA-256 of the token it replaced (reuse detection, grace)
  rotated_at          timestamptz NULL,      -- when previous_token_hash was replaced (grace window, E1-Q29 / E2-Q9: 60 s)
  created_at          timestamptz NOT NULL,
  last_used_at        timestamptz NOT NULL,
  expires_at          timestamptz NOT NULL,  -- last_used_at + inactivity lifetime (default 90 d)
  revoked_at          timestamptz NULL,
  CONSTRAINT auth_refresh_token_hash_uk UNIQUE (token_hash)
);
CREATE INDEX auth_refresh_token_user_idx ON auth_refresh_token (user_id);
CREATE INDEX auth_refresh_token_prev_idx ON auth_refresh_token (previous_token_hash)
  WHERE previous_token_hash IS NOT NULL;
```

### Tokens and claims (other stories rely on these)
- **Access token.** An HS256 JWT signed with the existing `JwtEncoder` (ADR-0006).
  - Claims:
    - `sub` = the user id (`auth_user.id`, as a string). It is **never the phone number**, which is PII.
    - `roles = ["AUCTIONEER"]`.
    - `iss`, `iat`, `exp`.
  - Lifetime `app.security.jwt.ttl`, default **15 min** (today 8 h).
  - Clock skew `app.security.jwt.clock-skew`, default **60 s** in every profile (Spring Security's default): a token is still accepted up to 60 s after `exp`, which tolerates small clock differences between pods. Tests that check expiry set it to `0s` together with a short `ttl` (lead decision 2026-12-12, FEAT-012 AC-13).
  - It cannot be revoked; it simply expires.
- **401 `UNAUTHENTICATED`.** A missing, malformed, badly signed or expired access token gets 401 `UNAUTHENTICATED`:
  - on every endpoint that needs a token
  - **also on public GETs when a bad token is sent**, so the app knows to refresh
  - **except on the five public auth endpoints** (`/register`, `/register/verify`, `/login`, `/login/verify`, `/refresh`), which ignore the `Authorization` header entirely, so an expired token never blocks a refresh (ADR-0019, FEAT-001 OQ-3, 2026-12-12)

  A public GET without any `Authorization` header is answered anonymously (ADR-0017).
- **Refresh token.** 32 bytes from `SecureRandom`, base64url (43 characters). Only its SHA-256 is stored. No salt or BCrypt is needed: the token has 256 bits of entropy, and the lookup must use an index.
  - Lifetime `app.security.refresh.inactivity-lifetime`, default **90 d**.
- **Opening a session.** The two OTP verify endpoints, `/auth/register/verify` and `/auth/login/verify` (ADR-0019, EPIC-002), insert an `auth_refresh_token` row for the device and return `{ accessToken, tokenType: "Bearer", expiresIn, refreshToken }`. Expired and revoked rows of the user are deleted at the same time; no scheduler is added.

### Refresh (`POST /api/v1/auth/refresh`, public)
Body `{ refreshToken }` (no `city` since 2026-12-12). Rotation is a single atomic statement:
```sql
UPDATE auth_refresh_token
   SET previous_token_hash = token_hash, token_hash = :newHash, rotated_at = :now,
       last_used_at = :now, expires_at = :now + :lifetime
 WHERE token_hash = :oldHash AND revoked_at IS NULL AND expires_at > :now
RETURNING user_id;
```
- **One row:** sign a new access token, and return the new refresh token. Two concurrent refreshes with the same token: exactly one wins.
- **Zero rows:** check whether `:oldHash` equals some session's `previous_token_hash`, i.e. an already-rotated token is being used again. What happens then was **E1-Q29**. **Decided by the user on 2026-12-12 (E2-Q9): option (b), a 60-second grace period.**
  - **(a) Re-login (rejected; still what happens after the grace window).** The session is revoked (`revoked_at = now`), `FinalLog.event("auth", "refresh.reuse")` is logged, and the answer is 401 `INVALID_REFRESH_TOKEN`. The phone must log in again.
  - **(b) Short grace period: chosen.**
    - If the previous token is used again within `app.security.refresh.reuse-grace` (**60 s**) of `rotated_at`, it is accepted **once** more and returns a fresh pair. The grace rotation runs only after the normal rotation matched 0 rows:
      ```sql
      UPDATE auth_refresh_token
         SET token_hash = :newHash, rotated_at = NULL, last_used_at = :now, expires_at = :now + :lifetime
       WHERE previous_token_hash = :oldHash AND rotated_at > :now - :grace
         AND revoked_at IS NULL AND expires_at > :now
      RETURNING user_id;
      ```
      `previous_token_hash` keeps the old token; `rotated_at = NULL` uses up the grace.
    - If that matches 0 rows as well, the reuse check runs: `UPDATE auth_refresh_token SET revoked_at = :now WHERE previous_token_hash = :oldHash AND revoked_at IS NULL`. If it hits a row, `refresh.reuse` is logged. Either way the answer is 401 `INVALID_REFRESH_TOKEN`.
    - **Exact rules (FEAT-012 OQ-1, 2026-12-12)**, with R1 rotated to R2:
      - R1 again within 60 s → 200 with R2'. R2, the pair of the possibly lost answer, now matches neither column. A refresh with R2 is 401 `INVALID_REFRESH_TOKEN` and ends nothing.
      - R1 a third time, within or after the 60 s → reuse: the session is revoked, 401.
      - R1 after the 60 s, with no grace use before → reuse: revoked, 401, as in (a).
      - Two concurrent refreshes with R1: the row lock serializes them. The first rotates to R2. The second matches 0 rows on `token_hash` after the first commits, then takes the grace rotation to R2'. Both answer 200, and only R2', the token issued later, keeps working. The client rule below makes this rare.
      - After R2' is rotated normally, `previous_token_hash` holds R2'. R1 then matches nothing: 401, nothing revoked.
      - A token that matches neither column (unknown or malformed): 401, nothing revoked.
  - **Why (b).** With OTP login, every forced re-login costs an SMS and an interruption. The user asked to stay logged in until logout (FQ-11). Two everyday events trigger (a) even though nothing is wrong:
    - a refresh response lost on a weak mobile network
    - two requests of the app refreshing at the same moment

    The risk added by (b) is small: a stolen previous token is useful only within 60 seconds of the real phone's refresh.
- **Client rule, either way.** The app keeps one refresh in flight at a time: other requests wait for it. It stores the new refresh token before using the new access token.

### Logout (`POST /api/v1/auth/logout`, access token required)
`UPDATE auth_refresh_token SET revoked_at = :now WHERE token_hash = :hash AND user_id = :sub AND revoked_at IS NULL`.
- 1 row → 204.
- 0 rows → 401 `INVALID_REFRESH_TOKEN`. That covers unknown, expired and already-revoked tokens, and another user's token (AC-20).

Other sessions of the same user are untouched. An access token already issued stays valid until it expires (at most 15 min).

### Client IP behind the ingress
`request.getRemoteAddr()` must be the real client IP; ADR-0019's per-IP OTP limit depends on it.
- **Today.** `server.forward-headers-strategy: framework` uses Spring's `ForwardedHeaderFilter`. It takes the **left-most** `X-Forwarded-For` value, which any client can set.
- **Decision.** Switch to `server.forward-headers-strategy: native` (Tomcat `RemoteIpValve`).
  - Set `server.tomcat.remoteip.internal-proxies` to the ingress controller's addresses per environment.
  - Set `remote-ip-header: x-forwarded-for`.
  - The valve walks `X-Forwarded-For` from the right and stops at the first untrusted hop, so a client-supplied value is ignored.
  - The ingress must forward the peer address (ingress-nginx does by default).
- **Local and functional tests.** Requests from `127.0.0.1` count as coming from a trusted proxy (default `internal-proxies`). That lets functional tests simulate client IPs with an `X-Forwarded-For` header.

### Security config
- Public: `POST /api/v1/auth/register`, `/register/verify`, `/login`, `/login/verify` (ADR-0019, EPIC-002) and `/refresh`. `/logout` needs a valid access token.
- final_log masks `accessToken` and `refreshToken` (`LogMasker`); ADR-0019 adds the OTP `code`.
- The `auth` module exposes no Java API to other modules. They read `sub` and `roles` from the validated JWT, as today.

## Consequences
- Easier:
  - Users stay logged in on a phone as long as they use it at least once every 90 days.
  - Logout is per device.
  - A stolen access token is useful for at most 15 minutes.
  - No new infrastructure.
- Harder:
  - Every refresh writes one row.
  - The grace period adds a second rotation path. A stolen previous token is usable only within 60 s of the real phone's refresh.
- **Developer follow-ups** (FEAT-001):
  - the `ttl` default changes to 15 min
  - the `clock-skew` property (default 60 s)
  - properties for the refresh lifetime and the reuse grace
  - `forward-headers-strategy: native` and `internal-proxies` per profile
  - ingress forwarding headers in `k8s/`
  - masking of the auth bodies

## Amendment 2026-12-13: one active session per user (EPIC-001 E1-Q62, user)
The user (2026-12-13): "as of now, we keep session alive in one device only. if user logged in another device, the old one will be logged out. it keeps code simple and less complex. we dont allow parallel sessions."

This replaces "one row per device session, other sessions untouched" with **at most one active session per user**:

1. **Opening a session replaces the old one.** `/auth/register/verify` (also when a known number is logged in through it, ADR-0019) and `/auth/login/verify` run in one transaction:
   - `SELECT id FROM auth_user WHERE id = :userId FOR UPDATE`, which serializes two logins of the same user on two phones, so exactly one session survives (the later commit);
   - `UPDATE auth_refresh_token SET revoked_at = :now, revoked_reason = 'NEW_LOGIN' WHERE user_id = :userId AND revoked_at IS NULL`;
   - the clean-up deletes only the user's **expired** rows (`expires_at <= :now`), no longer every revoked row, then the new row is inserted (BA point S-1, 2026-12-13). A revoked row keeps its `expires_at` (last use + 90 d), so it ages out on its own, and until then its token still gets the right answer (`SESSION_REPLACED`) even after later logins.
2. **The old phone's refresh token** stops working at once: its row is revoked, so refresh (including the 60 s grace path, which requires `revoked_at IS NULL`) returns 401. A new nullable column `revoked_reason text CHECK (revoked_reason IN ('LOGOUT','REUSE','NEW_LOGIN'))` lets the zero-row path answer 401 `SESSION_REPLACED` instead of `INVALID_REFRESH_TOKEN`, so the app can say "You were signed out because you signed in on another phone" (E1-Q66). Logout and reuse set their own reasons; their behaviour is unchanged.
3. **The old phone's access token** stays valid until it expires, at most 15 minutes (plus the 60 s clock skew). This needs no code. During that window the old phone can still read and write, including auction actions.
   - Rejected alternative: a session id claim (`sid`) in the access token, checked against `auth_refresh_token` on **every** authenticated request. It closes the window but adds one database read per request (or a cache, which is new infrastructure and has its own staleness), a custom JWT validator in the security chain, and a new 401 path on every endpoint. Not worth it for a 15-minute window; revisit if the user wants an immediate sign-out.
4. **Concurrency inside one session** is unchanged: optimistic locking with `version`, 409 `CONCURRENT_UPDATE`.
5. **Table:** `auth_refresh_token` keeps one row per session; at most one row per user has `revoked_at IS NULL`. Optional safety net: `CREATE UNIQUE INDEX auth_refresh_token_one_active ON auth_refresh_token (user_id) WHERE revoked_at IS NULL`.

Delivery: a new small auth story (see the EPIC-001 page, E1-Q62). The developer adds an additive migration: the `revoked_reason` column, then revoke all but the newest active session per user (EPIC-002 is live, so users may already have several), then the partial unique index.

**Clarifications 2026-12-13 (BA points S-1, S-3 on FEAT-016).**
- S-1: see the clean-up rule in item 1. After three logins, the first phone still gets `SESSION_REPLACED`, not `INVALID_REFRESH_TOKEN`, for as long as its token would have lived.
- S-3: `SESSION_REPLACED` is answered whenever the presented token matches the `token_hash` **or** the `previous_token_hash` of a row with `revoked_reason = 'NEW_LOGIN'`, including a previous token presented inside the 60 s grace window. The grace rotation requires `revoked_at IS NULL`, so it never revives a replaced session, and the reuse check only touches rows with `revoked_at IS NULL`, so it changes nothing. Order on a refresh that matched 0 rows: grace rotation → reuse check → reason lookup (`NEW_LOGIN` → `SESSION_REPLACED`, else `INVALID_REFRESH_TOKEN`).
