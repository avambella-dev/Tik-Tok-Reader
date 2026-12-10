-- Append-only audit trail dedicated to privileged delivery-review access.
-- Actor IDs are intentionally denormalized so account deletion cannot rewrite history.
CREATE TABLE IF NOT EXISTS security_admin_delivery_review_audit (
  id TEXT PRIMARY KEY NOT NULL,
  actor_account_id TEXT NOT NULL,
  action TEXT NOT NULL CHECK (action = 'SECURITY_DELIVERY_REVIEW_LIST'),
  result TEXT NOT NULL CHECK (result IN ('SUCCESS', 'DENIED')),
  reason_code TEXT,
  correlation_id TEXT NOT NULL,
  created_at INTEGER NOT NULL CHECK (created_at > 0),
  result_count INTEGER CHECK (result_count IS NULL OR result_count >= 0)
);

CREATE INDEX IF NOT EXISTS idx_security_admin_delivery_review_audit_actor
  ON security_admin_delivery_review_audit(actor_account_id, created_at);

CREATE TRIGGER IF NOT EXISTS trg_security_admin_delivery_review_audit_no_update
BEFORE UPDATE ON security_admin_delivery_review_audit
BEGIN
  SELECT RAISE(ABORT, 'security_admin_delivery_review_audit_append_only');
END;

CREATE TRIGGER IF NOT EXISTS trg_security_admin_delivery_review_audit_no_delete
BEFORE DELETE ON security_admin_delivery_review_audit
BEGIN
  SELECT RAISE(ABORT, 'security_admin_delivery_review_audit_append_only');
END;
