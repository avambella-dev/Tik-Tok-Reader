-- Atomic device public-key rotation (K1 -> K2).
-- This migration is additive; it is validated by CI only and is not applied to remote D1.

CREATE TABLE IF NOT EXISTS device_key_rotation_requests (
  id TEXT PRIMARY KEY NOT NULL,
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  device_id TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
  challenge_id TEXT NOT NULL UNIQUE REFERENCES device_challenges(id) ON DELETE CASCADE,
  idempotency_key_hash TEXT NOT NULL,
  request_digest TEXT NOT NULL,
  old_key_thumbprint TEXT NOT NULL,
  new_key_thumbprint TEXT NOT NULL,
  status TEXT NOT NULL CHECK (status IN ('PROCESSING', 'COMPLETED', 'FAILED')),
  created_at INTEGER NOT NULL,
  completed_at INTEGER,
  expires_at INTEGER NOT NULL,
  UNIQUE(account_id, device_id, idempotency_key_hash),
  CHECK (expires_at > created_at),
  CHECK ((status = 'COMPLETED' AND completed_at IS NOT NULL) OR
         (status <> 'COMPLETED' AND completed_at IS NULL))
);

CREATE INDEX IF NOT EXISTS idx_device_key_rotation_expiry
  ON device_key_rotation_requests(status, expires_at);

CREATE UNIQUE INDEX IF NOT EXISTS idx_one_pending_key_rotation_challenge
  ON device_challenges(device_id)
  WHERE purpose = 'KEY_ROTATION' AND consumed_at IS NULL;

CREATE TRIGGER IF NOT EXISTS trg_device_key_rotation_identity_immutable
BEFORE UPDATE OF account_id, device_id, challenge_id, idempotency_key_hash,
                 request_digest, old_key_thumbprint, new_key_thumbprint,
                 created_at, expires_at
ON device_key_rotation_requests
BEGIN
  SELECT RAISE(ABORT, 'device_key_rotation_identity_immutable');
END;

CREATE TRIGGER IF NOT EXISTS trg_device_key_rotation_status_transition
BEFORE UPDATE OF status ON device_key_rotation_requests
WHEN NOT (
  OLD.status = NEW.status OR
  (OLD.status = 'PROCESSING' AND NEW.status IN ('COMPLETED', 'FAILED'))
)
BEGIN
  SELECT RAISE(ABORT, 'invalid_device_key_rotation_transition');
END;

CREATE TRIGGER IF NOT EXISTS trg_device_key_rotation_no_delete
BEFORE DELETE ON device_key_rotation_requests
BEGIN
  SELECT RAISE(ABORT, 'device_key_rotation_immutable');
END;
