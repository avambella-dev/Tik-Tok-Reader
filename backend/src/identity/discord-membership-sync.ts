/**
 * Synchronizes a Discord role observation into the account's Discord-backed tier.
 * The caller must obtain hasRequiredRole from the server-side Discord API.
 * Client-supplied plan or role values are never accepted by an HTTP route.
 */
interface Statement {
  bind(...values: unknown[]): Statement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
}
interface BatchStatement extends Statement {}
export interface DiscordMembershipDatabase {
  prepare(query: string): BatchStatement;
  batch(statements: BatchStatement[]): Promise<{ success?: boolean; meta?: { changes?: number } }[]>;
}
export type DiscordTier = "FREE" | "FULL";
export interface DiscordMembershipSyncResult {
  accountId: string;
  membershipId: string;
  plan: DiscordTier;
  changed: boolean;
}
export type DiscordMembershipSyncErrorCode =
  | "INVALID_INPUT" | "ACCOUNT_UNAVAILABLE" | "IDENTITY_MEMBERSHIP_CONFLICT"
  | "MEMBERSHIP_SYNC_FAILED";
export class DiscordMembershipSyncError extends Error {
  constructor(readonly code: DiscordMembershipSyncErrorCode) {
    super(code);
    this.name = "DiscordMembershipSyncError";
  }
}
interface MembershipRow {
  id: string;
  account_id: string;
  provider_subject: string | null;
  plan: DiscordTier;
  provider_period_id: string | null;
  status: string;
}
const SUBJECT = /^\d{17,20}$/;

async function findTier(
  db: DiscordMembershipDatabase,
  accountId: string,
  subject: string,
): Promise<MembershipRow | null> {
  return db.prepare(
    "SELECT id,account_id,provider_subject,plan,provider_period_id,status FROM memberships " +
    "WHERE account_id=? AND provider='DISCORD' AND plan IN ('FREE','FULL') " +
    "AND (provider_subject=? OR provider_subject IS NULL) " +
    "ORDER BY CASE WHEN provider_subject=? THEN 0 ELSE 1 END, created_at DESC LIMIT 1",
  ).bind(accountId, subject, subject).first<MembershipRow>();
}

export async function syncDiscordMembership(
  db: DiscordMembershipDatabase,
  accountId: string,
  verifiedDiscordSubject: string,
  hasRequiredRole: boolean,
  now = Math.floor(Date.now() / 1000),
): Promise<DiscordMembershipSyncResult> {
  if (typeof accountId !== "string" || accountId.length < 1 ||
      !SUBJECT.test(verifiedDiscordSubject) || typeof hasRequiredRole !== "boolean" ||
      !Number.isSafeInteger(now) || now <= 0) {
    throw new DiscordMembershipSyncError("INVALID_INPUT");
  }
  const plan: DiscordTier = hasRequiredRole ? "FULL" : "FREE";
  const account = await db.prepare(
    "SELECT id FROM accounts WHERE id=? AND status='ACTIVE'",
  ).bind(accountId).first<{ id: string }>();
  if (!account) throw new DiscordMembershipSyncError("ACCOUNT_UNAVAILABLE");

  for (let attempt = 0; attempt < 2; attempt += 1) {
    const existing = await findTier(db, accountId, verifiedDiscordSubject);
    if (existing) {
      const changed = existing.plan !== plan || existing.status !== "ACTIVE" ||
        existing.provider_subject !== verifiedDiscordSubject;
      try {
        const roleGrantPeriodId = `DISCORD_ROLE_GRANT:${existing.id}:${crypto.randomUUID()}`;
        const statements: BatchStatement[] = [
          db.prepare(
            "UPDATE memberships SET provider_subject=?,plan=?," +
            "provider_period_id=CASE WHEN plan='FULL' AND ?='FREE' THEN NULL " +
            "WHEN plan='FULL' AND provider_period_id IS NULL AND ?='FULL' THEN ? " +
            "WHEN plan<>'FULL' AND ?='FULL' THEN ? ELSE provider_period_id END," +
            "status='ACTIVE',valid_until=NULL,last_verified_at=?,updated_at=? " +
            "WHERE id=? AND account_id=? AND provider='DISCORD' " +
            "AND (provider_subject IS NULL OR provider_subject=?)",
          ).bind(verifiedDiscordSubject, plan, plan, plan, roleGrantPeriodId, plan, roleGrantPeriodId,
          now, now, existing.id, accountId, verifiedDiscordSubject),
          db.prepare(
            "UPDATE lease_issuance_records SET revoked_at=?,revocation_reason='DISCORD_MEMBERSHIP_CHANGED' " +
            "WHERE membership_id=? AND revoked_at IS NULL AND expires_at>? AND membership_type<>?",
          ).bind(now, existing.id, now, plan),
        ];

        // Losing FULL must also terminate every guest derived from this host.
        // Order matters: revoke guest leases and memberships while the active
        // relationship still identifies the affected guest accounts, then
        // revoke the relationship. The D1 batch makes the transition atomic.
        if (existing.plan === "FULL" && plan !== "FULL") {
          statements.push(
            db.prepare(
              "UPDATE lease_issuance_records SET revoked_at=?,revocation_reason='GUEST_HOST_MEMBERSHIP_CHANGED' " +
              "WHERE membership_type='GUEST' AND revoked_at IS NULL AND expires_at>? AND account_id IN " +
              "(SELECT guest_account_id FROM guest_relationships WHERE principal_account_id=? AND status='ACTIVE')",
            ).bind(now, now, accountId),
            db.prepare(
              "UPDATE memberships SET status='REVOKED',updated_at=? WHERE plan='GUEST' AND status='ACTIVE' " +
              "AND account_id IN (SELECT guest_account_id FROM guest_relationships " +
              "WHERE principal_account_id=? AND status='ACTIVE')",
            ).bind(now, accountId),
            db.prepare(
              "UPDATE guest_relationships SET status='REVOKED',revoked_at=? " +
              "WHERE principal_account_id=? AND status='ACTIVE'",
            ).bind(now, accountId),
          );
        }

        const results = await db.batch(statements);
        if (!Array.isArray(results) || results.length !== statements.length ||
            results.some(result => result?.success === false)) {
          throw new Error("D1 membership sync batch failed");
        }
        const persisted = await findTier(db, accountId, verifiedDiscordSubject);
        if (!persisted || persisted.id !== existing.id || persisted.plan !== plan ||
            persisted.status !== "ACTIVE" || persisted.provider_subject !== verifiedDiscordSubject) {
          throw new Error("Discord membership state did not persist");
        }
        return { accountId, membershipId: existing.id, plan, changed };
      } catch (error) {
        const collision = await db.prepare(
          "SELECT account_id FROM memberships WHERE provider='DISCORD' AND provider_subject=? " +
          "AND status='ACTIVE' AND plan IN ('FREE','FULL') LIMIT 1",
        ).bind(verifiedDiscordSubject).first<{ account_id: string }>();
        if (collision && collision.account_id !== accountId) {
          throw new DiscordMembershipSyncError("IDENTITY_MEMBERSHIP_CONFLICT");
        }
        if (error instanceof DiscordMembershipSyncError) throw error;
        throw new DiscordMembershipSyncError("MEMBERSHIP_SYNC_FAILED");
      }
    }

    try {
      const results = await db.batch([
        db.prepare(
          "INSERT INTO memberships " +
          "(id,account_id,provider,provider_subject,plan,provider_period_id,status,valid_from,valid_until," +
          "last_verified_at,provider_event_version,created_at,updated_at) " +
          "SELECT ?,?,'DISCORD',?,?,?,'ACTIVE',?,NULL,?,0,?,? " +
          "WHERE EXISTS (SELECT 1 FROM accounts WHERE id=? AND status='ACTIVE') " +
          "AND NOT EXISTS (SELECT 1 FROM memberships WHERE account_id=? AND provider='DISCORD' " +
          "AND plan IN ('FREE','FULL') AND status='ACTIVE')",
        ).bind(crypto.randomUUID(), accountId, verifiedDiscordSubject, plan,
          plan === 'FULL' ? `DISCORD_ROLE_GRANT:${accountId}:${crypto.randomUUID()}` : null,
          now, now, now, now, accountId, accountId),
      ]);
      if (!Array.isArray(results) || results.length !== 1 || results[0]?.success === false) {
        throw new Error("D1 membership insert failed");
      }
      const inserted = await findTier(db, accountId, verifiedDiscordSubject);
      if (inserted) {
        return { accountId, membershipId: inserted.id, plan, changed: true };
      }
      // A concurrent callback may have inserted the row; retry and update it.
    } catch {
      const collision = await db.prepare(
        "SELECT account_id FROM memberships WHERE provider='DISCORD' AND provider_subject=? " +
        "AND status='ACTIVE' AND plan IN ('FREE','FULL') LIMIT 1",
      ).bind(verifiedDiscordSubject).first<{ account_id: string }>();
      if (collision && collision.account_id !== accountId) {
        throw new DiscordMembershipSyncError("IDENTITY_MEMBERSHIP_CONFLICT");
      }
    }
  }
  throw new DiscordMembershipSyncError("MEMBERSHIP_SYNC_FAILED");
}
