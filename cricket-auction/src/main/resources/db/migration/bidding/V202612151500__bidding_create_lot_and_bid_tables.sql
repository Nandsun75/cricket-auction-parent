-- FEAT-023 (EPIC-001 rev6, ADR-0022):
-- persisted lots and bids written atomically when a lot is marked Sold.

CREATE TABLE bidding_lot (
  auction_id    bigint      NOT NULL,
  player_id     bigint      NOT NULL,
  lot_id        text        NOT NULL UNIQUE,
  opening_price bigint      NOT NULL CHECK (opening_price > 0),
  opened_at     timestamptz NOT NULL,
  closed_at     timestamptz NOT NULL,
  PRIMARY KEY (auction_id, player_id)
);

CREATE TABLE bidding_bid (
  id         bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  auction_id bigint      NOT NULL,
  player_id  bigint      NOT NULL,
  team_id    bigint      NOT NULL,
  seq        integer     NOT NULL CHECK (seq >= 1),
  amount     bigint      NOT NULL CHECK (amount > 0),
  placed_at  timestamptz NOT NULL,
  FOREIGN KEY (auction_id, player_id) REFERENCES bidding_lot(auction_id, player_id) ON DELETE CASCADE,
  UNIQUE (auction_id, player_id, seq)
);
