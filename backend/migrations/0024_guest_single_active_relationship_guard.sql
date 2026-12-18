-- Replace the legacy two-guest allowance with the current single-guest policy.
-- Keep the old migrations immutable; this migration tightens both insert and
-- update paths at the database boundary.
DROP TRIGGER IF EXISTS trg_guest_max_two_active_insert;
DROP TRIGGER IF EXISTS trg_guest_max_two_active_update;

CREATE TRIGGER trg_guest_max_one_active_insert
BEFORE INSERT ON guest_relationships
WHEN NEW.status = 'ACTIVE'
 AND (SELECT COUNT(*) FROM guest_relationships
      WHERE principal_account_id = NEW.principal_account_id
        AND status = 'ACTIVE') >= 1
BEGIN
  SELECT RAISE(ABORT, 'principal_already_has_active_guest');
END;

CREATE TRIGGER trg_guest_max_one_active_update
BEFORE UPDATE OF principal_account_id, status ON guest_relationships
WHEN NEW.status = 'ACTIVE'
 AND (SELECT COUNT(*) FROM guest_relationships
      WHERE principal_account_id = NEW.principal_account_id
        AND status = 'ACTIVE'
        AND id <> OLD.id) >= 1
BEGIN
  SELECT RAISE(ABORT, 'principal_already_has_active_guest');
END;

-- The legacy two-pending triggers are superseded by the one-pending policy.
DROP TRIGGER IF EXISTS trg_invite_max_two_pending_insert;
DROP TRIGGER IF EXISTS trg_invite_max_two_pending_update;

CREATE TRIGGER trg_guest_invitation_single_pending_update
BEFORE UPDATE OF principal_account_id, status ON invitations
WHEN NEW.status = 'PENDING'
BEGIN
  SELECT CASE WHEN EXISTS (
    SELECT 1
      FROM invitations i
     WHERE i.principal_account_id = NEW.principal_account_id
       AND i.status = 'PENDING'
       AND i.id <> OLD.id
  ) THEN RAISE(ABORT, 'principal_already_has_pending_guest_invitation') END;
END;
