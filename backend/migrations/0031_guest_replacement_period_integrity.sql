-- Bind the guest replacement counter to the host's verified FULL grant period.
-- Counter identity and period boundaries are immutable; usage can only advance
-- one accepted replacement at a time and can never be reset or decremented.
CREATE TRIGGER IF NOT EXISTS trg_guest_replacement_period_insert_authorized
BEFORE INSERT ON guest_replacement_periods
BEGIN
  SELECT CASE WHEN NEW.replacements_used <> 0
    THEN RAISE(ABORT, 'guest replacement period must start at zero') END;
  SELECT CASE WHEN NOT EXISTS (
    SELECT 1
      FROM accounts a
      JOIN memberships m ON m.account_id = a.id
     WHERE a.id = NEW.principal_account_id
       AND a.status = 'ACTIVE'
       AND m.plan = 'FULL'
       AND m.status = 'ACTIVE'
       AND m.provider_period_id = NEW.provider_period_id
       AND m.valid_from <= NEW.period_started_at
       AND (m.valid_until IS NULL OR
            NEW.period_ends_at IS NULL OR
            NEW.period_ends_at <= m.valid_until)
  ) THEN RAISE(ABORT, 'guest replacement period is not bound to active FULL grant') END;
END;

CREATE TRIGGER IF NOT EXISTS trg_guest_replacement_period_update_integrity
BEFORE UPDATE ON guest_replacement_periods
WHEN NEW.id IS NOT OLD.id
  OR NEW.principal_account_id IS NOT OLD.principal_account_id
  OR NEW.provider_period_id IS NOT OLD.provider_period_id
  OR NEW.period_started_at IS NOT OLD.period_started_at
  OR NEW.period_ends_at IS NOT OLD.period_ends_at
  OR NEW.replacements_used <> OLD.replacements_used + 1
  OR NEW.replacements_used > 4
  OR NEW.updated_at < OLD.updated_at
BEGIN
  SELECT RAISE(ABORT, 'guest replacement counter transition invalid');
END;
