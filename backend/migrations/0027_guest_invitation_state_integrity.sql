-- Preserve invitation identity and make its state machine one-way.
-- Only the intended invitee may be bound when a pending TTR-ID invitation is accepted.
CREATE TRIGGER IF NOT EXISTS trg_guest_invitation_identity_immutable
BEFORE UPDATE OF principal_account_id, invitee_account_id, invitee_ttr_id,
                 token_hash, created_at, expires_at ON invitations
WHEN NEW.principal_account_id IS NOT OLD.principal_account_id
  OR NEW.invitee_ttr_id IS NOT OLD.invitee_ttr_id
  OR NEW.token_hash IS NOT OLD.token_hash
  OR NEW.created_at IS NOT OLD.created_at
  OR NEW.expires_at IS NOT OLD.expires_at
  OR (
    NEW.invitee_account_id IS NOT OLD.invitee_account_id
    AND NOT (
      OLD.invitee_account_id IS NULL
      AND NEW.invitee_account_id IS NOT NULL
      AND OLD.status = 'PENDING'
      AND NEW.status = 'ACCEPTED'
      AND EXISTS (
        SELECT 1 FROM accounts a
        WHERE a.id = NEW.invitee_account_id
          AND a.ttr_id = OLD.invitee_ttr_id
          AND a.status = 'ACTIVE'
          AND a.id <> OLD.principal_account_id
      )
    )
  )
BEGIN
  SELECT RAISE(ABORT, 'guest invitation identity is immutable');
END;

CREATE TRIGGER IF NOT EXISTS trg_guest_invitation_status_transition
BEFORE UPDATE OF status ON invitations
WHEN NEW.status IS NOT OLD.status
BEGIN
  SELECT CASE WHEN OLD.status <> 'PENDING'
    THEN RAISE(ABORT, 'guest invitation terminal status is immutable') END;
  SELECT CASE WHEN NEW.status NOT IN ('ACCEPTED','REJECTED','EXPIRED','CANCELLED','REVOKED')
    THEN RAISE(ABORT, 'invalid guest invitation status transition') END;
  SELECT CASE WHEN NEW.responded_at IS NULL
      OR NEW.responded_at < OLD.created_at
    THEN RAISE(ABORT, 'guest invitation terminal transition requires response time') END;
END;

CREATE TRIGGER IF NOT EXISTS trg_guest_invitation_response_immutable
BEFORE UPDATE OF responded_at ON invitations
WHEN NEW.responded_at IS NOT OLD.responded_at
 AND NOT (
   OLD.status = 'PENDING'
   AND NEW.status IN ('ACCEPTED','REJECTED','EXPIRED','CANCELLED','REVOKED')
   AND OLD.responded_at IS NULL
   AND NEW.responded_at IS NOT NULL
 )
BEGIN
  SELECT RAISE(ABORT, 'guest invitation response time is immutable');
END;
