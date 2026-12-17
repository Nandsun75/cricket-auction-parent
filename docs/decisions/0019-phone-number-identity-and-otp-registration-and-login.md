# ADR-0019: Phone-number identity, OTP registration and OTP login with Twilio Verify

- Status: Accepted (EPIC-002 design approved by the user on 2026-12-12, re-approved the same day with the C5 and C6 changes). The user answered E2-Q1..E2-Q13 on 2026-12-12, changed the OTP provider and code format later the same day and confirmed the Twilio facts; no product questions are open. All auth stories (registration, login, tokens, refresh, logout) belong to EPIC-002.
- Date: 2026-12-12
- Deciders: user (product owner), lead/architect
- Amends: ADR-0006 (no `PasswordEncoder`, no password login). Relies on: ADR-0016 (device sessions, client IP, refresh grace; EPIC-001, PR #4).

## Context
On 2026-12-12 the user replaced username/password authentication entirely (EPIC-002):

- Remove username and password authentication: no username, no password, no BCrypt login.
- **Registration:** the user enters `firstName` (mandatory), `lastName` (optional) and an Indian mobile number. An OTP is sent; once it is verified the user is registered and authenticated.
- **Login:** a registered user enters the mobile number, receives an OTP and is authenticated after verifying it.
- **Login with a number that is not registered** gets an error that tells the user to register the number first.
- Everything else stays: device sessions (ADR-0016), public auction links (ADR-0017), the city from the phone (since C5 sent only with the requests that use it, never at registration or login), the auction rules.

### The user's answers (2026-12-12)
| # | Answer |
|---|---|
| E2-Q1 | Registering a number that is already registered sends the OTP anyway; after verification the person is logged in. There is no "already registered" error. |
| E2-Q2 | ~~A 4-digit OTP, valid 10 minutes.~~ **Replaced 2026-12-12 by C2:** 6 digits, valid 5 minutes. The other limits are kept, except that tries are tightened by E2-Q10. |
| E2-Q3 | Twilio is the provider. ~~Programmable Messaging with our own codes.~~ **Refined 2026-12-12 by C1:** Twilio Verify. |
| E2-Q4 | dev: fixed test numbers that accept a fixed code (allow-list from config). uat and prod: real Twilio OTPs only. |
| E2-Q5 | The app shows a fixed `+91`. The API accepts exactly 10 digits and nothing else. |
| E2-Q6 | Names contain letters only (any script): `firstName` 1–100 characters, `lastName` up to 100, trimmed. See E2-Q11 for spaces. |
| E2-Q7 | Recycled or changed numbers are out of scope. |
| E2-Q8 | The verify responses return the tokens plus `firstName` and `lastName`. |
| E2-Q9 | 60-second refresh grace period (ADR-0016 option b). |
| E2-Q10 | 3 tries per code, and at most 10 wrong tries per number per day across all codes. Re-checked against 6 digits on 2026-12-12: kept (see "Guessing"). |
| E2-Q11 | No spaces: `firstName` and `lastName` are each a single word of letters, with no spaces, dots, apostrophes, hyphens or digits. |
| E2-Q12 | Dev also sends real OTPs (now through Twilio Verify) to numbers that are not on the test list, capped at about 50 a day. Once the feature works and is released to UAT, real SMS is turned off in dev only, with the existing config switch, so only the test numbers work there. uat and prod: real Twilio only. (The user said "dev and QA"; QA is our `dev` profile.) **Confirmed by the user 2026-12-12.** |
| E2-Q13 | The user sets up Twilio (account, budget, India DLT registration). The message is English only. ~~Our own text "1234 is your CricketAuction OTP…".~~ **Replaced 2026-12-12 by C3:** Verify sends its own template; see "Message text and DLT". |
| C1 (2026-12-12) | Use **Twilio Verify**, not Programmable Messaging. Twilio generates, sends and checks the code. The app keeps its own limits (per number, per IP, daily wrong-try budget, global SMS cap) and the dev test-number allow-list with a fixed code, which is checked locally and never sent to Twilio. |
| C2 (2026-12-12) | The OTP is **6 digits, valid 5 minutes**, set on the Verify service. |
| C3 (2026-12-12) | Record which text and language Verify uses and what DLT work remains for the user; mark Twilio facts that were not checked. |
| C4 (2026-12-12) | The user confirmed the Twilio facts: only Indian numbers may register or log in; Verify's default expiry is 5 minutes; the message is "Your CricketAuction verification code is: 123456", English only; Twilio handles India's DLT rules (no DLT work for the user); Verify allows 5 tries and then locks for 10 minutes. |
| C5 (2026-12-12) | **No city at registration, OTP request or verify.** Twilio only validates the OTP. After a successful login the app reads the city with the OS location SDKs and sends it with the requests that use it (`GET /api/v1/auctions?city=`, the auction create body). No `city` in the token, none on refresh (ADR-0016, ADR-0017). This answers BA Q20 / FEAT-001 OQ-1 differently from both offered options. The city rules stay where it is sent: up to 100 characters, case-insensitive, not trimmed. |
| C6 (2026-12-12) | **Twilio health check and circuit breaker** (FEAT-013): a free read-only GET of the Verify Service details, healthy if it answers within 1 minute, and a circuit breaker around the Twilio calls. Design in ADR-0020 (Accepted 2026-12-12; Q-H1, Q-H2: the proposals; a friendly "try again in 2 minutes" message with `Retry-After: 120`). |

An earlier draft of this ADR (EPIC-001 rev3, 2026-12-11, never approved) used one combined OTP flow that hid whether a number is registered. The user asked for separate flows and an explicit "register first" error on login, so this ADR replaces that draft.

Forces:
- Every OTP costs money.
- Open OTP endpoints are an abuse target:
  - SMS pumping (bots sending SMS for revenue share)
  - SMS bombing of one victim
  - guessing the code (10^6 values with 6 digits)
- The login endpoint reveals whether a number is registered (requested). The register endpoint does not, because it sends a code in both cases (E2-Q1).
- Functional tests must receive OTPs without a real SMS, and so must manual testers in dev.
- The app runs on 2–6 pods, so every limit must hold across pods.

### Options considered
**Register and login flows**
- (a) One combined flow that hides registration status until the code is verified (rev3 draft). Rejected: the user wants an explicit "register first" error on login.
- (b) **Chosen:** separate `register` and `login` endpoints.
  - Login checks `auth_user` before sending and refuses unknown numbers with no SMS.
  - Register always sends; at verification a known number simply logs in (E2-Q1).

**Who generates, sends and checks the code (C1)**
- (a) Our app generates the code, stores an HMAC of it and sends the text through Twilio Programmable Messaging (the first version of this ADR). Replaced by the user's decision: it needs an `OTP_HMAC_SECRET`, our own message text and our own DLT template.
- (b) **Chosen:** Twilio Verify generates, sends and checks the code. The app never sees or stores a real code. It keeps what Verify does not give it:
  - our limits and the global SMS cap, across pods (Verify has its own protections, but not our business limits)
  - the challenge (`challengeId`), so the flow stays bound to one request, one purpose and the names typed at registration
  - the dev test numbers with a fixed code, checked locally
- Costs of (b): the flow and its adapter are tied to one vendor; Verify is billed per verification (the price is for the user to check).

**Where challenges and counters live**
- (a) In memory per pod. Rejected: limits multiply by the pod count, and a verify can land on another pod.
- (b) Redis with TTL keys. Rejected: new stateful infrastructure for a few rows per minute (same reason as in ADR-0016).
- (c) **Chosen:** an `auth_otp_request` table in PostgreSQL. One row per request is both the challenge and the counter. It stores no code.

**Codes for tests and for dev**
- Functional tests (`local`, `test`): a fake `OtpProvider` generates 6-digit codes and keeps them in memory; ~~the tests read them in the same JVM~~ the tests read them from the fake's outbox file (2026-12-12, see "Functional test support"). No HTTP endpoint ever returns a code.
- dev manual testing (E2-Q4): an allow-list of test numbers that accept one fixed code from config. Nothing is sent to Twilio for them, neither the start nor the check.
  - Rejected: enabling the fake in dev. Testers could not read codes from it.
  - Rejected: a code-returning endpoint. It would be an account-takeover endpoint if ever exposed.
  - Both the fake and the test numbers are refused at startup outside their profiles.

## Decision

### Phone number (E2-Q5)
- **Only Indian mobile numbers can register or log in** (confirmed by the user, 2026-12-12). Any other number is refused with 400 `INVALID_PHONE_NUMBER` before anything is stored or sent.
- The API field `phone` is **exactly 10 digits**, matching `^[6-9][0-9]{9}$`. No spaces, hyphens, `+91`, `91` or leading `0`. Otherwise 400 `INVALID_PHONE_NUMBER`.
- It is stored and compared as E.164: `+91` followed by the 10 digits. That is also the `To` sent to Twilio.
- The app shows a fixed `+91`. Supporting more countries later means `libphonenumber` and a country allow-list.
- The phone number is PII: never in the JWT, a log line or a FinalLog event.

### Names (E2-Q6, E2-Q11)
- Both names are trimmed first.
- `firstName`: required, 1–100 characters. `lastName`: optional, up to 100; empty or blank becomes null.
- Each name is **one word** of letters in any script: `^[\p{L}\p{M}]+$`.
  - Indic scripts need combining marks (Devanagari vowel signs are `\p{M}`).
  - No spaces, dots, apostrophes, hyphens or digits: "Sai Kiran" and "K. Rahul" are rejected.
- Otherwise 400 `VALIDATION_FAILED`.

### Which validation error wins (FEAT-001 OQ-2, 2026-12-12)
- All fields of the body are validated together, and every failing field is listed in the problem detail's `fieldErrors`.
- If any field other than `phone` fails (a name, `challengeId`, `code`), the answer is 400 `VALIDATION_FAILED`. `fieldErrors` also lists `phone` when it is wrong too.
- 400 `INVALID_PHONE_NUMBER` is answered only when `phone` is the only failing field (missing, null or the wrong format).
- Unknown JSON fields are ignored. An old `{ username, password }` body is therefore just a body without `phone`: 400 `INVALID_PHONE_NUMBER`.
- **Wrong JSON types are invalid, not coerced** (FEAT-001 OQ-4, 2026-12-12). A field sent with a JSON type other than its declared one counts as a failing field. Examples: `phone` as a number (`9876543210`), `code` as a number, `firstName` as an array or object, `challengeId` as a number. Jackson's default coercion would turn `9876543210` into `"9876543210"` and accept it.
  - The precedence above applies unchanged. A non-string `phone` as the only failure gives 400 `INVALID_PHONE_NUMBER`. Any other wrong-typed field gives 400 `VALIDATION_FAILED`, and `fieldErrors` lists every failing field, so a type mismatch must not stop the other fields from being checked.
  - A body that is not JSON at all, or not a JSON object, gives 400 `VALIDATION_FAILED` with no `fieldErrors`. That includes an empty body (no body or `Content-Length: 0`), `null`, `[]`, a string or a number (FEAT-001 follow-up, 2026-12-12).
  - **Content-Type is checked first.** The auth POSTs accept only `application/json` (parameters such as `charset=UTF-8` allowed). A missing or other `Content-Type` gives **415 `UNSUPPORTED_MEDIA_TYPE`** (RFC 7807 with `errorCode`), whatever the body, before the body is read. So an empty body with no `Content-Type` is 415, and an empty body with `application/json` is 400 `VALIDATION_FAILED`. If `GlobalExceptionHandler` does not yet render Spring's media-type error with this `errorCode`, the developer adds it.
  - Why strict: the API contract says "exactly 10 digits as a string"; accepting numbers would also accept forms like `9.87654321E9` and drop leading zeros of other numeric strings in future fields.
  - Scope: the auth request bodies of this ADR. Other modules keep their own contracts; making strict typing project-wide would be a separate decision.
  - Mechanism (developer's choice): for example, read the string fields with a strict deserializer that records a type error for that field instead of throwing, then let Bean Validation report it with the others.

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

CREATE TABLE auth_otp_request (             -- one row per register/login request; also the counters. No code is stored.
  id               uuid        PRIMARY KEY,                          -- random; the public challengeId when a code was started
  purpose          text        NOT NULL CHECK (purpose IN ('REGISTER','LOGIN')),
  phone_e164       text        NOT NULL,
  first_name       text        NULL,                                 -- REGISTER only; used if the number is new
  last_name        text        NULL,
  client_ip        inet        NOT NULL,
  outcome          text        NOT NULL CHECK (outcome IN ('PENDING','SENT','SEND_FAILED','TEST_CODE','NOT_REGISTERED')),
  verification_sid text        NULL,                                 -- Twilio Verify SID (traceability only), when SENT
  created_at       timestamptz NOT NULL,
  expires_at       timestamptz NULL,                                 -- created_at + validity (5 min); NULL when refused
  attempts         integer     NOT NULL DEFAULT 0,
  max_attempts     smallint    NOT NULL DEFAULT 0,                   -- tries allowed for this code: min(3, wrong-try budget left today)
  consumed_at      timestamptz NULL,                                 -- right code entered
  superseded_at    timestamptz NULL,                                 -- a newer code was started for the number
  CONSTRAINT auth_otp_request_expiry_ck CHECK ((expires_at IS NULL) = (outcome = 'NOT_REGISTERED'))
);
CREATE INDEX auth_otp_request_phone_idx   ON auth_otp_request (phone_e164, created_at);
CREATE INDEX auth_otp_request_ip_idx      ON auth_otp_request (client_ip, created_at);
CREATE INDEX auth_otp_request_created_idx ON auth_otp_request (created_at);
```
- `auth_refresh_token` is ADR-0016's table, with an FK to `auth_user` in the same module.
- There is no `username`, `password_hash`, code hash, OTP secret, login-failure table or registration token. Nothing of the earlier designs was built, so no migration has to undo them.
- Rows older than the longest counting window (1 day) are deleted opportunistically on each request, in small batches. No scheduler.
- What Verify made redundant (C1): the code hash column, `OTP_HMAC_SECRET` and our code generation. What stays, because Verify does not cover it: the row per request (limits, SMS cap, purpose, names, single use, supersede), `attempts`/`max_attempts` (the daily wrong-try budget) and `expires_at` (our 5 minutes hold even if the service setting differs).

### Request a code
- `POST /api/v1/auth/register` (public), body `{ firstName, lastName?, phone }`.
- `POST /api/v1/auth/login` (public), body `{ phone }`.

Both run the same service with a different `purpose`:
1. **Validate** the names and the phone as above. On failure: 400 `VALIDATION_FAILED` or `INVALID_PHONE_NUMBER`.
   - **Then, dev with real SMS off** (`app.sms.real-sms-enabled=false`, E2-Q12): a number that is not on the test list gets 400 `NOT_A_TEST_NUMBER`. No row is stored and nothing is sent.
   - Like a validation error, this refusal comes before the lock and every count. It does not count for the per-IP limit. On `/login`, an unregistered number that is not on the list gets 400, not 404 (FEAT-013 OQ-2, 2026-12-12).
2. **One transaction.** Take `pg_advisory_xact_lock(hashtextextended('otp:' || :phone, 0))`, so concurrent requests for one number are serialized across pods.
3. **Per client IP:** 20 requests in the last hour, counting every outcome → 429. The client IP comes from Tomcat's `RemoteIpValve` (ADR-0016).
4. **Login only:** read `auth_user` by phone.
   - No user → insert a `NOT_REGISTERED` row, commit, and return 404 `PHONE_NOT_REGISTERED` with detail "This mobile number is not registered. Please register first."
   - The row must be committed although an error is returned: the service returns a result, or `noRollbackFor` on that exception. Nothing is sent.
   - **Register never reads `auth_user` here.** A known number gets a code like a new one (E2-Q1).
5. *(Moved to step 1 on 2026-12-12: the `NOT_A_TEST_NUMBER` check. The step numbers are kept, because the stories refer to them.)*
6. **Send limits.** Only rows that started a code count (`PENDING`, `SENT`, `SEND_FAILED`, `TEST_CODE`), for both purposes together:
   - resend wait: the newest such row of the number is less than 30 s old → 429
   - per number: 5 in the last hour, 10 in the last day → 429
   - wrong tries per number (E2-Q10): `sum(attempts) - count(consumed_at)` over the number's rows of the last 24 h. At 10 or more → 429, with `Retry-After` until the oldest of those rows leaves the window. Otherwise the new row gets `max_attempts = min(3, 10 - wrongToday)`, so at most 10 wrong guesses a day can ever be made.
   - global daily SMS cap: 1,000 in the last 24 h, counting `PENDING`, `SENT` and `SEND_FAILED` (not `TEST_CODE`) → 503 `OTP_UNAVAILABLE`, plus `FinalLog.event("auth", "otp.daily-cap-reached")` for alerting. Test numbers do not count.

   Every 429 is `OTP_RATE_LIMITED` with `Retry-After`. Limit refusals are not stored. The per-IP and global counts are not serialized across numbers, so they can overshoot by a few concurrent requests; that is accepted.
7. Mark the number's live challenges `superseded_at = now`, so only the newest challenge works, whatever its purpose.
8. **Test number in dev** (see below): insert the row with outcome `TEST_CODE` (no code stored) and commit. Nothing is sent to Twilio; 202 at once.
9. **Otherwise:** insert the row (`PENDING`, plus the names for `REGISTER`, `expires_at = now + 5 min`) and commit.
10. **After commit**, call `OtpProvider.start(phone)` with a 5 s timeout. Twilio Verify generates the 6-digit code and sends the SMS.
    - Success → `SENT` with the `verification_sid`, 202 `{ challengeId, expiresIn, resendAfter }`.
    - Twilio reports its 10-minute lock → `SEND_FAILED`, 429 `OTP_RATE_LIMITED` with `Retry-After: 600`. The row still counts.
    - Any other error or timeout → `SEND_FAILED`, 503 `OTP_SEND_FAILED` with `Retry-After: 120` and the detail "Our servers are busy right now. Please try again in 2 minutes." (ADR-0020). The row still counts.

**Circuit breaker (ADR-0020, C6).** For a number that is not a dev test number, the `twilio-verify` breaker is asked right after step 1. While it is OPEN the answer is 503 `OTP_UNAVAILABLE` with `Retry-After`, before the lock and every count; no row is stored. Verify does the same before step 1 for a challenge that is not `TEST_CODE`, so no try is counted.

Resending is simply calling `register` or `login` again after `resendAfter`; there is no separate resend endpoint. It supersedes the earlier challenge and starts a new verification.

### Verify the code
- `POST /api/v1/auth/register/verify` and `POST /api/v1/auth/login/verify` (public).
- Body `{ challengeId, code }` (no `city` since C5; an unknown `city` field is ignored like any unknown field). `code` must be exactly 6 digits, otherwise 400 `VALIDATION_FAILED`.

1. **Count the try** in one statement, committed on its own, before any check:
   ```sql
   UPDATE auth_otp_request SET attempts = attempts + 1
    WHERE id = :id AND purpose = :purpose AND outcome IN ('SENT','TEST_CODE')
      AND consumed_at IS NULL AND superseded_at IS NULL
      AND expires_at > :now AND attempts < max_attempts
   RETURNING phone_e164, first_name, last_name, outcome, attempts, max_attempts;
   ```
   No row → 401 `OTP_EXPIRED`. That covers an unknown id, the other flow, an expired, used or replaced code, and tries used up.
2. **Check the code**, outside any transaction:
   - `TEST_CODE` row (dev): compare with `app.security.otp.test-code` in constant time (`MessageDigest.isEqual`). Twilio is never called.
   - Otherwise `OtpProvider.check(phone, code)`, 5 s timeout, no retry:
     - `APPROVED` → step 3
     - `LOCKED` (Verify reports its own try limit, see "Our limits and Verify's lock") → 429 `OTP_RATE_LIMITED` with `Retry-After: 600`; the counted try stays
     - `WRONG` (Verify answers that the verification is still pending) → 401 `INVALID_OTP` with `attemptsLeft`; the counted try stays
     - `EXPIRED` (Verify has no pending verification for the number, reported as 404) → 401 `OTP_EXPIRED`
     - error or timeout → 503 `OTP_CHECK_FAILED` (new error code), with `Retry-After: 120` and the same "servers are busy" detail (ADR-0020). The counted try stays: we cannot know whether Twilio checked the code.
3. **Right code, one transaction.** `UPDATE auth_otp_request SET consumed_at = :now WHERE id = :id AND consumed_at IS NULL AND superseded_at IS NULL`; 0 rows (a parallel verify won, or a new code was requested meanwhile) → 401 `OTP_EXPIRED`. Then:
   - **`REGISTER`:**
     - `INSERT INTO auth_user (...) VALUES (...) ON CONFLICT ON CONSTRAINT auth_user_phone_uk DO NOTHING RETURNING id, first_name, last_name`.
     - A row comes back → a new account, answer **201**.
     - No row → the number already has an account. This is a login, answer **200**:
       - `UPDATE auth_user SET last_login_at = :now WHERE phone_e164 = :phone RETURNING id, first_name, last_name`
       - **The submitted names are ignored and the stored names are kept and returned** (E2-Q1). The app shows the names from the response, so the user sees which account they entered.
   - **`LOGIN`:** the same `UPDATE … RETURNING`, answer 200.
   - Then insert the device session and sign the access token (ADR-0016): `sub` = user id, `roles = ["AUCTIONEER"]`. No city (C5).
   - Response body (E2-Q8): `{ accessToken, tokenType: "Bearer", expiresIn, refreshToken, firstName, lastName }`. `lastName` is `null` when absent.
   - The refresh response stays as in ADR-0016, with tokens only.

Verify checks against the number, not against our challenge. Our row decides which challenge is live. Verify's default expiry is 5 minutes (confirmed by the user, 2026-12-12), and our own 5-minute `expires_at` is kept as well, so both agree and ours still holds if the service setting ever changes.

**Guessing (6 digits, E2-Q10 re-checked).** 3 tries per code and at most 10 wrong tries per number per day allow 10 guesses a day against 10^6 codes:
- a success chance of 0.001 % per number per day
- about 0.03 % for an attacker who keeps at it for a month against one known number

That is 100 times lower than with the earlier 4 digits. There is no security reason to change the limits, so they are kept. They could be relaxed for convenience later; that would be a product decision. A real user who mistypes 10 times in a day waits until the window passes.

**Our limits and Verify's lock.** Verify allows 5 tries and then locks for 10 minutes (confirmed by the user, 2026-12-12). Our limits are stricter and are checked first: 3 tries per challenge, 10 wrong tries per number per day.
- Within one challenge, Verify's lock cannot be reached: our counter stops at 3, and the 4th try gets 401 `OTP_EXPIRED` without calling Twilio.
- It can be reached only across challenges. Example: 3 wrong tries, then a resend after 30 s while Twilio still holds the same pending verification for the number, then 2 more wrong tries. Whether Twilio keeps counting across such a resend is a detail of its API that the developer confirms when building the adapter. The design does not depend on it.
- If Twilio reports the lock, on a check or on a new start, the API answers **429 `OTP_RATE_LIMITED` with `Retry-After: 600`**. That is the existing limit error, and the app already shows "try again later" for it. On a check the counted try stays. On a start the row is `SEND_FAILED` and counts like any other send.
- No product decision is needed: in the worst case a user who mistyped 5 times waits 10 minutes, which is milder than our own daily limit.

Clients refresh their access token only on 401 `UNAUTHENTICATED` (ADR-0016), never on 401 `OTP_EXPIRED` or `INVALID_OTP`.

### OTP provider port and Twilio Verify (E2-Q3, C1)
- `OtpProvider` is an outbound port inside the auth module (`auth.internal.otp`), since no other module uses OTPs:
  - `start(PhoneNumber to)` → the verification SID
  - `check(PhoneNumber to, String code)` → `APPROVED`, `WRONG`, `EXPIRED` or `LOCKED`
  - `start` reports `LOCKED` as well; both throw a provider exception on any other error or timeout
- **`TwilioVerifyOtpProvider`** calls the Twilio Verify v2 REST API through Spring's `RestClient`, with HTTP basic auth (Account SID, Auth Token), a 5 s timeout and no retry. That needs no new dependency (no Twilio SDK in `pom.xml`). The calls (the developer checks the exact paths, fields and error codes against Twilio's API reference when building the adapter):
  - start: `POST https://verify.twilio.com/v2/Services/{VerifyServiceSid}/Verifications` with `To` (E.164), `Channel=sms` and `Locale=en`
  - check: `POST https://verify.twilio.com/v2/Services/{VerifyServiceSid}/VerificationCheck` with `To` and `Code`; `status` is `approved` when right and `pending` when wrong; 404 when no pending verification exists (expired or approved); Twilio's max-attempts error when the lock applies, mapped to `LOCKED`
- **Health check and circuit breaker:** see ADR-0020 (startup GET of the Verify Service, 60 s; Resilience4j breaker around `start` and `check`; never for `fake` or test numbers).
- **`FakeOtpProvider`** (`local`, `test`): generates a uniform 6-digit code with `SecureRandom`, keeps the latest code per number in memory, and `check` compares it. Functional tests read the issued codes from its outbox file (`app.sms.fake.outbox-file`, see "Functional test support").
- **Credentials** come only from environment variables (K8s Secrets, Actions secrets):
  - `TWILIO_ACCOUNT_SID`
  - `TWILIO_AUTH_TOKEN`
  - `TWILIO_VERIFY_SERVICE_SID`
- The adapter never logs request or response bodies (the check request contains the code). It logs only the verification SID and status.
- `app.sms.provider` selects `twilio-verify` or `fake`.
- **Base URL** (FEAT-013 OQ-1, 2026-12-12): `app.sms.twilio.base-url`, default `https://verify.twilio.com`.
  - The functional tests point it at a stub HTTP server that the test controls. Prefer the JDK's built-in `com.sun.net.httpserver.HttpServer`, which needs no new test dependency. WireMock would need a `pom.xml` change, which is for the lead.
  - The app refuses to start in `uat` and `prod` with a base URL that is not `https://`, so the credentials never travel in clear text.

### Verify service settings, message text and DLT (C2, C3, C4)
The user creates and configures the Verify service in Twilio. The app expects:
- code length **6** (the API rejects any other length)
- code validity **5 minutes**: Verify's default, so no custom setting is needed; our `expires_at` enforces it as well
- friendly name **CricketAuction** (it appears in the message)

Twilio facts confirmed by the user, 2026-12-12:
- **Message:** Verify's own template, not ours: "Your CricketAuction verification code is: 123456". **English only**; the adapter sends `Locale=en`.
- **Expiry:** 5 minutes by default.
- **Tries:** 5 per verification, then a 10-minute lock (see "Our limits and Verify's lock").
- **India DLT:** Twilio handles India's DLT rules for Verify. **No DLT work for the user.**
- **Numbers:** only Indian numbers are allowed (our validation, see "Phone number").

**Setup left for the user** (E2-Q13):
1. Create the Verify service (6 digits, friendly name CricketAuction) and note its SID.
2. Restrict SMS geo-permissions to India.
3. Set the budget and alerts.
4. Put the three credentials into the dev, uat and prod secrets.

### Profiles: fake provider and dev test numbers (E2-Q4, E2-Q12)
| Profile | `app.sms.provider` | Test numbers |
|---|---|---|
| `local`, `test` | `fake` (in-memory; functional tests read its outbox file) | not allowed |
| `dev` (also used as "QA") | `twilio-verify` for other numbers while `app.sms.real-sms-enabled=true` (now, cap about 50/day); refused with 400 `NOT_A_TEST_NUMBER` once it is set to false after the UAT release (E2-Q12) | allowed: `app.security.otp.test-numbers` + `app.security.otp.test-code` |
| `uat`, `prod` | `twilio-verify` only | not allowed |

- **Startup refusal.** An auth configuration check fails the application at startup when:
  - `fake` is active together with any profile other than `local` or `test`
  - `test-numbers` or `test-code` is set (non-empty) together with any profile other than `dev`
  - `app.sms.real-sms-enabled=false` together with any profile other than `dev`: uat and prod must always send real SMS
  - `twilio-verify` is selected and any of the three Twilio credentials is missing
  - `app.sms.twilio.base-url` is not `https://` in `uat` or `prod`
  - `app.sms.fake.outbox-file` is set (non-empty) together with any profile other than `local` or `test`

  The fixed-code path therefore cannot be enabled outside dev by configuration alone; unit tests cover the check.
- **Test numbers.**
  - They are 10-digit numbers in the same format as the API.
  - They come from config, i.e. env vars in the dev overlay, not hard-coded.
  - The fixed `test-code` must be 6 digits.
  - The numbers should be numbers the team owns: anyone who knows a test number can log in as it in dev.
  - A test number still goes through validation, the login registration check and all limits except the SMS cap.
  - Its row has outcome `TEST_CODE`; no code is stored and Twilio is never called for it.
- No HTTP endpoint exposes codes in any profile. The fake's outbox file (local/test only) is the only way tests read codes.

### Limits are configuration (`app.security.otp.*`)
| Property | Value |
|---|---|
| `code-length` | 6 (C2; must match the Verify service) |
| `validity` | 5 min (C2) |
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

### Functional test support (FEAT-001 tester questions, 2026-12-12)
Functional tests may import only `CricketAuctionApplication` and talk over HTTP (ADR-0009), so they cannot reach `FakeOtpProvider` in-process. The tester's options were (a) a fixed fake code, (b) a test-only HTTP endpoint, (c) a test-support contract.

**1. Reading the codes: a fake-provider outbox file (option c).**
- Property `app.sms.fake.outbox-file` (a file path, default empty = no outbox). When set and the provider is `fake`, `FakeOtpProvider.start` appends one line per code it issues, as JSON Lines in UTF-8, flushed before `start` returns:
  ```
  {"phone":"9876543210","code":"482913","issuedAt":"2026-12-12T10:15:30.123Z"}
  ```
  - `phone` is the 10-digit API form, `code` 6 digits, `issuedAt` an ISO-8601 instant. Appends are synchronized; the file is never truncated by the app.
  - The functional base sets the property to a fresh temp file per test JVM (`@DynamicPropertySource`). Tests filter by their fresh number:
    - "exactly one code issued" = one line for the number
    - "no code issued" = no line (login refusals, limit refusals, test numbers and validation errors never call `start`)
    - "a new code supersedes the old" = two lines; the last is the live code, and the old challenge id gets 401 `OTP_EXPIRED` (its row is superseded), and the old code sent with the new challenge id gets 401 `INVALID_OTP` (the fake answers `WRONG`)
- **The fake behaves like Verify:** it keeps only the latest code per number; `check` answers `APPROVED` for that code within `validity` (then forgets it), `WRONG` for another code, `EXPIRED` when none is pending or it is older than `validity`. It never answers `LOCKED` (the Twilio stub contexts of FEAT-013 cover that).
- **Kept out of dev, uat and prod:** the outbox exists only inside `FakeOtpProvider`, which is refused at startup outside `local`/`test`, and a non-empty `app.sms.fake.outbox-file` with any other profile is a sixth startup refusal. There is **no HTTP endpoint**: a code can only be read from the file system of the machine that runs the app, so the earlier rejection of a code-returning endpoint still holds.
- Rejected: (a) a fixed fake code (cannot show "no code issued" or "supersedes"); (b) a test-only HTTP endpoint (an account-takeover endpoint if a profile mistake ever exposed it).

**2. Property names** (the developer creates them in FEAT-001; `Duration` values accept `30s`, `5m`, `15m`, `90d`):

| What | Property | Default |
|---|---|---|
| provider | `app.sms.provider` (`twilio-verify` or `fake`) | `twilio-verify`; `fake` in `application-local.yml` and `application-test.yml` |
| fake outbox | `app.sms.fake.outbox-file` | empty |
| resend wait | `app.security.otp.resend-wait` | `30s` |
| code validity | `app.security.otp.validity` | `5m` |
| tries per code | `app.security.otp.max-attempts` | `3` |
| per-IP hourly limit | `app.security.otp.per-ip.hourly` | `20` |
| per-number hourly limit | `app.security.otp.per-number.hourly` | `5` |
| per-number daily limit | `app.security.otp.per-number.daily` | `10` |
| wrong-try daily budget | `app.security.otp.per-number.daily-wrong-tries` | `10` |
| global daily SMS cap | `app.security.otp.daily-sms-cap` | `1000` (dev `50`); counts fake sends too |
| access-token lifetime | `app.security.jwt.ttl` (env `APP_JWT_TTL`, existing) | `15m` (today `8h`; ADR-0016) |
| refresh inactivity lifetime | `app.security.refresh.inactivity-lifetime` | `90d` |

**Functional base values** (the tester owns `FunctionalTestBase`): `@ActiveProfiles("test")`; `app.sms.provider=fake`; `app.sms.fake.outbox-file=<temp file>`; `app.security.otp.per-ip.hourly=100000`; `app.security.otp.daily-sms-cap=100000`. Everything else keeps its default, so the default limits (30 s resend wait, 5 per hour, 3 tries) are testable in the shared context. Tests that need other values (for example a short `resend-wait` for "supersedes", a short `validity` for expiry, or low per-IP limits) use their own context with `@TestPropertySource`.

**3. Trusted proxy in functional tests: active.** `server.forward-headers-strategy: native` (Tomcat `RemoteIpValve`, ADR-0016) in `application.yml`, set by the developer in FEAT-001 because the per-IP limit needs it. `server.tomcat.remoteip.internal-proxies` keeps Spring Boot's default in `local` and `test`, which trusts the loopback addresses `127.0.0.1` and `::1`, and `server.tomcat.remoteip.remote-ip-header` is `x-forwarded-for`. So a functional test that sends `X-Forwarded-For: 203.0.113.7` from localhost is counted as that IP; without the header it counts as the loopback address. dev, uat and prod set `internal-proxies` to the ingress addresses (ADR-0016). The functional base does not need to set anything for this.

### Security config and masking
- Public: `POST /api/v1/auth/register`, `/register/verify`, `/login`, `/login/verify` and `/refresh` (ADR-0016). `/logout` needs an access token.
- **A bearer token on the five public auth endpoints is ignored** (FEAT-001 OQ-3, 2026-12-12). On `/register`, `/register/verify`, `/login`, `/login/verify` and `/refresh`, an `Authorization` header is not read at all: a missing, malformed, badly signed or expired token never gives 401 there, and a valid one changes nothing.
  - Why: the app calls `/refresh` exactly when its access token has expired, and an HTTP client often still attaches it. A 401 there would make refreshing impossible. The other four are pre-login calls, where no identity is used.
  - Difference from the public auction GETs (ADR-0016, ADR-0017): there a bad token still gives 401 `UNAUTHENTICATED`, because a valid token changes the answer (`canManage`, phone numbers for the owner), so the app must refresh rather than silently get the anonymous view. The rule is: **an endpoint that can use the caller's identity validates a sent token; an endpoint that never uses it ignores the header.**
  - `/logout` needs a valid access token (401 `UNAUTHENTICATED` otherwise).
  - Mechanism (developer's choice): for example, a `BearerTokenResolver` that returns no token for these five paths, so the resource server never sees one.
- `LogMasker` already masks `phone`, `accessToken` and `refreshToken`. It must also mask the JSON key `code`.
- FinalLog events carry the request id or user id, never the phone or the code:
  - `otp.requested`, `otp.refused` (reason), `otp.rate-limited`, `otp.send-failed`, `otp.test-code` (dev)
  - `otp.verified`, `otp.invalid`, `otp.check-failed`
  - `user.registered`, `user.logged-in`

## Consequences
- Easier:
  - No passwords to store, reset or brute-force; no BCrypt.
  - No OTP code or OTP secret in our database or configuration; Twilio generates, sends and checks the code.
  - The register flow never says "already registered"; a returning user is simply logged in.
  - Limits and the SMS bill are bounded across pods without new infrastructure.
  - Tests and dev testers get codes without SMS, and neither path can run in uat or prod.
- Harder:
  - The login endpoint tells anyone whether a number is registered, at 20 lookups per IP per hour (requested).
  - Each verify makes a Twilio call (up to 5 s); a Twilio outage blocks both sending and checking (503). ADR-0020 makes that fail fast while the circuit breaker is open.
  - The flow depends on one vendor's API; the `OtpProvider` port limits a later switch to one adapter.
  - Every login costs one verification. The 60-second refresh grace (ADR-0016) avoids re-logins after lost refresh responses.
  - A Twilio account with a Verify service and a budget, set up by the user (E2-Q13), is needed before dev real SMS, uat and prod can log in. Twilio handles India's DLT rules.
  - A recycled phone number gives its new holder the old account. This is out of scope (E2-Q7).
- **Developer follow-ups** (outside `docs/`):
  - `SecurityConfig`: remove the `PasswordEncoder` bean and `BCryptPasswordEncoder`; permit the five public auth paths instead of `/api/v1/auth/login` alone.
  - `LogMasker`: mask the JSON key `code`.
  - `application*.yml`: `app.sms.*` and `app.security.otp.*`; `TWILIO_ACCOUNT_SID`, `TWILIO_AUTH_TOKEN`, `TWILIO_VERIFY_SERVICE_SID` from env vars; dev test numbers, the test code and `APP_SMS_REAL_SMS_ENABLED` from env vars.
  - `k8s/`: Secrets per overlay for the three Twilio values; test numbers only in the dev overlay. `docker/`: env placeholders, with `fake` for local.
  - The startup checks for `fake`, for test numbers, for `real-sms-enabled=false` and for missing Twilio credentials.
  - The functional base: `app.sms.provider=fake`, relaxed per-IP and daily limits.
  - Functional contexts for FEAT-013 (2026-12-12):
    - one with `app.sms.provider=twilio-verify`, dummy credentials and the base URL pointing at the stub
    - one with the profile `dev` (test numbers, test code, the stub), which the startup checks allow because the only active profile is `dev`; that context supplies the database and the JWT key as properties, like the functional base does
- **Lead follow-ups:**
  - `CLAUDE.md`: "Passwords with BCrypt (`PasswordEncoder` bean)" and "JWT bearer on everything except `POST /api/v1/auth/login`".
  - The `spring-security-review` skill's BCrypt item.
- **Later:** more countries, changing the phone number, CAPTCHA or app attestation before sending if abuse appears.
