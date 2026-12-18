-- Use the actual transition time for derived revocation timestamps.
-- The relationship's activated_at is historical and must never be reused as
-- the revocation time when callers omit an explicit transition timestamp.
DROP TRIGGER IF EXISTS trg_guest_relationship_termination_cascades;

CREATE TRIGGER trg_guest_relationship_termination_cascades
AFTER UPDATE OF status ON guest_relationships
WHEN NEW.status IN ('SUSPENDED', 'REVOKED') AND OLD.status = 'ACTIVE'
BEGIN
  UPDATE lease_issuance_records
     SET revoked_at = unixepoch(),
         revocation_reason = 'GUEST_RELATIONSHIP_ENDED'
   WHERE account_id = NEW.guest_account_id
     AND membership_type = 'GUEST'
     AND revoked_at IS NULL;

  UPDATE memberships
     SET status = CASE WHEN NEW.status = 'REVOKED' THEN 'REVOKED' ELSE 'SUSPENDED' END,
         updated_at = unixepoch()
   WHERE account_id = NEW.guest_account_id
     AND plan = 'GUEST'
     AND status = 'ACTIVE';
END;
