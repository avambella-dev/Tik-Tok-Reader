-- Recovery lifecycle hardening.
-- Additive only. Local CI applies this migration; remote D1 is not changed here.
PRAGMA foreign_keys = ON;

ALTER TABLE recovery_codes
  ADD COLUMN verifier_key_version INTEGER NOT NULL DEFAULT 1
  CHECK (verifier_key_version >= 1);

CREATE TABLE IF NOT EXISTS account_recovery_events (
  event_id TEXT PRIMARY KEY NOT NULL,
  recovery_id TEXT NOT NULL REFERENCES account_recoveries(recovery_id) ON DELETE RESTRICT,
  event_type TEXT NOT NULL CHECK (event_type IN ('CREATED', 'STATUS_CHANGED')),
  from_status TEXT,
  to_status TEXT NOT NULL CHECK (to_status IN (
    'REQUESTED', 'IDENTITY_VERIFICATION', 'PENDING_WAIT', 'MANUAL_REVIEW',
    'APPROVED', 'COMPLETED', 'CANCELLED', 'REJECTED', 'FROZEN', 'EXPIRED'
  )),
  actor_type TEXT NOT NULL CHECK (actor_type IN ('SYSTEM', 'ACCOUNT', 'ADMIN')),
  actor_account_id TEXT REFERENCES accounts(id) ON DELETE SET NULL,
  reason_code TEXT NOT NULL,
  occurred_at INTEGER NOT NULL,
  CHECK (
    (event_type = 'CREATED' AND from_status IS NULL AND to_status = 'REQUESTED')
    OR
    (event_type = 'STATUS_CHANGED' AND from_status IS NOT NULL AND from_status <> to_status)
  )
);

CREATE INDEX IF NOT EXISTS idx_recovery_events_recovery_time
  ON account_recovery_events(recovery_id, occurred_at, event_id);

CREATE TRIGGER IF NOT EXISTS trg_recovery_insert_initial_state
BEFORE INSERT ON account_recoveries
WHEN NEW.status <> 'REQUESTED'
BEGIN
  SELECT RAISE(ABORT, 'recovery_must_start_requested');
END;

CREATE TRIGGER IF NOT EXISTS trg_recovery_identity_immutable
BEFORE UPDATE ON account_recoveries
WHEN NEW.recovery_id <> OLD.recovery_id
  OR NEW.account_id <> OLD.account_id
  OR NEW.requested_at <> OLD.requested_at
  OR (OLD.wait_until IS NOT NULL AND NEW.wait_until IS NOT OLD.wait_until)
  OR (OLD.old_device_id IS NOT NULL AND NEW.old_device_id IS NOT OLD.old_device_id)
BEGIN
  SELECT RAISE(ABORT, 'recovery_identity_immutable');
END;

CREATE TRIGGER IF NOT EXISTS trg_recovery_wait_policy
BEFORE UPDATE OF status, wait_until ON account_recoveries
WHEN
  (NEW.status = 'PENDING_WAIT' AND (
    NEW.wait_until IS NULL OR NEW.wait_until < NEW.requested_at + 86400
    OR (SELECT status FROM accounts WHERE id = NEW.account_id) <> 'ACTIVE'
  ))
  OR
  (NEW.status <> 'PENDING_WAIT' AND NEW.wait_until IS NOT OLD.wait_until
    AND OLD.wait_until IS NOT NULL)
BEGIN
  SELECT RAISE(ABORT, 'recovery_wait_policy_violation');
END;

CREATE TRIGGER IF NOT EXISTS trg_recovery_status_transition
BEFORE UPDATE OF status ON account_recoveries
WHEN NEW.status <> OLD.status
 AND NOT (
   (OLD.status = 'REQUESTED' AND NEW.status IN (
     'IDENTITY_VERIFICATION', 'PENDING_WAIT', 'MANUAL_REVIEW',
     'CANCELLED', 'REJECTED', 'EXPIRED', 'FROZEN'
   ))
   OR
   (OLD.status = 'IDENTITY_VERIFICATION' AND NEW.status IN (
     'PENDING_WAIT', 'MANUAL_REVIEW', 'CANCELLED', 'REJECTED', 'EXPIRED', 'FROZEN'
   ))
   OR
   (OLD.status = 'PENDING_WAIT' AND NEW.status IN (
     'APPROVED', 'MANUAL_REVIEW', 'CANCELLED', 'REJECTED', 'EXPIRED', 'FROZEN'
   ))
   OR
   (OLD.status = 'MANUAL_REVIEW' AND NEW.status IN (
     'APPROVED', 'CANCELLED', 'REJECTED', 'FROZEN'
   ))
   OR
   (OLD.status = 'APPROVED' AND NEW.status IN (
     'COMPLETED', 'CANCELLED', 'EXPIRED', 'FROZEN'
   ))
   OR
   (OLD.status = 'FROZEN' AND NEW.status IN (
     'MANUAL_REVIEW', 'CANCELLED', 'REJECTED'
   ))
 )
BEGIN
  SELECT RAISE(ABORT, 'invalid_recovery_status_transition');
END;

CREATE TRIGGER IF NOT EXISTS trg_recovery_event_created
AFTER INSERT ON account_recoveries
BEGIN
  INSERT INTO account_recovery_events (
    event_id, recovery_id, event_type, from_status, to_status,
    actor_type, actor_account_id, reason_code, occurred_at
  ) VALUES (
    lower(hex(randomblob(16))), NEW.recovery_id, 'CREATED', NULL, 'REQUESTED',
    'SYSTEM', NULL, NEW.reason_code, NEW.requested_at
  );
END;

CREATE TRIGGER IF NOT EXISTS trg_recovery_event_status_changed
AFTER UPDATE OF status ON account_recoveries
WHEN NEW.status <> OLD.status
BEGIN
  INSERT INTO account_recovery_events (
    event_id, recovery_id, event_type, from_status, to_status,
    actor_type, actor_account_id, reason_code, occurred_at
  ) VALUES (
    lower(hex(randomblob(16))), NEW.recovery_id, 'STATUS_CHANGED', OLD.status, NEW.status,
    CASE
      WHEN NEW.reviewed_by_account_id IS NOT NULL THEN 'ADMIN'
      WHEN NEW.cancelled_at IS NOT NULL THEN 'ACCOUNT'
      ELSE 'SYSTEM'
    END,
    NEW.reviewed_by_account_id,
    NEW.reason_code,
    COALESCE(NEW.completed_at, NEW.cancelled_at, NEW.wait_until, NEW.requested_at)
  );
END;

CREATE TRIGGER IF NOT EXISTS trg_recovery_events_no_update
BEFORE UPDATE ON account_recovery_events
BEGIN
  SELECT RAISE(ABORT, 'recovery_events_immutable');
END;

CREATE TRIGGER IF NOT EXISTS trg_recovery_events_no_delete
BEFORE DELETE ON account_recovery_events
BEGIN
  SELECT RAISE(ABORT, 'recovery_events_immutable');
END;

CREATE TRIGGER IF NOT EXISTS trg_recovery_code_verifier_immutable
BEFORE UPDATE ON recovery_codes
WHEN NEW.id <> OLD.id
  OR NEW.account_id <> OLD.account_id
  OR NEW.code_hash <> OLD.code_hash
  OR NEW.created_at <> OLD.created_at
  OR NEW.verifier_key_version <> OLD.verifier_key_version
  OR (OLD.used_at IS NOT NULL AND NEW.used_at IS NOT OLD.used_at)
  OR (OLD.invalidated_at IS NOT NULL AND NEW.invalidated_at IS NOT OLD.invalidated_at)
BEGIN
  SELECT RAISE(ABORT, 'recovery_code_verifier_immutable');
END;

CREATE TRIGGER IF NOT EXISTS trg_recovery_code_no_delete
BEFORE DELETE ON recovery_codes
BEGIN
  SELECT RAISE(ABORT, 'recovery_code_history_immutable');
END;
