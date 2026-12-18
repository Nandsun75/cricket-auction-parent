-- FEAT-027 (EPIC-004, ADR-0027): a retained player is a SOLD player marked retained, sold to a team in DRAFT.
-- captaincy is part of ADR-0027's schema; FEAT-028 sets it, FEAT-027 always leaves it NULL.

ALTER TABLE player_player
  ADD COLUMN retained  boolean NOT NULL DEFAULT false,
  ADD COLUMN captaincy text    NULL CHECK (captaincy IN ('CAPTAIN', 'VICE_CAPTAIN')),
  ADD CONSTRAINT player_captaincy_retained CHECK (captaincy IS NULL OR retained),
  ADD CONSTRAINT player_retained_sold      CHECK (NOT retained OR status = 'SOLD');

CREATE UNIQUE INDEX player_one_captaincy_per_team
  ON player_player (auction_id, sold_team_id, captaincy)
  WHERE captaincy IS NOT NULL;

CREATE INDEX player_auction_retained_idx
  ON player_player (auction_id, sold_team_id)
  WHERE retained;
