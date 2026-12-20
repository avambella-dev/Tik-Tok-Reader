-- A completed registration must have every linked device/session record.
-- D1 batches do not roll back merely because a conditional statement changed zero rows.
-- This trigger turns an incomplete finalization into a SQL error so the whole batch rolls back.
CREATE TRIGGER trg_device_registration_completed_requires_full_state
BEFORE UPDATE OF status ON device_registration_requests
WHEN OLD.status = 'PROCESSING' AND NEW.status = 'COMPLETED'
BEGIN
  SELECT CASE WHEN NEW.device_id IS NULL OR NEW.family_id IS NULL OR NEW.response_ciphertext IS NULL
    THEN RAISE(ABORT, 'device registration response is incomplete') END;

  SELECT CASE WHEN NOT EXISTS (
    SELECT 1
      FROM devices d
      JOIN device_key_history k
        ON k.device_id = d.id
       AND k.key_thumbprint = d.key_thumbprint
       AND k.status = 'ACTIVE'
     WHERE d.id = NEW.device_id
       AND d.account_id = NEW.account_id
       AND d.status = 'ACTIVE'
       AND d.revoked_at IS NULL
  ) THEN RAISE(ABORT, 'device registration device or key missing') END;

  SELECT CASE WHEN NOT EXISTS (
    SELECT 1
      FROM session_families f
     WHERE f.id = NEW.family_id
       AND f.account_id = NEW.account_id
       AND f.device_id = NEW.device_id
       AND f.revoked_at IS NULL
  ) THEN RAISE(ABORT, 'device registration session family missing') END;

  SELECT CASE WHEN NOT EXISTS (
    SELECT 1
      FROM auth_sessions s
     WHERE s.account_id = NEW.account_id
       AND s.device_id = NEW.device_id
       AND s.family_id = NEW.family_id
       AND s.revoked_at IS NULL
  ) THEN RAISE(ABORT, 'device registration auth session missing') END;

  SELECT CASE WHEN NOT EXISTS (
    SELECT 1
      FROM device_challenges c
      JOIN native_bootstrap_credentials b
        ON b.id = c.bootstrap_credential_id
       AND b.account_id = c.account_id
     WHERE c.id = NEW.challenge_id
       AND c.account_id = NEW.account_id
       AND c.purpose = 'REGISTER'
       AND c.consumed_at IS NOT NULL
       AND b.consumed_at IS NOT NULL
  ) THEN RAISE(ABORT, 'device registration challenge or bootstrap not consumed') END;
END;
