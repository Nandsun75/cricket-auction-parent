-- FEAT-015: partial index supporting MVP results ordering (sold_price DESC, sold_at ASC, id ASC).
CREATE INDEX player_mvp_results_idx
  ON player_player (auction_id, sold_price DESC, sold_at ASC, id ASC)
  WHERE status = 'SOLD';
