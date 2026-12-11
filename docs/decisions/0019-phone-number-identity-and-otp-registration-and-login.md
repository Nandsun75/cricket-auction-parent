# ADR-0019: Phone-number identity, OTP registration and OTP login through an SMS port

- Status: Proposed (EPIC-002, awaiting the user's approval; product parameters open as E2-Q1..E2-Q9)
- Date: 2026-12-12
- Deciders: user (product owner), lead/architect
- Amends: ADR-0006 (no `PasswordEncoder`, no `POST /auth/login` with a password). Relies on: ADR-0016 (device sessions, client IP; EPIC-001, PR #4).

## Context
On 2026-12-12 the user replaced username/password authentication entirely (EPIC-002):

- Remove username and password authentication: no username, no password, no BCrypt login.
- **Registration:** the user enters `firstName` (mandatory), `lastName` (optional) and an Indian mobile number. An OTP is sent; once it is verified the user is registered and authenticated.
- **Login:** a registered user enters the mobile number, receives an OTP and is authenticated after verifying it.
- **Login with a number that is not registered** gets an error that tells the user to register the number first.
- Everything else stays: device sessions (ADR-0016), public auction links (ADR-0017), the city from the phone, the auction rules.

An earlier draft of this ADR (EPIC-001 rev3, 2026-12-11, never approved) used one combined OTP flow that hid whether a number is registered until the code was proven. The user's request now asks for separate register and login flows and an explicit "not registered" answer, so that draft is replaced by this one.

Forces:
- Every OTP costs money (one SMS). Open OTP endpoints are an abuse target: SMS pumping (bots sending SMS for revenue share), SMS bombing of one victim, guessing a 6-digit code.
- Separate flows reveal whether a number has an account to anyone who types it (account enumeration). The user asked for this behaviour; this ADR limits its cost.
- Functional tests must receive OTPs without a real SMS.
- The app runs on 2–6 pods, so every limit must hold across pods.

### Options considered
**Register and login flows**
- (a) One combined flow that hides registration status until the code is verified (rev3 draft). Rejected: the user asked for an explicit "register first" error on login, and it sends an SMS to numbers that cannot log in.
- (b) **Chosen:** separate `register` and `login` endpoints. Each checks `auth_user` before sending anything, so a refused request costs no SMS. Enumeration is slowed by the per-IP limit, which counts refused requests too.

**Where OTPs and counters live**
- (a) In memory per pod. Rejected: limits multiply by the pod count, and a verify can land on a different pod.
- (b) Redis with TTL keys. Rejected: new stateful infrastructure for a few rows per minute (same reasoning as ADR-0016).
- (c) The SMS provider's own verify API. Rejected as the base design: it ties the flow and the tests to one vendor, and we still need our own limits and cap. A provider adapter may use it later behind the same port.
- (d) **Chosen:** an `auth_otp_request` table in PostgreSQL. One row per request (sent or refused) is both the challenge and the counter.

**How the code is stored**
- (a) Plain text. Rejected: a database read would expose live codes.
- (b) SHA-256 of the code. Rejected: 10^6 possible codes, reversed instantly.
- (c) **Chosen:** HMAC-SHA256 with a server secret that is not in the database (`OTP_HMAC_SECRET`), over the request id plus the code.

**How functional tests get the code**
- (a) A fixed OTP in the test profile. Rejected: a misconfiguration could enable it elsewhere.
- (b) An HTTP endpoint that returns the last code. Rejected: an account-takeover endpoint if ever exposed.
- (c) **Chosen:** a fake `OtpSender` that keeps sent codes in memory; functional tests run in the same JVM and read it directly. The fake can only run in `local` and `test`.

## Decision

### Phone number
- Store and compare **E.164** (`+919876543210`). Accepted input formats are E2-Q5; the proposal is `+91` followed by 10 digits, `91` followed by 10 digits, `0` followed by 10 digits, or 10 digits alone, after removing spaces and hyphens.
- The 10-digit national number must start with 6–9 (Indian mobile). Anything else: 400 `INVALID_PHONE_NUMBER`.
- No phone library while only India is supported. More countries later means `libphonenumber` and a country allow-list (also the main defence against SMS pumping).
- The phone number is PII: never in the JWT, a log line or a FinalLog event. Logs use the request id or the user id.

### Tables (auth module, `db/migration/auth/`)
```sql
CREATE TABLE auth_user (
  id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,   -- JWT sub; stable if the number ever changes
  phone_e164    text        NOT NULL CHECK (phone_e164 ~ '^\+91[6-9][0-9]{9}$'),
  first_name    text        NOT NULL CHECK (char_length(first_name) BETWEEN 1 AND 100),
  last_name     text        NULL     CHECK (char_length(last_name) BETWEEN 1 AND 100),
  created_at    timestamptz NOT NULL,
  last_login_at timestamptz NOT NULL,
  CONSTRAINT auth_user_phone_uk UNIQUE (phone_e164)                  -- the identity
);

CREATE TABLE auth_otp_request (             -- one row per register/login request; also the counters
  id            uuid        PRIMARY KEY,                             -- random; the public challengeId when a code is sent
  purpose       text        NOT NULL CHECK (purpose IN ('REGISTER','LOGIN')),
  phone_e164    text        NOT NULL,
  first_name    text        NULL,                                    -- REGISTER only, used when the code is verified
  last_name     text        NULL,
  client_ip     inet        NOT NULL,
  outcome       text        NOT NULL CHECK (outcome IN ('PENDING','SENT','SEND_FAILED','NOT_REGISTERED','ALREADY_REGISTERED')),
  code_hash     bytea       NULL,                                    -- HMAC-SHA256(OTP_HMAC_SECRET, id || code); NULL when refused
  created_at    timestamptz NOT NULL,
  expires_at    timestamptz NULL,                                    -- created_at + validity; NULL when refused
  attempts      integer     NOT NULL DEFAULT 0,
  consumed_at   timestamptz NULL,                                    -- right code entered
  superseded_at timestamptz NULL,                                    -- a newer code was sent to the number
  CONSTRAINT auth_otp_request_code_ck CHECK ((code_hash IS NULL) = (outcome IN ('NOT_REGISTERED','ALREADY_REGISTERED')))
);
CREATE INDEX auth_otp_request_phone_idx   ON auth_otp_request (phone_e164, created_at);
CREATE INDEX auth_otp_request_ip_idx      ON auth_otp_request (client_ip, created_at);
CREATE INDEX auth_otp_request_created_idx ON auth_otp_request (created_at);
```
- `auth_refresh_token` is ADR-0016's table (FK to `auth_user`, same module).
- There is no `username`, `password_hash`, login-failure table or registration token anywhere. Nothing of the earlier designs was built, so no migration has to undo them.
- Rows older than the longest counting window (1 day) are deleted opportunistically on each request, in small batches. No scheduler.

### Request a code
- `POST /api/v1/auth/register` (public), body `{ firstName, lastName?, phone }`.
- `POST /api/v1/auth/login` (public), body `{ phone }`.

Both run the same service with a different `purpose`:
1. **Validate.** `firstName` trimmed, 1–100 characters, not blank; `lastName` trimmed, empty becomes null, at most 100 (E2-Q6). Otherwise 400 `VALIDATION_FAILED`. Normalize the phone, otherwise 400 `INVALID_PHONE_NUMBER`.
2. **One transaction.** Take `pg_advisory_xact_lock(hashtextextended('otp:' || :phone, 0))`, so concurrent requests for one number are serialized across pods.
3. **Per client IP:** 20 requests in the last hour, counting every outcome → 429. The client IP comes from Tomcat's `RemoteIpValve` (ADR-0016).
4. **Registration check.** Read `auth_user` by phone.
   - `LOGIN` and no user → insert a refusal row (`NOT_REGISTERED`), commit, 404 `PHONE_NOT_REGISTERED`, detail "This mobile number is not registered. Please register first."
   - `REGISTER` and a user exists → insert a refusal row (`ALREADY_REGISTERED`), commit, 409 `PHONE_ALREADY_REGISTERED`, detail "This mobile number is already registered. Please log in." (E2-Q1)
   - The refusal row must be committed although an error is returned (the service returns a result, or `noRollbackFor` on that exception). No SMS is sent.
5. **Send limits**, counting only rows with a code (`PENDING`, `SENT`, `SEND_FAILED`), for both purposes together:
   - resend wait: the newest such row of the number is less than 30 s old → 429
   - per number: 5 in the last hour, 10 in the last day → 429
   - global daily SMS cap: 1,000 in the last 24 h → 503 `OTP_UNAVAILABLE`, plus `FinalLog.event("auth", "otp.daily-cap-reached")` for alerting.

   Every 429 is `OTP_RATE_LIMITED` with `Retry-After` (seconds until the oldest counted row leaves its window, or until the resend wait ends). Limit refusals are not stored. The per-IP and global counts are not serialized across numbers, so they can overshoot by a few concurrent requests; that is accepted.
6. Mark the number's live codes `superseded_at = now` (only the newest code works, whatever its purpose). Generate the code with `SecureRandom`, uniform, zero-padded, 6 digits. Insert the row (`PENDING`, names for `REGISTER`), commit.
7. **After commit**, call `OtpSender.send(phone, code, validFor)` with a 5 s timeout.
   - Success → `SENT`, 202 `{ challengeId, expiresIn, resendAfter }`.
   - Error or timeout → `SEND_FAILED`, 503 `OTP_SEND_FAILED`. The row still counts.

Resending is simply calling `register` or `login` again after `resendAfter`; there is no separate resend endpoint.

### Verify the code
- `POST /api/v1/auth/register/verify` and `POST /api/v1/auth/login/verify` (public), body `{ challengeId, code, city? }`.

1. **Count the try** in one statement, before the compare, so parallel guesses can't exceed the limit:
   ```sql
   UPDATE auth_otp_request SET attempts = attempts + 1
    WHERE id = :id AND purpose = :purpose AND outcome = 'SENT'
      AND consumed_at IS NULL AND superseded_at IS NULL
      AND expires_at > :now AND attempts < :maxAttempts
   RETURNING phone_e164, first_name, last_name, code_hash, attempts;
   ```
   No row → 401 `OTP_EXPIRED` (unknown id, other flow, expired, used, replaced, or tries used up; the app asks for a new code).
2. Compare the HMAC in constant time (`MessageDigest.isEqual`). Wrong → 401 `INVALID_OTP` with `attemptsLeft`. The counted try stays committed.
3. **Right code, one transaction:** set `consumed_at`, then
   - `REGISTER`: insert `auth_user` with the names from the row, `created_at = last_login_at = now`. A unique violation on `auth_user_phone_uk` (registered meanwhile) → 409 `PHONE_ALREADY_REGISTERED`.
   - `LOGIN`: `UPDATE auth_user SET last_login_at = :now WHERE phone_e164 = :phone RETURNING id`.
   - Insert the device session and sign the access token (ADR-0016): `sub` = user id, `roles = ["AUCTIONEER"]`, `city` when the request sent one.
   - Register answers 201, login 200, with `{ accessToken, tokenType: "Bearer", expiresIn, refreshToken }`.

Guessing: 5 tries per code and at most 10 codes per number per day allow 50 guesses a day against 10^6 codes, a success chance of 5 × 10^-5 per number per day. Accepted.

Error codes and status codes are listed together in the EPIC-002 feature page (LLD, API table) so the stories stay consistent. Clients refresh their access token only on 401 `UNAUTHENTICATED` (ADR-0016), never on 401 `OTP_EXPIRED` or `INVALID_OTP`.

### SMS port
- `OtpSender` is an outbound port inside the auth module (`auth.internal.sms`), since no other module sends SMS: `send(PhoneNumber to, String code, Duration validFor)`.
- The adapter owns the message text and template. Indian regulation (TRAI DLT) requires a registered sender ID and template, so the provider and the text are E2-Q3.
- `app.sms.provider` selects the adapter: `fake` (in-memory recorder) or the real provider, added once chosen (E2-Q3).
- Credentials (API key, sender ID, DLT template id) come only from environment variables (K8s Secrets, Actions secrets). The adapter must not log request or response bodies: the text contains the code.

### Keeping the fake out of shared environments
- `FakeOtpSender` exists only when `app.sms.provider=fake`. A startup check fails the application if `fake` is active together with any profile other than `local` or `test` (so never in `dev`, `uat`, `prod`; E2-Q4 asks whether `dev` may use it).
- The fake keeps the last code per number in a bounded in-memory map and logs nothing. Functional tests autowire it in-process. No HTTP endpoint exposes codes in any profile.

### Limits are configuration (`app.security.otp.*`)
| Property | Default (proposed, E2-Q2) |
|---|---|
| `code-length` | 6 |
| `validity` | 5 min |
| `max-attempts` | 5 |
| `resend-wait` | 30 s |
| `per-number.hourly` / `per-number.daily` | 5 / 10 |
| `per-ip.hourly` | 20 |
| `daily-sms-cap` | 1000 |

The `test` profile raises `per-ip.hourly` and `daily-sms-cap` (the suite registers many owners from one IP, each with a fresh number). Rate-limit tests simulate client IPs with `X-Forwarded-For` from `127.0.0.1` (a trusted proxy, ADR-0016) and use low limits in their own context.

### Security config and masking
- Public: `POST /api/v1/auth/register`, `/register/verify`, `/login`, `/login/verify` and `/refresh` (ADR-0016). `/logout` needs an access token.
- `LogMasker` already masks `phone`, `accessToken` and `refreshToken`; it must also mask the JSON key `code`.
- FinalLog events carry the request id or user id, never the phone or the code: `otp.requested`, `otp.refused` (with the reason), `otp.rate-limited`, `otp.send-failed`, `otp.verified`, `otp.invalid`, `user.registered`, `user.logged-in`.

## Consequences
- Easier:
  - No passwords to store, reset or brute-force; no BCrypt cost.
  - The user gets a clear message for "register first" and "already registered", and refused requests cost no SMS.
  - Limits and the SMS bill are bounded across pods without new infrastructure.
  - Tests get codes without SMS; the fake cannot run in a shared environment.
- Harder:
  - Anyone can learn whether a number is registered, at 20 lookups per IP per hour (the user's requested behaviour; E2-Q1 records it).
  - Every login costs one SMS, so forced re-logins cost money; this strengthens the case for the refresh grace period (E1-Q29, ADR-0016).
  - A real SMS provider, DLT registration and a budget are needed before `dev` and `uat` can log in (E2-Q3, E2-Q4).
  - A recycled phone number gives its new holder the old account (E2-Q7).
- **Developer follow-ups** (FEAT-001, outside `docs/`):
  - `SecurityConfig`: remove the `PasswordEncoder` bean and `BCryptPasswordEncoder`; permit the five public auth paths instead of `/api/v1/auth/login` alone.
  - `LogMasker`: mask the JSON key `code`.
  - `application*.yml`: `app.sms.*`, `app.security.otp.*`; `OTP_HMAC_SECRET` and the SMS credentials from env vars.
  - `k8s/` Secrets for `OTP_HMAC_SECRET` and the SMS credentials per overlay; `docker/` env placeholders and `fake` for local.
  - The startup check for the fake provider; the functional base with `app.sms.provider=fake` and relaxed per-IP and daily limits.
- **Lead follow-ups:** `CLAUDE.md` ("Passwords with BCrypt (`PasswordEncoder` bean)" and "JWT bearer on everything except `POST /api/v1/auth/login`") and the `spring-security-review` skill's BCrypt item.
- **Later:** more countries (libphonenumber, allow-list), changing the phone number (E2-Q7), CAPTCHA or app attestation before sending if abuse appears, a provider-side verify API behind the same port.
