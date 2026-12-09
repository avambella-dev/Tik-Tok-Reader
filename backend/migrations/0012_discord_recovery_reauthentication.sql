-- Bind Discord reauthentication transactions to an existing account-recovery action.
-- This does not create/link accounts and never trusts an account ID from the client.
PRAGMA foreign_keys = ON;

ALTER TABLE oauth_transactions
  ADD COLUMN recovery_id TEXT REFERENCES account_recoveries(recovery_id) ON DELETE CASCADE;

ALTER TABLE oauth_transactions
  ADD COLUMN recovery_action TEXT CHECK (recovery_action IN ('STATUS', 'CANCEL'));

CREATE INDEX IF NOT EXISTS idx_oauth_recovery_action_expiry
  ON oauth_transactions(recovery_id, recovery_action, expires_at, consumed_at)
  WHERE recovery_id IS NOT NULL;

CREATE TRIGGER IF NOT EXISTS trg_oauth_recovery_transaction_binding
BEFORE INSERT ON oauth_transactions
WHEN (NEW.recovery_id IS NULL) <> (NEW.recovery_action IS NULL)
  OR (NEW.recovery_id IS NOT NULL AND NEW.login_attempt_id IS NOT NULL)
  OR (NEW.recovery_id IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM account_recoveries r
     WHERE r.recovery_id = NEW.recovery_id
       AND r.status IN ('REQUESTED','IDENTITY_VERIFICATION','PENDING_WAIT',
                        'MANUAL_REVIEW','APPROVED','FROZEN')
  ))
BEGIN
  SELECT RAISE(ABORT, 'invalid_oauth_recovery_binding');
END;

CREATE TRIGGER IF NOT EXISTS trg_oauth_recovery_transaction_immutable
BEFORE UPDATE OF recovery_id, recovery_action ON oauth_transactions
BEGIN
  SELECT RAISE(ABORT, 'oauth_recovery_binding_immutable');
END;
