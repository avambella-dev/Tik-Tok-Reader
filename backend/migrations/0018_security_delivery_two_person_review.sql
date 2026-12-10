-- Two-person administrative adjudication for ambiguous security deliveries.
-- This records an outcome only; it never changes or requeues the outbox/ledger.
CREATE TABLE IF NOT EXISTS security_delivery_review_proposals (
  id TEXT PRIMARY KEY NOT NULL,
  outbox_id TEXT NOT NULL,
  resolution TEXT NOT NULL CHECK (resolution IN ('CONFIRMED_SENT', 'CLOSED_UNDELIVERED')),
  provider_message_id TEXT,
  reason_code TEXT NOT NULL CHECK (reason_code IN (
    'PROVIDER_MESSAGE_VERIFIED', 'NO_MESSAGE_FOUND_AFTER_REVIEW', 'MANUAL_REVIEW_COMPLETE'
  )),
  action_digest TEXT NOT NULL UNIQUE,
  requested_by_account_id TEXT NOT NULL,
  status TEXT NOT NULL CHECK (status IN ('PENDING', 'EXECUTED', 'REJECTED', 'EXPIRED')),
  created_at INTEGER NOT NULL CHECK (created_at > 0),
  expires_at INTEGER NOT NULL CHECK (expires_at > created_at),
  decided_by_account_id TEXT,
  decided_at INTEGER,
  executed_at INTEGER,
  CHECK (
    (resolution = 'CONFIRMED_SENT' AND provider_message_id IS NOT NULL
      AND length(provider_message_id) BETWEEN 17 AND 20
      AND provider_message_id NOT GLOB '*[^0-9]*')
    OR
    (resolution = 'CLOSED_UNDELIVERED' AND provider_message_id IS NULL)
  ),
  CHECK (
    (status = 'PENDING' AND decided_by_account_id IS NULL
      AND decided_at IS NULL AND executed_at IS NULL)
    OR
    (status = 'EXECUTED' AND decided_by_account_id IS NOT NULL
      AND decided_by_account_id <> requested_by_account_id
      AND decided_at IS NOT NULL AND executed_at IS NOT NULL)
    OR
    (status = 'REJECTED' AND decided_by_account_id IS NOT NULL
      AND decided_by_account_id <> requested_by_account_id
      AND decided_at IS NOT NULL AND executed_at IS NULL)
    OR
    (status = 'EXPIRED' AND decided_by_account_id IS NULL
      AND decided_at IS NULL AND executed_at IS NULL)
  )
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_security_delivery_one_pending_proposal
  ON security_delivery_review_proposals(outbox_id) WHERE status = 'PENDING';

CREATE INDEX IF NOT EXISTS idx_security_delivery_proposals_expiry
  ON security_delivery_review_proposals(status, expires_at);

CREATE TABLE IF NOT EXISTS security_delivery_review_resolutions (
  id TEXT PRIMARY KEY NOT NULL,
  proposal_id TEXT NOT NULL UNIQUE,
  outbox_id TEXT NOT NULL UNIQUE,
  resolution TEXT NOT NULL CHECK (resolution IN ('CONFIRMED_SENT', 'CLOSED_UNDELIVERED')),
  provider_message_id TEXT,
  reason_code TEXT NOT NULL,
  action_digest TEXT NOT NULL UNIQUE,
  requested_by_account_id TEXT NOT NULL,
  approved_by_account_id TEXT NOT NULL,
  requested_at INTEGER NOT NULL,
  approved_at INTEGER NOT NULL,
  recorded_at INTEGER NOT NULL,
  CHECK (approved_by_account_id <> requested_by_account_id),
  CHECK (
    (resolution = 'CONFIRMED_SENT' AND provider_message_id IS NOT NULL
      AND length(provider_message_id) BETWEEN 17 AND 20
      AND provider_message_id NOT GLOB '*[^0-9]*')
    OR
    (resolution = 'CLOSED_UNDELIVERED' AND provider_message_id IS NULL)
  )
);

CREATE INDEX IF NOT EXISTS idx_security_delivery_resolutions_recorded
  ON security_delivery_review_resolutions(recorded_at);

CREATE TRIGGER IF NOT EXISTS trg_security_delivery_proposal_identity_immutable
BEFORE UPDATE ON security_delivery_review_proposals
WHEN NEW.id <> OLD.id
  OR NEW.outbox_id <> OLD.outbox_id
  OR NEW.resolution <> OLD.resolution
  OR NEW.provider_message_id IS NOT OLD.provider_message_id
  OR NEW.reason_code <> OLD.reason_code
  OR NEW.action_digest <> OLD.action_digest
  OR NEW.requested_by_account_id <> OLD.requested_by_account_id
  OR NEW.created_at <> OLD.created_at
  OR NEW.expires_at <> OLD.expires_at
BEGIN
  SELECT RAISE(ABORT, 'security_delivery_proposal_identity_immutable');
END;

CREATE TRIGGER IF NOT EXISTS trg_security_delivery_proposal_transition
BEFORE UPDATE OF status ON security_delivery_review_proposals
WHEN NOT (
  (OLD.status = 'PENDING' AND NEW.status IN ('EXECUTED', 'REJECTED', 'EXPIRED'))
  OR NEW.status = OLD.status
)
BEGIN
  SELECT RAISE(ABORT, 'security_delivery_proposal_invalid_transition');
END;

CREATE TRIGGER IF NOT EXISTS trg_security_delivery_proposal_terminal
BEFORE UPDATE ON security_delivery_review_proposals
WHEN OLD.status IN ('EXECUTED', 'REJECTED', 'EXPIRED')
BEGIN
  SELECT RAISE(ABORT, 'security_delivery_proposal_terminal');
END;

CREATE TRIGGER IF NOT EXISTS trg_security_delivery_resolution_no_update
BEFORE UPDATE ON security_delivery_review_resolutions
BEGIN
  SELECT RAISE(ABORT, 'security_delivery_resolution_append_only');
END;

CREATE TRIGGER IF NOT EXISTS trg_security_delivery_resolution_no_delete
BEFORE DELETE ON security_delivery_review_resolutions
BEGIN
  SELECT RAISE(ABORT, 'security_delivery_resolution_append_only');
END;

CREATE TRIGGER IF NOT EXISTS trg_security_delivery_proposal_no_delete
BEFORE DELETE ON security_delivery_review_proposals
BEGIN
  SELECT RAISE(ABORT, 'security_delivery_proposal_append_only');
END;
