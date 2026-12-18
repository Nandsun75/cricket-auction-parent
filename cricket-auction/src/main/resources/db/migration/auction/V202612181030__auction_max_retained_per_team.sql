-- FEAT-027 (EPIC-004, ADR-0027): optional number of players each team may retain before the auction starts.
-- NULL means retentions are off.

ALTER TABLE auction_auction
  ADD COLUMN max_retained_per_team integer NULL CHECK (max_retained_per_team BETWEEN 1 AND 30),
  ADD CONSTRAINT auction_retained_le_max_players
    CHECK (max_retained_per_team IS NULL OR max_retained_per_team <= max_players_per_team);
