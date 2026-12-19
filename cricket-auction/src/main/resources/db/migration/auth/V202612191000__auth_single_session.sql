-- FEAT-016 (EPIC-001, ADR-0016 amendment): one active session per user.
-- Additive: a nullable revoked_reason; sessions revoked before this migration keep a NULL reason.

ALTER TABLE auth_refresh_token
  ADD COLUMN revoked_reason text NULL
    CONSTRAINT auth_refresh_token_revoked_reason_ck CHECK (revoked_reason IN ('LOGOUT', 'REUSE', 'NEW_LOGIN'));

-- Existing users with several active sessions keep only the most recently used one; the others are replaced.
-- The id tie-breaker makes the choice deterministic when two last_used_at values are identical, so the unique
-- index below can never fail on a tie. A replaced row keeps its expires_at (SESSION_REPLACED until then, BR-8).
UPDATE auth_refresh_token t
   SET revoked_at = now(), revoked_reason = 'NEW_LOGIN'
  FROM (SELECT id,
               ROW_NUMBER() OVER (PARTITION BY user_id ORDER BY last_used_at DESC, id DESC) AS rn
          FROM auth_refresh_token
         WHERE revoked_at IS NULL) ranked
 WHERE t.id = ranked.id AND ranked.rn > 1;

-- At most one active (not revoked) session per user, enforced by the database.
CREATE UNIQUE INDEX auth_refresh_token_one_active_uk ON auth_refresh_token (user_id) WHERE revoked_at IS NULL;
