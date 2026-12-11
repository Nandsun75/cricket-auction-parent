# ADR-0016: Auth sessions with rotating refresh tokens, and login rate limits in PostgreSQL

- Status: Proposed (EPIC-001 rev2, awaiting the user's approval)
- Date: 2026-12-11
- Deciders: user (product owner), lead/architect

## Context
The user's answers on FEAT-001 (2026-12-11) change the auth part of EPIC-001.
- **Accounts.** Anyone may self-register with `firstName`, `lastName`, `username` (unique, case-sensitive) and `password`. Every account has the role `AUCTIONEER`; ownership is per auction. Mobile number + OTP comes later.
- **Sessions.** "Log in once, stay logged in until I log out." Logout ends only that phone's session. Accepted proposal:
  - a short-lived access token (JWT)
  - an opaque refresh token, rotated on every refresh, that expires after 90 days without use (the window restarts on each use)
- **Login limits.** Only failed logins count, also for unknown usernames. 429 `TOO_MANY_LOGIN_ATTEMPTS` with `Retry-After`:
  - 5 per username per hour; a success resets the username count
  - 20 per client IP per hour
- **Multiple pods.** The app runs on 2–6 pods (HPA), so the counters must hold across pods. The client IP must come from a trusted proxy, not from a header any client can set.
- **City.** The `city` claim comes from the phone at login and refresh. It is not an account attribute (ADR-0017).

ADR-0006 (HS256 JWT through Spring's resource server) stays. This ADR adds what ADR-0006 left open: how tokens are issued, renewed and revoked, and where the login counters live.

### Options considered
**Session model**
- (a) A long-lived access JWT (e.g. 90 days). Rejected: logout cannot revoke one device's token, and a leaked token stays valid for months.
- (b) Stateless JWT refresh tokens. Rejected: rotation and per-device logout need server-side state anyway.
- (c) Spring Authorization Server or an external IdP. Rejected for now: full OAuth2 flows that we don't need. ADR-0006 keeps that door open.
- (d) Server-side HTTP sessions (Spring Session JDBC, cookies). Rejected: cookie sessions are awkward for a mobile API and make every request stateful.
- (e) **Chosen:** a short-lived HS256 access JWT, plus an opaque refresh token stored only as a hash, one row per device session.

**Shared login-failure counters**
- (a) In memory per pod (Bucket4j / Caffeine). Rejected: with N pods the limits are multiplied by N, and a restart resets them.
- (b) Redis. Rejected for now: it is new stateful infrastructure (compose, K8s, backup, monitoring) for a few rows per hour. Revisit if login volume makes PostgreSQL a bottleneck.
- (c) Ingress rate limiting (nginx `limit_req`). Rejected as the mechanism: it counts every request, not failed logins, and knows nothing about usernames. It may be added later as a coarse DoS shield.
- (d) Counters on `auth_user` (`failed_count`, `locked_until`). Rejected: they don't cover unknown usernames or the per-IP rule.
- (e) **Chosen:** an append-only `auth_login_failure` table in PostgreSQL, counted over a sliding window.

## Decision

### Tables (auth module, `db/migration/auth/`)
```sql
CREATE TABLE auth_user (
  id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  first_name    text        NOT NULL CHECK (char_length(first_name) BETWEEN 1 AND 100),
  last_name     text        NOT NULL CHECK (char_length(last_name) <= 100),  -- "not blank" is an API rule (FQ-9 open)
  username      text        NOT NULL CHECK (char_length(username) BETWEEN 1 AND 50),
  password_hash text        NOT NULL,                                       -- BCrypt (PasswordEncoder bean)
  created_at    timestamptz NOT NULL,
  CONSTRAINT auth_user_username_uk UNIQUE (username)                        -- text equality: case-sensitive
);

CREATE TABLE auth_refresh_token (            -- one row per device session
  id                  bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  user_id             bigint      NOT NULL REFERENCES auth_user (id) ON DELETE CASCADE,  -- same module
  token_hash          bytea       NOT NULL,  -- SHA-256 of the current refresh token
  previous_token_hash bytea       NULL,      -- SHA-256 of the token it replaced (reuse detection)
  created_at          timestamptz NOT NULL,
  last_used_at        timestamptz NOT NULL,
  expires_at          timestamptz NOT NULL,  -- last_used_at + inactivity lifetime (default 90 d)
  revoked_at          timestamptz NULL,
  CONSTRAINT auth_refresh_token_hash_uk UNIQUE (token_hash)
);
CREATE INDEX auth_refresh_token_user_idx ON auth_refresh_token (user_id);
CREATE INDEX auth_refresh_token_prev_idx ON auth_refresh_token (previous_token_hash)
  WHERE previous_token_hash IS NOT NULL;

CREATE TABLE auth_login_failure (            -- append-only, one row per failed login
  id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  username         text        NOT NULL,     -- as typed; unknown usernames too
  client_ip        inet        NOT NULL,
  failed_at        timestamptz NOT NULL,
  username_cleared boolean     NOT NULL DEFAULT false  -- set by a successful login; still counts for the IP
);
CREATE INDEX auth_login_failure_user_idx ON auth_login_failure (username, failed_at) WHERE NOT username_cleared;
CREATE INDEX auth_login_failure_ip_idx   ON auth_login_failure (client_ip, failed_at);
```

### Tokens
- **Access token.** An HS256 JWT signed with the existing `JwtEncoder` (ADR-0006).
  - Claims: `sub` (user id), `roles = ["AUCTIONEER"]`, `iss`, `iat`, `exp`, and `city` only when the request sent one.
  - Lifetime `app.security.jwt.ttl`, default **15 min** (today 8 h).
  - It cannot be revoked; it simply expires.
- **Refresh token.** 32 bytes from `SecureRandom`, base64url (43 characters). Only its SHA-256 is stored. No salt or BCrypt is needed: the token has 256 bits of entropy, and the lookup must use an index.
  - Lifetime `app.security.refresh.inactivity-lifetime`, default **90 d**.
- **Register.** `POST /auth/register` inserts `auth_user` with a BCrypt hash. A unique violation on `auth_user_username_uk` gives 409 `USERNAME_TAKEN`.

### Login (`POST /auth/login`, public)
One transaction:
1. `pg_advisory_xact_lock(hashtextextended('login:' || :username, 0))` serializes concurrent logins for one username across pods, so the per-username limit is exact.
2. Count failures in the window (`:now − 1 h`):
   - per username: `WHERE NOT username_cleared`
   - per client IP

   If a limit is reached, return 429 `TOO_MANY_LOGIN_ATTEMPTS` with `Retry-After` = ceil(oldest failure in the window + window − now), the larger of the two. A refused (429) attempt is **not** recorded, so the block ends one hour after the first failure, as FEAT-001 BR-5 says.
3. Load the user by username (exact, case-sensitive) and verify the password with BCrypt. For an unknown username, verify against a fixed dummy hash, so the response time does not reveal whether the account exists (AC-7).
4. **Failure:** insert into `auth_login_failure` in a transaction that **commits** before the 401 `INVALID_CREDENTIALS` is thrown. Opportunistically delete rows older than the longest window.
5. **Success:**
   - `UPDATE auth_login_failure SET username_cleared = true WHERE username = :u AND NOT username_cleared` resets the username count but keeps the IP count, so an attacker can't clear the IP counter by logging into their own account.
   - Insert a new `auth_refresh_token` row (a new device session).
   - Delete this user's expired or revoked session rows.
   - Commit, then return 200 `{ accessToken, tokenType: "Bearer", expiresIn, refreshToken }`.

The per-IP count is not serialized: a burst of parallel attempts from one IP can exceed 20 by at most the number of requests in flight. That is accepted.

Configuration, defaults as FEAT-001: `app.security.login-limit.per-username.max-failures=5`, `.window=1h`, `per-ip.max-failures=20`, `.window=1h`.

### Refresh (`POST /auth/refresh`, public)
Rotation is a single atomic statement:
```sql
UPDATE auth_refresh_token
   SET previous_token_hash = token_hash, token_hash = :newHash,
       last_used_at = :now, expires_at = :now + :lifetime
 WHERE token_hash = :oldHash AND revoked_at IS NULL AND expires_at > :now
RETURNING user_id;
```
- One row: sign a new access token with the `city` from this request, and return the new refresh token. Two concurrent refreshes with the same token: exactly one wins.
- Zero rows: 401 `INVALID_REFRESH_TOKEN`. If `:oldHash` equals some session's `previous_token_hash`, an already-rotated token was replayed. That device session is revoked (`revoked_at = now`), and `FinalLog.event("auth", "refresh.reuse")` is logged.
  - Consequence: if the phone lost a refresh response, it has to log in again. A grace window can be added later if this happens in practice. This is open as E1-Q29 (re-login vs a short grace period); the design keeps re-login until the user decides.

### Logout (`POST /auth/logout`, access token required)
`UPDATE auth_refresh_token SET revoked_at = :now WHERE token_hash = :hash AND user_id = :sub AND revoked_at IS NULL`.
- 1 row → 204.
- 0 rows → 401 `INVALID_REFRESH_TOKEN`. That covers unknown, expired and already-revoked tokens, and another user's token (AC-20).

Other sessions of the same user are untouched. An access token already issued stays valid until it expires (at most 15 min).

### Client IP behind the ingress
`request.getRemoteAddr()` must be the real client IP.
- **Today.** `server.forward-headers-strategy: framework` uses Spring's `ForwardedHeaderFilter`. It takes the **left-most** `X-Forwarded-For` value, which any client can set. That would let an attacker rotate "IPs" freely.
- **Decision.** Switch to `server.forward-headers-strategy: native` (Tomcat `RemoteIpValve`).
  - Set `server.tomcat.remoteip.internal-proxies` to the ingress controller's addresses (pod network) per environment.
  - Set `remote-ip-header: x-forwarded-for`.
  - The valve walks `X-Forwarded-For` from the right and stops at the first untrusted hop, so a client-supplied value is ignored.
  - The ingress must forward the peer address in `X-Forwarded-For` (ingress-nginx does by default).
- **Local and functional tests.** Without a proxy, the TCP peer is the client. Requests from `127.0.0.1` count as coming from a trusted proxy (default `internal-proxies`). That lets functional tests simulate different client IPs with an `X-Forwarded-For` header (AC-12).

### Security config
- `POST /api/v1/auth/register`, `/login` and `/refresh` are public; `/logout` needs a valid access token.
- final_log masks `password`, `accessToken` and `refreshToken` in these bodies (`LogMasker`).
- The `auth` module exposes no Java API to other modules. They read `sub`, `roles` and `city` from the validated JWT, as today.

## Consequences
- Easier:
  - Users stay logged in on a phone for as long as they use it at least once every 90 days.
  - Logout is per device.
  - A stolen access token is useful for at most 15 minutes.
  - Login limits are exact per username and hold across pods, without new infrastructure.
- Harder:
  - Every login and refresh writes to PostgreSQL. At the expected volume (people logging in before auctions) this is negligible.
  - The BCrypt check runs inside a per-username advisory lock, so concurrent logins for one username queue for about 100 ms each.
- **Developer follow-ups** (FEAT-001):
  - The `ttl` default changes to 15 min.
  - New properties for the refresh lifetime and the four limit numbers.
  - `forward-headers-strategy: native` and `internal-proxies` per profile.
  - Ingress forwarding headers in `k8s/`.
  - Masking of the auth bodies.
- **Cleanup.** Failure rows are pruned opportunistically; expired and revoked session rows are pruned per user at login. No scheduler is added. A periodic purge can come later if the tables grow.
- **Later.** Mobile number + OTP (FEAT-001 FQ-8) adds a nullable unique `mobile` column to `auth_user`; the session model stays.
