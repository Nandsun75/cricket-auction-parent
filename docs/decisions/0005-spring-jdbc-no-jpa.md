# ADR-0005: Spring JDBC, no JPA

- Status: Accepted
- Date: 2026-12-10
- Deciders: user (product owner), lead/architect

## Context
Required by the brief: explicit SQL, predictable performance, batch inserts for bulk upload.

## Decision
Data access uses Spring JDBC (`JdbcClient` / `NamedParameterJdbcTemplate`) and HikariCP, pool sizes from env vars. No JPA/Hibernate dependency is allowed. Concurrency on bids and sales uses a `version` column (optimistic locking).

## Consequences
More mapping code, no lazy-loading surprises. Developers wrap DB calls in `FinalLog.timed(...)` so they appear in the request's final_log.
