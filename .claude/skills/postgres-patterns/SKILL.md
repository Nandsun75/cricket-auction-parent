---
name: postgres-patterns
description: PostgreSQL schema, migration, index and query patterns for CricketAuction - per-module Flyway migrations, module-prefixed tables, data types (bigint ids, integer amounts, timestamptz), version columns for optimistic locking, constraints, indexes, pagination, row locking. Use when writing a migration, designing tables, writing SQL or investigating a slow query.
metadata:
  origin: Adapted for CricketAuction from ECC postgres-patterns (affaan-m/ECC, MIT; based on Supabase agent skills, MIT)
---

# PostgreSQL patterns (CricketAuction)

## Migrations

- One folder per module: `cricket-auction/src/main/resources/db/migration/<module>/`.
- File name: `V<yyyyMMddHHmm>__<module>_<desc>.sql`, e.g. `V202612111030__auction_create_auction.sql`. Timestamps avoid version clashes between parallel branches.
- Never edit a migration that has been merged; add a new one.
- Tables and indexes are prefixed with the module: `auction_auction`, `idx_auction_auction_status`.
- A module never references another module's table with a foreign key; store the id and go through the other module's public service.

## Types

| Use | Type | Avoid |
|---|---|---|
| Ids | `bigint generated always as identity` | `serial`, random UUID as PK |
| Amounts (points, no currency, max 1,000,000,000 per team) | `bigint` + `check (x between 0 and 1000000000)` | `float`, `double`, `money` |
| Text | `text` + `check (char_length(x) <= n)` | `varchar(255)` by habit |
| Time | `timestamptz` | `timestamp` |
| States | `text` + `check (status in ('DRAFT','LIVE','COMPLETED'))` | int codes |
| Flags | `boolean not null default false` | int / text |
| Optimistic locking | `version integer not null default 0` | - |

```sql
create table auction_auction (
    id          bigint generated always as identity primary key,
    name        text not null check (char_length(name) between 1 and 100),
    status      text not null default 'DRAFT' check (status in ('DRAFT', 'LIVE', 'COMPLETED')),
    version     integer not null default 0,
    created_at  timestamptz not null default now()
);
create unique index uq_auction_auction_name on auction_auction (lower(name));
```

Put business invariants in constraints too (not null, check, unique): the database is the last line of defence against races.

## Indexes

| Query pattern | Index |
|---|---|
| `where col = ?` | B-tree on `col` |
| `where a = ? and b > ?` | composite `(a, b)`: equality columns first |
| `where status = 'LIVE'` on a few rows | partial index `where status = 'LIVE'` |
| select only a few columns | covering: `include (...)` |

- Index every foreign key column inside the module.
- Check plans with `explain (analyze, buffers)` before adding indexes "just in case".

## Concurrency

- Default: optimistic locking with `version` (`update ... where id = :id and version = :v`, 0 rows => `OptimisticLockingFailureException` => 409).
- Hot single-row contention (e.g. the current lot during live bidding): `select ... for update` inside a short transaction, or a conditional update (`update lot set current_bid = :bid where id = :id and current_bid < :bid`).
- Work queues: `for update skip locked`.

## Queries

- Explicit column lists; named parameters.
- Pagination: keyset (`where id > :lastId order by id limit :n`) for large lists; `limit/offset` only for small admin pages.
- Upsert with `insert ... on conflict (...) do update` when the story asks for idempotent writes.
- Bulk loads: JDBC batch inserts in chunks; `copy` only if a story needs huge volumes.

## Investigating slowness

```sql
-- unindexed foreign keys
select conrelid::regclass, a.attname
from pg_constraint c join pg_attribute a on a.attrelid = c.conrelid and a.attnum = any(c.conkey)
where c.contype = 'f'
  and not exists (select 1 from pg_index i where i.indrelid = c.conrelid and a.attnum = any(i.indkey));
```

Use `FinalLog.timed("db", ...)` durations in the `final_log` events (Grafana/Loki) to find the slow call first.
