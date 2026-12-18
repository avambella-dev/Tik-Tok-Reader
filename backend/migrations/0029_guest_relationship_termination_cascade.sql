-- Ending a guest relationship must also terminate the derived membership
-- and revoke outstanding guest leases, regardless of which service initiated it.
CREATE TRIGGER IF NOT EXISTS trg_guest_relationship_termination_cascades
AFTER UPDATE OF status ON guest_relationships
WHEN NEW.status IN ('SUSPENDED', 'REVOKED') AND OLD.status = 'ACTIVE'
BEGIN
  UPDATE lease_issuance_records
     SET revoked_at = COALESCE(NEW.revoked_at, NEW.suspended_at, NEW.activated_at),
         revocation_reason = 'GUEST_RELATIONSHIP_ENDED'
   WHERE account_id = NEW.guest_account_id
     AND membership_type = 'GUEST'
     AND revoked_at IS NULL;

  UPDATE memberships
     SET status = CASE WHEN NEW.status = 'REVOKED' THEN 'REVOKED' ELSE 'SUSPENDED' END,
         updated_at = COALESCE(NEW.revoked_at, NEW.suspended_at, NEW.activated_at)
   WHERE account_id = NEW.guest_account_id
     AND plan = 'GUEST'
     AND status = 'ACTIVE';
END;
