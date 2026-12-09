-- Complete the session-generation storage contract.
-- Additive only; never applies itself to remote D1.
ALTER TABLE auth_sessions ADD COLUMN access_token_hash TEXT;
ALTER TABLE auth_sessions ADD COLUMN access_expires_at INTEGER
  CHECK (access_expires_at IS NULL OR access_expires_at > created_at);

CREATE UNIQUE INDEX IF NOT EXISTS idx_sessions_access_token_hash
  ON auth_sessions(access_token_hash)
  WHERE access_token_hash IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_sessions_access_expiry
  ON auth_sessions(access_expires_at, revoked_at)
  WHERE access_token_hash IS NOT NULL;

-- A family may have exactly one current, non-revoked refresh generation.
CREATE UNIQUE INDEX IF NOT EXISTS idx_one_current_refresh_per_family
  ON auth_sessions(family_id)
  WHERE family_id IS NOT NULL
    AND consumed_at IS NULL
    AND revoked_at IS NULL;

-- New generations must be contiguous and remain bound to their family owner.
CREATE TRIGGER IF NOT EXISTS trg_session_generation_sequence
BEFORE INSERT ON auth_sessions
WHEN NEW.family_id IS NOT NULL
 AND NEW.generation <> COALESCE(
   (SELECT MAX(generation) + 1 FROM auth_sessions WHERE family_id = NEW.family_id),
   0
 )
BEGIN
  SELECT RAISE(ABORT, 'invalid_session_generation');
END;

CREATE TRIGGER IF NOT EXISTS trg_session_family_binding
BEFORE INSERT ON auth_sessions
WHEN NEW.family_id IS NOT NULL
 AND EXISTS (
   SELECT 1 FROM session_families
   WHERE id = NEW.family_id
     AND (account_id <> NEW.account_id OR device_id <> NEW.device_id)
 )
BEGIN
  SELECT RAISE(ABORT, 'session_family_binding_mismatch');
END;

CREATE INDEX IF NOT EXISTS idx_refresh_rotation_family_created
  ON refresh_rotation_requests(family_id, created_at DESC);
