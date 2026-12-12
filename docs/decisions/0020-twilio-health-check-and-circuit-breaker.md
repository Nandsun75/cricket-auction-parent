# ADR-0020: Twilio health check and circuit breaker (Resilience4j)

- Status: Accepted (EPIC-002 re-approved by the user on 2026-12-12 with these changes; Q-H1 and Q-H2 answered: the proposals)
- Date: 2026-12-12
- Deciders: user (product owner), lead/architect
- Extends: ADR-0019 (OTP provider port and Twilio Verify). Story: FEAT-013.

## Context
The user asked on 2026-12-12 (FEAT-013):
- At every application startup, and/or before an OTP is triggered, the app tests the Twilio connection with a free, read-only GET that fetches the Verify Service (or Account) details. If Twilio answers within 1 minute, it is healthy.
- A circuit breaker wraps the Twilio REST calls.

Today (ADR-0019) every `start` and `check` has a 5 s timeout and no retry. During a Twilio outage each OTP request waits up to 5 s and then gets 503, and the request rows and counted tries pile up.

Forces:
- OTP login is the only way in, but the rest of the app (public auction views, refresh tokens, logged-in users) does not need Twilio. A Twilio outage must not take the whole app down.
- A user who taps "Send code" should not wait a minute.
- No Twilio call in `local`/`test` (fake provider), for dev test numbers, or in dev with real SMS off (ADR-0019).
- The app runs on 2 to 6 pods; each pod has its own breaker. That is fine: each learns the outage within a few calls.

### Options considered
**Where the health GET runs**
- (a) **At startup only, in the background, 60 s timeout; the breaker is the cached result afterwards (chosen; Q-H1 answered by the user 2026-12-12: the proposal).** Startup is not delayed, a user never waits for it, and the breaker keeps the state current from real calls.
- (b) Before each send, with a cached result (re-check when older than N minutes). Adds a second call on the send path; with a 60 s timeout a user could wait up to a minute. This was the alternative for Q-H1 (with a 5 s timeout); not chosen.
- (c) Before every send, uncached. Doubles the Twilio calls and the latency. Rejected.

**What a failed startup check does**
- (a) **Start anyway; the `twilio` health contributor reports DEGRADED (DOWN before FEAT-013 OQ-3) outside the readiness group; the breaker starts OPEN (chosen; Q-H2 answered by the user 2026-12-12: the proposal).**
- (b) Readiness DOWN until Twilio is healthy. Kubernetes would stop sending any traffic, so auctions and public views go down with Twilio. Rejected unless the user wants it (alternative for Q-H2).
- (c) Refuse to start in uat/prod. A Twilio outage during a deploy or a pod restart would crash-loop every pod. Rejected.

**Circuit breaker library**
- (a) **Resilience4j core (`io.github.resilience4j:resilience4j-circuitbreaker`) plus `resilience4j-micrometer`, used programmatically (chosen).** The de-facto Java circuit breaker, small, no Spring dependency, metrics in Prometheus through Micrometer. Used in code (`CircuitBreaker.decorateCheckedSupplier`), not through annotations, so it does not depend on a Spring Boot starter.
- (b) `resilience4j-spring-boot3` starter (annotations, yml config). Built for Spring Boot 3; its support for Spring Boot 4.2 is UNVERIFIED. Rejected for now; the developer may switch if a Boot 4 starter is available and verified.
- (c) Spring Cloud Circuit Breaker. Another abstraction over Resilience4j and a Spring Cloud release train to align with Boot 4.2. Rejected.
- (d) Spring Framework 7's own resilience features (`@Retryable`, `@ConcurrencyLimit`). No circuit breaker. Rejected.
- (e) A hand-written breaker. An untested state machine for no gain. Rejected.

## Decision
### Startup health check
- Runs only when `app.sms.provider=twilio-verify` **and** real SMS is enabled (dev with `app.sms.real-sms-enabled=true`, uat, prod). Never with `fake` (`local`, `test`), never in dev with real SMS off.
- After `ApplicationReadyEvent`, on a background thread (startup is not delayed):
  `GET {app.sms.twilio.base-url}/v2/Services/{TWILIO_VERIFY_SERVICE_SID}` with the same basic auth as the other calls. It is read-only and free (the developer confirms "free" against Twilio's pricing; UNVERIFIED). It also proves that the credentials and the service SID are right, which the Account endpoint would not.
- Timeout `app.sms.twilio.health-check-timeout`, default **60 s** (the user's 1-minute rule).
- **Healthy:** HTTP 200 within the timeout. **Unhealthy:** timeout, connection error, 5xx, 401/403 (bad credentials) or 404 (wrong service SID).
- The result is logged as a JSON log line (`event = twilio.health-check`, status, HTTP status, duration; never the credentials) and kept for the health contributor.
- **Unhealthy:** the app keeps running and stays ready. The circuit breaker is moved to OPEN (`transitionToOpenState()`), so the first OTP requests fail fast instead of waiting 5 s each. After the open wait it goes HALF_OPEN and real calls probe Twilio as usual.

### Health contributor and what `/actuator/health` shows (FEAT-013 OQ-3, 2026-12-12)
- `TwilioHealthIndicator`, component `twilio`. **Its status follows the breaker** (FEAT-013 OQ-4, 2026-12-12): `UP` while the breaker is CLOSED, the custom status **`DEGRADED`** while it is OPEN or HALF_OPEN. A failed startup check opens the breaker, so it shows `DEGRADED` at once.
- **Recovery without traffic.** The breaker only leaves OPEN on a call, so with no OTP requests it would stay DEGRADED although Twilio is back. Therefore, while the breaker is not CLOSED, the background health GET (same request, 60 s timeout) runs again every 120 s (`app.sms.twilio.health-recheck-interval`). Success → `transitionToClosedState()`, `UP`. Failure → `transitionToOpenState()` (restarts the 120 s). While CLOSED it does not run, so Q-H1 holds: no extra calls in normal operation and never on a user's request. With the fake provider or with real SMS off it reports `UP` with the detail `mode=fake` / `mode=disabled`.
  - Why not `DOWN`: the root `/actuator/health` aggregates every component, so a `DOWN` Twilio would turn the whole app's health into 503 DOWN, against Q-H2 ("the app stays up").
  - `management.endpoint.health.status.order: down, out-of-service, up, degraded, unknown` puts `DEGRADED` below `UP`: the root status stays `UP` when only Twilio is degraded, and still shows `DOWN` when, for example, the database is down.
  - `management.endpoint.health.status.http-mapping.degraded: 503`.
- **Health group `twilio`** (`management.endpoint.health.group.twilio.include: twilio`): `GET /actuator/health/twilio` answers 200 `{"status":"UP"}` or 503 `{"status":"DEGRADED"}`. It is public like the other health paths (`SecurityConfig` already permits `/actuator/health/**`) and shows the status only, so uptime monitors and tests need no token and no component details.
- `twilio` is **not** in the `liveness` or `readiness` groups: a Twilio outage must not restart pods or take them out of the Service.
- **Public health stays minimal.** Anonymous callers see statuses only, never components or details:

| Profile | `show-details` / `show-components` | Anonymous caller sees |
|---|---|---|
| `local` | `always` (as today) | everything |
| `dev` | `when-authorized` (as today) | statuses only; a logged-in caller sees components and details |
| `uat`, `prod` | `never` (the base default, as today) | statuses only |

  The details (breaker state, time of the last check) are for local and dev; uat and prod watch Twilio through the group status and Prometheus.
- Alerting reads the Resilience4j metrics in Prometheus (`resilience4j_circuitbreaker_state{name="twilio-verify"}`) or polls `/actuator/health/twilio`; a Grafana alert rule is a follow-up.
- **Functional tests** assert `/actuator/health/twilio` (503 `DEGRADED` while the stub fails, 200 `UP` when it answers), and that `/actuator/health/readiness` and `/actuator/health` stay 200 `UP` meanwhile. They do not need `show-components=always`: that would test a setting no deployed profile uses. The breaker state detail stays a developer test.

### Circuit breaker `twilio-verify`
One breaker per pod around `OtpProvider.start` and `OtpProvider.check` in `TwilioVerifyOtpProvider` (the health GET is not wrapped; it feeds the breaker as described above). The per-call timeout stays **5 s**, no retry.

| Setting (`app.sms.twilio.circuit-breaker.*`) | Default |
|---|---|
| sliding window | count-based, 10 calls |
| minimum calls before it can open | 5 |
| failure rate to open | 50 % |
| wait in OPEN | 120 s (matches `Retry-After: 120` and the 2-minute user message) |
| trial calls in HALF_OPEN | 3 (all must succeed to close; one failure opens again) |
| automatic OPEN → HALF_OPEN | off (the next call after 120 s moves it) |

- **Counted as failures:** timeouts, connection errors, HTTP 5xx, 401/403 (our credentials), and Twilio's account-level 429 (too many requests to the API).
- **Counted as successes** (Twilio worked; the answer is about the user): `APPROVED`, `WRONG` (pending), `EXPIRED` (404 on check), `LOCKED` (Verify's 5-try lock) and a 400 for one number's parameters.

### API answers when the breaker is OPEN
The breaker is checked **before anything is counted**, right after validation and the `NOT_A_TEST_NUMBER` check (ADR-0019 request step 1, verify before step 1), and only when the call would go to Twilio:
- Request (`/register`, `/login`): the number is not a dev test number and the breaker does not permit a call → **503 `OTP_UNAVAILABLE`** with `Retry-After: 120` and the user message below. No row, no lock, no count, nothing sent. `OTP_UNAVAILABLE` is the existing "OTP service unavailable" code (daily SMS cap), so the app already handles it.
- Verify (`/register/verify`, `/login/verify`): the challenge row is not `TEST_CODE` and the breaker does not permit a call → **503 `OTP_UNAVAILABLE`** with `Retry-After: 120` and the user message below; **the try is not counted** (the row's outcome is read first, without updating it). The user keeps all tries for when Twilio is back, within the 5-minute validity.
- Race: the breaker was closed at the pre-check but opens before the Twilio call (`CallNotPermittedException`). The ADR-0019 paths apply unchanged: on request the row is `SEND_FAILED`, 503 `OTP_SEND_FAILED`; on verify the counted try stays, 503 `OTP_CHECK_FAILED`. This is rare and needs no extra code.
- While the breaker is CLOSED or HALF_OPEN nothing changes: a failing call still answers 503 `OTP_SEND_FAILED` / `OTP_CHECK_FAILED` as in ADR-0019, and feeds the breaker.
### What the user sees when Twilio is down (user, 2026-12-12)
The user asked for a friendly message in the spirit of "Servers are busy, kindly try again after 2 minutes". All three Twilio-outage answers carry the same RFC 7807 `detail`, which the app shows as is, and `Retry-After: 120`:

> **"Our servers are busy right now. Please try again in 2 minutes."**

| Answer | When | Retry-After |
|---|---|---|
| 503 `OTP_UNAVAILABLE` | breaker OPEN (request or verify) | 120 |
| 503 `OTP_SEND_FAILED` | Twilio start failed or timed out | 120 |
| 503 `OTP_CHECK_FAILED` | Twilio check failed or timed out | 120 |

- **Why a fixed 120 s:** the breaker stays OPEN 120 s, so after a fresh opening the advice is exact. If the breaker opened earlier, the next try after 120 s may find it already HALF_OPEN, which is harmless. A fixed value keeps the message and the header consistent; the remaining open time would make "2 minutes" wrong.
- The error codes stay distinct for logs and tests; the app can treat all three the same.
- The daily SMS cap also answers 503 `OTP_UNAVAILABLE` (ADR-0019) but is not a 2-minute problem. It gets the detail "Our servers are busy right now. Please try again later." and no `Retry-After`.
- **Who is affected:** registration, login, and also **logging in on a new device or after a logout or an expired session**, because every new session needs an OTP. Phones that already hold a valid refresh token keep working (refresh does not call Twilio), and public auction views need no login.

- FinalLog event `auth` / `otp.circuit-open` on every refusal (no phone, no code).

### Paths without Twilio
- `fake` provider (`local`, `test`): no health check, no breaker; the fake never fails.
- Dev test numbers and `TEST_CODE` rows: never touch the breaker, so dev testing keeps working during a Twilio outage.
- Dev with real SMS off: no health check (only test numbers work there).

### Testing
- Unit tests drive the breaker with Resilience4j's own state transitions (no sleeps).
- FEAT-013's functional context with the JDK stub HTTP server (ADR-0019) can make the stub answer 500 several times and assert 503 `OTP_UNAVAILABLE` with `Retry-After: 120`, the detail text and no counted try; small thresholds and a short wait come from properties in that context. The health check in that context points at the stub too.

## Consequences
- Easier:
  - During a Twilio outage OTP requests fail in milliseconds with a clear 503 and `Retry-After`, without request rows, counted tries or 5 s waits.
  - Twilio problems are visible on `/actuator/health` and in Prometheus; wrong credentials or a wrong service SID show up right after a deploy, not at the first login.
  - The rest of the app keeps working through a Twilio outage.
- Harder:
  - A new dependency: `resilience4j-circuitbreaker` and `resilience4j-micrometer` in `cricket-auction/pom.xml` (FEAT-013 developer story; if versions are managed in the root `pom.xml`, the lead adds the version there). The developer picks the latest 2.x release that runs on Java 25.
  - Each pod has its own breaker, so each needs a few failing calls (or its own startup check) to open.
  - A healthy startup check does not prove later sends will work; the breaker covers that.
- **Developer follow-ups (FEAT-013):** the dependency; `TwilioHealthCheck` (startup, background, 60 s); `TwilioHealthIndicator` (`UP`/`DEGRADED`) outside the probe groups, the `twilio` health group, the status order and the 503 mapping for `degraded`; the breaker around `start`/`check` with the failure classification above; the pre-check and 503 `OTP_UNAVAILABLE` + `Retry-After` in the request and verify services; `app.sms.twilio.health-check-timeout` and `app.sms.twilio.circuit-breaker.*` in `application*.yml`.
- **User answers (2026-12-12):** Q-H1 and Q-H2: the proposals. Friendly 2-minute message with `Retry-After: 120` and a 120 s open state.
