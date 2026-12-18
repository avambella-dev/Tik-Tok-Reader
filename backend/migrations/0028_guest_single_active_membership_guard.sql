-- An account may hold only one active GUEST membership at a time.
-- Relationship uniqueness alone is insufficient: duplicate membership rows
-- could otherwise be selected inconsistently by lease and access services.
CREATE UNIQUE INDEX IF NOT EXISTS idx_one_active_guest_membership_per_account
  ON memberships(account_id)
  WHERE plan = 'GUEST' AND status = 'ACTIVE';
