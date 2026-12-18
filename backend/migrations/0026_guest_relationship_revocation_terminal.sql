-- Revocation is terminal: a guest removed after host entitlement loss must
-- accept a fresh invitation if the host later regains FULL.
CREATE TRIGGER IF NOT EXISTS trg_guest_relationship_revocation_terminal
BEFORE UPDATE OF status ON guest_relationships
WHEN OLD.status = 'REVOKED' AND NEW.status <> 'REVOKED'
BEGIN
  SELECT RAISE(ABORT, 'revoked guest relationship is terminal');
END;
