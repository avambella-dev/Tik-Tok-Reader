-- Membership lease issuance integrity and initial canonical policy.
-- This migration is additive and is not applied to remote D1 automatically.

ALTER TABLE lease_issuance_records
  ADD COLUMN environment TEXT NOT NULL DEFAULT 'staging'
    CHECK (environment IN ('staging', 'production'));
ALTER TABLE lease_issuance_records
  ADD COLUMN session_id TEXT REFERENCES auth_sessions(id) ON DELETE CASCADE;
ALTER TABLE lease_issuance_records
  ADD COLUMN membership_id TEXT REFERENCES memberships(id) ON DELETE SET NULL;
ALTER TABLE lease_issuance_records
  ADD COLUMN membership_type TEXT NOT NULL DEFAULT 'FREE'
    CHECK (membership_type IN ('FREE', 'FULL', 'GUEST', 'CUSTOM'));
ALTER TABLE lease_issuance_records
  ADD COLUMN device_key_thumbprint TEXT NOT NULL DEFAULT '';
ALTER TABLE lease_issuance_records
  ADD COLUMN revocation_reason TEXT;

CREATE INDEX IF NOT EXISTS idx_lease_session_active
  ON lease_issuance_records(session_id, revoked_at, expires_at);
CREATE INDEX IF NOT EXISTS idx_lease_membership_active
  ON lease_issuance_records(membership_id, revoked_at, expires_at);
CREATE INDEX IF NOT EXISTS idx_lease_device_active
  ON lease_issuance_records(device_id, revoked_at, expires_at);

CREATE UNIQUE INDEX IF NOT EXISTS idx_one_active_membership_policy_version
  ON membership_policy_versions(status)
  WHERE status = 'ACTIVE';

CREATE UNIQUE INDEX IF NOT EXISTS idx_one_active_signing_key_per_environment
  ON signing_key_registry(environment)
  WHERE status = 'ACTIVE';

INSERT OR IGNORE INTO membership_policy_versions
  (policy_version, policy_digest, status, created_at, activated_at, retired_at)
VALUES
  (1, '_b9H68pVqQq5C83Y0NYlpv-vkfOqBI4ep9-goGja8U8', 'ACTIVE', 0, 0, NULL);

CREATE TRIGGER IF NOT EXISTS trg_membership_policy_immutable_fields
BEFORE UPDATE OF policy_version, policy_digest, created_at ON membership_policy_versions
BEGIN
  SELECT RAISE(ABORT, 'membership_policy_immutable');
END;

CREATE TRIGGER IF NOT EXISTS trg_membership_policy_status_transition
BEFORE UPDATE OF status ON membership_policy_versions
WHEN NOT (
  OLD.status = NEW.status OR
  (OLD.status = 'ACTIVE' AND NEW.status = 'RETIRED')
)
BEGIN
  SELECT RAISE(ABORT, 'invalid_membership_policy_transition');
END;

CREATE TRIGGER IF NOT EXISTS trg_membership_policy_no_delete
BEFORE DELETE ON membership_policy_versions
BEGIN
  SELECT RAISE(ABORT, 'membership_policy_immutable');
END;

CREATE TRIGGER IF NOT EXISTS trg_signing_key_immutable_fields
BEFORE UPDATE OF kid, environment, algorithm, public_jwk, valid_from,
                 valid_until, root_signature, created_at ON signing_key_registry
BEGIN
  SELECT RAISE(ABORT, 'signing_key_immutable');
END;

CREATE TRIGGER IF NOT EXISTS trg_signing_key_status_transition
BEFORE UPDATE OF status ON signing_key_registry
WHEN NOT (
  OLD.status = NEW.status OR
  (OLD.status = 'ACTIVE' AND NEW.status IN ('RETIRING', 'REVOKED')) OR
  (OLD.status = 'RETIRING' AND NEW.status = 'REVOKED')
)
BEGIN
  SELECT RAISE(ABORT, 'invalid_signing_key_transition');
END;

CREATE TRIGGER IF NOT EXISTS trg_signing_key_no_delete
BEFORE DELETE ON signing_key_registry
BEGIN
  SELECT RAISE(ABORT, 'signing_key_immutable');
END;

CREATE TRIGGER IF NOT EXISTS trg_membership_permission_insert_active_version
BEFORE INSERT ON membership_permissions
WHEN NOT EXISTS (
  SELECT 1 FROM membership_policy_versions p
   WHERE p.policy_version = NEW.policy_version AND p.status = 'ACTIVE'
)
BEGIN
  SELECT RAISE(ABORT, 'membership_permission_policy_version_inactive');
END;

CREATE TRIGGER IF NOT EXISTS trg_membership_permission_update_new_version
BEFORE UPDATE ON membership_permissions
WHEN NEW.policy_version <= OLD.policy_version OR NOT EXISTS (
  SELECT 1 FROM membership_policy_versions p
   WHERE p.policy_version = NEW.policy_version AND p.status = 'ACTIVE'
)
BEGIN
  SELECT RAISE(ABORT, 'membership_permission_requires_new_policy_version');
END;

CREATE TRIGGER IF NOT EXISTS trg_membership_permission_no_delete
BEFORE DELETE ON membership_permissions
BEGIN
  SELECT RAISE(ABORT, 'membership_permission_history_immutable');
END;

CREATE TRIGGER IF NOT EXISTS trg_lease_issuance_integrity
BEFORE INSERT ON lease_issuance_records
WHEN
  NEW.session_id IS NULL OR length(NEW.device_key_thumbprint) <> 43 OR
  NOT EXISTS (
    SELECT 1 FROM accounts a
     WHERE a.id = NEW.account_id AND a.status = 'ACTIVE'
  ) OR
  NOT EXISTS (
    SELECT 1 FROM devices d
    JOIN device_key_history k ON k.device_id = d.id
     WHERE d.id = NEW.device_id AND d.account_id = NEW.account_id
       AND d.status = 'ACTIVE' AND d.revoked_at IS NULL
       AND k.status = 'ACTIVE' AND k.key_thumbprint = NEW.device_key_thumbprint
  ) OR
  NOT EXISTS (
    SELECT 1 FROM auth_sessions s
    JOIN session_families f ON f.id = s.family_id
     WHERE s.id = NEW.session_id AND s.account_id = NEW.account_id
       AND s.device_id = NEW.device_id AND s.revoked_at IS NULL
       AND s.access_expires_at > NEW.issued_at
       AND s.absolute_expires_at >= NEW.expires_at
       AND f.revoked_at IS NULL AND f.idle_expires_at > NEW.issued_at
       AND f.absolute_expires_at >= NEW.expires_at
       AND f.idle_expires_at >= NEW.expires_at
  ) OR
  NOT EXISTS (
    SELECT 1 FROM membership_policy_versions p
     WHERE p.policy_version = NEW.policy_version AND p.status = 'ACTIVE'
  ) OR
  NOT EXISTS (
    SELECT 1 FROM signing_key_registry k
     WHERE k.kid = NEW.signing_key_id AND k.environment = NEW.environment
       AND k.algorithm = 'ES256' AND k.status = 'ACTIVE' AND k.revoked_at IS NULL
       AND k.valid_from <= NEW.issued_at
       AND (k.valid_until IS NULL OR k.valid_until >= NEW.expires_at)
  ) OR
  NOT EXISTS (
    SELECT 1 FROM memberships m
     WHERE m.id = NEW.membership_id AND m.account_id = NEW.account_id
       AND m.plan = NEW.membership_type AND m.status = 'ACTIVE'
       AND m.valid_from <= NEW.issued_at
       AND (m.valid_until IS NULL OR m.valid_until >= NEW.expires_at)
  ) OR
  (
    NEW.membership_type = 'GUEST' AND NOT EXISTS (
      SELECT 1
        FROM guest_relationships g
        JOIN accounts host_account ON host_account.id = g.principal_account_id
        JOIN memberships host_membership ON host_membership.account_id = g.principal_account_id
       WHERE g.guest_account_id = NEW.account_id AND g.status = 'ACTIVE'
         AND host_account.status = 'ACTIVE'
         AND host_membership.plan = 'FULL' AND host_membership.status = 'ACTIVE'
         AND host_membership.valid_from <= NEW.issued_at
         AND (host_membership.valid_until IS NULL OR host_membership.valid_until >= NEW.expires_at)
    )
  )
BEGIN
  SELECT RAISE(ABORT, 'lease_issuance_integrity_failed');
END;

CREATE TRIGGER IF NOT EXISTS trg_lease_issuance_immutable
BEFORE UPDATE OF lease_id, account_id, device_id, policy_version, signing_key_id,
                 lease_digest, issued_at, expires_at, environment, session_id,
                 membership_id, membership_type, device_key_thumbprint
ON lease_issuance_records
BEGIN
  SELECT RAISE(ABORT, 'lease_issuance_immutable');
END;

CREATE TRIGGER IF NOT EXISTS trg_lease_issuance_no_delete
BEFORE DELETE ON lease_issuance_records
BEGIN
  SELECT RAISE(ABORT, 'lease_issuance_immutable');
END;
