-- Permit the FK's ON DELETE SET NULL action only after the source invitation
-- has actually been deleted. A caller cannot detach or replace live provenance.
DROP TRIGGER IF EXISTS trg_guest_relationship_invitation_immutable;

CREATE TRIGGER trg_guest_relationship_invitation_immutable
BEFORE UPDATE OF invitation_id ON guest_relationships
WHEN OLD.invitation_id IS NOT NEW.invitation_id
 AND (
   NEW.invitation_id IS NOT NULL
   OR EXISTS (SELECT 1 FROM invitations WHERE id = OLD.invitation_id)
 )
BEGIN
  SELECT RAISE(ABORT, 'guest relationship invitation is immutable');
END;
