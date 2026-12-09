-- Tik Tok Reader membership database — initial schema.
-- D1 / SQLite. Never store provider access tokens, passwords, private keys,
-- TikTok cookies, LIVE comments, gifts or other LIVE event payloads here.
PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS accounts (
  id TEXT PRIMARY KEY NOT NULL,
  ttr_id TEXT NOT NULL UNIQUE,
  public_alias TEXT NOT NULL,
  searchable INTEGER NOT NULL DEFAULT 0 CHECK (searchable IN (0, 1)),
  status TEXT NOT NULL DEFAULT 'ACTIVE'
    CHECK (status IN ('ACTIVE', 'PENDING_DELETION', 'DELETED', 'SECURITY_REVIEW', 'SUSPENDED')),
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  deletion_requested_at INTEGER,
  deletion_scheduled_at INTEGER,
  CHECK (length(ttr_id) BETWEEN 8 AND 32),
  CHECK (length(public_alias) BETWEEN 1 AND 48)
);

CREATE INDEX IF NOT EXISTS idx_accounts_searchable_ttr
  ON accounts(searchable, ttr_id);

CREATE TABLE IF NOT EXISTS external_identities (
  id TEXT PRIMARY KEY NOT NULL,
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  provider TEXT NOT NULL CHECK (provider IN ('DISCORD', 'KOFI')),
  provider_subject TEXT NOT NULL,
  linked_at INTEGER NOT NULL,
  verified_at INTEGER NOT NULL,
  unlinked_at INTEGER,
  UNIQUE(provider, provider_subject)
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_one_active_identity_per_provider
  ON external_identities(account_id, provider) WHERE unlinked_at IS NULL;

CREATE INDEX IF NOT EXISTS idx_external_identities_account
  ON external_identities(account_id, linked_at);

CREATE TABLE IF NOT EXISTS memberships (
  id TEXT PRIMARY KEY NOT NULL,
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  provider TEXT NOT NULL CHECK (provider IN ('DISCORD', 'KOFI', 'OWNER_GRANT')),
  provider_subject TEXT,
  plan TEXT NOT NULL CHECK (plan IN ('FREE', 'FULL', 'GUEST', 'CUSTOM')),
  status TEXT NOT NULL
    CHECK (status IN ('ACTIVE', 'GRACE', 'SUSPENDED', 'REVOKED', 'EXPIRED')),
  provider_period_id TEXT,
  valid_from INTEGER NOT NULL,
  valid_until INTEGER,
  last_verified_at INTEGER,
  provider_event_version INTEGER NOT NULL DEFAULT 0,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_memberships_account_status
  ON memberships(account_id, status, valid_until);

CREATE TABLE IF NOT EXISTS membership_permissions (
  membership_id TEXT NOT NULL REFERENCES memberships(id) ON DELETE CASCADE,
  permission_key TEXT NOT NULL,
  enabled INTEGER NOT NULL CHECK (enabled IN (0, 1)),
  policy_version INTEGER NOT NULL,
  updated_at INTEGER NOT NULL,
  PRIMARY KEY(membership_id, permission_key)
);

CREATE TABLE IF NOT EXISTS devices (
  id TEXT PRIMARY KEY NOT NULL,
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  public_key_jwk TEXT NOT NULL,
  key_thumbprint TEXT NOT NULL,
  platform TEXT NOT NULL CHECK (platform IN ('ANDROID', 'WINDOWS', 'WEB')),
  label TEXT,
  app_version TEXT,
  linked_at INTEGER NOT NULL,
  last_seen_at INTEGER NOT NULL,
  revoked_at INTEGER,
  UNIQUE(account_id, key_thumbprint)
);

CREATE INDEX IF NOT EXISTS idx_devices_account_active
  ON devices(account_id, revoked_at);

CREATE TABLE IF NOT EXISTS auth_sessions (
  id TEXT PRIMARY KEY NOT NULL,
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  device_id TEXT NOT NULL REFERENCES devices(id) ON DELETE CASCADE,
  refresh_token_hash TEXT NOT NULL UNIQUE,
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  last_rotated_at INTEGER NOT NULL,
  revoked_at INTEGER,
  replaced_by_session_id TEXT REFERENCES auth_sessions(id)
);

CREATE INDEX IF NOT EXISTS idx_sessions_account_active
  ON auth_sessions(account_id, revoked_at, expires_at);

CREATE TABLE IF NOT EXISTS invitations (
  id TEXT PRIMARY KEY NOT NULL,
  principal_account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  invitee_account_id TEXT REFERENCES accounts(id) ON DELETE SET NULL,
  invitee_ttr_id TEXT,
  token_hash TEXT NOT NULL UNIQUE,
  status TEXT NOT NULL
    CHECK (status IN ('PENDING', 'ACCEPTED', 'REJECTED', 'EXPIRED', 'CANCELLED', 'REVOKED', 'SUSPENDED')),
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  responded_at INTEGER,
  CHECK ((invitee_account_id IS NOT NULL) OR (invitee_ttr_id IS NOT NULL))
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_one_pending_invitation_per_principal
  ON invitations(principal_account_id) WHERE status = 'PENDING';

CREATE INDEX IF NOT EXISTS idx_invitations_invitee
  ON invitations(invitee_account_id, status);

CREATE TABLE IF NOT EXISTS guest_relationships (
  id TEXT PRIMARY KEY NOT NULL,
  principal_account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  guest_account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  status TEXT NOT NULL CHECK (status IN ('ACTIVE', 'SUSPENDED', 'REVOKED')),
  activated_at INTEGER NOT NULL,
  suspended_at INTEGER,
  revoked_at INTEGER,
  UNIQUE(principal_account_id, guest_account_id),
  CHECK (principal_account_id <> guest_account_id)
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_one_active_guest_per_principal
  ON guest_relationships(principal_account_id) WHERE status = 'ACTIVE';

CREATE UNIQUE INDEX IF NOT EXISTS idx_one_active_principal_per_guest
  ON guest_relationships(guest_account_id) WHERE status = 'ACTIVE';

CREATE TABLE IF NOT EXISTS guest_replacement_periods (
  id TEXT PRIMARY KEY NOT NULL,
  principal_account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  provider_period_id TEXT NOT NULL,
  replacements_used INTEGER NOT NULL DEFAULT 0 CHECK (replacements_used BETWEEN 0 AND 4),
  period_started_at INTEGER NOT NULL,
  period_ends_at INTEGER,
  updated_at INTEGER NOT NULL,
  UNIQUE(principal_account_id, provider_period_id)
);

CREATE TABLE IF NOT EXISTS recovery_codes (
  id TEXT PRIMARY KEY NOT NULL,
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  code_hash TEXT NOT NULL UNIQUE,
  created_at INTEGER NOT NULL,
  used_at INTEGER,
  invalidated_at INTEGER
);

CREATE INDEX IF NOT EXISTS idx_recovery_codes_account
  ON recovery_codes(account_id, used_at, invalidated_at);

CREATE TABLE IF NOT EXISTS provider_events (
  id TEXT PRIMARY KEY NOT NULL,
  provider TEXT NOT NULL CHECK (provider IN ('DISCORD', 'KOFI')),
  provider_event_id TEXT NOT NULL,
  event_type TEXT NOT NULL,
  occurred_at INTEGER,
  received_at INTEGER NOT NULL,
  processed_at INTEGER,
  processing_status TEXT NOT NULL
    CHECK (processing_status IN ('RECEIVED', 'PROCESSED', 'IGNORED', 'FAILED')),
  payload_digest TEXT NOT NULL,
  UNIQUE(provider, provider_event_id)
);

CREATE TABLE IF NOT EXISTS audit_events (
  id TEXT PRIMARY KEY NOT NULL,
  actor_type TEXT NOT NULL CHECK (actor_type IN ('USER', 'ADMIN', 'SYSTEM', 'PROVIDER')),
  actor_id TEXT,
  target_account_id TEXT REFERENCES accounts(id) ON DELETE SET NULL,
  action TEXT NOT NULL,
  result TEXT NOT NULL CHECK (result IN ('SUCCESS', 'DENIED', 'ERROR')),
  reason_code TEXT,
  correlation_id TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  metadata_json TEXT
);

CREATE INDEX IF NOT EXISTS idx_audit_target_created
  ON audit_events(target_account_id, created_at);

CREATE INDEX IF NOT EXISTS idx_audit_action_created
  ON audit_events(action, created_at);

-- Durable Object state (replay nonces, distributed rate limits, invitation
-- concurrency) intentionally does not live in these ordinary account tables.

-- Administrative authorization is separate from ordinary membership plans.
CREATE TABLE IF NOT EXISTS admin_role_assignments (
  id TEXT PRIMARY KEY NOT NULL,
  account_id TEXT NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  role TEXT NOT NULL
    CHECK (role IN ('OWNER', 'SECURITY_ADMIN', 'ADMIN', 'SUPPORT', 'AUDITOR')),
  assigned_by_account_id TEXT REFERENCES accounts(id) ON DELETE SET NULL,
  assigned_at INTEGER NOT NULL,
  revoked_at INTEGER,
  reason_code TEXT NOT NULL
);

CREATE UNIQUE INDEX IF NOT EXISTS idx_one_active_admin_role
  ON admin_role_assignments(account_id, role) WHERE revoked_at IS NULL;

-- Exactly one active OWNER identity is allowed at a time.
CREATE UNIQUE INDEX IF NOT EXISTS idx_single_active_owner
  ON admin_role_assignments(role)
  WHERE role = 'OWNER' AND revoked_at IS NULL;

CREATE TABLE IF NOT EXISTS admin_action_approvals (
  id TEXT PRIMARY KEY NOT NULL,
  action_digest TEXT NOT NULL,
  requested_by_account_id TEXT NOT NULL REFERENCES accounts(id),
  approved_by_account_id TEXT REFERENCES accounts(id),
  action_type TEXT NOT NULL,
  reason TEXT NOT NULL,
  status TEXT NOT NULL
    CHECK (status IN ('PENDING', 'APPROVED', 'REJECTED', 'EXPIRED', 'EXECUTED', 'CANCELLED')),
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  approved_at INTEGER,
  executed_at INTEGER,
  CHECK (approved_by_account_id IS NULL OR approved_by_account_id <> requested_by_account_id)
);

CREATE INDEX IF NOT EXISTS idx_admin_approvals_status_expiry
  ON admin_action_approvals(status, expires_at);

CREATE TABLE IF NOT EXISTS security_incidents (
  id TEXT PRIMARY KEY NOT NULL,
  severity TEXT NOT NULL CHECK (severity IN ('LOW', 'MEDIUM', 'HIGH', 'CRITICAL')),
  status TEXT NOT NULL CHECK (status IN ('OPEN', 'CONTAINED', 'INVESTIGATING', 'RESOLVED', 'CLOSED')),
  source TEXT NOT NULL,
  summary TEXT NOT NULL,
  opened_at INTEGER NOT NULL,
  contained_at INTEGER,
  resolved_at INTEGER,
  closed_at INTEGER,
  owner_account_id TEXT REFERENCES accounts(id) ON DELETE SET NULL
);

CREATE INDEX IF NOT EXISTS idx_security_incidents_status_severity
  ON security_incidents(status, severity, opened_at);
