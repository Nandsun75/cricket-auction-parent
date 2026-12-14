-- FEAT-017 (EPIC-001 rev6, ADR-0023):
-- the owner's auction list looks teams up by owner_user_id across auctions (BR-8).
-- The unique (auction_id, owner_user_id) index cannot serve a lookup by owner alone.

CREATE INDEX team_team_owner_user_id_idx
  ON team_team (owner_user_id);
