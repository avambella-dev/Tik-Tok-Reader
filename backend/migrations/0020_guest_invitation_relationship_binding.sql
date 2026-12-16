-- Bind every newly activated guest relationship to the invitation that authorized it.
-- Existing relationships remain readable with invitation_id = NULL for compatibility.
ALTER TABLE guest_relationships
  ADD COLUMN invitation_id TEXT REFERENCES invitations(id) ON DELETE SET NULL;

CREATE UNIQUE INDEX IF NOT EXISTS idx_guest_relationship_invitation
  ON guest_relationships(invitation_id)
  WHERE invitation_id IS NOT NULL;

CREATE TRIGGER IF NOT EXISTS trg_guest_relationship_invitation_insert
BEFORE INSERT ON guest_relationships
WHEN NEW.invitation_id IS NOT NULL
BEGIN
  SELECT CASE WHEN NOT EXISTS (
    SELECT 1
      FROM invitations i
      JOIN accounts g ON g.id = NEW.guest_account_id
     WHERE i.id = NEW.invitation_id
       AND i.principal_account_id = NEW.principal_account_id
       AND i.status = 'ACCEPTED'
       AND (
         i.invitee_account_id = NEW.guest_account_id
         OR (i.invitee_account_id IS NULL AND i.invitee_ttr_id = g.ttr_id)
       )
  ) THEN RAISE(ABORT, 'guest relationship invitation mismatch') END;
END;

CREATE TRIGGER IF NOT EXISTS trg_guest_relationship_invitation_immutable
BEFORE UPDATE OF invitation_id ON guest_relationships
WHEN OLD.invitation_id IS NOT NEW.invitation_id
BEGIN
  SELECT RAISE(ABORT, 'guest relationship invitation is immutable');
END;
