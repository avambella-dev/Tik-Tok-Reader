-- A guest replacement must consume its provider-period allowance before
-- the new relationship can be inserted. This closes the zero-row D1 batch
-- case where a guarded counter update could otherwise be skipped while later
-- statements still commit.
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
       AND m.plan = 'FULL'
       AND m.status = 'ACTIVE'
       AND m.valid_from <= NEW.activated_at
       AND (m.valid_until IS NULL OR m.valid_until > NEW.activated_at)
  ) THEN RAISE(ABORT, 'guest relationship invitation or host membership invalid') END;

  SELECT CASE WHEN EXISTS (
    SELECT 1
      FROM guest_relationships prior
      JOIN memberships m ON m.account_id = NEW.principal_account_id
     WHERE prior.principal_account_id = NEW.principal_account_id
       AND prior.activated_at >= m.valid_from
       AND (m.valid_until IS NULL OR prior.activated_at < m.valid_until)
       AND m.plan = 'FULL'
       AND m.status = 'ACTIVE'
       AND m.valid_from <= NEW.activated_at
       AND (m.valid_until IS NULL OR m.valid_until > NEW.activated_at)
  ) AND NOT EXISTS (
    SELECT 1
      FROM memberships m
      JOIN guest_replacement_periods rp
        ON rp.principal_account_id = m.account_id
       AND rp.provider_period_id = m.provider_period_id
     WHERE m.account_id = NEW.principal_account_id
       AND m.plan = 'FULL'
       AND m.status = 'ACTIVE'
       AND m.valid_from <= NEW.activated_at
       AND (m.valid_until IS NULL OR m.valid_until > NEW.activated_at)
       AND rp.replacements_used >= (
         SELECT COUNT(*)
           FROM guest_relationships prior
          WHERE prior.principal_account_id = NEW.principal_account_id
            AND prior.activated_at >= m.valid_from
            AND (m.valid_until IS NULL OR prior.activated_at < m.valid_until)
       )
  ) THEN RAISE(ABORT, 'guest replacement counter must advance before relationship activation') END;
END;
