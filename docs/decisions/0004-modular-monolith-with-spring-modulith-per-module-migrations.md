# ADR-0004: Modular monolith with Spring Modulith; per-module migrations

- Status: Accepted
- Date: 2026-12-10
- Deciders: user (product owner), lead/architect

## Context
Modules must stay independent so they can become services later.

## Decision
One top-level package per module (`auth, auction, team, player, bidding, media`, plus OPEN `common`). `ModularityTest` (Spring Modulith `ApplicationModules.verify()`) runs in every build. Each module keeps Flyway scripts in `db/migration/<module>/` with timestamp versions (`V<yyyyMMddHHmm>__<module>_<desc>.sql`) and module-prefixed tables.

## Consequences
Boundary violations fail the build. Timestamp versions avoid version clashes between modules developed in parallel.
