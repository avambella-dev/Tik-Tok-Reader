/**
 * Explicit, revocable consent for optional Discord security DMs.
 *
 * The account ID must come from a verified server-side session. This service
 * records preference and audit evidence only; it never sends a message.
 */
export interface SecurityPreferenceStatement {
  bind(...values: unknown[]): SecurityPreferenceStatement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  run(): Promise<{ success?: boolean; meta?: { changes?: number } }>;
}

export interface SecurityPreferenceDatabase {
  prepare(query: string): SecurityPreferenceStatement;
  batch(statements: SecurityPreferenceStatement[]): Promise<
    { success?: boolean; meta?: { changes?: number } }[]
  >;
}

export interface SecurityNotificationPreferences {
  discordDmEnabled: boolean;
  consentVersion: 1 | null;
  consentedAt: number | null;
  revokedAt: number | null;
  updatedAt: number | null;
}

interface PreferenceRow {
  discord_dm_enabled: number;
  discord_dm_consent_version: number | null;
  discord_dm_consented_at: number | null;
  discord_dm_revoked_at: number | null;
  updated_at: number;
}

export class SecurityNotificationPreferenceError extends Error {
  constructor(readonly code:
    | "INVALID_SECURITY_PREFERENCE_INPUT"
    | "ACCOUNT_NOT_ACTIVE"
    | "SECURITY_PREFERENCE_WRITE_FAILED"
    | "SECURITY_PREFERENCE_READ_FAILED") {
    super(code);
    this.name = "SecurityNotificationPreferenceError";
  }
}

function validAccountId(accountId: string): boolean {
  return typeof accountId === "string" && accountId.length >= 1 && accountId.length <= 128;
}

function validTime(nowSeconds: number): boolean {
  return Number.isSafeInteger(nowSeconds) && nowSeconds > 0;
}

function mapRow(row: PreferenceRow | null): SecurityNotificationPreferences {
  if (!row) {
    return {
      discordDmEnabled: false,
      consentVersion: null,
      consentedAt: null,
      revokedAt: null,
      updatedAt: null,
    };
  }
  return {
    discordDmEnabled: row.discord_dm_enabled === 1,
    consentVersion: row.discord_dm_consent_version === 1 ? 1 : null,
    consentedAt: row.discord_dm_consented_at,
    revokedAt: row.discord_dm_revoked_at,
    updatedAt: row.updated_at,
  };
}

/** Missing preference rows are treated as opt-out, never opt-in. */
export async function getSecurityNotificationPreferences(
  database: SecurityPreferenceDatabase,
  accountId: string,
): Promise<SecurityNotificationPreferences> {
  if (!validAccountId(accountId)) {
    throw new SecurityNotificationPreferenceError("INVALID_SECURITY_PREFERENCE_INPUT");
  }
  const row = await database.prepare(
    `SELECT p.discord_dm_enabled, p.discord_dm_consent_version,
            p.discord_dm_consented_at, p.discord_dm_revoked_at, p.updated_at
       FROM account_security_notification_preferences p
       JOIN accounts a ON a.id = p.account_id
      WHERE p.account_id = ? AND a.status = 'ACTIVE'
      LIMIT 1`,
  ).bind(accountId).first<PreferenceRow>();
  if (row) return mapRow(row);

  const account = await database.prepare(
    "SELECT id FROM accounts WHERE id = ? AND status = 'ACTIVE' LIMIT 1",
  ).bind(accountId).first<{ id: string }>();
  if (!account) throw new SecurityNotificationPreferenceError("ACCOUNT_NOT_ACTIVE");
  return mapRow(null);
}

/**
 * Persists consent/revocation and its audit event in one D1 batch.
 * A successful opt-in is versioned; revocation preserves the original consent
 * timestamp for audit and makes the current permission false immediately.
 */
export async function setDiscordDmConsent(
  database: SecurityPreferenceDatabase,
  accountId: string,
  enabled: boolean,
  nowSeconds = Math.floor(Date.now() / 1000),
): Promise<SecurityNotificationPreferences> {
  if (!validAccountId(accountId) || typeof enabled !== "boolean" || !validTime(nowSeconds)) {
    throw new SecurityNotificationPreferenceError("INVALID_SECURITY_PREFERENCE_INPUT");
  }

  const correlationId = crypto.randomUUID();
  const auditId = crypto.randomUUID();
  const preferenceWrite = enabled
    ? database.prepare(
      `INSERT INTO account_security_notification_preferences
        (account_id, discord_dm_enabled, discord_dm_consent_version,
         discord_dm_consented_at, discord_dm_revoked_at, updated_at)
       SELECT id, 1, 1, ?, NULL, ?
         FROM accounts WHERE id = ? AND status = 'ACTIVE'
       ON CONFLICT(account_id) DO UPDATE SET
         discord_dm_enabled = 1,
         discord_dm_consent_version = 1,
         discord_dm_consented_at = excluded.discord_dm_consented_at,
         discord_dm_revoked_at = NULL,
         updated_at = excluded.updated_at`,
    ).bind(nowSeconds, nowSeconds, accountId)
    : database.prepare(
      `INSERT INTO account_security_notification_preferences
        (account_id, discord_dm_enabled, discord_dm_consent_version,
         discord_dm_consented_at, discord_dm_revoked_at, updated_at)
       SELECT id, 0, NULL, NULL, NULL, ?
         FROM accounts WHERE id = ? AND status = 'ACTIVE'
       ON CONFLICT(account_id) DO UPDATE SET
         discord_dm_revoked_at = CASE
           WHEN account_security_notification_preferences.discord_dm_enabled = 1
             THEN excluded.updated_at
           ELSE account_security_notification_preferences.discord_dm_revoked_at
         END,
         discord_dm_enabled = 0,
         updated_at = excluded.updated_at`,
    ).bind(nowSeconds, accountId);

  const auditWrite = database.prepare(
    `INSERT INTO audit_events
      (id, actor_type, actor_id, target_account_id, action, result,
       reason_code, correlation_id, created_at, metadata_json)
     SELECT ?, 'USER', id, id, ?, 'SUCCESS', ?, ?, ?, ?
       FROM accounts WHERE id = ? AND status = 'ACTIVE'`,
  ).bind(
    auditId,
    enabled ? "SECURITY_NOTIFICATION_DISCORD_DM_CONSENT_GRANTED"
      : "SECURITY_NOTIFICATION_DISCORD_DM_CONSENT_REVOKED",
    enabled ? "USER_OPTED_IN" : "USER_OPTED_OUT",
    correlationId,
    nowSeconds,
    JSON.stringify({ channel: "DISCORD_DM", consentVersion: enabled ? 1 : null }),
    accountId,
  );

  let results: { success?: boolean; meta?: { changes?: number } }[];
  try {
    results = await database.batch([preferenceWrite, auditWrite]);
  } catch {
    throw new SecurityNotificationPreferenceError("SECURITY_PREFERENCE_WRITE_FAILED");
  }
  if (!Array.isArray(results) || results.length !== 2 ||
      results.some(result => result?.success === false) ||
      results.some(result => result?.meta?.changes !== 1)) {
    throw new SecurityNotificationPreferenceError("ACCOUNT_NOT_ACTIVE");
  }
  return getSecurityNotificationPreferences(database, accountId);
}
