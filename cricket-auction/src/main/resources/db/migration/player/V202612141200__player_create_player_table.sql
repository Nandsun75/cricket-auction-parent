-- FEAT-004 (EPIC-001 rev3..rev6, ADR-0015, ADR-0017, ADR-0021):
-- players of an auction, optional photo metadata, status and sale columns.

CREATE TABLE player_player (
  id                 bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  auction_id         bigint      NOT NULL,
  first_name         text        NOT NULL CHECK (char_length(first_name) BETWEEN 1 AND 30),
  last_name          text        NULL     CHECK (last_name IS NULL OR char_length(last_name) BETWEEN 1 AND 30),
  role               text        NOT NULL CHECK (role IN ('BATSMAN', 'BOWLER', 'ALL_ROUNDER', 'WICKET_KEEPER')),
  phone              text        NULL     CHECK (phone IS NULL OR phone ~ '^[0-9]{1,10}$'),
  base_price         bigint      NULL,
  status             text        NOT NULL DEFAULT 'AVAILABLE' CHECK (status IN ('AVAILABLE', 'IN_BIDDING', 'SOLD', 'UNSOLD')),
  photo_key          text        NULL,
  photo_content_type text        NULL     CHECK (photo_content_type IS NULL OR photo_content_type IN ('image/jpeg', 'image/png')),
  sold_price         bigint      NULL     CHECK (sold_price IS NULL OR sold_price >= 0),
  sold_team_id       bigint      NULL,
  sold_at            timestamptz NULL,
  version            bigint      NOT NULL DEFAULT 0,
  created_at         timestamptz NOT NULL,
  updated_at         timestamptz NOT NULL,
  CONSTRAINT player_base_price_round CHECK (
    base_price IS NULL OR (base_price BETWEEN 1 AND 1000000000 AND base_price::text ~ '^[1-9]0*$')
  ),
  CONSTRAINT player_photo_consistent CHECK ((photo_key IS NULL) = (photo_content_type IS NULL)),
  CONSTRAINT player_sold_consistent CHECK (
    (status = 'SOLD' AND sold_price IS NOT NULL AND sold_team_id IS NOT NULL AND sold_at IS NOT NULL)
    OR (status <> 'SOLD' AND sold_price IS NULL AND sold_team_id IS NULL AND sold_at IS NULL)
  )
);

CREATE INDEX player_auction_id_idx
  ON player_player (auction_id, id);

CREATE INDEX player_auction_status_idx
  ON player_player (auction_id, status);

CREATE INDEX player_auction_sold_team_idx
  ON player_player (auction_id, sold_team_id)
  WHERE sold_team_id IS NOT NULL;

CREATE UNIQUE INDEX player_one_phone_per_auction
  ON player_player (auction_id, phone)
  WHERE phone IS NOT NULL;

CREATE UNIQUE INDEX player_one_in_bidding
  ON player_player (auction_id)
  WHERE status = 'IN_BIDDING';
