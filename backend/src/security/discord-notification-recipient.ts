/**
 * Server-only Discord recipient resolution for security notifications.
 *
 * The recipient is derived from a verified, still-linked Discord identity and
 * an active first-party account. No client-supplied provider subject is read.
 * A missing, stale, or revoked consent always suppresses external delivery.
 */
export interface DiscordRecipientStatement {
  bind(...values: unknown[]): DiscordRecipientStatement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
}

export interface DiscordRecipientDatabase {
  prepare(query: string): DiscordRecipientStatement;
}

export type DiscordRecipientSuppressionReason =
  | "ACCOUNT_NOT_ACTIVE"
  | "DISCORD_IDENTITY_NOT_LINKED"
  | "DISCORD_DM_CONSENT_NOT_GRANTED";

export interface DiscordDmRecipient {
  /** Verified Discord snowflake. Keep internal; never return it from public APIs. */
  recipientId: string;
  accountId: string;
  consentVersion: 1;
}

interface RecipientRow {
  account_id: string;
  provider_subject: string;
  discord_dm_enabled: number;
  discord_dm_consent_version: number | null;
  discord_dm_consented_at: number | null;
  discord_dm_revoked_at: number | null;
}

export interface DiscordRecipientResolution {
  recipient: DiscordDmRecipient | null;
  suppressedReason: DiscordRecipientSuppressionReason | null;
}

export class DiscordRecipientResolutionError extends Error {
  constructor(readonly code: "INVALID_DISCORD_RECIPIENT_INPUT" |
    "DISCORD_RECIPIENT_LOOKUP_FAILED") {
    super(code);
    this.name = "DiscordRecipientResolutionError";
  }
}

export async function resolveDiscordDmRecipient(
  database: DiscordRecipientDatabase,
  accountId: string,
  nowSeconds = Math.floor(Date.now() / 1000),
): Promise<DiscordRecipientResolution> {
  if (typeof accountId !== "string" || accountId.length < 1 || accountId.length > 128 ||
      !Number.isSafeInteger(nowSeconds) || nowSeconds <= 0) {
    throw new DiscordRecipientResolutionError("INVALID_DISCORD_RECIPIENT_INPUT");
  }

  let account: { id: string; status: string } | null;
  try {
    account = await database.prepare(
      "SELECT id, status FROM accounts WHERE id = ? LIMIT 1",
    ).bind(accountId).first<{ id: string; status: string }>();
  } catch {
    throw new DiscordRecipientResolutionError("DISCORD_RECIPIENT_LOOKUP_FAILED");
  }
  if (!account || account.status !== "ACTIVE") {
    return { recipient: null, suppressedReason: "ACCOUNT_NOT_ACTIVE" };
  }

  let row: RecipientRow | null;
  try {
    row = await database.prepare(
      `SELECT e.account_id, e.provider_subject,
              p.discord_dm_enabled, p.discord_dm_consent_version,
              p.discord_dm_consented_at, p.discord_dm_revoked_at
         FROM external_identities e
         JOIN accounts a ON a.id = e.account_id
         LEFT JOIN account_security_notification_preferences p
           ON p.account_id = e.account_id
        WHERE e.account_id = ?
          AND e.provider = 'DISCORD'
          AND e.verified_at > 0
          AND e.unlinked_at IS NULL
          AND a.status = 'ACTIVE'
        LIMIT 1`,
    ).bind(accountId).first<RecipientRow>();
  } catch {
    throw new DiscordRecipientResolutionError("DISCORD_RECIPIENT_LOOKUP_FAILED");
  }

  if (!row || !/^\d{17,20}$/.test(row.provider_subject)) {
    return { recipient: null, suppressedReason: "DISCORD_IDENTITY_NOT_LINKED" };
  }

  const consentIsCurrent = row.discord_dm_enabled === 1 &&
    row.discord_dm_consent_version === 1 &&
    row.discord_dm_consented_at !== null &&
    row.discord_dm_consented_at > 0 &&
    row.discord_dm_consented_at <= nowSeconds &&
    row.discord_dm_revoked_at === null;

  if (!consentIsCurrent) {
    return { recipient: null, suppressedReason: "DISCORD_DM_CONSENT_NOT_GRANTED" };
  }

  return {
    recipient: {
      recipientId: row.provider_subject,
      accountId: row.account_id,
      consentVersion: 1,
    },
    suppressedReason: null,
  };
}
