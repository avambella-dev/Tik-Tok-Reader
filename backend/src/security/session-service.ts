/**
 * First-party session persistence and access-token authentication.
 *
 * Raw credentials are returned once. D1 stores SHA-256 digests only.
 * Session creation is committed as one D1 batch so a family cannot exist
 * without its initial generation.
 */
import {
  calculateSessionExpiry,
  hashPresentedSessionToken,
  issueOpaqueSessionToken,
  type IssuedOpaqueToken,
} from "./session-tokens";

interface D1Result {
  success?: boolean;
  meta?: { changes?: number };
}

interface D1Statement {
  bind(...values: unknown[]): D1Statement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  run(): Promise<D1Result>;
}

export interface SessionDatabase {
  prepare(query: string): D1Statement;
  batch<T = D1Result>(statements: D1Statement[]): Promise<T[]>;
}

export interface CreatedSession {
  sessionId: string;
  familyId: string;
  accountId: string;
  deviceId: string;
  accessToken: string;
  refreshToken: string;
  accessExpiresAt: number;
  refreshIdleExpiresAt: number;
  absoluteExpiresAt: number;
}

export type AccessAuthentication =
  | {
      authenticated: true;
      sessionId: string;
      familyId: string;
      accountId: string;
      deviceId: string;
      accessExpiresAt: number;
      absoluteSessionExpiresAt: number;
      idleSessionExpiresAt: number;
    }
  | { authenticated: false; reason: "INVALID" | "EXPIRED" | "REVOKED" | "DEVICE_INACTIVE" };

function assertIdentifier(value: string, label: string): void {
  if (typeof value !== "string" || value.length < 1 || value.length > 128) {
    throw new Error(`Invalid ${label}`);
  }
}

function assertTimestamp(nowSeconds: number): void {
  if (!Number.isSafeInteger(nowSeconds) || nowSeconds <= 0) {
    throw new Error("Invalid server timestamp");
  }
}

function assertBatchSucceeded(results: D1Result[]): void {
  if (!Array.isArray(results) || results.length === 0 ||
      results.some((result) => result?.success === false)) {
    throw new Error("Session transaction failed");
  }
}

export async function createSession(
  database: SessionDatabase,
  accountId: string,
  deviceId: string,
  nowSeconds = Math.floor(Date.now() / 1000),
): Promise<CreatedSession> {
  assertIdentifier(accountId, "account id");
  assertIdentifier(deviceId, "device id");
  assertTimestamp(nowSeconds);

  const familyId = crypto.randomUUID();
  const sessionId = crypto.randomUUID();
  const access: IssuedOpaqueToken = await issueOpaqueSessionToken();
  const refresh = await issueOpaqueSessionToken();
  const expiry = calculateSessionExpiry(nowSeconds);

  const familyInsert = database.prepare(
    `INSERT INTO session_families
      (id, account_id, device_id, created_at, last_activity_at,
       idle_expires_at, absolute_expires_at, revoked_at, revocation_reason)
     SELECT ?, ?, ?, ?, ?, ?, ?, NULL, NULL
     WHERE EXISTS (
       SELECT 1
         FROM devices d
         JOIN accounts a ON a.id = d.account_id
        WHERE d.id = ? AND d.account_id = ?
          AND d.status = 'ACTIVE' AND d.revoked_at IS NULL
          AND a.status = 'ACTIVE'
     )`,
  ).bind(
    familyId, accountId, deviceId, nowSeconds, nowSeconds,
    expiry.idleExpiresAt, expiry.absoluteExpiresAt, deviceId, accountId,
  );

  const sessionInsert = database.prepare(
    `INSERT INTO auth_sessions
      (id, account_id, device_id, refresh_token_hash, created_at, expires_at,
       last_rotated_at, revoked_at, replaced_by_session_id, family_id,
       generation, parent_session_id, consumed_at, rotation_id,
       revocation_reason, absolute_expires_at, access_token_hash, access_expires_at)
     SELECT ?, ?, ?, ?, ?, ?, ?, NULL, NULL, ?, 0, NULL, NULL, NULL, NULL, ?, ?, ?
     WHERE EXISTS (
       SELECT 1 FROM session_families
       WHERE id = ? AND account_id = ? AND device_id = ? AND revoked_at IS NULL
     )`,
  ).bind(
    sessionId, accountId, deviceId, refresh.tokenHash, nowSeconds,
    expiry.idleExpiresAt, nowSeconds, familyId, expiry.absoluteExpiresAt,
    access.tokenHash, expiry.accessExpiresAt, familyId, accountId, deviceId,
  );

  const results = await database.batch([familyInsert, sessionInsert]);
  assertBatchSucceeded(results);

  const persisted = await database.prepare(
    "SELECT id FROM auth_sessions WHERE id = ? AND family_id = ?",
  ).bind(sessionId, familyId).first<{ id: string }>();
  if (!persisted) throw new Error("Session transaction did not persist the initial generation");

  return {
    sessionId, familyId, accountId, deviceId,
    accessToken: access.token,
    refreshToken: refresh.token,
    accessExpiresAt: expiry.accessExpiresAt,
    refreshIdleExpiresAt: expiry.idleExpiresAt,
    absoluteExpiresAt: expiry.absoluteExpiresAt,
  };
}

export async function authenticateAccessToken(
  database: SessionDatabase,
  presentedToken: string,
  nowSeconds = Math.floor(Date.now() / 1000),
): Promise<AccessAuthentication> {
  assertTimestamp(nowSeconds);
  let tokenHash: string;
  try {
    tokenHash = await hashPresentedSessionToken(presentedToken);
  } catch {
    return { authenticated: false, reason: "INVALID" };
  }

  const row = await database.prepare(
    `SELECT s.id AS session_id, s.family_id, s.account_id, s.device_id,
            s.access_expires_at, s.revoked_at AS session_revoked_at,
            f.revoked_at AS family_revoked_at, f.idle_expires_at,
            f.absolute_expires_at, d.status AS device_status, d.revoked_at AS device_revoked_at,
            a.status AS account_status
       FROM auth_sessions s
       JOIN session_families f ON f.id = s.family_id
       JOIN devices d ON d.id = s.device_id AND d.account_id = s.account_id
       JOIN accounts a ON a.id = s.account_id
      WHERE s.access_token_hash = ?
      LIMIT 1`,
  ).bind(tokenHash).first<{
    session_id: string;
    family_id: string;
    account_id: string;
    device_id: string;
    access_expires_at: number | null;
    session_revoked_at: number | null;
    family_revoked_at: number | null;
    idle_expires_at: number;
    absolute_expires_at: number;
    device_status: string;
    device_revoked_at: number | null;
    account_status: string;
  }>();

  if (!row) return { authenticated: false, reason: "INVALID" };
  if (row.session_revoked_at !== null || row.family_revoked_at !== null) {
    return { authenticated: false, reason: "REVOKED" };
  }
  if (row.account_status !== "ACTIVE") {
    return { authenticated: false, reason: "REVOKED" };
  }
  if (row.device_status !== "ACTIVE" || row.device_revoked_at !== null) {
    return { authenticated: false, reason: "DEVICE_INACTIVE" };
  }
  if (!row.access_expires_at || row.access_expires_at <= nowSeconds ||
      row.idle_expires_at <= nowSeconds || row.absolute_expires_at <= nowSeconds) {
    return { authenticated: false, reason: "EXPIRED" };
  }

  return {
    authenticated: true,
    sessionId: row.session_id,
    familyId: row.family_id,
    accountId: row.account_id,
    deviceId: row.device_id,
    accessExpiresAt: row.access_expires_at,
    absoluteSessionExpiresAt: row.absolute_expires_at,
    idleSessionExpiresAt: row.idle_expires_at,
  };
}

export async function revokeSessionFamily(
  database: SessionDatabase,
  familyId: string,
  reason: string,
  nowSeconds = Math.floor(Date.now() / 1000),
): Promise<boolean> {
  assertIdentifier(familyId, "session family id");
  assertIdentifier(reason, "revocation reason");
  if (reason.length > 64) throw new Error("Invalid revocation reason");
  assertTimestamp(nowSeconds);

  const family = await database.prepare(
    "SELECT id FROM session_families WHERE id = ? AND revoked_at IS NULL",
  ).bind(familyId).first<{ id: string }>();
  if (!family) return false;

  const results = await database.batch([
    database.prepare(
      `UPDATE session_families
          SET revoked_at = ?, revocation_reason = ?
        WHERE id = ? AND revoked_at IS NULL`,
    ).bind(nowSeconds, reason, familyId),
    database.prepare(
      `UPDATE auth_sessions
          SET revoked_at = ?, revocation_reason = ?
        WHERE family_id = ? AND revoked_at IS NULL`,
    ).bind(nowSeconds, reason, familyId),
  ]);
  assertBatchSucceeded(results);
  return true;
}
