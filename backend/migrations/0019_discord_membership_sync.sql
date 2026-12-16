-- Synchronize the single Discord-backed FREE/FULL membership per account.
-- Role absence is a verified FREE state; guest and non-Discord grants are separate.
CREATE UNIQUE INDEX IF NOT EXISTS idx_one_active_discord_tier_per_account
  ON memberships(account_id)
  WHERE provider='DISCORD' AND plan IN ('FREE','FULL') AND status='ACTIVE';

CREATE UNIQUE INDEX IF NOT EXISTS idx_one_active_discord_tier_per_subject
  ON memberships(provider, provider_subject)
  WHERE provider='DISCORD' AND provider_subject IS NOT NULL AND status='ACTIVE';
