-- Deduplicate recurring replay alerts per revoked session family.
-- Audit events remain per attempt; the incident record is one-per-family.
ALTER TABLE security_incidents ADD COLUMN dedupe_key TEXT;

CREATE UNIQUE INDEX IF NOT EXISTS idx_security_incidents_dedupe_key
  ON security_incidents(dedupe_key)
  WHERE dedupe_key IS NOT NULL;
