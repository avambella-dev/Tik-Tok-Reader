-- Bind recovery device challenges to one approved recovery and finalize the
-- replacement device, sessions, revocations and evidence in one D1 batch.
PRAGMA foreign_keys = ON;

ALTER TABLE device_challenges
  ADD COLUMN recovery_id TEXT REFERENCES account_recoveries(recovery_id) ON DELETE CASCADE;

CREATE INDEX IF NOT EXISTS idx_device_challenges_recovery
  ON device_challenges(recovery_id, consumed_at, expires_at)
  WHERE recovery_id IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS idx_device_one_unconsumed_recovery_challenge
  ON device_challenges(recovery_id)
  WHERE recovery_id IS NOT NULL AND consumed_at IS NULL;

CREATE TRIGGER IF NOT EXISTS trg_recovery_challenge_binding
BEFORE INSERT ON device_challenges
WHEN (NEW.purpose = 'RECOVERY' AND NEW.recovery_id IS NULL)
  OR (NEW.purpose <> 'RECOVERY' AND NEW.recovery_id IS NOT NULL)
  OR (NEW.recovery_id IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM account_recoveries r
     WHERE r.recovery_id = NEW.recovery_id
       AND r.account_id = NEW.account_id
       AND r.status = 'APPROVED'
  ))
BEGIN
  SELECT RAISE(ABORT, 'invalid_recovery_challenge_binding');
END;

CREATE TABLE IF NOT EXISTS recovery_device_registration_requests (
  id TEXT PRIMARY KEY NOT NULL,
  recovery_id TEXT NOT NULL REFERENCES account_recoveries(recovery_id) ON DELETE CASCADE,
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
  UNIQUE(recovery_id, idempotency_key_hash),
  CHECK (expires_at > created_at),
  CHECK (status <> 'COMPLETED' OR
    (device_id IS NOT NULL AND family_id IS NOT NULL AND response_ciphertext IS NOT NULL))
);

CREATE INDEX IF NOT EXISTS idx_recovery_device_registration_expiry
  ON recovery_device_registration_requests(status, expires_at);

CREATE TRIGGER IF NOT EXISTS trg_recovery_device_registration_completion_guard
BEFORE UPDATE OF status ON recovery_device_registration_requests
WHEN NEW.status = 'COMPLETED' AND NOT (
  OLD.status = 'PROCESSING' AND
  NEW.device_id IS NOT NULL AND NEW.family_id IS NOT NULL AND
  NEW.response_ciphertext IS NOT NULL AND
  EXISTS (
    SELECT 1 FROM account_recoveries r
    JOIN devices d ON d.id = NEW.device_id AND d.account_id = r.account_id
    JOIN device_key_history k ON k.device_id = d.id
    JOIN session_families f ON f.device_id = d.id AND f.account_id = d.account_id
    JOIN auth_sessions s ON s.family_id = f.id AND s.device_id = d.id
    JOIN device_challenges c ON c.id = NEW.challenge_id
    WHERE r.recovery_id = NEW.recovery_id AND r.account_id = NEW.account_id
      AND r.status = 'COMPLETED' AND r.new_device_id = d.id
      AND r.completed_at = NEW.created_at
      AND d.status = 'ACTIVE' AND d.revoked_at IS NULL
      AND k.status = 'ACTIVE'
      AND f.id = NEW.family_id AND f.revoked_at IS NULL
      AND s.revoked_at IS NULL
      AND c.recovery_id = r.recovery_id AND c.consumed_at = NEW.created_at
  )
)
BEGIN
  SELECT RAISE(ABORT, 'recovery_device_registration_incomplete');
END;

CREATE TRIGGER IF NOT EXISTS trg_recovery_device_registration_request_immutable
BEFORE UPDATE OF recovery_id, account_id, challenge_id, idempotency_key_hash,
                 request_digest, created_at, expires_at
ON recovery_device_registration_requests
BEGIN
  SELECT RAISE(ABORT, 'recovery_device_registration_request_immutable');
END;

-- A completed recovery is a system transition, not another action by the
-- administrator who approved the request. Cancellation belongs to the account.
DROP TRIGGER IF EXISTS trg_recovery_event_status_changed;
CREATE TRIGGER trg_recovery_event_status_changed
AFTER UPDATE OF status ON account_recoveries
WHEN NEW.status <> OLD.status
BEGIN
  INSERT INTO account_recovery_events (
    event_id, recovery_id, event_type, from_status, to_status,
    actor_type, actor_account_id, reason_code, occurred_at
  ) VALUES (
    lower(hex(randomblob(16))), NEW.recovery_id, 'STATUS_CHANGED', OLD.status, NEW.status,
    CASE
      WHEN NEW.status = 'COMPLETED' THEN 'SYSTEM'
      WHEN NEW.cancelled_at IS NOT NULL THEN 'ACCOUNT'
      WHEN NEW.reviewed_by_account_id IS NOT NULL THEN 'ADMIN'
      ELSE 'SYSTEM'
    END,
    CASE
      WHEN NEW.status = 'COMPLETED' OR NEW.cancelled_at IS NOT NULL THEN NULL
      ELSE NEW.reviewed_by_account_id
    END,
    NEW.reason_code,
    unixepoch()
  );
END;
