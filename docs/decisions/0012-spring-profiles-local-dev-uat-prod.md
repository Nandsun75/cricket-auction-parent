# ADR-0012: Spring profiles local, dev, uat, prod

- Status: Accepted
- Date: 2026-12-10
- Deciders: user (product owner), lead/architect

## Context
The app in docker compose ran with the `dev` profile, the same profile the shared Kubernetes dev environment uses, and needed a hand-made `.env` with secrets. Running from the IDE needed environment variables too.

## Decision
- `local` (default profile): a developer laptop, both IDE runs and docker compose. PostgreSQL 18 from docker compose on `localhost:5432`, database `cricket_auction`, user/password `cricket`; MinIO on `localhost:9000`; a fixed JWT key. All are fixed, local-only, documented as not secrets. Inside compose the app gets `DB_URL` pointing at the `postgres` container. `.env` is optional and only overrides.
- `dev`: the shared dev environment (Kubernetes overlay `dev`). No defaults for connections or secrets: ConfigMap + `cricket-auction-secrets` Secret.
- `uat`, `prod`: as `dev`, with their own pool sizes and logging.
- Tests use `test` (unit/component); the functional test base starts its own PostgreSQL and random JWT key.

## Consequences
`docker compose up` and an IDE run work with no setup. Local values are public in the repo, so they must never be used anywhere shared; a wrong profile in a shared environment fails fast because `dev`/`uat`/`prod` have no fallbacks.
