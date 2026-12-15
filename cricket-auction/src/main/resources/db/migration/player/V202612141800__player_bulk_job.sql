-- FEAT-005 (EPIC-001 rev6, LLD D-8, D-9): player bulk upload jobs.
-- heartbeat_at is refreshed by every import batch; a RUNNING job whose heartbeat is older than
-- app.player.bulk.stale-after (default 2 minutes) is treated as stopped and marked FAILED.

CREATE TABLE player_bulk_job (
  id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  auction_id    bigint      NOT NULL,
  status        text        NOT NULL CHECK (status IN ('RUNNING', 'COMPLETED', 'FAILED')),
  file_name     text        NULL     CHECK (file_name IS NULL OR char_length(file_name) BETWEEN 1 AND 255),
  total_rows    integer     NOT NULL CHECK (total_rows BETWEEN 1 AND 1000),
  imported_rows integer     NOT NULL DEFAULT 0 CHECK (imported_rows >= 0),
  failed_rows   integer     NOT NULL DEFAULT 0 CHECK (failed_rows >= 0),
  errors        jsonb       NOT NULL DEFAULT '[]'::jsonb,
  created_at    timestamptz NOT NULL,
  heartbeat_at  timestamptz NOT NULL,
  finished_at   timestamptz NULL,
  CONSTRAINT player_bulk_job_finished CHECK ((status = 'RUNNING') = (finished_at IS NULL))
);

CREATE INDEX player_bulk_job_auction_status_idx
  ON player_bulk_job (auction_id, status);

-- At most one RUNNING job per auction (BR-11).
CREATE UNIQUE INDEX player_bulk_job_one_running
  ON player_bulk_job (auction_id)
  WHERE status = 'RUNNING';
