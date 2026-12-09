-- Native Android OAuth handoff and one-time bootstrap credentials.
-- Polling secrets and bootstrap credentials are stored only as SHA-256 digests.
CREATE TABLE IF NOT EXISTS native_login_attempts (
  id TEXT PRIMARY KEY NOT NULL,
  polling_secret_hash TEXT NOT NULL,
  pkce_challenge TEXT NOT NULL,
  status TEXT NOT NULL
    CHECK (status IN ('PENDING', 'VERIFIED', 'CONSUMED', 'CANCELLED', 'EXPIRED')),
  account_id TEXT REFERENCES accounts(id) ON DELETE CASCADE,
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  verified_at INTEGER,
  consumed_at INTEGER,
  CHECK (expires_at > created_at),
  CHECK (status NOT IN ('VERIFIED', 'CONSUMED') OR account_id IS NOT NULL),
  CHECK (status <> 'CONSUMED' OR consumed_at IS NOT NULL)
);

CREATE INDEX IF NOT EXISTS idx_native_login_attempts_expiry
  ON native_login_attempts(status, expires_at);

CREATE TABLE IF NOT EXISTS native_bootstrap_credentials (
  id TEXT PRIMARY KEY NOT NULL,
  login_attempt_id TEXT NOT NULL UNIQUE
    REFERENCES native_login_attempts(id) ON DELETE CASCADE,
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  credential_hash TEXT NOT NULL UNIQUE,
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  consumed_at INTEGER,
  CHECK (expires_at > created_at),
  CHECK (consumed_at IS NULL OR consumed_at >= created_at)
);

CREATE INDEX IF NOT EXISTS idx_native_bootstrap_expiry
  ON native_bootstrap_credentials(expires_at, consumed_at);

ALTER TABLE oauth_transactions
  ADD COLUMN login_attempt_id TEXT REFERENCES native_login_attempts(id) ON DELETE CASCADE;

CREATE INDEX IF NOT EXISTS idx_oauth_transactions_native_attempt
  ON oauth_transactions(login_attempt_id);

-- State transitions are monotonic; consumed/cancelled/expired attempts cannot
-- be revived or reassigned to another account.
CREATE TRIGGER IF NOT EXISTS trg_native_login_attempt_state_transition
BEFORE UPDATE OF status ON native_login_attempts
WHEN NOT (
  OLD.status = NEW.status OR
  (OLD.status = 'PENDING' AND NEW.status IN ('VERIFIED', 'CANCELLED', 'EXPIRED')) OR
  (OLD.status = 'VERIFIED' AND NEW.status IN ('CONSUMED', 'CANCELLED', 'EXPIRED'))
)
BEGIN
  SELECT RAISE(ABORT, 'invalid_native_login_state_transition');
END;

CREATE TRIGGER IF NOT EXISTS trg_native_login_attempt_identity_immutable
BEFORE UPDATE OF polling_secret_hash, pkce_challenge, created_at, expires_at ON native_login_attempts
BEGIN
  SELECT RAISE(ABORT, 'native_login_attempt_fields_are_immutable');
END;

CREATE TRIGGER IF NOT EXISTS trg_native_bootstrap_credential_immutable
BEFORE UPDATE OF login_attempt_id, account_id, credential_hash, created_at, expires_at ON native_bootstrap_credentials
BEGIN
  SELECT RAISE(ABORT, 'native_bootstrap_credential_fields_are_immutable');
END;
