---
name: spring-jdbc-patterns
description: CricketAuction backend patterns for Spring Boot 4 with Spring JDBC (no JPA) - controller/service/repository layering inside a Modulith module, JdbcClient queries, batch inserts, optimistic locking with a version column, transactions, ApiException errors, FinalLog events, background work. Use when writing or reviewing any endpoint, service or repository in cricket-auction/.
metadata:
  origin: Adapted for CricketAuction from ECC springboot-patterns (affaan-m/ECC, MIT)
---

# Spring JDBC patterns (CricketAuction)

Project rules win over anything here: read `CLAUDE.md` and `docs/decisions/` (ADR-0004 modules, ADR-0005 no JPA, ADR-0007 final_log).

## Layout inside a module

```
com.cricketauction.auction                  <- public API: services, DTOs (records), events
com.cricketauction.auction.internal         <- private: controller, repository, row mappers, SQL
src/main/resources/db/migration/auction/V202612111030__auction_create_auction.sql
```

- Other modules call only the top-level package (a service or an event). Never another module's repository or table. `ModularityTest` enforces it.
- Tables are prefixed with the module: `auction_auction`, `auction_settings`.

## Controller (thin)

```java
@RestController
@RequestMapping("/api/v1/auctions")
class AuctionController {
    private final AuctionService auctions;
    AuctionController(AuctionService auctions) { this.auctions = auctions; }

    @PostMapping
    @PreAuthorize("hasRole('AUCTIONEER')")
    ResponseEntity<AuctionResponse> create(@Valid @RequestBody CreateAuctionRequest request) {
        AuctionResponse created = auctions.create(request);
        return ResponseEntity.created(URI.create("/api/v1/auctions/" + created.id())).body(created);
    }
}
```

- Request/response DTOs are records with Bean Validation (`@NotBlank`, `@Positive`, `@Size`). Validation failures become `400 VALIDATION_FAILED` with `fieldErrors` automatically (GlobalExceptionHandler).
- Annotate for springdoc (`@Operation`, `@ApiResponse`) when the contract has non-obvious errors.

## Repository with JdbcClient

```java
@Repository
class AuctionRepository {
    private final JdbcClient jdbc;
    AuctionRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    Optional<Auction> findById(long id) {
        return FinalLog.timed("db", "auction.findById", () -> jdbc
                .sql("select id, name, status, version, created_at from auction_auction where id = :id")
                .param("id", id)
                .query(Auction.class)          // record with matching column names (snake_case -> camelCase)
                .optional());
    }

    long insert(String name, Instant now) {
        KeyHolder keys = new GeneratedKeyHolder();
        FinalLog.timed("db", "auction.insert", () -> jdbc
                .sql("insert into auction_auction(name, status, version, created_at) values (:name, 'DRAFT', 0, :now)")
                .param("name", name).param("now", Timestamp.from(now))
                .update(keys, "id"));
        return keys.getKeyAs(Long.class);
    }
}
```

- Always named parameters. Never concatenate user input into SQL (including `ORDER BY`: map sort fields through a whitelist).
- Wrap every DB call in `FinalLog.timed("db", "<module>.<action>", ...)`.
- Select explicit columns, never `select *`.

## Optimistic locking (bids, sales, any concurrent update)

```java
void updateStatus(long id, int expectedVersion, String status) {
    int rows = FinalLog.timed("db", "auction.updateStatus", () -> jdbc
            .sql("update auction_auction set status = :status, version = version + 1 where id = :id and version = :version")
            .param("status", status).param("id", id).param("version", expectedVersion)
            .update());
    if (rows == 0) {
        throw new OptimisticLockingFailureException("auction " + id + " version " + expectedVersion);
    }
}
```

`GlobalExceptionHandler` turns it into `409 CONCURRENT_UPDATE`. Do not catch it in the service unless the story says to retry.

## Batch inserts (bulk upload)

```java
void insertAll(List<PlayerRow> rows) {
    SqlParameterSource[] batch = rows.stream()
            .map(r -> new MapSqlParameterSource().addValue("name", r.name()).addValue("basePrice", r.basePrice()))
            .toArray(SqlParameterSource[]::new);
    FinalLog.timed("db", "player.batchInsert", () ->
            namedJdbc.batchUpdate("insert into player_player(name, base_price) values (:name, :basePrice)", batch));
}
```

Use `NamedParameterJdbcTemplate.batchUpdate` for anything over a handful of rows; chunk very large files (e.g. 500 rows per batch).

## Service and transactions

```java
@Service
public class AuctionService {
    @Transactional
    public AuctionResponse create(CreateAuctionRequest request) {
        if (repo.existsByName(request.name())) {
            throw new ApiException(HttpStatus.CONFLICT, "AUCTION_NAME_TAKEN", "An auction with this name already exists.");
        }
        long id = repo.insert(request.name(), clock.instant());
        FinalLog.event("domain", "auction.created");
        return AuctionResponse.from(repo.findById(id).orElseThrow());
    }

    @Transactional(readOnly = true)
    public AuctionResponse get(long id) { ... }
}
```

- Business errors: `throw new ApiException(status, "UPPER_SNAKE_CODE", "message")`. The `errorCode` is the contract the tester asserts on: use exactly the code in the story's API Contract.
- Inject a `Clock` for time; use `Instant` / `timestamptz`.
- Amounts are points (no currency), up to 1,000,000,000 per team: `long`, validated with `@PositiveOrZero @Max(1_000_000_000)`.
- Cross-module side effects: publish an event (`ApplicationEventPublisher`), listen with `@ApplicationModuleListener` in the other module.

## Background work

```java
@Qualifier(ExecutorConfig.BULK_UPLOAD_EXECUTOR) Executor executor;
executor.execute(() -> { FinalLog.event("async", "bulk-upload.started"); ... });
```

The executor propagates the request context. Never use `@Async` or `new Thread`. Background work must be idempotent.

## Logging

- One `final_log` per request is written for you. Add lifecycle events with `FinalLog.event` / `FinalLog.timed`; do not add per-request `log.info` lines.
- Never log passwords, tokens or phone numbers; pass free text through `LogMasker`.

## Checklist before you open the PR

- [ ] Endpoints, status codes and `errorCode`s match the story's API Contract exactly
- [ ] No class from another module's `internal` package or table is used
- [ ] Migration in the module's folder, table prefixed, `version` column where updates can race
- [ ] Every DB call wrapped in `FinalLog.timed`
- [ ] `./mvnw -pl cricket-auction -am verify` green (includes `ModularityTest`)
