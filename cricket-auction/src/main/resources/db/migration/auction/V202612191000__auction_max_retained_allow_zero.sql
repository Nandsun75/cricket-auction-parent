-- FEAT-034 (EPIC-004, ADR-0027): maxRetainedPerTeam 0 is allowed and means retentions are off, like NULL.

ALTER TABLE auction_auction
  DROP CONSTRAINT auction_auction_max_retained_per_team_check,
  ADD CONSTRAINT auction_auction_max_retained_per_team_check
    CHECK (max_retained_per_team BETWEEN 0 AND 30);
