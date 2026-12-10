-- Explicit, revocable consent for optional Discord direct-message security alerts.
-- No consent row means disabled. This migration does not enable any delivery provider.
PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS account_security_notification_preferences (
  account_id TEXT PRIMARY KEY NOT NULL REFERENCES accounts(id) ON DELETE CASCADE,
  discord_dm_enabled INTEGER NOT NULL DEFAULT 0 CHECK (discord_dm_enabled IN (0, 1)),
  discord_dm_consent_version INTEGER,
  discord_dm_consented_at INTEGER,
  discord_dm_revoked_at INTEGER,
  updated_at INTEGER NOT NULL,
  CHECK (
    discord_dm_enabled = 0 OR (
      discord_dm_consent_version = 1
      AND discord_dm_consented_at IS NOT NULL
      AND discord_dm_revoked_at IS NULL
    )
  ),
  CHECK (
    discord_dm_revoked_at IS NULL
    OR (discord_dm_consented_at IS NOT NULL AND discord_dm_revoked_at >= discord_dm_consented_at)
  )
);

CREATE INDEX IF NOT EXISTS idx_security_notification_discord_opt_in
  ON account_security_notification_preferences(discord_dm_enabled, updated_at)
  WHERE discord_dm_enabled = 1;

CREATE TRIGGER IF NOT EXISTS trg_security_notification_consent_version
BEFORE UPDATE OF discord_dm_enabled, discord_dm_consent_version, discord_dm_consented_at
ON account_security_notification_preferences
WHEN NEW.discord_dm_enabled = 1 AND (
  NEW.discord_dm_consent_version <> 1
  OR NEW.discord_dm_consented_at IS NULL
  OR NEW.discord_dm_revoked_at IS NOT NULL
)
BEGIN
  SELECT RAISE(ABORT, 'invalid_discord_notification_consent');
END;
