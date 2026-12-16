# ADR-0024: Native Android client in Kotlin and Jetpack Compose, in its own repository

- Status: Accepted (user approved the EPIC-003 design, 2026-12-16)
- Date: 2026-12-16
- Deciders: user (product owner), architect

## Context
The user (2026-12-16) wants an Android application as the front end of CricketAuction, and asked for an approach first. After reading the suggestion ("native Kotlin + Compose, separate repo, keep the web app for shared links and the projector") the user said "Start the design". Reviewing the draft, the user asked about iOS later and a monorepo for web, Android and iOS, then set the priority: "live bidding and best user experience is our top priority", "I want best android experience for the user over our convenience", Kotlin + Jetpack Compose for now, and left the repository layout to the architect. A client monorepo with a shared Kotlin Multiplatform core was considered and not chosen: with Android as the only native client it would share only the API spec with the React web app, and it would trade the Android-only stack (Retrofit, okhttp-sse, Hilt) for cross-platform libraries without a gain for the user. The user approved this design on 2026-12-16.

What the client has to handle, from the existing backend (develop `5089a81`):
- **Auth:** phone + OTP (ADR-0019), a 15-minute HS256 access JWT and a rotating opaque refresh token with a 60 s grace window (ADR-0016). **One active session per user** (ADR-0016 amendment 2026-12-13, decided but not yet on `develop`): a login on a second device revokes the first one, which then gets 401 `SESSION_REPLACED`. Until it is built, refresh returns 401 `INVALID_REFRESH_TOKEN` in that case.
- **Live bidding:** bids are ordinary authenticated REST calls `POST /api/v1/auctions/{id}/lots/current/bids` with `{ lotId, version, amount }`; every 409 carries the current state. Live updates are one-way **Server-Sent Events** at `GET /api/v1/auctions/{id}/live` (public); the first event is always a full `snapshot`, a reconnect gets a fresh snapshot, there is no replay. `GET …/live/state` returns the same snapshot as JSON; `503 LIVE_CONNECTIONS_FULL` means "poll `/live/state`" (ADR-0022).
- **Public reads** by the opaque 12-character auction id; writes are auctioneer-only, bids are team-owner-only (ADR-0017, ADR-0023).
- **Contracts:** REST under `/api/v1`, RFC 7807 errors with `errorCode`, an OpenAPI document at `/v3/api-docs` (springdoc).
- A **web front end** already exists outside this repository (`cricketauction-web`: Vite + React 19 + TypeScript). It has landing, register, login, OTP and the signed-in shell, and no auction screens yet. The backend has **no CORS**; the web app relies on a same-origin proxy.

Who uses which screen (PRODUCT notes of the web app, EPIC-001 rev6): team owners bid on a phone, often outdoors on mobile data; the auctioneer runs the auction from a phone or laptop; viewers open a shared link without an account; a projector or TV shows the room view.

### Options considered
- (a) **Native Android, Kotlin + Jetpack Compose. Chosen.** Kotlin runs on the JVM and reads like the Java the team already writes; Gradle and JUnit are familiar. OkHttp has a first-class SSE client (`okhttp-sse`), the Android SMS User Consent API fills the OTP without a server change, the Android Keystore protects the refresh token, and Firebase Cloud Messaging (FCM) is native. Android only; iOS later would mean a second app or a move of the shared layers to Kotlin Multiplatform (KMP).
- (b) Kotlin Multiplatform with Compose Multiplatform from day one. Shares networking, models and view models with a future iOS app, but adds build complexity and a less mature iOS UI story for a team that has asked only for Android. Kept as the path for iOS: the layering in the Decision keeps `core` free of Android types so it can move to KMP later.
- (c) React Native (Expo). Android and iOS from one TypeScript code base, and it could reuse the web app's API client, validation and error mapping. Rejected for now: a second language and toolchain for a Java team, a JavaScript bridge in the hot path of one-thumb bidding, and SSE needs a third-party library. The runner-up if iOS becomes urgent.
- (d) Flutter. Android, iOS and web from one code base, good performance. Rejected: Dart is new to the team and nothing can be shared with the existing React web app or the Java backend.
- (e) Finish the React web app as an installable Progressive Web App (and optionally ship it to Play as a Trusted Web Activity). Cheapest, one code base for phone, link viewers and projector. Rejected as the *only* front end: weaker OTP autofill, push and background behaviour on Android, and the user asked for an Android app. The web app stays for viewers and the projector (Decision 6).

## Decision
1. **Technology.** Kotlin, Jetpack Compose with Material 3, one `:app` Android module plus pure-Kotlin modules; coroutines and `StateFlow`; unidirectional data flow (screen state + events) with one `ViewModel` per screen; Hilt for dependency injection; Navigation Compose with type-safe routes. Minimum SDK 29 (Android 10, user's answer to E3-Q4); target SDK is the latest that Play requires.
2. **Repository.** A new GitHub repository `Nandsun75/cricket-auction-android` (confirmed by the user, E3-Q1), **not** a module of this Maven build: different toolchain (Gradle, Android SDK), different CI, different release cadence (Play). Layout:
   ```
   app/                 Android entry point, navigation, DI wiring, theme
   core/api/            generated OpenAPI client + hand-written SSE client + error mapping (pure Kotlin/JVM)
   core/auth/           token store (Keystore), refresh authenticator, session state (Android)
   core/model/          domain models used by the screens (pure Kotlin)
   feature/<name>/      one module per screen group: login, auctions, invite, auction, live, results
   ```
   It gets its own `CLAUDE.md` and agent files in the same style as this repository (developer, functional tester, BA rules unchanged; Notion stays the source of truth).
3. **API client.** Generated from this backend's OpenAPI document with `openapi-generator` (`kotlin`, `jvm-retrofit2`, `kotlinx_serialization`) from a spec file **checked into the Android repository** and refreshed on purpose (`./gradlew updateApiSpec` against a running backend), so a backend change never breaks an app build silently. A contract test in the Android repository fails when a story's endpoint is missing from the checked-in spec.
4. **Auth on the device.**
   - Access token in memory only; refresh token encrypted with an Android Keystore key and stored in DataStore. Never logged, never in crash reports.
   - An OkHttp `Authenticator` refreshes on 401 `UNAUTHENTICATED` only (never on `INVALID_OTP` / `OTP_EXPIRED`, ADR-0019), with **one refresh at a time** (a mutex; concurrent 401s wait and retry once). The new refresh token is stored before the new access token is used.
   - 401 `SESSION_REPLACED` or `INVALID_REFRESH_TOKEN` on refresh clears the tokens and shows "You were signed out because you signed in on another phone" (or the plain signed-out message). Network or 5xx errors during refresh keep the refresh token.
   - OTP: the SMS User Consent API offers the code; the user can always type it. Phone input is a fixed `+91` and 10 digits (ADR-0019).
5. **Live screen.**
   - Opens `GET …/live` with `okhttp-sse` (`Accept: text/event-stream`, read timeout above the 15 s heartbeat, e.g. 45 s). The first `snapshot` replaces the whole screen state; each later event is applied only if its `seq` is exactly `lastSeq + 1`, otherwise the client drops the stream and reconnects (a fresh snapshot). The event payloads come from the approved live-bidding stories, not from this ADR.
   - Reconnect with backoff (1 s, 2 s, 5 s, then every 10 s) while the screen is visible; the stream is closed when the app goes to the background (`Lifecycle.State.STARTED`) and reopened on return, which yields a fresh snapshot. No background service.
   - `503 LIVE_CONNECTIONS_FULL`: poll `GET …/live/state` every 2 s while visible, retry the stream every 30 s.
   - A bid sends the `lotId` and `version` of the state on screen. A 409 (`BID_OUTDATED`, `LOT_CLOSING`, `NO_OPEN_LOT`, `SQUAD_FULL`, `BID_ABOVE_MAX_BID`) replaces the screen state with the state in the response and shows one short line; the user taps again if they still want to bid. No automatic re-bid. A 200 when the caller already leads changes nothing (ADR-0022), so a double tap is harmless.
6. **The web app stays** for viewers with a shared link (no install, no account) and for the projector or TV view; it gets its auction screens in later stories. A shared link is a web URL; the Android app opens it through Android App Links when the app is installed (EPIC-003 phase B, ADR-0025).
7. **Scope of the first release (phase A) needs no backend change.** It uses only endpoints that exist on `develop`. Push notifications, App Links and a minimum-version check are phase B (ADR-0025).
8. **Testing.** Unit tests for view models and the SSE reducer (JUnit 5, Turbine, MockWebServer for the HTTP layer); Compose UI tests per screen; a small end-to-end suite (Maestro, or Compose UI tests on an emulator in CI) against a backend started with Docker Compose and the fake OTP provider, one or more tests per acceptance criterion, owned by the functional tester as in ADR-0009.
9. **Distribution.** Debug builds from CI as artifacts; release builds signed with Play App Signing and shipped to an internal testing track first. The upload key is a CI secret, never in the repository.

## Consequences
- **Easier.** The team stays on the JVM; the generated client keeps request and response types in step with the backend; the live screen reuses the backend's existing snapshot + SSE design, so the app needs no replay logic; phase A ships without touching the backend.
- **Harder.**
  - Two front ends (Android, web) to keep consistent. Mitigation: both follow the same Notion stories; the BA writes one story per screen with platform notes, not one story per platform.
  - **One active session per user** means the same account cannot be signed in on the Android app and the web app at once: signing in on one signs the other out (within 15 minutes). Raised as E3-Q3.
  - iOS is not covered; moving `core/*` to KMP later is the planned route.
  - The backend runs one pod in v1 (ADR-0022), so many phones on mobile data reconnecting at once land on one instance; the existing connection caps and the `/live/state` fallback cover it.
- **Follow-ups (not architect-owned):** create the Android repository and its CI (lead); a Google Play developer account and the app id (user, E3-Q2); keep the ingress settings for SSE from ADR-0022 in every environment the app talks to; the backend must be reachable over HTTPS from phones (a debug build may allow cleartext to a LAN address only).
