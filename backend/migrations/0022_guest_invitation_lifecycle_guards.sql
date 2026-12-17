-- Enforce the guest invitation lifecycle at the database boundary.
-- New guest relationships must carry accepted invitation provenance; a caller
-- cannot bypass the invite flow by inserting an unbound relationship.

CREATE TRIGGER IF NOT EXISTS trg_guest_invitation_insert_authorized
BEFORE INSERT ON invitations
BEGIN
  SELECT CASE WHEN NEW.status <> 'PENDING'
    THEN RAISE(ABORT, 'new guest invitation must start pending') END;
  SELECT CASE WHEN NEW.expires_at <= NEW.created_at
      OR NEW.expires_at > NEW.created_at + 86400
    THEN RAISE(ABORT, 'guest invitation expiry outside policy') END;
  SELECT CASE WHEN NEW.invitee_account_id = NEW.principal_account_id
      OR (NEW.invitee_account_id IS NULL AND NEW.invitee_ttr_id = (
        SELECT ttr_id FROM accounts WHERE id = NEW.principal_account_id
      ))
    THEN RAISE(ABORT, 'guest invitation cannot target its host') END;
  SELECT CASE WHEN NOT EXISTS (
    SELECT 1 FROM accounts a
    JOIN memberships m ON m.account_id = a.id
    WHERE a.id = NEW.principal_account_id
      AND a.status = 'ACTIVE'
      AND m.provider = 'DISCORD'
      AND m.plan = 'FULL'
      AND m.status = 'ACTIVE'
      AND m.valid_from <= NEW.created_at
      AND (m.valid_until IS NULL OR m.valid_until > NEW.created_at)
  ) THEN RAISE(ABORT, 'guest invitation requires active FULL host') END;
END;

CREATE TRIGGER IF NOT EXISTS trg_guest_invitation_accept_authorized
BEFORE UPDATE OF status ON invitations
WHEN OLD.status = 'PENDING' AND NEW.status = 'ACCEPTED'
BEGIN
  SELECT CASE WHEN NEW.responded_at IS NULL
      OR NEW.responded_at < OLD.created_at
      OR NEW.responded_at > OLD.expires_at
    THEN RAISE(ABORT, 'guest invitation is expired or response time invalid') END;
  SELECT CASE WHEN NOT EXISTS (
    SELECT 1 FROM accounts h
    JOIN memberships m ON m.account_id = h.id
    WHERE h.id = NEW.principal_account_id
      AND h.status = 'ACTIVE'
      AND m.provider = 'DISCORD'
      AND m.plan = 'FULL'
      AND m.status = 'ACTIVE'
      AND m.valid_from <= NEW.responded_at
      AND (m.valid_until IS NULL OR m.valid_until > NEW.responded_at)
  ) THEN RAISE(ABORT, 'guest invitation host is not FULL at acceptance') END;
  SELECT CASE WHEN NEW.invitee_account_id IS NOT NULL AND NOT EXISTS (
    SELECT 1 FROM accounts g
    WHERE g.id = NEW.invitee_account_id
      AND g.status = 'ACTIVE'
      AND g.id <> NEW.principal_account_id
  ) THEN RAISE(ABORT, 'guest invitation target account is unavailable') END;
  SELECT CASE WHEN NEW.invitee_account_id IS NULL AND NOT EXISTS (
    SELECT 1 FROM accounts g
    WHERE g.ttr_id = NEW.invitee_ttr_id
      AND g.status = 'ACTIVE'
      AND g.id <> NEW.principal_account_id
  ) THEN RAISE(ABORT, 'guest invitation target account is unavailable') END;
END;

DROP TRIGGER IF EXISTS trg_guest_relationship_invitation_insert;
CREATE TRIGGER trg_guest_relationship_invitation_insert
BEFORE INSERT ON guest_relationships
BEGIN
  SELECT CASE WHEN NEW.invitation_id IS NULL
    THEN RAISE(ABORT, 'guest relationship requires invitation provenance') END;
  SELECT CASE WHEN NEW.status <> 'ACTIVE'
    THEN RAISE(ABORT, 'new guest relationship must start active') END;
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
       AND m.provider = 'DISCORD'
       AND m.plan = 'FULL'
       AND m.status = 'ACTIVE'
       AND m.valid_from <= NEW.activated_at
       AND (m.valid_until IS NULL OR m.valid_until > NEW.activated_at)
  ) THEN RAISE(ABORT, 'guest relationship invitation or host membership invalid') END;
END;

CREATE TRIGGER IF NOT EXISTS trg_guest_membership_insert_authorized
BEFORE INSERT ON memberships
WHEN NEW.plan = 'GUEST' AND NEW.status = 'ACTIVE'
BEGIN
  SELECT CASE WHEN NOT EXISTS (
    SELECT 1
      FROM guest_relationships g
      JOIN accounts h ON h.id = g.principal_account_id
      JOIN memberships hm ON hm.account_id = h.id
     WHERE g.guest_account_id = NEW.account_id
       AND g.status = 'ACTIVE'
       AND h.status = 'ACTIVE'
       AND hm.provider = 'DISCORD'
       AND hm.plan = 'FULL'
       AND hm.status = 'ACTIVE'
       AND hm.valid_from <= NEW.valid_from
       AND (hm.valid_until IS NULL OR hm.valid_until > NEW.valid_from)
  ) THEN RAISE(ABORT, 'active GUEST membership requires active FULL host relationship') END;
END;

CREATE TRIGGER IF NOT EXISTS trg_guest_membership_update_authorized
BEFORE UPDATE OF plan, status, valid_from, account_id ON memberships
WHEN NEW.plan = 'GUEST' AND NEW.status = 'ACTIVE'
BEGIN
  SELECT CASE WHEN NOT EXISTS (
    SELECT 1
      FROM guest_relationships g
      JOIN accounts h ON h.id = g.principal_account_id
      JOIN memberships hm ON hm.account_id = h.id
     WHERE g.guest_account_id = NEW.account_id
       AND g.status = 'ACTIVE'
       AND h.status = 'ACTIVE'
       AND hm.provider = 'DISCORD'
       AND hm.plan = 'FULL'
       AND hm.status = 'ACTIVE'
       AND hm.valid_from <= NEW.valid_from
       AND (hm.valid_until IS NULL OR hm.valid_until > NEW.valid_from)
  ) THEN RAISE(ABORT, 'active GUEST membership requires active FULL host relationship') END;
END;
