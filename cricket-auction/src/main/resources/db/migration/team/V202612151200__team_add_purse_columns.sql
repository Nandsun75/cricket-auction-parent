-- FEAT-006 (EPIC-001 rev6, ADR-0021 amendment):
-- team purse tracking (spent points and squad size). Auction-level budget/max_players live in auction_auction.

ALTER TABLE team_team
  ADD COLUMN spent      bigint  NOT NULL DEFAULT 0 CHECK (spent BETWEEN 0 AND 1000000000),
  ADD COLUMN squad_size integer NOT NULL DEFAULT 0 CHECK (squad_size BETWEEN 0 AND 30);
