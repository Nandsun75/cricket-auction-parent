# ADR-0006: JWT with Spring Security's OAuth2 resource server (HMAC)

- Status: Accepted
- Date: 2026-12-10
- Deciders: user (product owner), lead/architect

## Context
The API needs stateless JWT auth with roles. Only AUCTIONEER exists now.

## Decision
Use `spring-boot-starter-security-oauth2-resource-server` with `NimbusJwtDecoder`/`NimbusJwtEncoder` and an HS256 key from `APP_JWT_SECRET` (Base64, >= 32 bytes). Roles come from the `roles` claim (`ROLE_` prefix) and are checked with `@PreAuthorize`. No third-party JWT library.

## Consequences
One shared secret per environment; moving to asymmetric keys or an external IdP later only changes the decoder/encoder beans.

## Amendment (2026-12-12, EPIC-002, Proposed)
The decision stands (HS256 through the resource server). What changes around it:
- There is no password login. `POST /api/v1/auth/login` now requests an OTP for a registered phone number, and the `PasswordEncoder` / BCrypt bean is removed (ADR-0019).
- Tokens are issued after an OTP is verified (`/auth/register/verify`, `/auth/login/verify`) and renewed through rotating refresh tokens (ADR-0016). The access-token lifetime default becomes 15 minutes.
- Claims: `sub` = user id (never the phone number), `roles`, and `city` when the phone sent one.
