-- FEAT-003 (EPIC-001 rev6, ADR-0023):
-- teams of an auction, with registered owner user id and invitation status.
-- No FK to auction_auction or auth_user (module isolation, ADR-0004).

CREATE TABLE team_team (
  id                 bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  auction_id         bigint      NOT NULL,
  name               text        NOT NULL CHECK (char_length(name) BETWEEN 1 AND 50),
  owner_user_id      bigint      NOT NULL,
  owner_status       text        NOT NULL DEFAULT 'PENDING' CHECK (owner_status IN ('PENDING', 'ACCEPTED', 'REJECTED')),
  owner_responded_at timestamptz NULL,
  version            bigint      NOT NULL DEFAULT 0,
  created_at         timestamptz NOT NULL,
  updated_at         timestamptz NOT NULL
);

CREATE UNIQUE INDEX team_one_team_per_owner
  ON team_team (auction_id, owner_user_id);

CREATE UNIQUE INDEX team_unique_name_per_auction
  ON team_team (auction_id, lower(name));

CREATE INDEX team_team_auction_id_idx
  ON team_team (auction_id);
