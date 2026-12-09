-- Expand identity, device, session, recovery and security schema.
-- Additive only: this migration does not deploy itself or mutate any remote D1.
PRAGMA foreign_keys = ON;

-- Device lifecycle and cryptographic key history.
ALTER TABLE devices ADD COLUMN status TEXT NOT NULL DEFAULT 'ACTIVE'
  CHECK (status IN ('PENDING', 'ACTIVE', 'PENDING_RECOVERY', 'SUSPENDED', 'REVOKED'));
UPDATE devices SET status = 'REVOKED' WHERE revoked_at IS NOT NULL;

CREATE INDEX IF NOT EXISTS idx_devices_account_status
  ON devices(account_id, status, last_seen_at);

CREATE TRIGGER IF NOT EXISTS trg_devices_max_two_active_insert
BEFORE INSERT ON devices
WHEN NEW.status = 'ACTIVE'
 AND (SELECT COUNT(*) FROM devices
      WHERE account_id = NEW.account_id AND status = 'ACTIVE') >= 2
BEGIN
  SELECT RAISE(ABORT, 'device_limit_exceeded');
END;

CREATE TRIGGER IF NOT EXISTS trg_devices_max_two_active_update
BEFORE UPDATE OF account_id, status ON devices
WHEN NEW.status = 'ACTIVE'
 AND (SELECT COUNT(*) FROM devices
      WHERE account_id = NEW.account_id
        AND status = 'ACTIVE'
        AND id <> OLD.id) >= 2
BEGIN
  SELECT RAISE(ABORT, 'device_limit_exceeded');
END;

CREATE TABLE IF NOT EXISTS device_key_history (
  id TEXT PRIMARY KEY NOT NULL,
  device_id TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
  key_thumbprint TEXT NOT NULL,
  public_key_jwk TEXT NOT NULL,
  status TEXT NOT NULL
    CHECK (status IN ('PENDING', 'ACTIVE', 'REPLACED', 'REVOKED')),
  created_at INTEGER NOT NULL,
  activated_at INTEGER,
  replaced_at INTEGER,
  revoked_at INTEGER,
  UNIQUE(device_id, key_thumbprint)
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_device_one_active_key
  ON device_key_history(device_id) WHERE status = 'ACTIVE';

CREATE TABLE IF NOT EXISTS device_challenges (
  id TEXT PRIMARY KEY NOT NULL,
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  device_id TEXT REFERENCES devices(id) ON DELETE CASCADE,
  challenge_hash TEXT NOT NULL UNIQUE,
  purpose TEXT NOT NULL
    CHECK (purpose IN ('REGISTER', 'KEY_ROTATION', 'RECOVERY', 'REAUTH')),
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  consumed_at INTEGER,
  CHECK (expires_at > created_at)
);

CREATE INDEX IF NOT EXISTS idx_device_challenges_expiry
  ON device_challenges(expires_at, consumed_at);

-- Session families and refresh-token rotation.
ALTER TABLE auth_sessions ADD COLUMN family_id TEXT;
ALTER TABLE auth_sessions ADD COLUMN generation INTEGER NOT NULL DEFAULT 0
  CHECK (generation >= 0);
ALTER TABLE auth_sessions ADD COLUMN parent_session_id TEXT
  REFERENCES auth_sessions(id);
ALTER TABLE auth_sessions ADD COLUMN consumed_at INTEGER;
ALTER TABLE auth_sessions ADD COLUMN rotation_id TEXT;
ALTER TABLE auth_sessions ADD COLUMN revocation_reason TEXT;
ALTER TABLE auth_sessions ADD COLUMN absolute_expires_at INTEGER;

UPDATE auth_sessions
SET family_id = id,
    absolute_expires_at = created_at + 7776000
WHERE family_id IS NULL;

UPDATE auth_sessions
SET expires_at = absolute_expires_at
WHERE expires_at > absolute_expires_at;

CREATE TABLE IF NOT EXISTS session_families (
  id TEXT PRIMARY KEY NOT NULL,
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  device_id TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
  created_at INTEGER NOT NULL,
  last_activity_at INTEGER NOT NULL,
  idle_expires_at INTEGER NOT NULL,
  absolute_expires_at INTEGER NOT NULL,
  revoked_at INTEGER,
  revocation_reason TEXT,
  CHECK (idle_expires_at <= absolute_expires_at)
);

INSERT OR IGNORE INTO session_families
  (id, account_id, device_id, created_at, last_activity_at,
   idle_expires_at, absolute_expires_at, revoked_at, revocation_reason)
SELECT family_id, account_id, device_id, created_at, last_rotated_at,
       expires_at, absolute_expires_at, revoked_at, revocation_reason
FROM auth_sessions
WHERE family_id IS NOT NULL;

CREATE UNIQUE INDEX IF NOT EXISTS idx_sessions_family_generation
  ON auth_sessions(family_id, generation);

CREATE INDEX IF NOT EXISTS idx_session_families_account_active
  ON session_families(account_id, revoked_at, idle_expires_at, absolute_expires_at);

CREATE TABLE IF NOT EXISTS refresh_rotation_requests (
  id TEXT PRIMARY KEY NOT NULL,
  family_id TEXT NOT NULL REFERENCES session_families(id) ON DELETE CASCADE,
  idempotency_key_hash TEXT NOT NULL,
  request_digest TEXT NOT NULL,
  resulting_session_id TEXT REFERENCES auth_sessions(id),
  response_ciphertext TEXT,
  status TEXT NOT NULL
    CHECK (status IN ('PROCESSING', 'COMPLETED', 'FAILED')),
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  UNIQUE(family_id, idempotency_key_hash),
  CHECK (expires_at > created_at)
);

CREATE INDEX IF NOT EXISTS idx_refresh_rotation_expiry
  ON refresh_rotation_requests(expires_at);

-- Request replay protection and idempotent response records.
CREATE TABLE IF NOT EXISTS used_nonces (
  id TEXT PRIMARY KEY NOT NULL,
  device_id TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
  nonce_hash TEXT NOT NULL,
  request_id TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  UNIQUE(device_id, nonce_hash),
  UNIQUE(device_id, request_id),
  CHECK (expires_at > created_at)
);

CREATE INDEX IF NOT EXISTS idx_used_nonces_expiry
  ON used_nonces(expires_at);

CREATE TABLE IF NOT EXISTS idempotency_records (
  id TEXT PRIMARY KEY NOT NULL,
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  device_id TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
  operation TEXT NOT NULL,
  idempotency_key_hash TEXT NOT NULL,
  request_digest TEXT NOT NULL,
  response_ciphertext TEXT,
  status TEXT NOT NULL
    CHECK (status IN ('PROCESSING', 'COMPLETED', 'FAILED')),
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  UNIQUE(account_id, device_id, operation, idempotency_key_hash),
  CHECK (expires_at > created_at)
);

CREATE INDEX IF NOT EXISTS idx_idempotency_expiry
  ON idempotency_records(expires_at);

-- Versioned membership policy and signed lease issuance metadata.
CREATE TABLE IF NOT EXISTS membership_policy_versions (
  policy_version INTEGER PRIMARY KEY NOT NULL,
  policy_digest TEXT NOT NULL UNIQUE,
  status TEXT NOT NULL CHECK (status IN ('ACTIVE', 'RETIRED')),
  created_at INTEGER NOT NULL,
  activated_at INTEGER,
  retired_at INTEGER
);

CREATE TABLE IF NOT EXISTS lease_issuance_records (
  lease_id TEXT PRIMARY KEY NOT NULL,
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  device_id TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
  policy_version INTEGER NOT NULL REFERENCES membership_policy_versions(policy_version),
  signing_key_id TEXT NOT NULL,
  lease_digest TEXT NOT NULL UNIQUE,
  issued_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  revoked_at INTEGER,
  CHECK (expires_at > issued_at)
);

CREATE INDEX IF NOT EXISTS idx_lease_account_device_expiry
  ON lease_issuance_records(account_id, device_id, expires_at, revoked_at);

CREATE TABLE IF NOT EXISTS signing_key_registry (
  kid TEXT PRIMARY KEY NOT NULL,
  environment TEXT NOT NULL CHECK (environment IN ('staging', 'production')),
  algorithm TEXT NOT NULL CHECK (algorithm = 'ES256'),
  public_jwk TEXT NOT NULL,
  status TEXT NOT NULL CHECK (status IN ('ACTIVE', 'RETIRING', 'REVOKED')),
  valid_from INTEGER NOT NULL,
  valid_until INTEGER,
  revoked_at INTEGER,
  root_signature TEXT NOT NULL,
  created_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_signing_keys_environment_status
  ON signing_key_registry(environment, status, valid_from, valid_until);

-- Account recovery and notifications. Recovery secrets are never stored here.
CREATE TABLE IF NOT EXISTS account_recoveries (
  recovery_id TEXT PRIMARY KEY NOT NULL,
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  requested_at INTEGER NOT NULL,
  status TEXT NOT NULL CHECK (status IN (
    'REQUESTED', 'IDENTITY_VERIFICATION', 'PENDING_WAIT', 'MANUAL_REVIEW',
    'APPROVED', 'COMPLETED', 'CANCELLED', 'REJECTED', 'FROZEN', 'EXPIRED'
  )),
  reason_code TEXT NOT NULL,
  old_device_id TEXT REFERENCES devices(id) ON DELETE SET NULL,
  new_device_id TEXT REFERENCES devices(id) ON DELETE SET NULL,
  verification_method TEXT,
  wait_until INTEGER,
  risk_level TEXT NOT NULL CHECK (risk_level IN ('LOW', 'MEDIUM', 'HIGH', 'CRITICAL')),
  reviewed_by_account_id TEXT REFERENCES accounts(id) ON DELETE SET NULL,
  completed_at INTEGER,
  cancelled_at INTEGER
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_one_active_recovery_per_account
  ON account_recoveries(account_id)
  WHERE status IN (
    'REQUESTED', 'IDENTITY_VERIFICATION', 'PENDING_WAIT',
    'MANUAL_REVIEW', 'APPROVED', 'FROZEN'
  );

CREATE INDEX IF NOT EXISTS idx_recoveries_status_wait
  ON account_recoveries(status, wait_until);

CREATE TABLE IF NOT EXISTS recovery_notifications (
  id TEXT PRIMARY KEY NOT NULL,
  recovery_id TEXT NOT NULL REFERENCES account_recoveries(recovery_id) ON DELETE CASCADE,
  channel TEXT NOT NULL,
  notification_type TEXT NOT NULL,
  status TEXT NOT NULL CHECK (status IN ('PENDING', 'SENT', 'FAILED', 'CANCELLED')),
  created_at INTEGER NOT NULL,
  sent_at INTEGER,
  provider_reference TEXT
);

-- GUEST policy: allow two active guests and two pending invitations per host.
DROP INDEX IF EXISTS idx_one_active_guest_per_principal;
DROP INDEX IF EXISTS idx_one_pending_invitation_per_principal;

CREATE TRIGGER IF NOT EXISTS trg_guest_max_two_active_insert
BEFORE INSERT ON guest_relationships
WHEN NEW.status = 'ACTIVE'
 AND (SELECT COUNT(*) FROM guest_relationships
      WHERE principal_account_id = NEW.principal_account_id
        AND status = 'ACTIVE') >= 2
BEGIN
  SELECT RAISE(ABORT, 'guest_limit_exceeded');
END;

CREATE TRIGGER IF NOT EXISTS trg_guest_max_two_active_update
BEFORE UPDATE OF principal_account_id, status ON guest_relationships
WHEN NEW.status = 'ACTIVE'
 AND (SELECT COUNT(*) FROM guest_relationships
      WHERE principal_account_id = NEW.principal_account_id
        AND status = 'ACTIVE'
        AND id <> OLD.id) >= 2
BEGIN
  SELECT RAISE(ABORT, 'guest_limit_exceeded');
END;

CREATE TRIGGER IF NOT EXISTS trg_invite_max_two_pending_insert
BEFORE INSERT ON invitations
WHEN NEW.status = 'PENDING'
 AND (SELECT COUNT(*) FROM invitations
      WHERE principal_account_id = NEW.principal_account_id
        AND status = 'PENDING') >= 2
BEGIN
  SELECT RAISE(ABORT, 'pending_invitation_limit_exceeded');
END;

CREATE TRIGGER IF NOT EXISTS trg_invite_max_two_pending_update
BEFORE UPDATE OF principal_account_id, status ON invitations
WHEN NEW.status = 'PENDING'
 AND (SELECT COUNT(*) FROM invitations
      WHERE principal_account_id = NEW.principal_account_id
        AND status = 'PENDING'
        AND id <> OLD.id) >= 2
BEGIN
  SELECT RAISE(ABORT, 'pending_invitation_limit_exceeded');
END;

ALTER TABLE guest_replacement_periods ADD COLUMN replacement_window_started_at INTEGER;
ALTER TABLE guest_replacement_periods ADD COLUMN replacement_window_ends_at INTEGER;
ALTER TABLE guest_replacement_periods ADD COLUMN last_replacement_at INTEGER;
ALTER TABLE guest_replacement_periods ADD COLUMN replacement_request_count INTEGER NOT NULL DEFAULT 0
  CHECK (replacement_request_count >= 0);

-- Account deletion workflow.
CREATE TABLE IF NOT EXISTS account_deletion_requests (
  id TEXT PRIMARY KEY NOT NULL,
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  requested_at INTEGER NOT NULL,
  scheduled_at INTEGER NOT NULL,
  cancelled_at INTEGER,
  completed_at INTEGER,
  status TEXT NOT NULL CHECK (status IN ('PENDING', 'CANCELLED', 'COMPLETED')),
  CHECK (scheduled_at > requested_at)
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_one_pending_deletion_per_account
  ON account_deletion_requests(account_id) WHERE status = 'PENDING';

CREATE TABLE IF NOT EXISTS data_erasure_jobs (
  id TEXT PRIMARY KEY NOT NULL,
  account_id TEXT NOT NULL,
  category TEXT NOT NULL,
  status TEXT NOT NULL CHECK (status IN ('PENDING', 'RUNNING', 'COMPLETED', 'FAILED', 'RETAINED')),
  created_at INTEGER NOT NULL,
  completed_at INTEGER,
  retention_reason TEXT
);

-- Administrative emergency state is a singleton, with every transition audited.
CREATE TABLE IF NOT EXISTS admin_safe_mode (
  singleton_id INTEGER PRIMARY KEY NOT NULL CHECK (singleton_id = 1),
  safe_mode_enabled INTEGER NOT NULL DEFAULT 0 CHECK (safe_mode_enabled IN (0, 1)),
  emergency_mode_enabled INTEGER NOT NULL DEFAULT 0 CHECK (emergency_mode_enabled IN (0, 1)),
  activated_at INTEGER,
  activated_by_account_id TEXT REFERENCES accounts(id) ON DELETE SET NULL,
  reason_code TEXT,
  updated_at INTEGER NOT NULL
);

INSERT OR IGNORE INTO admin_safe_mode
  (singleton_id, safe_mode_enabled, emergency_mode_enabled, updated_at)
VALUES (1, 0, 0, 0);

CREATE TABLE IF NOT EXISTS security_event_outbox (
  id TEXT PRIMARY KEY NOT NULL,
  event_type TEXT NOT NULL,
  aggregate_id TEXT NOT NULL,
  payload_digest TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  published_at INTEGER,
  attempts INTEGER NOT NULL DEFAULT 0 CHECK (attempts >= 0)
);

CREATE INDEX IF NOT EXISTS idx_security_outbox_pending
  ON security_event_outbox(published_at, created_at);
