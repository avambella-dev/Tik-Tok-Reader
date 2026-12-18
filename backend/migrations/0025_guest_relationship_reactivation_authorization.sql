-- Re-activation must revalidate the original invitation and current host entitlement.
-- A suspended relationship must not become active again after its host loses FULL.
CREATE TRIGGER IF NOT EXISTS trg_guest_relationship_reactivation_authorized
BEFORE UPDATE OF principal_account_id, guest_account_id, status, activated_at ON guest_relationships
WHEN NEW.status = 'ACTIVE'
BEGIN
  SELECT CASE WHEN NEW.invitation_id IS NULL
    THEN RAISE(ABORT, 'guest relationship requires invitation provenance') END;
  SELECT CASE WHEN NOT EXISTS (
    SELECT 1
      FROM invitations i
      JOIN accounts h ON h.id = NEW.principal_account_id
      JOIN accounts g ON g.id = NEW.guest_account_id
      JOIN memberships m ON m.account_id = h.id
     WHERE i.id = NEW.invitation_id
       AND i.principal_account_id = NEW.principal_account_id
       AND i.status = 'ACCEPTED'
       AND i.responded_at <= NEW.activated_at
       AND h.status = 'ACTIVE'
       AND g.status = 'ACTIVE'
       AND g.id <> h.id
       AND (
         i.invitee_account_id = NEW.guest_account_id
         OR (i.invitee_account_id IS NULL AND i.invitee_ttr_id = g.ttr_id)
       )
       AND m.plan = 'FULL'
       AND m.status = 'ACTIVE'
       AND m.valid_from <= NEW.activated_at
       AND (m.valid_until IS NULL OR m.valid_until > NEW.activated_at)
  ) THEN RAISE(ABORT, 'guest relationship reactivation requires accepted invitation and active FULL host') END;
END;
