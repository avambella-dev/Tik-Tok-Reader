-- Bind a one-time device registration challenge to a bootstrap credential.
ALTER TABLE device_challenges
  ADD COLUMN bootstrap_credential_id TEXT
  REFERENCES native_bootstrap_credentials(id) ON DELETE CASCADE;

CREATE UNIQUE INDEX IF NOT EXISTS idx_device_challenge_one_per_bootstrap
  ON device_challenges(bootstrap_credential_id)
  WHERE bootstrap_credential_id IS NOT NULL;

CREATE TABLE IF NOT EXISTS device_registration_requests (
  id TEXT PRIMARY KEY NOT NULL,
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  challenge_id TEXT NOT NULL UNIQUE REFERENCES device_challenges(id) ON DELETE CASCADE,
  idempotency_key_hash TEXT NOT NULL,
  request_digest TEXT NOT NULL,
  device_id TEXT REFERENCES devices(id) ON DELETE SET NULL,
  family_id TEXT REFERENCES session_families(id) ON DELETE SET NULL,
  response_ciphertext TEXT,
  status TEXT NOT NULL CHECK (status IN ('PROCESSING', 'COMPLETED', 'FAILED')),
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  UNIQUE(account_id, idempotency_key_hash),
  CHECK (expires_at > created_at),
  CHECK (status <> 'COMPLETED' OR
    (device_id IS NOT NULL AND family_id IS NOT NULL AND response_ciphertext IS NOT NULL))
);

CREATE INDEX IF NOT EXISTS idx_device_registration_expiry
  ON device_registration_requests(status, expires_at);

-- Completion is the transaction's commit guard. If any prerequisite insert or
-- conditional consume did not happen, abort the whole D1 batch.
CREATE TRIGGER IF NOT EXISTS trg_device_registration_completion_guard
BEFORE UPDATE OF status ON device_registration_requests
WHEN NEW.status = 'COMPLETED' AND NOT (
  OLD.status = 'PROCESSING' AND
  NEW.device_id IS NOT NULL AND
  NEW.family_id IS NOT NULL AND
  NEW.response_ciphertext IS NOT NULL AND
  EXISTS (
    SELECT 1 FROM devices d
    JOIN accounts a ON a.id = d.account_id
    JOIN device_key_history k ON k.device_id = d.id
    JOIN session_families f ON f.device_id = d.id AND f.account_id = d.account_id
    JOIN auth_sessions s ON s.family_id = f.id AND s.device_id = d.id
    JOIN device_challenges c ON c.account_id = a.id
    JOIN native_bootstrap_credentials b ON b.id = c.bootstrap_credential_id
    WHERE d.id = NEW.device_id AND d.account_id = NEW.account_id
      AND d.status = 'ACTIVE' AND d.revoked_at IS NULL
      AND a.status = 'ACTIVE'
      AND k.status = 'ACTIVE'
      AND f.id = NEW.family_id AND f.revoked_at IS NULL
      AND s.revoked_at IS NULL
      AND c.id = NEW.challenge_id AND c.consumed_at = NEW.created_at
      AND b.account_id = NEW.account_id AND b.consumed_at = NEW.created_at
  )
)
BEGIN
  SELECT RAISE(ABORT, 'device_registration_incomplete');
END;

CREATE TRIGGER IF NOT EXISTS trg_device_registration_request_immutable
BEFORE UPDATE OF account_id, challenge_id, idempotency_key_hash,
                 request_digest, created_at, expires_at ON device_registration_requests
BEGIN
  SELECT RAISE(ABORT, 'device_registration_request_fields_are_immutable');
END;
