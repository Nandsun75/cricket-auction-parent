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
