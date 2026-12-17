-- FEAT-012 (EPIC-002, ADR-0016): marks that the 60 s reuse grace of the current previous_token_hash
-- has been consumed, so a replaced refresh token is accepted once only (BR-3).

ALTER TABLE auth_refresh_token ADD COLUMN grace_used_at timestamptz NULL;
