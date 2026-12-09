/**
 * Resolves a Discord identity to one first-party Tik Tok Reader account.
 *
 * This module accepts only a provider subject that has already been verified
 * by the server-side OAuth callback. Never expose it as a client API input.
 * D1 batch atomicity plus UNIQUE(provider, provider_subject) prevents orphan
 * accounts and duplicate accounts during concurrent OAuth callbacks.
 */
export interface IdentityStatement {
  bind(...values: unknown[]): IdentityStatement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
}

export interface IdentityDatabase {
  prepare(query: string): IdentityStatement;
  batch<T = { success?: boolean; meta?: { changes?: number } }>(
    statements: IdentityStatement[],
  ): Promise<T[]>;
}

export interface ResolvedDiscordAccount {
  accountId: string;
  ttrId: string;
  publicAlias: string;
  created: boolean;
}

export type IdentityResolutionErrorCode =
  | "INVALID_PROVIDER_SUBJECT"
  | "IDENTITY_UNLINKED"
  | "ACCOUNT_INACTIVE"
  | "ACCOUNT_RESOLUTION_FAILED";

export class IdentityResolutionError extends Error {
  constructor(readonly code: IdentityResolutionErrorCode) {
    super(code);
    this.name = "IdentityResolutionError";
  }
}

interface ExistingIdentityRow {
  account_id: string;
  ttr_id: string;
  public_alias: string;
  account_status: string;
  unlinked_at: number | null;
}

function base64Url(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\\+/g, "-").replace(/\\//g, "_").replace(/=+$/g, "");
}

function randomBase64Url(byteLength: number): string {
  return base64Url(crypto.getRandomValues(new Uint8Array(byteLength)));
}

function validateNow(nowSeconds: number): void {
  if (!Number.isSafeInteger(nowSeconds) || nowSeconds <= 0) {
    throw new IdentityResolutionError("ACCOUNT_RESOLUTION_FAILED");
  }
}

async function findExistingIdentity(
  database: IdentityDatabase,
  providerSubject: string,
): Promise<ResolvedDiscordAccount | null> {
  const row = await database.prepare(
    `SELECT e.account_id, e.unlinked_at, a.ttr_id, a.public_alias, a.status AS account_status
       FROM external_identities e
       JOIN accounts a ON a.id = e.account_id
      WHERE e.provider = 'DISCORD' AND e.provider_subject = ?
      LIMIT 1`,
  ).bind(providerSubject).first<ExistingIdentityRow>();

  if (!row) return null;
  if (row.unlinked_at !== null) {
    throw new IdentityResolutionError("IDENTITY_UNLINKED");
  }
  if (row.account_status !== "ACTIVE") {
    throw new IdentityResolutionError("ACCOUNT_INACTIVE");
  }

  return {
    accountId: row.account_id,
    ttrId: row.ttr_id,
    publicAlias: row.public_alias,
    created: false,
  };
}

/**
 * Creates a FREE account and its verified Discord identity as one atomic
 * D1 batch, or returns the account already bound to that identity.
 */
export async function resolveOrCreateDiscordAccount(
  database: IdentityDatabase,
  verifiedDiscordSubject: string,
  nowSeconds = Math.floor(Date.now() / 1000),
): Promise<ResolvedDiscordAccount> {
  if (typeof verifiedDiscordSubject !== "string" ||
      !/^\\d{17,20}$/.test(verifiedDiscordSubject)) {
    throw new IdentityResolutionError("INVALID_PROVIDER_SUBJECT");
  }
  validateNow(nowSeconds);

  const existing = await findExistingIdentity(database, verifiedDiscordSubject);
  if (existing) return existing;

  // Retry only random local identifier collisions. A concurrent identity
  // insert is resolved by the unique provider-subject constraint below.
  for (let attempt = 0; attempt < 3; attempt += 1) {
    const accountId = crypto.randomUUID();
    const identityId = crypto.randomUUID();
    const membershipId = crypto.randomUUID();
    const ttrId = randomBase64Url(16); // 128-bit opaque, non-semantic identifier.
    const publicAlias = `Usuario-${randomBase64Url(6)}`;

    const statements = [
      database.prepare(
        `INSERT INTO accounts
          (id, ttr_id, public_alias, searchable, status, created_at, updated_at)
         VALUES (?, ?, ?, 0, 'ACTIVE', ?, ?)`,
      ).bind(accountId, ttrId, publicAlias, nowSeconds, nowSeconds),
      database.prepare(
        `INSERT INTO external_identities
          (id, account_id, provider, provider_subject, linked_at, verified_at, unlinked_at)
         VALUES (?, ?, 'DISCORD', ?, ?, ?, NULL)`,
      ).bind(identityId, accountId, verifiedDiscordSubject, nowSeconds, nowSeconds),
      database.prepare(
        `INSERT INTO memberships
          (id, account_id, provider, provider_subject, plan, status,
           valid_from, valid_until, last_verified_at, provider_event_version,
           created_at, updated_at)
         VALUES (?, ?, 'DISCORD', NULL, 'FREE', 'ACTIVE',
                 ?, NULL, ?, 0, ?, ?)`,
      ).bind(membershipId, accountId, nowSeconds, nowSeconds, nowSeconds, nowSeconds),
    ];

    try {
      const results = await database.batch(statements);
      if (!Array.isArray(results) || results.length !== statements.length ||
          results.some((result) => result?.success === false)) {
        throw new IdentityResolutionError("ACCOUNT_RESOLUTION_FAILED");
      }

      const persisted = await database.prepare(
        `SELECT e.account_id, e.unlinked_at, a.ttr_id, a.public_alias,
                a.status AS account_status
           FROM external_identities e
           JOIN accounts a ON a.id = e.account_id
          WHERE e.provider = 'DISCORD' AND e.provider_subject = ?
          LIMIT 1`,
      ).bind(verifiedDiscordSubject).first<ExistingIdentityRow>();

      if (!persisted || persisted.account_id !== accountId ||
          persisted.unlinked_at !== null || persisted.account_status !== "ACTIVE") {
        throw new IdentityResolutionError("ACCOUNT_RESOLUTION_FAILED");
      }

      return {
        accountId,
        ttrId: persisted.ttr_id,
        publicAlias: persisted.public_alias,
        created: true,
      };
    } catch (error) {
      // If another callback won the unique identity race, its committed row
      // is authoritative. Never return the losing request's random account.
      const winner = await findExistingIdentity(database, verifiedDiscordSubject);
      if (winner) return winner;

      if (error instanceof IdentityResolutionError) throw error;
      if (attempt === 2) {
        throw new IdentityResolutionError("ACCOUNT_RESOLUTION_FAILED");
      }
    }
  }

  throw new IdentityResolutionError("ACCOUNT_RESOLUTION_FAILED");
}
