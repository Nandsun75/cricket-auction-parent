# ADR-0019: Phone-number identity, OTP registration and OTP login through an SMS port

- Status: Proposed (EPIC-002, awaiting the user's approval of the design). The user answered E2-Q1..E2-Q13 on 2026-12-12; no product questions are open.
- Date: 2026-12-12
- Deciders: user (product owner), lead/architect
- Amends: ADR-0006 (no `PasswordEncoder`, no password login). Relies on: ADR-0016 (device sessions, client IP, refresh grace; EPIC-001, PR #4).

## Context
On 2026-12-12 the user replaced username/password authentication entirely (EPIC-002):

- Remove username and password authentication: no username, no password, no BCrypt login.
- **Registration:** the user enters `firstName` (mandatory), `lastName` (optional) and an Indian mobile number. An OTP is sent; once it is verified the user is registered and authenticated.
- **Login:** a registered user enters the mobile number, receives an OTP and is authenticated after verifying it.
- **Login with a number that is not registered** gets an error that tells the user to register the number first.
- Everything else stays: device sessions (ADR-0016), public auction links (ADR-0017), the city from the phone, the auction rules.

### The user's answers (2026-12-12)
| # | Answer |
|---|---|
| E2-Q1 | Registering a number that is already registered sends the OTP anyway; after verification the person is logged in. There is no "already registered" error. |
| E2-Q2 | A 4-digit OTP, valid 10 minutes. The other limits are kept, except that tries are tightened by E2-Q10. |
| E2-Q3 | Twilio is the SMS provider. |
| E2-Q4 | dev: fixed test numbers that accept a fixed code (allow-list from config). uat and prod: real Twilio OTPs only. |
| E2-Q5 | The app shows a fixed `+91`. The API accepts exactly 10 digits and nothing else. |
| E2-Q6 | Names contain letters only (any script): `firstName` 1–100 characters, `lastName` up to 100, trimmed. See E2-Q11 for spaces. |
| E2-Q7 | Recycled or changed numbers are out of scope. |
| E2-Q8 | The verify responses return the tokens plus `firstName` and `lastName`. |
| E2-Q9 | 60-second refresh grace period (ADR-0016 option b). |
| E2-Q10 | 3 tries per code, and at most 10 wrong tries per number per day across all codes. |
| E2-Q11 | No spaces: `firstName` and `lastName` are each a single word of letters, with no spaces, dots, apostrophes, hyphens or digits. |
| E2-Q12 | For now dev also sends real Twilio SMS to numbers that are not on the test list, capped at about 50 a day. Once the feature is in UAT, real SMS is turned off in dev, so only the test numbers work there. It must be a config switch, not a code change. (The user said "dev and QA"; QA is our `dev` profile. uat stays real Twilio only.) |
| E2-Q13 | The user sets up Twilio (account, budget, India DLT registration). The message is English only. |

An earlier draft of this ADR (EPIC-001 rev3, 2026-12-11, never approved) used one combined OTP flow that hid whether a number is registered. The user asked for separate flows and an explicit "register first" error on login, so this ADR replaces that draft.

Forces:
- Every OTP SMS costs money.
- Open OTP endpoints are an abuse target:
  - SMS pumping (bots sending SMS for revenue share)
  - SMS bombing of one victim
  - guessing the code, which with 4 digits has only 10^4 values
- The login endpoint reveals whether a number is registered (requested). The register endpoint no longer does, because it sends a code in both cases (E2-Q1).
- Functional tests must receive OTPs without a real SMS, and so must manual testers in dev.
- The app runs on 2–6 pods, so every limit must hold across pods.

### Options considered
**Register and login flows**
- (a) One combined flow that hides registration status until the code is verified (rev3 draft). Rejected: the user wants an explicit "register first" error on login.
- (b) **Chosen:** separate `register` and `login` endpoints.
  - Login checks `auth_user` before sending and refuses unknown numbers with no SMS.
  - Register always sends; at verification a known number simply logs in (E2-Q1).

**Where OTPs and counters live**
- (a) In memory per pod. Rejected: limits multiply by the pod count, and a verify can land on another pod.
- (b) Redis with TTL keys. Rejected: new stateful infrastructure for a few rows per minute (same reason as in ADR-0016).
- (c) Twilio Verify, where Twilio generates and checks the code. Rejected:
  - the dev fixed-code test numbers and our own limits and SMS cap are still needed
  - it ties the flow and the tests to the vendor
  - it charges per verification on top of the SMS
- (d) **Chosen:** an `auth_otp_request` table in PostgreSQL. One row per request is both the challenge and the counter. Twilio Programmable Messaging only delivers the text.

**How the code is stored**
- (a) Plain text. Rejected.
- (b) SHA-256. Rejected: trivially reversed.
- (c) **Chosen:** HMAC-SHA256 with a server secret that is not in the database (`OTP_HMAC_SECRET`), over the request id plus the code. With 4 digits the secret is what protects the codes, so it must never sit next to a database dump.

**Codes for tests and for dev**
- Functional tests (`local`, `test`): a fake `OtpSender` keeps the sent codes in memory, and the tests read them in the same JVM. No HTTP endpoint ever returns a code.
- dev manual testing (E2-Q4): an allow-list of test numbers that accept one fixed code from config. No SMS is sent for them.
  - Rejected: enabling the fake in dev. Testers could not read codes from it.
  - Rejected: a code-returning endpoint. It would be an account-takeover endpoint if ever exposed.
  - Both the fake and the test numbers are refused at startup outside their profiles.

## Decision

### Phone number (E2-Q5)
- The API field `phone` is **exactly 10 digits**, matching `^[6-9][0-9]{9}$`. No spaces, hyphens, `+91`, `91` or leading `0`. Otherwise 400 `INVALID_PHONE_NUMBER`.
- It is stored and compared as E.164: `+91` followed by the 10 digits.
- The app shows a fixed `+91`. Supporting more countries later means `libphonenumber` and a country allow-list.
- The phone number is PII: never in the JWT, a log line or a FinalLog event.

### Names (E2-Q6, E2-Q11)
- Both names are trimmed first.
- `firstName`: required, 1–100 characters. `lastName`: optional, up to 100; empty or blank becomes null.
- Each name is **one word** of letters in any script: `^[\p{L}\p{M}]+$`.
  - Indic scripts need combining marks (Devanagari vowel signs are `\p{M}`).
  - No spaces, dots, apostrophes, hyphens or digits: "Sai Kiran" and "K. Rahul" are rejected.
- Otherwise 400 `VALIDATION_FAILED`.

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
  id            uuid        PRIMARY KEY,                             -- random; the public challengeId when a code exists
  purpose       text        NOT NULL CHECK (purpose IN ('REGISTER','LOGIN')),
  phone_e164    text        NOT NULL,
  first_name    text        NULL,                                    -- REGISTER only; used if the number is new
  last_name     text        NULL,
  client_ip     inet        NOT NULL,
  outcome       text        NOT NULL CHECK (outcome IN ('PENDING','SENT','SEND_FAILED','TEST_CODE','NOT_REGISTERED')),
  code_hash     bytea       NULL,                                    -- HMAC-SHA256(OTP_HMAC_SECRET, id || code); NULL when refused
  created_at    timestamptz NOT NULL,
  expires_at    timestamptz NULL,                                    -- created_at + validity (10 min); NULL when refused
  attempts      integer     NOT NULL DEFAULT 0,
  max_attempts  smallint    NOT NULL DEFAULT 0,                      -- tries allowed for this code: min(3, wrong-try budget left today)
  consumed_at   timestamptz NULL,                                    -- right code entered
  superseded_at timestamptz NULL,                                    -- a newer code was issued for the number
  CONSTRAINT auth_otp_request_code_ck CHECK ((code_hash IS NULL) = (outcome = 'NOT_REGISTERED'))
);
CREATE INDEX auth_otp_request_phone_idx   ON auth_otp_request (phone_e164, created_at);
CREATE INDEX auth_otp_request_ip_idx      ON auth_otp_request (client_ip, created_at);
CREATE INDEX auth_otp_request_created_idx ON auth_otp_request (created_at);
```
- `auth_refresh_token` is ADR-0016's table, with an FK to `auth_user` in the same module.
- There is no `username`, `password_hash`, login-failure table or registration token. Nothing of the earlier designs was built, so no migration has to undo them.
- Rows older than the longest counting window (1 day) are deleted opportunistically on each request, in small batches. No scheduler.

### Request a code
- `POST /api/v1/auth/register` (public), body `{ firstName, lastName?, phone }`.
- `POST /api/v1/auth/login` (public), body `{ phone }`.

Both run the same service with a different `purpose`:
1. **Validate** the names and the phone as above. On failure: 400 `VALIDATION_FAILED` or `INVALID_PHONE_NUMBER`.
2. **One transaction.** Take `pg_advisory_xact_lock(hashtextextended('otp:' || :phone, 0))`, so concurrent requests for one number are serialized across pods.
3. **Per client IP:** 20 requests in the last hour, counting every outcome → 429. The client IP comes from Tomcat's `RemoteIpValve` (ADR-0016).
4. **Login only:** read `auth_user` by phone.
   - No user → insert a `NOT_REGISTERED` row, commit, and return 404 `PHONE_NOT_REGISTERED` with detail "This mobile number is not registered. Please register first."
   - The row must be committed although an error is returned: the service returns a result, or `noRollbackFor` on that exception. No SMS is sent.
   - **Register never reads `auth_user` here.** A known number gets a code like a new one (E2-Q1).
5. **Send limits.** Only rows with a code count (`PENDING`, `SENT`, `SEND_FAILED`, `TEST_CODE`), for both purposes together:
   - resend wait: the newest such row of the number is less than 30 s old → 429
   - per number: 5 in the last hour, 10 in the last day → 429
   - wrong tries per number (E2-Q10): `sum(attempts) - count(consumed_at)` over the number's rows of the last 24 h. At 10 or more → 429, with `Retry-After` until the oldest of those rows leaves the window. Otherwise the new row gets `max_attempts = min(3, 10 - wrongToday)`, so at most 10 wrong guesses a day can ever be made.
   - global daily SMS cap: 1,000 SMS in the last 24 h, counting `PENDING`, `SENT` and `SEND_FAILED` (not `TEST_CODE`) → 503 `OTP_UNAVAILABLE`, plus `FinalLog.event("auth", "otp.daily-cap-reached")` for alerting.

   Every 429 is `OTP_RATE_LIMITED` with `Retry-After`. Limit refusals are not stored. The per-IP and global counts are not serialized across numbers, so they can overshoot by a few concurrent requests; that is accepted.
6. Mark the number's live codes `superseded_at = now`, so only the newest code works, whatever its purpose.
7. **Test number in dev** (see below): the code is the configured fixed code; insert the row with outcome `TEST_CODE` and commit. No SMS.
   - **A number that is not on the list, while real SMS is off** (`app.sms.real-sms-enabled=false`, dev only, E2-Q12): 400 `NOT_A_TEST_NUMBER`, with no row and no SMS. This check runs before step 5.
8. **Otherwise:** generate the code with `SecureRandom`, uniform, zero-padded, **4 digits**. Insert the row (`PENDING`, plus the names for `REGISTER`) and commit.
9. **After commit**, call `OtpSender.send(phone, code, validFor)` with a 5 s timeout.
   - Success → `SENT`, 202 `{ challengeId, expiresIn, resendAfter }`.
   - Error or timeout → `SEND_FAILED`, 503 `OTP_SEND_FAILED`. The row still counts.

   A `TEST_CODE` row answers the same 202 at once.

Resending is simply calling `register` or `login` again after `resendAfter`; there is no separate resend endpoint.

### Verify the code
- `POST /api/v1/auth/register/verify` and `POST /api/v1/auth/login/verify` (public).
- Body `{ challengeId, code, city? }`. `code` must be exactly 4 digits, otherwise 400 `VALIDATION_FAILED`.

1. **Count the try** in one statement, before the compare:
   ```sql
   UPDATE auth_otp_request SET attempts = attempts + 1
    WHERE id = :id AND purpose = :purpose AND outcome IN ('SENT','TEST_CODE')
      AND consumed_at IS NULL AND superseded_at IS NULL
      AND expires_at > :now AND attempts < max_attempts
   RETURNING phone_e164, first_name, last_name, code_hash, attempts;
   ```
   No row → 401 `OTP_EXPIRED`. That covers an unknown id, the other flow, an expired, used or replaced code, and tries used up.
2. **Compare the HMAC** in constant time (`MessageDigest.isEqual`). Wrong → 401 `INVALID_OTP` with `attemptsLeft`; the counted try stays committed.
3. **Right code, one transaction.** Set `consumed_at`, then:
   - **`REGISTER`:**
     - `INSERT INTO auth_user (...) VALUES (...) ON CONFLICT ON CONSTRAINT auth_user_phone_uk DO NOTHING RETURNING id, first_name, last_name`.
     - A row comes back → a new account, answer **201**.
     - No row → the number already has an account. This is a login, answer **200**:
       - `UPDATE auth_user SET last_login_at = :now WHERE phone_e164 = :phone RETURNING id, first_name, last_name`
       - **The submitted names are ignored and the stored names are kept and returned** (E2-Q1). The app shows the names from the response, so the user sees which account they entered.
   - **`LOGIN`:** the same `UPDATE … RETURNING`, answer 200.
   - Then insert the device session and sign the access token (ADR-0016): `sub` = user id, `roles = ["AUCTIONEER"]`, `city` when the request sent one.
   - Response body (E2-Q8): `{ accessToken, tokenType: "Bearer", expiresIn, refreshToken, firstName, lastName }`. `lastName` is `null` when absent.
   - The refresh response stays as in ADR-0016, with tokens only.

**Guessing (4 digits, E2-Q10).** 3 tries per code and at most 10 wrong tries per number per day allow 10 guesses a day against 10^4 codes:
- a success chance of 0.1 % per number per day
- about 3 % for an attacker who keeps at it for a month against one known number

A real user who mistypes 10 times in a day waits until the window passes.

Clients refresh their access token only on 401 `UNAUTHENTICATED` (ADR-0016), never on 401 `OTP_EXPIRED` or `INVALID_OTP`.

### SMS port and Twilio (E2-Q3)
- `OtpSender` is an outbound port inside the auth module (`auth.internal.sms`), since no other module sends SMS: `send(PhoneNumber to, String code, Duration validFor)`.
- **`TwilioOtpSender`** calls Twilio Programmable Messaging (`POST /2010-04-01/Accounts/{AccountSid}/Messages.json`) through Spring's `RestClient`, with HTTP basic auth, a 5 s timeout and no retry. That needs no new dependency (no Twilio SDK in `pom.xml`).
  - Sender: a Twilio Messaging Service SID, or a DLT-registered sender ID.
  - India requires TRAI DLT registration of the entity, the sender ID and the message template. **The user sets up the Twilio account, the budget and the DLT registration (E2-Q13).**
  - Message (English only): "1234 is your CricketAuction OTP. It is valid for 10 minutes. Do not share it."
- **Credentials** come only from environment variables (K8s Secrets, Actions secrets): `TWILIO_ACCOUNT_SID`, `TWILIO_AUTH_TOKEN`, `TWILIO_MESSAGING_SERVICE_SID` (or `TWILIO_FROM`), and the DLT template id if Twilio needs it in the request.
- The adapter logs neither request nor response bodies, because the text contains the code. It logs only the Twilio message SID and status.
- `app.sms.provider` selects `twilio` or `fake`.

### Profiles: fake sender and dev test numbers (E2-Q4)
| Profile | `app.sms.provider` | Test numbers |
|---|---|---|
| `local`, `test` | `fake` (in-memory, read by functional tests in-process) | not allowed |
| `dev` (also used as "QA") | `twilio` for other numbers while `app.sms.real-sms-enabled=true` (now, cap about 50/day); refused with 400 `NOT_A_TEST_NUMBER` once it is set to false after UAT release (E2-Q12) | allowed: `app.security.otp.test-numbers` + `app.security.otp.test-code` |
| `uat`, `prod` | `twilio` only | not allowed |

- **Startup refusal.** An auth configuration check fails the application at startup in two cases:
  - `fake` is active together with any profile other than `local` or `test`
  - `test-numbers` or `test-code` is set (non-empty) together with any profile other than `dev`
  - `app.sms.real-sms-enabled=false` together with any profile other than `dev`: uat and prod must always send real SMS

  That includes `local`, `test`, `uat` and `prod`. The fixed-code path therefore cannot be enabled outside dev by configuration alone; unit tests cover the check.
- **Test numbers.**
  - They are 10-digit numbers in the same format as the API.
  - They come from config, i.e. env vars in the dev overlay, not hard-coded.
  - The fixed `test-code` must be 4 digits.
  - The numbers should be numbers the team owns: anyone who knows a test number can log in as it in dev.
  - A test number still goes through validation, the login registration check and all limits except the SMS cap.
  - Its row has outcome `TEST_CODE`, and the code is still stored as an HMAC.
- No HTTP endpoint exposes codes in any profile.

### Limits are configuration (`app.security.otp.*`)
| Property | Value |
|---|---|
| `code-length` | 4 (E2-Q2) |
| `validity` | 10 min (E2-Q2) |
| `max-attempts` | 3 (E2-Q10) |
| `per-number.daily-wrong-tries` | 10 (E2-Q10) |
| `resend-wait` | 30 s |
| `per-number.hourly` / `per-number.daily` | 5 / 10 |
| `per-ip.hourly` | 20 |
| `daily-sms-cap` | 1000 (dev: 50) |
| `app.sms.real-sms-enabled` | true; may be false only in dev (E2-Q12) |
| `test-numbers`, `test-code` | dev only, empty by default |

- The `test` profile raises `per-ip.hourly` and `daily-sms-cap`: the suite registers many owners from one IP, each with a fresh number.
- Rate-limit tests simulate client IPs with `X-Forwarded-For` from `127.0.0.1`, which is a trusted proxy (ADR-0016), and use low limits in their own context.

### Security config and masking
- Public: `POST /api/v1/auth/register`, `/register/verify`, `/login`, `/login/verify` and `/refresh` (ADR-0016). `/logout` needs an access token.
- `LogMasker` already masks `phone`, `accessToken` and `refreshToken`. It must also mask the JSON key `code`.
- FinalLog events carry the request id or user id, never the phone or the code:
  - `otp.requested`, `otp.refused` (reason), `otp.rate-limited`, `otp.send-failed`, `otp.test-code` (dev)
  - `otp.verified`, `otp.invalid`
  - `user.registered`, `user.logged-in`

## Consequences
- Easier:
  - No passwords to store, reset or brute-force; no BCrypt.
  - The register flow never says "already registered"; a returning user is simply logged in.
  - Limits and the SMS bill are bounded across pods without new infrastructure.
  - Tests and dev testers get codes without SMS, and neither path can run in uat or prod.
- Harder:
  - The login endpoint tells anyone whether a number is registered, at 20 lookups per IP per hour (requested).
  - 4-digit codes make guessing easier than 6 digits. The 10-wrong-tries-per-day budget (E2-Q10) keeps it to 0.1 % per day.
  - Every login costs one SMS. The 60-second refresh grace (ADR-0016) avoids re-logins after lost refresh responses.
  - A Twilio account with India DLT registration and a budget, set up by the user (E2-Q13), is needed before uat and prod can log in.
  - A recycled phone number gives its new holder the old account. This is out of scope (E2-Q7).
- **Developer follow-ups** (outside `docs/`):
  - `SecurityConfig`: remove the `PasswordEncoder` bean and `BCryptPasswordEncoder`; permit the five public auth paths instead of `/api/v1/auth/login` alone.
  - `LogMasker`: mask the JSON key `code`.
  - `application*.yml`: `app.sms.*` and `app.security.otp.*`; `OTP_HMAC_SECRET` and the Twilio credentials from env vars; dev test numbers, the test code and `APP_SMS_REAL_SMS_ENABLED` from env vars.
  - `k8s/`: Secrets per overlay for `OTP_HMAC_SECRET` and Twilio; test numbers only in the dev overlay. `docker/`: env placeholders, with `fake` for local.
  - The startup checks for `fake`, for test numbers and for `real-sms-enabled=false`.
  - The functional base: `app.sms.provider=fake`, relaxed per-IP and daily limits.
- **Lead follow-ups:**
  - `CLAUDE.md`: "Passwords with BCrypt (`PasswordEncoder` bean)" and "JWT bearer on everything except `POST /api/v1/auth/login`".
  - The `spring-security-review` skill's BCrypt item.
- **Later:** more countries, changing the phone number, CAPTCHA or app attestation before sending if abuse appears.
