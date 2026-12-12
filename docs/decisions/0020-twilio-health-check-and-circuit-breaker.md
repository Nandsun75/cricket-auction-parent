# ADR-0020: Twilio health check and circuit breaker (Resilience4j)

- Status: Proposed (EPIC-002 change requested by the user on 2026-12-12; Q-H1 and Q-H2 open)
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
- (a) **At startup only, in the background, 60 s timeout; the breaker is the cached result afterwards (chosen, proposal for Q-H1).** Startup is not delayed, a user never waits for it, and the breaker keeps the state current from real calls.
- (b) Before each send, with a cached result (re-check when older than N minutes). Adds a second call on the send path; with a 60 s timeout a user could wait up to a minute. Alternative for Q-H1, with a 5 s timeout on that check.
- (c) Before every send, uncached. Doubles the Twilio calls and the latency. Rejected.

**What a failed startup check does**
- (a) **Start anyway; the `twilio` health contributor reports DOWN outside the readiness group; the breaker starts OPEN (chosen, proposal for Q-H2).**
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

### Health contributor
- `TwilioHealthIndicator`, shown as `twilio` under `/actuator/health` (details only for authorized callers, as today). It reports DOWN when the last health check failed and no call has succeeded since, or while the breaker is OPEN; otherwise UP. Details: breaker state, time of the last check.
- It is **not** in the `liveness` or `readiness` groups: a Twilio outage must not restart pods or take them out of the Service.
- Alerting reads the Resilience4j metrics in Prometheus (`resilience4j_circuitbreaker_state{name="twilio-verify"}`); a Grafana alert rule is a follow-up.

### Circuit breaker `twilio-verify`
One breaker per pod around `OtpProvider.start` and `OtpProvider.check` in `TwilioVerifyOtpProvider` (the health GET is not wrapped; it feeds the breaker as described above). The per-call timeout stays **5 s**, no retry.

| Setting (`app.sms.twilio.circuit-breaker.*`) | Default |
|---|---|
| sliding window | count-based, 10 calls |
| minimum calls before it can open | 5 |
| failure rate to open | 50 % |
| wait in OPEN | 60 s |
| trial calls in HALF_OPEN | 3 (all must succeed to close; one failure opens again) |
| automatic OPEN → HALF_OPEN | off (the next call after 60 s moves it) |

- **Counted as failures:** timeouts, connection errors, HTTP 5xx, 401/403 (our credentials), and Twilio's account-level 429 (too many requests to the API).
- **Counted as successes** (Twilio worked; the answer is about the user): `APPROVED`, `WRONG` (pending), `EXPIRED` (404 on check), `LOCKED` (Verify's 5-try lock) and a 400 for one number's parameters.

### API answers when the breaker is OPEN
The breaker is checked **before anything is counted**, right after validation and the `NOT_A_TEST_NUMBER` check (ADR-0019 request step 1, verify before step 1), and only when the call would go to Twilio:
- Request (`/register`, `/login`): the number is not a dev test number and the breaker does not permit a call → **503 `OTP_UNAVAILABLE`** with `Retry-After` = the seconds left in OPEN (at least 1). No row, no lock, no count, nothing sent. `OTP_UNAVAILABLE` is the existing "OTP service unavailable" code (daily SMS cap), so the app already handles it.
- Verify (`/register/verify`, `/login/verify`): the challenge row is not `TEST_CODE` and the breaker does not permit a call → **503 `OTP_UNAVAILABLE`** with `Retry-After`; **the try is not counted** (the row's outcome is read first, without updating it). The user keeps all tries for when Twilio is back, within the 5-minute validity.
- Race: the breaker was closed at the pre-check but opens before the Twilio call (`CallNotPermittedException`). The ADR-0019 paths apply unchanged: on request the row is `SEND_FAILED`, 503 `OTP_SEND_FAILED`; on verify the counted try stays, 503 `OTP_CHECK_FAILED`. This is rare and needs no extra code.
- While the breaker is CLOSED or HALF_OPEN nothing changes: a failing call still answers 503 `OTP_SEND_FAILED` / `OTP_CHECK_FAILED` as in ADR-0019, and feeds the breaker.
- FinalLog event `auth` / `otp.circuit-open` on every refusal (no phone, no code).

### Paths without Twilio
- `fake` provider (`local`, `test`): no health check, no breaker; the fake never fails.
- Dev test numbers and `TEST_CODE` rows: never touch the breaker, so dev testing keeps working during a Twilio outage.
- Dev with real SMS off: no health check (only test numbers work there).

### Testing
- Unit tests drive the breaker with Resilience4j's own state transitions (no sleeps).
- FEAT-013's functional context with the JDK stub HTTP server (ADR-0019) can make the stub answer 500 several times and assert 503 `OTP_UNAVAILABLE` with `Retry-After` and no counted try; small thresholds and a short wait come from properties in that context. The health check in that context points at the stub too.

## Consequences
- Easier:
  - During a Twilio outage OTP requests fail in milliseconds with a clear 503 and `Retry-After`, without request rows, counted tries or 5 s waits.
  - Twilio problems are visible on `/actuator/health` and in Prometheus; wrong credentials or a wrong service SID show up right after a deploy, not at the first login.
  - The rest of the app keeps working through a Twilio outage.
- Harder:
  - A new dependency: `resilience4j-circuitbreaker` and `resilience4j-micrometer` in `cricket-auction/pom.xml` (FEAT-013 developer story; if versions are managed in the root `pom.xml`, the lead adds the version there). The developer picks the latest 2.x release that runs on Java 25.
  - Each pod has its own breaker, so each needs a few failing calls (or its own startup check) to open.
  - A healthy startup check does not prove later sends will work; the breaker covers that.
- **Developer follow-ups (FEAT-013):** the dependency; `TwilioHealthCheck` (startup, background, 60 s); `TwilioHealthIndicator` outside the probe groups; the breaker around `start`/`check` with the failure classification above; the pre-check and 503 `OTP_UNAVAILABLE` + `Retry-After` in the request and verify services; `app.sms.twilio.health-check-timeout` and `app.sms.twilio.circuit-breaker.*` in `application*.yml`.
- **Open for the user:** Q-H1 (where the 1-minute limit applies) and Q-H2 (what a failed startup check does). The design above is the proposal for both.
