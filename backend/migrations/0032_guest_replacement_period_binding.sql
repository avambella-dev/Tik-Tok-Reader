-- Tighten the replacement-period binding to the exact membership interval
-- and require that the FULL grant is still active at insertion time.
DROP TRIGGER IF EXISTS trg_guest_replacement_period_insert_authorized;
CREATE TRIGGER trg_guest_replacement_period_insert_authorized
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
       AND m.valid_from = NEW.period_started_at
       AND m.valid_until IS NEW.period_ends_at
       AND m.valid_from <= unixepoch()
       AND (m.valid_until IS NULL OR m.valid_until > unixepoch())
  ) THEN RAISE(ABORT, 'guest replacement period is not bound to active FULL grant') END;
END;
