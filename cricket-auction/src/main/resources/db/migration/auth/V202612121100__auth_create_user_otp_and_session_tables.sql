-- FEAT-001 (EPIC-002, ADR-0019, ADR-0016): users identified by their Indian mobile number,
-- one row per OTP request (challenge and counter, no code stored) and one row per device session.

CREATE TABLE auth_user (
  id            bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  phone_e164    text        NOT NULL CHECK (phone_e164 ~ '^\+91[6-9][0-9]{9}$'),
  first_name    text        NOT NULL CHECK (char_length(first_name) BETWEEN 1 AND 100),
  last_name     text        NULL     CHECK (char_length(last_name) BETWEEN 1 AND 100),
  created_at    timestamptz NOT NULL,
  last_login_at timestamptz NOT NULL,
  CONSTRAINT auth_user_phone_uk UNIQUE (phone_e164)
);

CREATE TABLE auth_otp_request (
  id               uuid        PRIMARY KEY,
  purpose          text        NOT NULL CHECK (purpose IN ('REGISTER','LOGIN')),
  phone_e164       text        NOT NULL,
  first_name       text        NULL,
  last_name        text        NULL,
  client_ip        inet        NOT NULL,
  outcome          text        NOT NULL CHECK (outcome IN ('PENDING','SENT','SEND_FAILED','TEST_CODE','NOT_REGISTERED')),
  verification_sid text        NULL,
  created_at       timestamptz NOT NULL,
  expires_at       timestamptz NULL,
  attempts         integer     NOT NULL DEFAULT 0,
  max_attempts     smallint    NOT NULL DEFAULT 0,
  consumed_at      timestamptz NULL,
  superseded_at    timestamptz NULL,
  CONSTRAINT auth_otp_request_expiry_ck CHECK ((expires_at IS NULL) = (outcome = 'NOT_REGISTERED'))
);
CREATE INDEX auth_otp_request_phone_idx   ON auth_otp_request (phone_e164, created_at);
CREATE INDEX auth_otp_request_ip_idx      ON auth_otp_request (client_ip, created_at);
CREATE INDEX auth_otp_request_created_idx ON auth_otp_request (created_at);

CREATE TABLE auth_refresh_token (
  id                  bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  user_id             bigint      NOT NULL REFERENCES auth_user (id) ON DELETE CASCADE,
  token_hash          bytea       NOT NULL,
  previous_token_hash bytea       NULL,
  rotated_at          timestamptz NULL,
  created_at          timestamptz NOT NULL,
  last_used_at        timestamptz NOT NULL,
  expires_at          timestamptz NOT NULL,
  revoked_at          timestamptz NULL,
  CONSTRAINT auth_refresh_token_hash_uk UNIQUE (token_hash)
);
CREATE INDEX auth_refresh_token_user_idx ON auth_refresh_token (user_id);
CREATE INDEX auth_refresh_token_prev_idx ON auth_refresh_token (previous_token_hash)
  WHERE previous_token_hash IS NOT NULL;
