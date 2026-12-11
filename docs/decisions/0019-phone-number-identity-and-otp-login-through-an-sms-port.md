# ADR-0019: Phone-number identity and OTP login through an SMS port

- Status: Proposed (EPIC-001 rev3, awaiting the user's approval; product parameters open as E1-Q30..E1-Q36)
- Date: 2026-12-11
- Deciders: user (product owner), lead/architect

## Context
On 2026-12-11 the user replaced username/password with OTP:

> "one Big design change. I have decided to go with OTP based authentication. username and password not required. while registering, user enters firstName ( mandatory) , lastname(optional) and phonenumber. authenticate based on OTP sent to the mobile number. user unquely identified using mobile number only"

What this changes:
- **Identity.** An account is identified by its mobile number. A user registers with `firstName` (required), `lastName` (optional) and the phone number. There is no username and no password.
- **Login.** A one-time code (OTP) is sent by SMS to the number; entering it proves the user holds the number.

What stays:
- The device sessions of ADR-0016: a 15-minute access JWT and a rotating 90-day refresh token per device, with logout per device.
- The JWT claims: `sub` = user id, `roles = ["AUCTIONEER"]`, and `city` from the phone.
- Public viewing (ADR-0017), and everything outside auth.

New forces:
- Every OTP costs money (one SMS).
- Open OTP endpoints are a known abuse target:
  - SMS pumping: bots trigger SMS to premium or foreign numbers for revenue share.
  - SMS bombing of one victim.
  - Guessing a 6-digit code.
- Answers must not reveal whether a number has an account.
- Functional tests must receive OTPs without a real SMS.
- The app runs on 2–6 pods, so all limits must hold across pods.

### Options considered
**Where OTPs and counters live**
- (a) In memory per pod. Rejected: limits multiply by the pod count, and a verify can land on another pod than its request.
- (b) Redis with TTL keys. Rejected for the same reason as in ADR-0016: new stateful infrastructure for a few rows per minute.
- (c) The SMS provider's own "verify" API, where the provider generates and checks the code. Rejected as the base design: it ties the flow and the tests to one vendor, and we still need our own send limits and SMS cap. A provider adapter may still use it later behind the same port.
- (d) **Chosen:** an `auth_otp_challenge` table in PostgreSQL. One row per sent code holds the hashed code, its expiry, the try count and the send outcome. The same rows are the send counters.

**How the code is stored**
- (a) Plain text. Rejected: a database read would expose live codes.
- (b) SHA-256 of the code. Rejected: a 6-digit code has only 10^6 values, so the hash is reversed instantly.
- (c) **Chosen:** HMAC-SHA256 with a server secret that is not in the database (`OTP_HMAC_SECRET`). The input is the challenge id plus the code. A database dump alone does not reveal codes.

**Register vs login**
- (a) Separate request endpoints for register and login. Rejected: "register" with a known number, or "login" with an unknown one, would have to answer differently before any proof and so reveal whether the number has an account.
- (b) **Chosen:** one OTP flow for both.
  - Requesting a code never looks at `auth_user`.
  - Only after a correct code does the server say whether the number is registered.
  - The person holding the number may know that.

**How functional tests get the code**
- (a) A fixed OTP in the test profile. Rejected: it skips code generation, so a wrong configuration could enable a fixed code elsewhere.
- (b) An HTTP endpoint that returns the last code. Rejected: it is an account-takeover endpoint if it is ever exposed.
- (c) **Chosen:** a fake `OtpSender` that keeps sent codes in memory.
  - Functional tests run the app in the same JVM (`@SpringBootTest` on a random port), so they read the code from the fake bean directly. No HTTP path exposes codes.
  - The fake can be activated only in the `local` and `test` profiles (see "Keeping the fake out of production").

## Decision

### Phone number
- Store and compare **E.164** (`+919876543210`). The API accepts `+91` followed by 10 digits, or 10 digits alone (`+91` is then assumed); spaces and hyphens are removed.
- Valid numbers start with 6–9. This assumes India only (E1-Q32). Anything else gets 400 `INVALID_PHONE_NUMBER`.
- No phone library is needed while only India is supported. More countries later means `libphonenumber` (a `pom.xml` change) and a country allow-list. The allow-list is also the main defence against SMS pumping.
- The phone number is PII. It never goes into the JWT, a log line or a FinalLog event; logs use the challenge id or the user id.

### Tables (auth module, `db/migration/auth/`)
```sql
CREATE TABLE auth_user (
  id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,   -- JWT sub; internal key, stable if the number ever changes
  phone_e164    text        NOT NULL CHECK (phone_e164 ~ '^\+[1-9][0-9]{7,14}$'),
  first_name    text        NOT NULL CHECK (char_length(first_name) BETWEEN 1 AND 100),
  last_name     text        NULL     CHECK (char_length(last_name) <= 100),
  created_at    timestamptz NOT NULL,
  last_login_at timestamptz NOT NULL,
  CONSTRAINT auth_user_phone_uk UNIQUE (phone_e164)                  -- the identity
);

CREATE TABLE auth_otp_challenge (           -- one row per code sent; also the send counter
  id                        uuid        PRIMARY KEY,                -- random; the public challengeId
  phone_e164                text        NOT NULL,
  code_hash                 bytea       NOT NULL,                   -- HMAC-SHA256(OTP_HMAC_SECRET, id || code)
  client_ip                 inet        NOT NULL,
  created_at                timestamptz NOT NULL,
  expires_at                timestamptz NOT NULL,                   -- created_at + code lifetime (5 min proposed)
  attempts                  integer     NOT NULL DEFAULT 0,
  sms_status                text        NOT NULL CHECK (sms_status IN ('PENDING','SENT','FAILED')),
  consumed_at               timestamptz NULL,                       -- right code entered
  superseded_at             timestamptz NULL,                       -- a newer code was requested for the number
  registration_token_hash   bytea       NULL,                       -- SHA-256 of a 32-byte random token
  registration_expires_at   timestamptz NULL,
  registration_used_at      timestamptz NULL,
  CONSTRAINT auth_otp_registration_uk UNIQUE (registration_token_hash)
);
CREATE INDEX auth_otp_challenge_phone_idx   ON auth_otp_challenge (phone_e164, created_at);
CREATE INDEX auth_otp_challenge_ip_idx      ON auth_otp_challenge (client_ip, created_at);
CREATE INDEX auth_otp_challenge_created_idx ON auth_otp_challenge (created_at);
```
- `auth_refresh_token` stays as in ADR-0016.
- ADR-0016's rev2 tables `auth_login_failure` and the `username` / `password_hash` columns are dropped from the design. Nothing is built yet, so no migration has to undo them.
- Challenge rows older than the longest counting window (1 day) are deleted opportunistically on each request, in small batches. No scheduler is added.

### Request a code: `POST /api/v1/auth/otp` (public)
Body `{ "phone": "..." }`.
1. Normalize the number and check it. On failure: 400 `INVALID_PHONE_NUMBER`.
2. One transaction. Take `pg_advisory_xact_lock(hashtextextended('otp:' || :phone, 0))`, so concurrent requests for one number are serialized across pods and the per-number limits are exact. Then count the rows:
   - **Resend wait:** the newest row for the number is less than 30 s old → 429.
   - **Per number:** 5 in the last hour, 10 in the last day → 429.
   - **Per client IP:** 20 in the last hour → 429. The client IP comes from `RemoteIpValve`, as in ADR-0016.
   - **Global daily SMS cap:** e.g. 1,000 in the last 24 h → 503 `OTP_UNAVAILABLE`, plus `FinalLog.event("auth", "otp.daily-cap-reached")` so it can be alerted on. This bounds the bill if every other control fails.

   Every 429 is `OTP_RATE_LIMITED` with `Retry-After` (seconds until the oldest counted row leaves its window, or until the resend wait ends). Refused requests are not stored.
3. Mark the number's live challenges `superseded_at = now`, so only the newest code works. Generate the code: `SecureRandom`, uniform, zero-padded, 6 digits. Insert the row with `sms_status = 'PENDING'`, then commit.
4. **After commit**, call `OtpSender.send(phone, code, validFor)` with a timeout of about 5 s.
   - On success, set `SENT` and return 202 `{ challengeId, expiresIn, resendAfter }`.
   - On error or timeout, set `FAILED` and return 503 `OTP_SEND_FAILED`. The row still counts toward the limits.

The answer is the same whether or not the number has an account, and `auth_user` is not read, so the timing is the same too.

### Verify a code: `POST /api/v1/auth/otp/verify` (public)
Body `{ challengeId, code, firstName?, lastName?, city? }`.
1. Count the try in one statement:
   ```sql
   UPDATE auth_otp_challenge SET attempts = attempts + 1
    WHERE id = :id AND consumed_at IS NULL AND superseded_at IS NULL
      AND expires_at > :now AND sms_status = 'SENT' AND attempts < :maxAttempts
   RETURNING phone_e164, code_hash, attempts;
   ```
   - The try is counted before the code is compared, so parallel guesses can't exceed the limit.
   - **No row:** 401 `OTP_EXPIRED`. That covers a missing, expired, used or replaced challenge, and one whose tries are used up; the app asks for a new code.
2. Compare the HMAC in constant time (`MessageDigest.isEqual`).
   - **Wrong:** 401 `INVALID_OTP` with `attemptsLeft`.
   - The incremented `attempts` must be committed: the exception is thrown after commit, or the service uses `noRollbackFor`.
3. **Right:** set `consumed_at`, then read `auth_user` by phone.
   - **Registered:**
     - Set `last_login_at`.
     - Insert a device session (ADR-0016).
     - Return 200 `{ result: "AUTHENTICATED", accessToken, tokenType, expiresIn, refreshToken }`.
     - `firstName`/`lastName` in the body are ignored, so a known number is never renamed by this call.
   - **New number, `firstName` sent:**
     - Insert the user and the session in the same transaction.
     - Return 200 `{ result: "REGISTERED", ...tokens }`.
   - **New number, no `firstName`:**
     - Store the SHA-256 of a new 32-byte random registration token on the challenge row, valid for 10 minutes and usable once.
     - Return 200 `{ result: "REGISTRATION_REQUIRED", registrationToken, expiresIn }`.
     - The app then asks for the name without sending a second SMS.

Guessing: 5 tries per code and at most 10 codes per number per day allow 50 guesses a day against 10^6 codes, a success chance of 5 × 10^-5 per number per day. That is accepted.

### Register: `POST /api/v1/auth/register` (public)
Body `{ registrationToken, firstName, lastName?, city? }`.
1. Use the token in one statement: `UPDATE auth_otp_challenge SET registration_used_at = :now WHERE registration_token_hash = :hash AND registration_used_at IS NULL AND registration_expires_at > :now RETURNING phone_e164`.
   - **No row:** 401 `INVALID_REGISTRATION_TOKEN`.
2. Insert `auth_user` and the first device session, then return 201 with the token body.
   - **Unique violation on `auth_user_phone_uk`** (the number registered meanwhile): 409 `PHONE_ALREADY_REGISTERED`.

Validation: `firstName` 1–100 characters and not blank; `lastName` optional, at most 100 characters; both trimmed. Otherwise 400 `VALIDATION_FAILED`.

### SMS port
- `OtpSender` is an outbound port **inside the auth module** (`auth.internal.sms`), because no other module sends SMS. It has one method: `send(PhoneNumber to, String code, Duration validFor)`.
  - The adapter owns the message text and template. Indian regulations (TRAI DLT) require a registered sender ID and template.
  - The adapter is chosen by `app.sms.provider`:
    - `fake`: the in-memory recorder.
    - `<provider>`: the real adapter, added once the provider is chosen (E1-Q30).
- Credentials (API key, sender ID, DLT template id) come only from environment variables, i.e. K8s Secrets and Actions secrets. Nothing is in the repo or in `application-*.yml` beyond `${...}` placeholders.
- The adapter must not log request or response bodies: the message text contains the code.

### Keeping the fake out of production
- `FakeOtpSender` exists only when `app.sms.provider=fake`.
- At startup, an auth configuration check fails the application if `fake` is active while any profile other than `local` or `test` is active. That covers `dev`, `uat` and `prod`.
- `dev` and `uat` therefore need the real provider with a small daily cap (E1-Q30).
- The fake holds the last code per number in a bounded in-memory map and writes **nothing** to logs.
  - Functional tests autowire it in-process and read the code. No HTTP endpoint exposes codes in any profile.
  - Local manual testing uses the same bean through a debugger or a component test. If a local-only helper endpoint is ever wanted, it needs a lead review.

### Limits are configuration
All numbers are under `app.security.otp.*`:

| Property | Default (proposed) |
|---|---|
| `code-length` | 6 |
| `validity` | 5 min |
| `max-attempts` | 5 |
| `resend-wait` | 30 s |
| `per-number.hourly` | 5 |
| `per-number.daily` | 10 |
| `per-ip.hourly` | 20 |
| `daily-sms-cap` | 1000 |
| `registration-token-validity` | 10 min |

The `test` profile raises `per-ip.hourly` and `daily-sms-cap`. The suite registers many owners from one IP, each with a fresh number, so per-number limits stay realistic. Rate-limit tests:
- simulate client IPs with `X-Forwarded-For` (localhost is a trusted proxy, ADR-0016)
- use `@TestPropertySource` with low limits for the cap test, which runs in its own context

### Security config and masking
- Public: `POST /api/v1/auth/otp`, `/otp/verify`, `/register` and `/refresh`. `/logout` needs an access token.
- `LogMasker` must also mask the JSON keys `code`, `otp` and `registrationToken`. It already masks `phone`, `accessToken` and `refreshToken`.
- FinalLog events carry `challengeId`, never the number or the code: `otp.requested`, `otp.rate-limited`, `otp.send-failed`, `otp.verified`, `otp.invalid`, `user.registered`.

## Consequences
- Easier:
  - No passwords to store, reset or brute-force, and no BCrypt cost per login.
  - Register and login are one flow that reveals nothing before the code is proven.
  - Limits and the SMS bill are bounded across pods without new infrastructure.
  - Tests get codes without SMS, and the fake can't run in `dev`, `uat` or `prod`.
- Harder:
  - Every login costs one SMS, so forced re-logins cost money. This strengthens the case for E1-Q29's grace period (ADR-0016).
  - A real SMS provider, DLT registration and a budget are needed before `dev` and `uat` can log in (E1-Q30).
  - A recycled phone number gives its new holder the old account (E1-Q35).
- **Developer follow-ups** (FEAT-001, outside `docs/`):
  - `SecurityConfig`: remove the `PasswordEncoder` bean and `BCryptPasswordEncoder`; make the new auth endpoints public.
  - `LogMasker`: add the keys `code`, `otp` and `registrationToken`.
  - `application*.yml`: `app.sms.*` and `app.security.otp.*`; `OTP_HMAC_SECRET` and the SMS credentials from env vars.
  - `k8s/`: Secrets for `OTP_HMAC_SECRET` and the SMS credentials per overlay.
  - `docker/`: env placeholders for local, and the `fake` provider.
  - A startup guard for the fake provider.
  - The lead updates `CLAUDE.md`: the "Passwords with BCrypt (`PasswordEncoder` bean)" line and the public-endpoint list.
  - The functional base: the `test` profile with `app.sms.provider=fake` and relaxed per-IP and daily limits.
- **Later:**
  - more countries (libphonenumber, allow-list)
  - changing the phone number (E1-Q34)
  - app attestation or CAPTCHA before sending, if abuse appears
  - a provider-side verify API behind the same port
