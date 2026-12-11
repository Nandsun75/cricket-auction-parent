---
name: java-coding-standards
description: Java 25 coding standards for CricketAuction - naming, records and immutability, Optional, streams, constructor injection, exceptions via ApiException, null handling, package layout per Modulith module, code smells to avoid. Use when writing or reviewing Java code in cricket-auction/.
metadata:
  origin: Adapted for CricketAuction from ECC java-coding-standards (affaan-m/ECC, MIT)
---

# Java coding standards (CricketAuction, Java 25 / Spring Boot 4)

Clarity over cleverness. Small classes, small methods, explicit types at boundaries.

## Naming

- Classes `PascalCase` nouns (`BidService`, `AuctionRepository`); methods verbs (`placeBid`, `findById`).
- Constants `UPPER_SNAKE_CASE`; error codes `UPPER_SNAKE_CASE` strings that match the story contract.
- Tests named by behaviour: `rejectsBidAboveTeamPurse`.
- Use the domain words from the story (auction, lot, purse, base price, sold, unsold), not invented synonyms.

## Types and immutability

- DTOs, commands, query results and events are `record`s. Validate in the compact constructor when an invariant must always hold.
- Use `sealed` interfaces + pattern matching `switch` for closed sets of states/results; enums for simple states.
- Fields `final`; no setters; return unmodifiable collections (`List.copyOf`, `.toList()`).
- `var` only when the type is obvious from the right-hand side.

## Optional and null

- `Optional` only as a return type for "may be absent" lookups; never as a field or parameter.
- Don't return `null` collections; return empty ones.
- Convert absence to a business error at the service: `.orElseThrow(() -> new ApiException(NOT_FOUND, "AUCTION_NOT_FOUND", "..."))`.

## Dependency injection

- Constructor injection only, single constructor, no `@Autowired` on fields.
- Inject `Clock` for time, `JdbcClient` for data, the named executor for background work.

## Exceptions

- Business errors: `ApiException(status, "ERROR_CODE", message)`. Concurrency: `OptimisticLockingFailureException`. Everything else propagates to `GlobalExceptionHandler`.
- Don't catch `Exception` to log and rethrow; don't swallow exceptions.
- No checked exceptions in public module APIs.

## Streams and loops

- Streams for transformations; plain loops when there is control flow, early exit or side effects.
- No streams over DB calls (N+1): fetch in one query or a batch.

## Structure

- One module per top-level package; private code in `internal`. Public API = services + records + events only.
- Keep controllers thin; logic in services; SQL in repositories.
- Methods ≲ 30 lines, classes with one reason to change.

## Smells to avoid

- God services, boolean flag parameters (`create(x, true, false)`), primitive obsession for money/ids where a small record clarifies.
- Commented-out code, `TODO` without a story/defect id, magic numbers (name them).
- Copy-paste between modules: if two modules need it, it belongs in `common` (infrastructure only) or behind a public service.

## Logging

- Request-scoped facts go to `FinalLog.event/timed`, not ad-hoc `log.info`.
- `log.warn/error` only for things an operator must act on; include ids, never PII (use `LogMasker`).

## Formatting

- 4-space indent, 120-column lines, imports without wildcards, one top-level type per file.
