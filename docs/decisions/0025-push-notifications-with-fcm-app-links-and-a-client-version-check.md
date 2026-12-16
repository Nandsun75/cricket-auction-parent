# ADR-0025: Push notifications with Firebase Cloud Messaging, App Links and a client version check

- Status: Proposed (EPIC-003 design, phase B, awaiting the user's approval)
- Date: 2026-12-16
- Deciders: user (product owner), architect

## Context
The Android app (ADR-0024) can ship its first release against today's API. Three things a phone app normally needs are missing from the backend:
1. **Notifications while the app is closed.** A team owner learns about an invitation only by opening the app; nobody is told that an auction has started. There is no push channel, no device registration and no event for "a team owner was invited" (the `team` module publishes none today; `auction` publishes `AuctionStarted(auctionId, scheduledStartAt, startedAt, startedEarly)`).
2. **Shared links that open the app.** A shared auction link must work for viewers without the app (the web app, ADR-0024 Decision 6) and open the app when it is installed. Android App Links need a fixed HTTPS host that serves `/.well-known/assetlinks.json` with the app id and its signing certificate fingerprint.
3. **Old app versions.** A phone can run an old build for months. When an API contract changes in a way old builds cannot handle, the app must be able to tell the user to update.

Constraints: one application pod in v1 (ADR-0022); modules own their tables and talk through public APIs or events (ADR-0004); new infrastructure needs an ADR; secrets come from env vars (ADR-0012). One active session per user (ADR-0016 amendment) means one device per user at a time.

### Options considered (push)
- (a) **Firebase Cloud Messaging HTTP v1 API, called from the backend. Chosen.** Free, the standard channel on Android (and it also reaches iOS through APNs later). Needs a Firebase project and a service account key.
- (b) Firebase Admin SDK for Java. Same channel, but a large dependency tree for one HTTP call. Rejected; may be revisited if topics or batch sends are needed.
- (c) A third-party push service (OneSignal, Pusher Beams). Another vendor and data processor for no gain at this size. Rejected.
- (d) No push; poll when the app opens. Misses the main use (an invitation while the app is closed). Rejected.
- (e) SMS for invitations through the existing Twilio account. Costs per message and the daily SMS cap is reserved for OTP (ADR-0019). Rejected.

## Decision
1. **New module `notification`** (package `com.cricketauction.notification`, tables `notification_*`). It depends on `auth` (user lookup, session events), `auction` (`AuctionStarted`, `AuctionDirectory`) and `team` (`TeamDirectory`, owner events). Nothing depends on it.
2. **Device token, one per user.**
   ```sql
   CREATE TABLE notification_push_token (
     user_id     bigint      PRIMARY KEY,          -- auth_user.id, plain id, no FK (ADR-0004)
     platform    text        NOT NULL CHECK (platform IN ('ANDROID')),
     token       text        NOT NULL,             -- FCM registration token, up to 4,096 chars
     app_version integer     NOT NULL,             -- Android versionCode, for diagnostics
     updated_at  timestamptz NOT NULL
   );
   ```
   - `PUT /api/v1/me/push-token` (login) `{ platform, token, appVersion }` → 204; upsert by `user_id`. The app calls it after every login and whenever FCM rotates the token.
   - `DELETE /api/v1/me/push-token` (login) → 204, idempotent. The app calls it before logout.
   - `auth` publishes `SessionEnded(userId, reason)` after commit when a session is revoked (`LOGOUT`, `REUSE`, `NEW_LOGIN`); `notification` deletes the user's token on `LOGOUT` and `REUSE`. On `NEW_LOGIN` the new device's `PUT` replaces the token; deleting it there would race with that `PUT`.
   - One row per user matches one active session per user. If parallel sessions come back, the key becomes the session id.
3. **What is pushed (v1 proposal; the user confirms the list, E3-Q6).**
   | Trigger (event, after commit) | Published by | Who gets it | Text (data payload carries the auction id) |
   |---|---|---|---|
   | `TeamOwnerInvited(auctionId, teamId, ownerUserId)` (**new**) | `team`, when an owner is set or changed and the status becomes `PENDING` | that owner | "{auctioneer} invited you to own {team} in {auction}" |
   | `AuctionStarted` (exists) | `auction` | every `ACCEPTED` team owner | "{auction} is live. Tap to join the bidding." |
   No push per bid or per sale in v1: during bidding the app is open and the SSE stream is faster than any push.
4. **Sending.** `PushSender` port in `notification`, with `FcmPushSender` (Spring `RestClient` to `https://fcm.googleapis.com/v1/projects/{projectId}/messages:send`, OAuth2 access token from the service account via `google-auth-library-oauth2-http`, 5 s timeout) and a `FakePushSender` for `local` and `test` that records messages. Listeners run `@TransactionalEventListener(AFTER_COMMIT)` + `@Async` on a small bounded executor, so a slow or failing FCM never delays the request that caused it. A send is best effort: no retry table; `404 UNREGISTERED` / `400 INVALID_ARGUMENT` for the token deletes the row; other errors are logged. Messages are `data` + `notification` with `android.priority=high`, collapse key per auction and kind.
5. **Secrets and config.** `FIREBASE_PROJECT_ID` and `FIREBASE_SERVICE_ACCOUNT_JSON` from env vars (K8s Secret) in `dev`, `uat`, `prod`; push is off (fake sender) when they are missing in `local`. The app's `google-services.json` lives in the Android repository's CI secrets, not in git.
6. **Client version check.** `GET /api/v1/client-config?platform=ANDROID` (public) → `{ minSupportedVersion, latestVersion }` from `app.clients.android.*` properties (env-overridable). The app calls it on start; below `minSupportedVersion` it shows a blocking "Update the app" screen with a Play link; below `latestVersion` a dismissible banner. Owned by `common` (configuration only, no table).
7. **App Links.** Shared links take the form `https://{web host}/a/{publicId}` (host to be decided, E3-Q5). The **web front end's host** serves `/.well-known/assetlinks.json` (a static file built with the app id and the Play App Signing SHA-256 fingerprint); the backend is not involved. The Android app declares an auto-verified intent filter for `/a/*` and opens the auction screen; without the app the browser shows the web viewer.
8. **Observability.** final_log lifecycle events `push.send` (kind, outcome, no token); metrics `push_sent_total{kind,outcome}`. Tokens are never logged; `LogMasker` masks the `token` field of `/me/push-token` bodies.

## Consequences
- **Easier.** Owners hear about invitations and live auctions without opening the app; links behave like any modern app; old builds can be retired safely.
- **Harder.**
  - A Firebase project and a Google service account to own and rotate (user, E3-Q2); each push passes through Google (only the push text and the auction id, never a phone number).
  - A new module and one new event in `team` (`TeamOwnerInvited`), one in `auth` (`SessionEnded`); `ModularityTest` and `architecture.md` change.
  - Pushes are best effort; a lost push is acceptable because the app lists invitations and live auctions on open.
- **Phase B only.** None of this blocks phase A of EPIC-003; the stories are ordered after the phase A screens.
