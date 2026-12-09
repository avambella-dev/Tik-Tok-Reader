-- Add a per-account read marker for the authenticated in-app security inbox.
-- This does not change delivery status or imply external provider delivery.
PRAGMA foreign_keys = ON;

ALTER TABLE recovery_notifications
  ADD COLUMN read_at INTEGER;

CREATE INDEX IF NOT EXISTS idx_recovery_notifications_inbox
  ON recovery_notifications(recovery_id, created_at DESC, id DESC);

CREATE TRIGGER IF NOT EXISTS trg_recovery_notification_read_once
BEFORE UPDATE OF read_at ON recovery_notifications
WHEN OLD.read_at IS NOT NULL AND NEW.read_at IS NOT OLD.read_at
BEGIN
  SELECT RAISE(ABORT, 'security_notification_read_once');
END;

CREATE TRIGGER IF NOT EXISTS trg_recovery_notification_read_monotonic
BEFORE UPDATE OF read_at ON recovery_notifications
WHEN NEW.read_at IS NOT NULL AND NEW.read_at < OLD.created_at
BEGIN
  SELECT RAISE(ABORT, 'security_notification_invalid_read_time');
END;
