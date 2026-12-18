-- Enforce the one-pending-invitation rule with an explicit lifecycle guard.
-- The partial unique index remains the concurrency-safe backstop; this trigger
-- provides a clear database-level rejection for every insertion path.
CREATE TRIGGER IF NOT EXISTS trg_guest_invitation_single_pending
BEFORE INSERT ON invitations
WHEN NEW.status = 'PENDING'
BEGIN
  SELECT CASE WHEN EXISTS (
    SELECT 1
      FROM invitations i
     WHERE i.principal_account_id = NEW.principal_account_id
       AND i.status = 'PENDING'
  ) THEN RAISE(ABORT, 'principal already has a pending guest invitation') END;
END;
