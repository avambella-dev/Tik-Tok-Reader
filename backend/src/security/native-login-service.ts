/**
 * Native OAuth handoff state machine.
 *
 * The Android app keeps the PKCE verifier and polling secret. D1 stores only
 * SHA-256 digests for the polling secret and one-time bootstrap credential.
 * This module is intentionally not wired to public routes yet.
 */
export interface NativeLoginStatement {
  bind(...values: unknown[]): NativeLoginStatement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  run(): Promise<{ success?: boolean; meta?: { changes?: number } }>;
}

export interface NativeLoginDatabase {
  prepare(query: string): NativeLoginStatement;
  batch(
    statements: NativeLoginStatement[],
  ): Promise<{ success?: boolean; meta?: { changes?: number } }[]>;
}

export interface CreatedNativeLoginAttempt {
  attemptId: string;
  expiresAt: number;
}

export type NativeLoginStatus =
  | "PENDING"
  | "VERIFIED"
  | "CONSUMED"
  | "CANCELLED"
  | "EXPIRED";

export interface FinalizedNativeLogin {
  bootstrapCredential: string;
  expiresAt: number;
}

export type NativeLoginErrorCode =
  | "INVALID_INPUT"
  | "ATTEMPT_NOT_AVAILABLE"
  | "PKCE_VERIFICATION_FAILED"
  | "BOOTSTRAP_ISSUANCE_FAILED";

export class NativeLoginError extends Error {
  constructor(readonly code: NativeLoginErrorCode) {
    super(code);
    this.name = "NativeLoginError";
  }
}

interface AttemptRow {
  pkce_challenge: string;
  account_id: string;
  status: NativeLoginStatus;
  expires_at: number;
}

const ATTEMPT_TTL_SECONDS = 600;
const BOOTSTRAP_TTL_SECONDS = 60;

function base64Url(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replaceAll("+", "-").replaceAll("/", "_").replace(/=+$/g, "");
}

function randomToken(): string {
  return base64Url(crypto.getRandomValues(new Uint8Array(32)));
}

async function sha256Base64Url(value: string): Promise<string> {
  const bytes = new TextEncoder().encode(value);
  const digest = await crypto.subtle.digest("SHA-256", bytes);
  return base64Url(new Uint8Array(digest));
}

function constantTimeStringEqual(left: string, right: string): boolean {
  const maxLength = Math.max(left.length, right.length);
  let difference = left.length ^ right.length;
  for (let index = 0; index < maxLength; index += 1) {
    difference |= (left.charCodeAt(index) || 0) ^ (right.charCodeAt(index) || 0);
  }
  return difference === 0;
}

function validateTimestamp(nowSeconds: number): void {
  if (!Number.isSafeInteger(nowSeconds) || nowSeconds <= 0) {
    throw new NativeLoginError("INVALID_INPUT");
  }
}

function validateAttemptInput(attemptId: string, pollingSecret: string): void {
  if (typeof attemptId !== "string" ||
      !/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(attemptId) ||
      typeof pollingSecret !== "string" ||
      !/^[A-Za-z0-9_-]{43}$/.test(pollingSecret)) {
    throw new NativeLoginError("INVALID_INPUT");
  }
}

export async function createNativeLoginAttempt(
  database: NativeLoginDatabase,
  pollingSecret: string,
  pkceChallenge: string,
  nowSeconds = Math.floor(Date.now() / 1000),
): Promise<CreatedNativeLoginAttempt> {
  validateTimestamp(nowSeconds);
  if (typeof pollingSecret !== "string" ||
      !/^[A-Za-z0-9_-]{43}$/.test(pollingSecret) ||
      typeof pkceChallenge !== "string" ||
      !/^[A-Za-z0-9_-]{43}$/.test(pkceChallenge)) {
    throw new NativeLoginError("INVALID_INPUT");
  }

  const attemptId = crypto.randomUUID();
  const pollingSecretHash = await sha256Base64Url(pollingSecret);
  const expiresAt = nowSeconds + ATTEMPT_TTL_SECONDS;
  const result = await database.prepare(
    `INSERT INTO native_login_attempts
      (id, polling_secret_hash, pkce_challenge, status, account_id,
       created_at, expires_at, verified_at, consumed_at)
     VALUES (?, ?, ?, 'PENDING', NULL, ?, ?, NULL, NULL)`,
  ).bind(attemptId, pollingSecretHash, pkceChallenge, nowSeconds, expiresAt).run();

  if (result.success === false) {
    throw new NativeLoginError("ATTEMPT_NOT_AVAILABLE");
  }

  return { attemptId, expiresAt };
}

export async function verifyNativeLoginAttempt(
  database: NativeLoginDatabase,
  attemptId: string,
  pollingSecret: string,
  accountId: string,
  nowSeconds = Math.floor(Date.now() / 1000),
): Promise<boolean> {
  validateTimestamp(nowSeconds);
  validateAttemptInput(attemptId, pollingSecret);
  if (typeof accountId !== "string" || accountId.length < 1 || accountId.length > 128) {
    throw new NativeLoginError("INVALID_INPUT");
  }

  const pollingSecretHash = await sha256Base64Url(pollingSecret);
  const row = await database.prepare(
    `UPDATE native_login_attempts
        SET status = 'VERIFIED', account_id = ?, verified_at = ?
      WHERE id = ? AND polling_secret_hash = ? AND status = 'PENDING'
        AND expires_at > ?
        AND EXISTS (SELECT 1 FROM accounts WHERE id = ? AND status = 'ACTIVE')
      RETURNING id`,
  ).bind(accountId, nowSeconds, attemptId, pollingSecretHash, nowSeconds, accountId)
    .first<{ id: string }>();

  return Boolean(row);
}

/**
 * Server-only transition used after the Discord OAuth callback has consumed
 * the linked, state- and browser-bound OAuth transaction and verified role.
 * Never expose this helper through an unauthenticated client route.
 */
export async function verifyNativeLoginAttemptFromOAuth(
  database: NativeLoginDatabase,
  attemptId: string,
  accountId: string,
  nowSeconds = Math.floor(Date.now() / 1000),
): Promise<boolean> {
  validateTimestamp(nowSeconds);
  if (typeof attemptId !== "string" ||
      !/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(attemptId) ||
      typeof accountId !== "string" || accountId.length < 1 || accountId.length > 128) {
    throw new NativeLoginError("INVALID_INPUT");
  }
  const row = await database.prepare(
    `UPDATE native_login_attempts
        SET status = 'VERIFIED', account_id = ?, verified_at = ?
      WHERE id = ? AND status = 'PENDING' AND expires_at > ?
        AND EXISTS (SELECT 1 FROM accounts WHERE id = ? AND status = 'ACTIVE')
      RETURNING id`,
  ).bind(accountId, nowSeconds, attemptId, nowSeconds, accountId)
    .first<{ id: string }>();
  return Boolean(row);
}

export async function cancelNativeLoginAttempt(
  database: NativeLoginDatabase,
  attemptId: string,
  pollingSecret: string,
  nowSeconds = Math.floor(Date.now() / 1000),
): Promise<boolean> {
  validateTimestamp(nowSeconds);
  validateAttemptInput(attemptId, pollingSecret);
  const pollingSecretHash = await sha256Base64Url(pollingSecret);
  const row = await database.prepare(
    `UPDATE native_login_attempts SET status = 'CANCELLED'
      WHERE id = ? AND polling_secret_hash = ?
        AND status IN ('PENDING', 'VERIFIED') AND expires_at > ?
      RETURNING id`,
  ).bind(attemptId, pollingSecretHash, nowSeconds).first<{ id: string }>();
  return Boolean(row);
}

export async function getNativeLoginAttemptStatus(
  database: NativeLoginDatabase,
  attemptId: string,
  pollingSecret: string,
  nowSeconds = Math.floor(Date.now() / 1000),
): Promise<NativeLoginStatus | null> {
  validateTimestamp(nowSeconds);
  validateAttemptInput(attemptId, pollingSecret);
  const pollingSecretHash = await sha256Base64Url(pollingSecret);

  const row = await database.prepare(
    `SELECT status, expires_at FROM native_login_attempts
      WHERE id = ? AND polling_secret_hash = ? LIMIT 1`,
  ).bind(attemptId, pollingSecretHash).first<{
    status: NativeLoginStatus;
    expires_at: number;
  }>();

  if (!row) return null;
  if (row.expires_at <= nowSeconds &&
      (row.status === "PENDING" || row.status === "VERIFIED")) {
    const expired = await database.prepare(
      `UPDATE native_login_attempts SET status = 'EXPIRED'
        WHERE id = ? AND polling_secret_hash = ?
          AND status IN ('PENDING', 'VERIFIED') AND expires_at <= ?
        RETURNING id`,
    ).bind(attemptId, pollingSecretHash, nowSeconds).first<{ id: string }>();
    if (expired) return "EXPIRED";

    // A concurrent cancel/finalize may have won the state transition.
    const current = await database.prepare(
      `SELECT status FROM native_login_attempts
        WHERE id = ? AND polling_secret_hash = ? LIMIT 1`,
    ).bind(attemptId, pollingSecretHash).first<{ status: NativeLoginStatus }>();
    return current?.status ?? null;
  }
  return row.status;
}

export async function finalizeNativeLoginAttempt(
  database: NativeLoginDatabase,
  attemptId: string,
  pollingSecret: string,
  pkceVerifier: string,
  nowSeconds = Math.floor(Date.now() / 1000),
): Promise<FinalizedNativeLogin> {
  validateTimestamp(nowSeconds);
  validateAttemptInput(attemptId, pollingSecret);
  if (typeof pkceVerifier !== "string" ||
      !/^[A-Za-z0-9._~-]{43,128}$/.test(pkceVerifier)) {
    throw new NativeLoginError("INVALID_INPUT");
  }

  const pollingSecretHash = await sha256Base64Url(pollingSecret);
  const attempt = await database.prepare(
    `SELECT pkce_challenge, account_id, status, expires_at
       FROM native_login_attempts
      WHERE id = ? AND polling_secret_hash = ?
      LIMIT 1`,
  ).bind(attemptId, pollingSecretHash).first<AttemptRow>();

  if (!attempt || attempt.status !== "VERIFIED" ||
      attempt.expires_at <= nowSeconds || !attempt.account_id) {
    throw new NativeLoginError("ATTEMPT_NOT_AVAILABLE");
  }

  const presentedChallenge = await sha256Base64Url(pkceVerifier);
  if (!constantTimeStringEqual(presentedChallenge, attempt.pkce_challenge)) {
    throw new NativeLoginError("PKCE_VERIFICATION_FAILED");
  }

  const bootstrapCredential = randomToken();
  const credentialHash = await sha256Base64Url(bootstrapCredential);
  const expiresAt = nowSeconds + BOOTSTRAP_TTL_SECONDS;
  const credentialId = crypto.randomUUID();

  const update = database.prepare(
    `UPDATE native_login_attempts
        SET status = 'CONSUMED', consumed_at = ?
      WHERE id = ? AND polling_secret_hash = ? AND status = 'VERIFIED'
        AND expires_at > ? AND account_id = ?
        AND EXISTS (SELECT 1 FROM accounts WHERE id = ? AND status = 'ACTIVE')`,
  ).bind(nowSeconds, attemptId, pollingSecretHash, nowSeconds, attempt.account_id, attempt.account_id);

  const insert = database.prepare(
    `INSERT INTO native_bootstrap_credentials
      (id, login_attempt_id, account_id, credential_hash, created_at, expires_at, consumed_at)
     SELECT ?, id, account_id, ?, ?, ?, NULL
       FROM native_login_attempts
      WHERE id = ? AND polling_secret_hash = ? AND status = 'CONSUMED'
        AND consumed_at = ? AND expires_at > ? AND account_id = ?
        AND EXISTS (SELECT 1 FROM accounts WHERE id = ? AND status = 'ACTIVE')`,
  ).bind(
    credentialId, credentialHash, nowSeconds, expiresAt,
    attemptId, pollingSecretHash, nowSeconds, nowSeconds, attempt.account_id, attempt.account_id,
  );

  try {
    const results = await database.batch([update, insert]);
    if (!Array.isArray(results) || results.length !== 2 ||
        results.some(result => result?.success === false)) {
      throw new NativeLoginError("BOOTSTRAP_ISSUANCE_FAILED");
    }
  } catch {
    throw new NativeLoginError("BOOTSTRAP_ISSUANCE_FAILED");
  }

  const persisted = await database.prepare(
    `SELECT id FROM native_bootstrap_credentials
      WHERE login_attempt_id = ? AND credential_hash = ? AND consumed_at IS NULL`,
  ).bind(attemptId, credentialHash).first<{ id: string }>();

  if (!persisted) throw new NativeLoginError("BOOTSTRAP_ISSUANCE_FAILED");
  return { bootstrapCredential, expiresAt };
}

export async function consumeNativeBootstrapCredential(
  database: NativeLoginDatabase,
  bootstrapCredential: string,
  nowSeconds = Math.floor(Date.now() / 1000),
): Promise<{ accountId: string } | null> {
  validateTimestamp(nowSeconds);
  if (typeof bootstrapCredential !== "string" ||
      !/^[A-Za-z0-9_-]{43}$/.test(bootstrapCredential)) {
    return null;
  }

  const credentialHash = await sha256Base64Url(bootstrapCredential);
  const row = await database.prepare(
    `UPDATE native_bootstrap_credentials
        SET consumed_at = ?
      WHERE credential_hash = ? AND consumed_at IS NULL AND expires_at > ?
        AND EXISTS (
          SELECT 1 FROM accounts
           WHERE accounts.id = native_bootstrap_credentials.account_id
             AND accounts.status = 'ACTIVE'
        )
      RETURNING account_id`,
  ).bind(nowSeconds, credentialHash, nowSeconds).first<{ account_id: string }>();

  return row ? { accountId: row.account_id } : null;
}
