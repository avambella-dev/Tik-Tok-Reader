-- Durable delivery lifecycle for the security event outbox.
-- Additive only. CI applies this migration to local SQLite; never applies remote D1.
PRAGMA foreign_keys = ON;

ALTER TABLE security_event_outbox
  ADD COLUMN delivery_status TEXT NOT NULL DEFAULT 'PENDING'
  CHECK (delivery_status IN ('PENDING', 'PROCESSING', 'DELIVERED', 'DEAD_LETTER'));

ALTER TABLE security_event_outbox
  ADD COLUMN next_attempt_at INTEGER NOT NULL DEFAULT 0
  CHECK (next_attempt_at >= 0);

ALTER TABLE security_event_outbox
  ADD COLUMN locked_until INTEGER;

ALTER TABLE security_event_outbox
  ADD COLUMN lock_token TEXT;

ALTER TABLE security_event_outbox
  ADD COLUMN delivered_at INTEGER;

ALTER TABLE security_event_outbox
  ADD COLUMN last_error_code TEXT;

ALTER TABLE security_event_outbox
  ADD COLUMN provider_reference TEXT;

UPDATE security_event_outbox
   SET delivery_status = CASE WHEN published_at IS NOT NULL THEN 'DELIVERED' ELSE 'PENDING' END,
       next_attempt_at = created_at,
       delivered_at = published_at;

CREATE INDEX IF NOT EXISTS idx_security_outbox_delivery_due
  ON security_event_outbox(delivery_status, next_attempt_at, locked_until, created_at);

CREATE UNIQUE INDEX IF NOT EXISTS idx_security_outbox_lock_token
  ON security_event_outbox(lock_token)
  WHERE lock_token IS NOT NULL;

CREATE TRIGGER IF NOT EXISTS trg_security_outbox_payload_immutable
BEFORE UPDATE ON security_event_outbox
WHEN NEW.id <> OLD.id
  OR NEW.event_type <> OLD.event_type
  OR NEW.aggregate_id <> OLD.aggregate_id
  OR NEW.payload_digest <> OLD.payload_digest
  OR NEW.created_at <> OLD.created_at
BEGIN
  SELECT RAISE(ABORT, 'security_outbox_payload_immutable');
END;

CREATE TRIGGER IF NOT EXISTS trg_security_outbox_terminal_state
BEFORE UPDATE OF delivery_status ON security_event_outbox
WHEN OLD.delivery_status IN ('DELIVERED', 'DEAD_LETTER')
  AND NEW.delivery_status <> OLD.delivery_status
BEGIN
  SELECT RAISE(ABORT, 'security_outbox_terminal_state');
END;

CREATE TRIGGER IF NOT EXISTS trg_security_outbox_delivery_consistency
BEFORE UPDATE ON security_event_outbox
WHEN
  (NEW.delivery_status = 'DELIVERED' AND
    (NEW.delivered_at IS NULL OR NEW.published_at IS NULL OR NEW.lock_token IS NOT NULL OR NEW.locked_until IS NOT NULL))
  OR
  (NEW.delivery_status = 'PROCESSING' AND
    (NEW.lock_token IS NULL OR NEW.locked_until IS NULL))
  OR
  (NEW.delivery_status IN ('PENDING', 'DEAD_LETTER') AND
    (NEW.lock_token IS NOT NULL OR NEW.locked_until IS NOT NULL))
BEGIN
  SELECT RAISE(ABORT, 'security_outbox_delivery_inconsistent');
END;
