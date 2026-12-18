-- FEAT-029 (EPIC-004, ADR-0026): guest auctioneers without a phone number.
-- Additive: every existing row becomes REGISTERED and keeps its phone; the phone format check and the
-- unique phone constraint stay (NULLs never clash). Only a GUEST has no phone, and a GUEST never has one.

ALTER TABLE auth_user
  ADD COLUMN kind text NOT NULL DEFAULT 'REGISTERED' CHECK (kind IN ('REGISTERED', 'GUEST'));

ALTER TABLE auth_user ALTER COLUMN phone_e164 DROP NOT NULL;

ALTER TABLE auth_user
  ADD CONSTRAINT auth_user_kind_phone_ck CHECK ((kind = 'GUEST') = (phone_e164 IS NULL));

-- Daily clean-up of inactive guests (BR-6).
CREATE INDEX auth_user_guest_idx ON auth_user (last_login_at) WHERE kind = 'GUEST';

-- One row per guest session created, for the per-IP daily limit (BR-2). Rows older than a day are deleted.
CREATE TABLE auth_guest_request (
  id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  client_ip  inet        NOT NULL,
  created_at timestamptz NOT NULL
);
CREATE INDEX auth_guest_request_ip_idx      ON auth_guest_request (client_ip, created_at);
CREATE INDEX auth_guest_request_created_idx ON auth_guest_request (created_at);

-- One row per phone lookup made by a guest, for the daily lookup limit (BR-4). No phone number is stored.
CREATE TABLE auth_guest_lookup (
  id         bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  user_id    bigint      NOT NULL REFERENCES auth_user (id) ON DELETE CASCADE,
  created_at timestamptz NOT NULL
);
CREATE INDEX auth_guest_lookup_user_idx    ON auth_guest_lookup (user_id, created_at);
CREATE INDEX auth_guest_lookup_created_idx ON auth_guest_lookup (created_at);
