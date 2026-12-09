/**
 * Atomic refresh-token rotation for first-party Tik Tok Reader sessions.
 *
 * D1 is the source of truth. Raw tokens are returned only after the rotation
 * and encrypted idempotency response have been committed successfully.
 */
import {
  hashPresentedSessionToken,
  issueOpaqueSessionToken,
} from "./session-tokens";
import {
  decryptIdempotentResponse,
  encryptIdempotentResponse,
} from "./idempotency-encryption";

interface D1Result {
  success?: boolean;
  meta?: { changes?: number };
}
interface D1Statement {
  bind(...values: unknown[]): D1Statement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  run(): Promise<D1Result>;
}
export interface RefreshDatabase {
  prepare(query: string): D1Statement;
  batch<T = D1Result>(statements: D1Statement[]): Promise<T[]>;
}
export interface RotatedSession {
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
export type RefreshRotationResult =
  | { ok: true; session: RotatedSession; replayed: boolean }
  | { ok: false; reason: "INVALID" | "EXPIRED" | "REVOKED" | "IDEMPOTENCY_CONFLICT" | "IN_PROGRESS" | "REPLAY_DETECTED" };

interface RefreshRow {
  id: string;
  family_id: string;
  account_id: string;
  device_id: string;
  device_key_thumbprint: string;
  generation: number;
  consumed_at: number | null;
  rotation_id: string | null;
  revoked_at: number | null;
  session_expires_at: number;
  family_revoked_at: number | null;
  idle_expires_at: number;
  absolute_expires_at: number;
  device_status: string;
  device_revoked_at: number | null;
  account_status: string;
}
interface RotationRequestRow {
  id: string;
  request_digest: string;
  response_ciphertext: string | null;
  status: "PROCESSING" | "COMPLETED" | "FAILED";
  expires_at: number;
}
interface StoredRotationResponse {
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

const IDEMPOTENCY_WINDOW_SECONDS = 120;
const ACCESS_TTL_SECONDS = 600;
const REFRESH_IDLE_TTL_SECONDS = 30 * 86400;
const KEY_PATTERN = /^[A-Za-z0-9_-]{22,128}$/;

function assertNow(now: number): void {
  if (!Number.isSafeInteger(now) || now <= 0) throw new Error("Invalid server timestamp");
}
function assertBatch(results: D1Result[]): void {
  if (!Array.isArray(results) || results.some((result) => result?.success === false)) {
    throw new Error("Refresh rotation transaction failed");
  }
}
async function hashText(value: string): Promise<string> {
  const bytes = new TextEncoder().encode(value);
  const digest = new Uint8Array(await crypto.subtle.digest("SHA-256", bytes));
  let binary = "";
  for (const byte of digest) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

async function recordReplayAndRevoke(
  database: RefreshDatabase,
  row: RefreshRow,
  now: number,
): Promise<void> {
  const incidentId = crypto.randomUUID();
  const auditId = crypto.randomUUID();
  const correlationId = crypto.randomUUID();
  const results = await database.batch([
    database.prepare(
      `UPDATE session_families
          SET revoked_at = COALESCE(revoked_at, ?),
              revocation_reason = 'REFRESH_TOKEN_REPLAY'
        WHERE id = ?`,
    ).bind(now, row.family_id),
    database.prepare(
      `UPDATE auth_sessions
          SET revoked_at = COALESCE(revoked_at, ?),
              revocation_reason = 'REFRESH_TOKEN_REPLAY'
        WHERE family_id = ?`,
    ).bind(now, row.family_id),
    database.prepare(
      `INSERT OR IGNORE INTO security_incidents
        (id, dedupe_key, severity, status, source, summary, opened_at)
       VALUES (?, ?, 'HIGH', 'OPEN', 'SESSION_REFRESH',
         'Refresh token reuse detected; affected session family revoked.', ?)`,
    ).bind(incidentId, `SESSION_REFRESH_REPLAY:${row.family_id}`, now),
    database.prepare(
      `INSERT INTO audit_events
        (id, actor_type, actor_id, target_account_id, action, result,
         reason_code, correlation_id, created_at, metadata_json)
       VALUES (?, 'SYSTEM', NULL, ?, 'SESSION_REFRESH_REPLAY_DETECTED',
         'DENIED', 'REFRESH_TOKEN_REPLAY', ?, ?,
         '{"familyRevoked":true}')`,
    ).bind(auditId, row.account_id, correlationId, now),
  ]);
  assertBatch(results);
}

function responseFromStored(value: StoredRotationResponse): RotatedSession {
  return { ...value };
}

/**
 * Rotates one current refresh generation. A matching idempotency key and
 * request digest inside 120 seconds returns the exact encrypted response.
 * Reuse of a consumed refresh token under a different key revokes only its
 * family and records both an audit event and a security incident.
 */
export async function rotateRefreshToken(
  database: RefreshDatabase,
  presentedRefreshToken: string,
  idempotencyKey: string,
  expectedDeviceId: string,
  expectedDeviceKeyThumbprint: string,
  encryptionSecret: string,
  nowSeconds = Math.floor(Date.now() / 1000),
): Promise<RefreshRotationResult> {
  assertNow(nowSeconds);
  if (typeof idempotencyKey !== "string" || !KEY_PATTERN.test(idempotencyKey) ||
      typeof expectedDeviceId !== "string" || !/^[A-Za-z0-9_-]{1,128}$/.test(expectedDeviceId) ||
      typeof expectedDeviceKeyThumbprint !== "string" ||
      expectedDeviceKeyThumbprint.length < 16 || expectedDeviceKeyThumbprint.length > 128) {
    return { ok: false, reason: "INVALID" };
  }

  let refreshHash: string;
  try {
    refreshHash = await hashPresentedSessionToken(presentedRefreshToken);
  } catch {
    return { ok: false, reason: "INVALID" };
  }

  const row = await database.prepare(
    `SELECT s.id, s.family_id, s.account_id, s.device_id, s.generation,
            s.consumed_at, s.rotation_id, s.revoked_at,
            s.expires_at AS session_expires_at,
            f.revoked_at AS family_revoked_at, f.idle_expires_at,
            f.absolute_expires_at, k.key_thumbprint AS device_key_thumbprint,
            d.status AS device_status,
            d.revoked_at AS device_revoked_at, a.status AS account_status
       FROM auth_sessions s
       JOIN session_families f ON f.id = s.family_id
       JOIN devices d ON d.id = s.device_id AND d.account_id = s.account_id
       JOIN device_key_history k ON k.device_id = d.id AND k.status = 'ACTIVE'
       JOIN accounts a ON a.id = s.account_id
      WHERE s.refresh_token_hash = ?
      LIMIT 1`,
  ).bind(refreshHash).first<RefreshRow>();

  if (!row || row.device_id !== expectedDeviceId ||
      row.device_key_thumbprint !== expectedDeviceKeyThumbprint) {
    return { ok: false, reason: "INVALID" };
  }

  if (row.revoked_at !== null || row.family_revoked_at !== null ||
      row.account_status !== "ACTIVE" || row.device_status !== "ACTIVE" ||
      row.device_revoked_at !== null) {
    return { ok: false, reason: "REVOKED" };
  }

  if (row.session_expires_at <= nowSeconds ||
      row.idle_expires_at <= nowSeconds ||
      row.absolute_expires_at <= nowSeconds) {
    return { ok: false, reason: "EXPIRED" };
  }

  const keyHash = await hashText(idempotencyKey);
  const requestDigest = await hashText(`refresh-rotation:v1:${refreshHash}:${row.device_id}`);
  const existing = await database.prepare(
    `SELECT id, request_digest, response_ciphertext, status, expires_at
       FROM refresh_rotation_requests
      WHERE family_id = ? AND idempotency_key_hash = ?
      LIMIT 1`,
  ).bind(row.family_id, keyHash).first<RotationRequestRow>();

  if (existing && existing.expires_at > nowSeconds) {
    if (existing.request_digest !== requestDigest) {
      return { ok: false, reason: "IDEMPOTENCY_CONFLICT" };
    }
    if (existing.status === "COMPLETED" && existing.response_ciphertext) {
      try {
        const stored = await decryptIdempotentResponse<StoredRotationResponse>(
          existing.response_ciphertext,
          encryptionSecret,
          {
            familyId: row.family_id,
            rotationRequestId: existing.id,
            requestDigest,
            expiresAt: existing.expires_at,
          },
        );
        return { ok: true, session: responseFromStored(stored), replayed: true };
      } catch {
        // A corrupted or undecryptable record must never trigger a new rotation.
        return { ok: false, reason: "REVOKED" };
      }
    }
    return { ok: false, reason: existing.status === "PROCESSING" ? "IN_PROGRESS" : "REVOKED" };
  }

  if (row.consumed_at !== null) {
    await recordReplayAndRevoke(database, row, nowSeconds);
    return { ok: false, reason: "REPLAY_DETECTED" };
  }

  const rotationId = crypto.randomUUID();
  const newSessionId = crypto.randomUUID();
  const access = await issueOpaqueSessionToken();
  const refresh = await issueOpaqueSessionToken();
  const accessExpiresAt = Math.min(nowSeconds + ACCESS_TTL_SECONDS, row.absolute_expires_at);
  const refreshIdleExpiresAt = Math.min(nowSeconds + REFRESH_IDLE_TTL_SECONDS, row.absolute_expires_at);

  const storedResponse: StoredRotationResponse = {
    sessionId: newSessionId,
    familyId: row.family_id,
    accountId: row.account_id,
    deviceId: row.device_id,
    accessToken: access.token,
    refreshToken: refresh.token,
    accessExpiresAt,
    refreshIdleExpiresAt,
    absoluteExpiresAt: row.absolute_expires_at,
  };
  const context = {
    familyId: row.family_id,
    rotationRequestId: rotationId,
    requestDigest,
    expiresAt: nowSeconds + IDEMPOTENCY_WINDOW_SECONDS,
  };
  const encryptedResponse = await encryptIdempotentResponse(storedResponse, encryptionSecret, context);

  // Reservation is unique per family + key. D1 batch is transactional; only
  // the request that inserted the reservation is allowed to rotate.
  const reserve = await database.batch([
    database.prepare(
      "DELETE FROM refresh_rotation_requests WHERE family_id = ? AND expires_at <= ?",
    ).bind(row.family_id, nowSeconds),
    database.prepare(
      `INSERT OR IGNORE INTO refresh_rotation_requests
        (id, family_id, idempotency_key_hash, request_digest, resulting_session_id,
         response_ciphertext, status, created_at, expires_at)
       VALUES (?, ?, ?, ?, NULL, NULL, 'PROCESSING', ?, ?)`,
    ).bind(rotationId, row.family_id, keyHash, requestDigest, nowSeconds, context.expiresAt),
  ]);
  assertBatch(reserve);
  if (reserve[1]?.meta?.changes !== 1) {
    const winner = await database.prepare(
      `SELECT id, request_digest, response_ciphertext, status, expires_at
         FROM refresh_rotation_requests
        WHERE family_id = ? AND idempotency_key_hash = ? LIMIT 1`,
    ).bind(row.family_id, keyHash).first<RotationRequestRow>();
    if (!winner || winner.request_digest !== requestDigest) {
      return { ok: false, reason: "IDEMPOTENCY_CONFLICT" };
    }
    if (winner.status === "COMPLETED" && winner.response_ciphertext && winner.expires_at > nowSeconds) {
      const stored = await decryptIdempotentResponse<StoredRotationResponse>(
        winner.response_ciphertext, encryptionSecret,
        { familyId: row.family_id, rotationRequestId: winner.id, requestDigest, expiresAt: winner.expires_at },
      );
      return { ok: true, session: responseFromStored(stored), replayed: true };
    }
    return { ok: false, reason: "IN_PROGRESS" };
  }

  const results = await database.batch([
    database.prepare(
      \`UPDATE auth_sessions
          SET consumed_at = ?, rotation_id = ?
        WHERE id = ? AND family_id = ? AND refresh_token_hash = ?
          AND consumed_at IS NULL AND revoked_at IS NULL AND expires_at > ?
          AND EXISTS (
            SELECT 1 FROM session_families f
            JOIN devices d ON d.id = f.device_id
            JOIN accounts a ON a.id = f.account_id
            WHERE f.id = ? AND f.revoked_at IS NULL
              AND f.idle_expires_at > ? AND f.absolute_expires_at > ?
              AND d.status = 'ACTIVE' AND d.revoked_at IS NULL
              AND a.status = 'ACTIVE'
              AND EXISTS (
                SELECT 1 FROM device_key_history k
                WHERE k.device_id = d.id AND k.status = 'ACTIVE'
                  AND k.key_thumbprint = ?
              )
          )
          AND EXISTS (
            SELECT 1 FROM refresh_rotation_requests
            WHERE id = ? AND family_id = ? AND status = 'PROCESSING'
          )\`,
    ).bind(
      nowSeconds, rotationId, row.id, row.family_id, refreshHash, nowSeconds,
      row.family_id, nowSeconds, nowSeconds, expectedDeviceKeyThumbprint,
      rotationId, row.family_id,
    ),
    database.prepare(
      \`INSERT INTO auth_sessions
        (id, account_id, device_id, refresh_token_hash, created_at, expires_at,
         last_rotated_at, revoked_at, replaced_by_session_id, family_id,
         generation, parent_session_id, consumed_at, rotation_id,
         revocation_reason, absolute_expires_at, access_token_hash, access_expires_at)
       SELECT ?, ?, ?, ?, ?, ?, ?, NULL, NULL, ?, ?, ?, NULL, NULL,
              NULL, ?, ?, ?
        WHERE EXISTS (
          SELECT 1 FROM auth_sessions
           WHERE id = ? AND family_id = ? AND consumed_at = ?
             AND rotation_id = ? AND replaced_by_session_id IS NULL
        )
          AND EXISTS (
            SELECT 1 FROM session_families f
            JOIN devices d ON d.id = f.device_id
            JOIN accounts a ON a.id = f.account_id
           WHERE f.id = ? AND f.revoked_at IS NULL
             AND f.idle_expires_at > ? AND f.absolute_expires_at > ?
             AND d.status = 'ACTIVE' AND d.revoked_at IS NULL
             AND a.status = 'ACTIVE'
             AND EXISTS (
               SELECT 1 FROM device_key_history k
                WHERE k.device_id = d.id AND k.status = 'ACTIVE'
                  AND k.key_thumbprint = ?
             )
        )\`,
    ).bind(
      newSessionId, row.account_id, row.device_id, refresh.tokenHash,
      nowSeconds, refreshIdleExpiresAt, nowSeconds, row.family_id,
      row.generation + 1, row.id, row.absolute_expires_at,
      access.tokenHash, accessExpiresAt, row.id, row.family_id,
      nowSeconds, rotationId, row.family_id, nowSeconds, nowSeconds,
      expectedDeviceKeyThumbprint,
    ),
    database.prepare(
      \`UPDATE auth_sessions
          SET replaced_by_session_id = ?
        WHERE id = ? AND family_id = ? AND consumed_at = ?
          AND rotation_id = ? AND replaced_by_session_id IS NULL
          AND EXISTS (
            SELECT 1 FROM auth_sessions
            WHERE id = ? AND family_id = ? AND parent_session_id = ?
          )\`,
    ).bind(newSessionId, row.id, row.family_id, nowSeconds, rotationId,
      newSessionId, row.family_id, row.id),
    database.prepare(
      \`UPDATE session_families
          SET last_activity_at = ?, idle_expires_at = ?
        WHERE id = ? AND revoked_at IS NULL
          AND EXISTS (SELECT 1 FROM auth_sessions WHERE id = ? AND family_id = ?)\`,
    ).bind(nowSeconds, refreshIdleExpiresAt, row.family_id, newSessionId, row.family_id),
    database.prepare(
      \`UPDATE refresh_rotation_requests
          SET resulting_session_id = ?, response_ciphertext = ?, status = 'COMPLETED'
        WHERE id = ? AND family_id = ? AND status = 'PROCESSING'
          AND EXISTS (SELECT 1 FROM auth_sessions WHERE id = ? AND family_id = ?)\`,
    ).bind(newSessionId, encryptedResponse, rotationId, row.family_id, newSessionId, row.family_id),
  ]);
  assertBatch(results);

  const committed = await database.prepare(
    `SELECT id, request_digest, response_ciphertext, status, expires_at
       FROM refresh_rotation_requests WHERE id = ? AND family_id = ? LIMIT 1`,
  ).bind(rotationId, row.family_id).first<RotationRequestRow>();

  if (!committed || committed.status !== "COMPLETED" || !committed.response_ciphertext) {
    const current = await database.prepare(
      "SELECT consumed_at, rotation_id FROM auth_sessions WHERE id = ? AND family_id = ?",
    ).bind(row.id, row.family_id).first<{ consumed_at: number | null; rotation_id: string | null }>();
    if (current?.consumed_at !== null && current?.consumed_at !== undefined &&
        current.rotation_id !== rotationId) {
      await recordReplayAndRevoke(database, row, nowSeconds);
      return { ok: false, reason: "REPLAY_DETECTED" };
    }
    await database.batch([
      database.prepare(
        "UPDATE refresh_rotation_requests SET status = 'FAILED' WHERE id = ? AND status = 'PROCESSING'",
      ).bind(rotationId),
    ]);
    return { ok: false, reason: "EXPIRED" };
  }

  return { ok: true, session: responseFromStored(storedResponse), replayed: false };
}
