-- Long-lived idempotency ledger for external security notification delivery.
-- This deliberately favors duplicate prevention over automatic resend after an
-- ambiguous network outcome. Discord nonce enforcement is only a short window.
PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS security_notification_delivery_attempts (
  outbox_id TEXT PRIMARY KEY NOT NULL
    REFERENCES security_event_outbox(id) ON DELETE CASCADE,
  status TEXT NOT NULL CHECK (status IN (
    'PREPARED', 'SENDING', 'SENT', 'UNKNOWN', 'SUPPRESSED', 'FAILED'
  )),
  nonce TEXT NOT NULL UNIQUE CHECK (length(nonce) BETWEEN 1 AND 25),
  channel_id TEXT,
  message_id TEXT,
  error_code TEXT,
  created_at INTEGER NOT NULL CHECK (created_at > 0),
  updated_at INTEGER NOT NULL CHECK (updated_at >= created_at),
  send_started_at INTEGER,
  CHECK (
    (status = 'SENT' AND message_id IS NOT NULL AND send_started_at IS NOT NULL)
    OR (status <> 'SENT' AND message_id IS NULL)
  ),
  CHECK (
    status <> 'SENDING' OR (channel_id IS NOT NULL AND send_started_at IS NOT NULL)
  )
);

CREATE INDEX IF NOT EXISTS idx_security_delivery_attempts_status
  ON security_notification_delivery_attempts(status, updated_at);

CREATE TRIGGER IF NOT EXISTS trg_security_delivery_attempt_identity_immutable
BEFORE UPDATE ON security_notification_delivery_attempts
WHEN NEW.outbox_id <> OLD.outbox_id
  OR NEW.nonce <> OLD.nonce
  OR NEW.created_at <> OLD.created_at
BEGIN
  SELECT RAISE(ABORT, 'security_delivery_attempt_identity_immutable');
END;

CREATE TRIGGER IF NOT EXISTS trg_security_delivery_attempt_terminal
BEFORE UPDATE OF status ON security_notification_delivery_attempts
WHEN OLD.status IN ('SENT', 'UNKNOWN', 'SUPPRESSED', 'FAILED')
  AND NEW.status <> OLD.status
BEGIN
  SELECT RAISE(ABORT, 'security_delivery_attempt_terminal');
END;

CREATE TRIGGER IF NOT EXISTS trg_security_delivery_attempt_transition
BEFORE UPDATE OF status ON security_notification_delivery_attempts
WHEN NOT (
  NEW.status = OLD.status
  OR (OLD.status = 'PREPARED' AND NEW.status IN ('SENDING', 'SUPPRESSED', 'FAILED'))
  OR (OLD.status = 'SENDING' AND NEW.status IN ('PREPARED', 'SENT', 'UNKNOWN', 'FAILED'))
)
BEGIN
  SELECT RAISE(ABORT, 'security_delivery_attempt_invalid_transition');
END;
