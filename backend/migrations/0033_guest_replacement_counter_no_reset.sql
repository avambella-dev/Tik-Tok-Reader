-- Prevent resetting a live provider-period replacement allowance by
-- deleting and recreating its counter row. Account deletion remains possible
-- because the parent account is no longer ACTIVE during its cascade.
CREATE TRIGGER IF NOT EXISTS trg_guest_replacement_period_no_delete
BEFORE DELETE ON guest_replacement_periods
WHEN EXISTS (
  SELECT 1 FROM accounts
   WHERE id = OLD.principal_account_id
     AND status = 'ACTIVE'
)
BEGIN
  SELECT RAISE(ABORT, 'active guest replacement period is immutable');
END;
