-- Short-lived Discord OAuth transactions and coarse per-IP throttling.
-- PKCE verifiers are encrypted with a key derived from the Worker-only
-- Discord client secret. No Discord access or refresh tokens are persisted.
CREATE TABLE IF NOT EXISTS oauth_transactions (
  id TEXT PRIMARY KEY NOT NULL,
  provider TEXT NOT NULL CHECK (provider = 'DISCORD'),
  state_hash TEXT NOT NULL UNIQUE,
  browser_binding_hash TEXT NOT NULL,
  code_verifier_ciphertext TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  expires_at INTEGER NOT NULL,
  consumed_at INTEGER,
  CHECK (expires_at > created_at)
);

CREATE INDEX IF NOT EXISTS idx_oauth_transactions_expiry
  ON oauth_transactions(expires_at, consumed_at);

CREATE TABLE IF NOT EXISTS oauth_rate_limits (
  bucket_key TEXT PRIMARY KEY NOT NULL,
  window_start INTEGER NOT NULL,
  request_count INTEGER NOT NULL CHECK (request_count > 0)
);
