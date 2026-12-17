---
name: spring-security-review
description: Security checklist for CricketAuction endpoints on Spring Boot 4 - JWT bearer (HMAC resource server), roles via @PreAuthorize, input validation, SQL injection with JdbcClient, OTP login via Twilio Verify, secrets from env vars, PII masking in final_log, file uploads to MinIO. Use when adding or reviewing an endpoint, auth logic, uploads, config or anything handling user input.
metadata:
  origin: Adapted for CricketAuction from ECC springboot-security (affaan-m/ECC, MIT)
---

# Security review (CricketAuction)

Background: ADR-0006 (JWT with Spring Security's OAuth2 resource server, HMAC), `common/security/SecurityConfig`, `Roles`.

## Authentication

- Every endpoint needs a valid bearer JWT except the public auth endpoints (`POST /api/v1/auth/register`, `/register/verify`, `/login`, `/login/verify`, `/refresh`), public auction links, `/actuator/health`, metrics and the OpenAPI docs. A new public endpoint is a design decision: it must be in the story and approved, never added "for convenience" in `SecurityConfig`.
- Tokens are signed with the HMAC secret from `app.security.jwt.secret`, which comes from an env var in dev/uat/prod. Never commit a real secret; `application-local.yml` and `application-test.yml` hold only local/test values.
- Login is OTP-only (ADR-0019): no passwords, no `PasswordEncoder`. Check that the OTP limits (tries per code, wrong tries per number per day, per-IP and global SMS caps) are enforced before calling Twilio, that a code or Twilio credential never appears in a response or log, and that the fake provider and dev test numbers/code refuse to start outside their profiles. `404 PHONE_NOT_REGISTERED` on login is a deliberate, approved disclosure.

## Authorization

- Check roles on the controller method: `@PreAuthorize("hasRole('AUCTIONEER')")`. Roles come from the token's `roles` claim (`Roles` enum).
- Also check **ownership** in the service when the story limits access to "own" data (e.g. a TEAM_OWNER may only bid for their own team): the role check alone is not enough.
- Denials render as `403 FORBIDDEN` via `GlobalExceptionHandler`; do not catch `AccessDeniedException` yourself.

## Input

- Records with Bean Validation on every request body; `@Valid` on the parameter. Bound sizes (`@Size(max=...)`), ranges (`@Positive`, `@Max`) and collection sizes.
- Path/query params: typed (`long id`), validated; paging sizes capped.
- SQL: named parameters only. Dynamic `ORDER BY`/column names only via a whitelist map.

## Data protection and logging

- `final_log` masks request/response bodies; still never log passwords, tokens or phone numbers yourself. Free text goes through `LogMasker`.
- Error messages must not leak SQL, stack traces or internal ids of other users. `INTERNAL_ERROR` stays generic.

## File uploads (player photos, bulk sheets)

- Check content type and size limits before reading; check the file signature (magic bytes), not only the extension.
- Generate the object key server-side (e.g. `players/<id>/<uuid>.jpg`); never use the client's filename as a path.
- Parse spreadsheets with row limits; reject formulas or treat cells as plain values.

## Config and dependencies

- CORS: explicit origins per profile, never `*` with credentials.
- CSRF stays disabled only because the API is stateless bearer-token; no cookie sessions.
- New dependency: check it is maintained and has no known CVEs.

## Checklist

- [ ] Endpoint has the role the story requires, plus ownership checks where needed
- [ ] All input validated and bounded; no string-built SQL
- [ ] No secret, token, password or phone number in code, config, logs or test data
- [ ] Error responses are RFC 7807 with the contract's `errorCode`, no internal details
- [ ] Uploads: size, type and signature checked; server-generated keys
