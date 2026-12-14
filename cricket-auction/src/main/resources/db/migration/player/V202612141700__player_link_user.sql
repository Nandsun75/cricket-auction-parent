-- FEAT-021: a player row is linked to the registered user with the same phone (no FK into auth_*).
ALTER TABLE player_player ADD COLUMN user_id bigint NULL;

-- BR-4: one user is linked to at most one player per auction (safety net for the one-phone rule).
CREATE UNIQUE INDEX player_one_user_per_auction ON player_player (auction_id, user_id) WHERE user_id IS NOT NULL;

-- BR-5: auctions where the caller is a linked player.
CREATE INDEX player_user_idx ON player_player (user_id) WHERE user_id IS NOT NULL;

-- BR-3: registration looks up unlinked rows by phone without a full scan.
CREATE INDEX player_unlinked_phone_idx ON player_player (phone) WHERE phone IS NOT NULL AND user_id IS NULL;
