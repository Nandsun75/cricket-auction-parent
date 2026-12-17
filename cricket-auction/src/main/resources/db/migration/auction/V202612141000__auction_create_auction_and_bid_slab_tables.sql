-- FEAT-002 (EPIC-001 rev5/rev6, ADR-0015, ADR-0017, ADR-0018, ADR-0021):
-- auctions (opaque 12-char public_id, no city, round min_bid/bid_increment) and optional bid slabs.

CREATE TABLE auction_auction (
  id                     bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  owner_user_id          bigint      NOT NULL,
  name                   text        NOT NULL CHECK (char_length(name) BETWEEN 1 AND 100),
  public_id              text        NOT NULL UNIQUE CHECK (public_id ~ '^[A-Za-z0-9]{12}$'),
  scheduled_start_at     timestamptz NOT NULL,
  started_at             timestamptz NULL,
  completed_at           timestamptz NULL,
  status                 text        NOT NULL DEFAULT 'DRAFT' CHECK (status IN ('DRAFT', 'LIVE', 'COMPLETED')),
  budget_per_team        bigint      NOT NULL CHECK (budget_per_team BETWEEN 1000 AND 1000000000),
  min_players_per_team   integer     NOT NULL CHECK (min_players_per_team >= 1),
  max_players_per_team   integer     NOT NULL CHECK (max_players_per_team <= 30),
  min_bid                bigint      NOT NULL CHECK (min_bid >= 1),
  bid_increment          bigint      NOT NULL CHECK (bid_increment >= 1),
  version                bigint      NOT NULL DEFAULT 0,
  created_at             timestamptz NOT NULL,
  updated_at             timestamptz NOT NULL,
  CONSTRAINT auction_min_le_max           CHECK (min_players_per_team <= max_players_per_team),
  CONSTRAINT auction_started_consistent   CHECK ((status = 'DRAFT') = (started_at IS NULL)),
  CONSTRAINT auction_completed_consistent CHECK ((status = 'COMPLETED') = (completed_at IS NOT NULL)),
  CONSTRAINT auction_min_bid_le_7pct      CHECK (min_bid * 100 <= budget_per_team * 7),
  CONSTRAINT auction_increment_le_budget  CHECK (bid_increment <= budget_per_team),
  CONSTRAINT auction_budget_covers_min    CHECK (budget_per_team >= min_players_per_team * min_bid),
  CONSTRAINT auction_min_bid_round        CHECK (min_bid::text ~ '^[1-9]0*$'),
  CONSTRAINT auction_increment_round      CHECK (bid_increment::text ~ '^[1-9]0*$')
);

CREATE INDEX auction_auction_owner_start_idx
  ON auction_auction (owner_user_id, scheduled_start_at);

CREATE UNIQUE INDEX auction_one_live_per_owner
  ON auction_auction (owner_user_id)
  WHERE status = 'LIVE';

CREATE TABLE auction_bid_slab (
  auction_id  bigint NOT NULL REFERENCES auction_auction (id) ON DELETE CASCADE,
  from_amount bigint NOT NULL CHECK (from_amount BETWEEN 1 AND 1000000000 AND from_amount::text ~ '^[1-9]0*$'),
  increment   bigint NOT NULL CHECK (increment   BETWEEN 1 AND 1000000000 AND increment::text   ~ '^[1-9]0*$'),
  PRIMARY KEY (auction_id, from_amount)
);
