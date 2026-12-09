/**
 * Recovery-code issuance and one-time verification.
 *
 * Raw codes are returned only by the issuance call. D1 stores a versioned
 * HMAC verifier; callers must enforce account/IP/device rate limits before
 * invoking verification.
 */
export interface RecoveryStatement {
  bind(...values: unknown[]): RecoveryStatement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
}

export interface RecoveryDatabase {
  prepare(query: string): RecoveryStatement;
  batch(
    statements: RecoveryStatement[],
  ): Promise<{ success?: boolean; meta?: { changes?: number } }[]>;
}

export interface RecoveryCodeKeyRing {
  currentVersion: number;
  keys: Readonly<Record<number, Uint8Array>>;
}

export interface IssuedRecoveryCodes {
  codes: string[];
  keyVersion: number;
  issuedAt: number;
}

export class RecoveryCodeError extends Error {
  constructor(readonly code: "INVALID_INPUT" | "KEY_CONFIGURATION_INVALID" | "ACCOUNT_NOT_ACTIVE" | "ISSUANCE_FAILED") {
    super(code);
    this.name = "RecoveryCodeError";
  }
}

const CODE_ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ";
const CODE_PREFIX = "TTR";
const CODE_COUNT = 10;

function base64Url(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

function encodeBase32(bytes: Uint8Array): string {
  let buffer = 0;
  let bits = 0;
  let output = "";
  for (const byte of bytes) {
    buffer = (buffer << 8) | byte;
    bits += 8;
    while (bits >= 5) {
      bits -= 5;
      output += CODE_ALPHABET[(buffer >>> bits) & 31];
    }
  }
  if (bits > 0) output += CODE_ALPHABET[(buffer << (5 - bits)) & 31];
  return output;
}

function normalizeCode(value: string): string | null {
  if (typeof value !== "string" || value.length > 64) return null;
  const normalized = value.toUpperCase().replace(/[ -]/g, "");
  return /^TTR[0-9A-HJKMNP-TV-Z]{26}$/.test(normalized) ? normalized : null;
}

function validateKeyRing(keyRing: RecoveryCodeKeyRing): void {
  if (!keyRing || !Number.isSafeInteger(keyRing.currentVersion) ||
      keyRing.currentVersion < 1 || !keyRing.keys ||
      !(keyRing.keys[keyRing.currentVersion] instanceof Uint8Array) ||
      keyRing.keys[keyRing.currentVersion].byteLength !== 32) {
    throw new RecoveryCodeError("KEY_CONFIGURATION_INVALID");
  }
  for (const [versionText, key] of Object.entries(keyRing.keys)) {
    const version = Number(versionText);
    if (!Number.isSafeInteger(version) || version < 1 ||
        !(key instanceof Uint8Array) || key.byteLength !== 32) {
      throw new RecoveryCodeError("KEY_CONFIGURATION_INVALID");
    }
  }
}

function validateNow(nowSeconds: number): void {
  if (!Number.isSafeInteger(nowSeconds) || nowSeconds <= 0) {
    throw new RecoveryCodeError("INVALID_INPUT");
  }
}

function toArrayBuffer(bytes: Uint8Array): ArrayBuffer {
  const buffer = new ArrayBuffer(bytes.byteLength);
  new Uint8Array(buffer).set(bytes);
  return buffer;
}

async function verifier(code: string, key: Uint8Array): Promise<string> {
  const cryptoKey = await crypto.subtle.importKey(
    "raw", toArrayBuffer(key), { name: "HMAC", hash: "SHA-256" }, false, ["sign"],
  );
  const payload = new TextEncoder().encode(`TikTokReader recovery code v1\0${code}`);
  const digest = new Uint8Array(await crypto.subtle.sign("HMAC", cryptoKey, toArrayBuffer(payload)));
  return base64Url(digest);
}

function newCode(): string {
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  const body = encodeBase32(bytes);
  return `${CODE_PREFIX}-${body.match(/.{1,5}/g)!.join("-")}`;
}

/**
 * Replaces the account's unused recovery-code batch atomically.
 * The ten plaintext codes are returned once and must never be logged or stored.
 */
export async function issueRecoveryCodes(
  database: RecoveryDatabase,
  accountId: string,
  keyRing: RecoveryCodeKeyRing,
  nowSeconds = Math.floor(Date.now() / 1000),
): Promise<IssuedRecoveryCodes> {
  validateNow(nowSeconds);
  validateKeyRing(keyRing);
  if (typeof accountId !== "string" || accountId.length < 1 || accountId.length > 128) {
    throw new RecoveryCodeError("INVALID_INPUT");
  }

  const account = await database.prepare(
    "SELECT id FROM accounts WHERE id = ? AND status = 'ACTIVE' " +
    "AND NOT EXISTS (SELECT 1 FROM account_recoveries WHERE account_id = accounts.id " +
    "AND status IN ('REQUESTED','IDENTITY_VERIFICATION','PENDING_WAIT','MANUAL_REVIEW','APPROVED','FROZEN'))",
  ).bind(accountId).first<{ id: string }>();
  if (!account) throw new RecoveryCodeError("ACCOUNT_NOT_ACTIVE");

  const rawCodes = Array.from({ length: CODE_COUNT }, newCode);
  const key = keyRing.keys[keyRing.currentVersion];
  const hashes = await Promise.all(rawCodes.map(code => verifier(normalizeCode(code)!, key)));
  const invalidate = database.prepare(
    `UPDATE recovery_codes SET invalidated_at = ?
      WHERE account_id = ? AND used_at IS NULL AND invalidated_at IS NULL
        AND EXISTS (SELECT 1 FROM accounts WHERE id = ? AND status = 'ACTIVE')
        AND NOT EXISTS (SELECT 1 FROM account_recoveries WHERE account_id = ? 
          AND status IN ('REQUESTED','IDENTITY_VERIFICATION','PENDING_WAIT','MANUAL_REVIEW','APPROVED','FROZEN'))`,
  ).bind(nowSeconds, accountId, accountId, accountId);
  const inserts = hashes.map(hash => database.prepare(
    `INSERT INTO recovery_codes
      (id, account_id, code_hash, created_at, used_at, invalidated_at, verifier_key_version)
     SELECT ?, id, ?, ?, NULL, NULL, ?
       FROM accounts WHERE id = ? AND status = 'ACTIVE'
         AND NOT EXISTS (SELECT 1 FROM account_recoveries WHERE account_id = accounts.id
           AND status IN ('REQUESTED','IDENTITY_VERIFICATION','PENDING_WAIT','MANUAL_REVIEW','APPROVED','FROZEN'))`,
  ).bind(crypto.randomUUID(), hash, nowSeconds, keyRing.currentVersion, accountId));

  let results: { success?: boolean; meta?: { changes?: number } }[];
  try {
    results = await database.batch([invalidate, ...inserts]);
  } catch {
    throw new RecoveryCodeError("ISSUANCE_FAILED");
  }
  if (!Array.isArray(results) || results.length !== CODE_COUNT + 1 ||
      results.some((result, index) =>
        result?.success === false || (index > 0 && result?.meta?.changes !== 1))) {
    throw new RecoveryCodeError("ISSUANCE_FAILED");
  }

  return { codes: rawCodes, keyVersion: keyRing.currentVersion, issuedAt: nowSeconds };
}

/**
 * Atomically consumes a matching code. Returns its account ID once, or null
 * for malformed, unknown, expired-by-regeneration, invalidated, or used codes.
 */

/** Looks up a valid code without consuming it; consumption is bound to the recovery-start D1 batch. */
export async function findRecoveryCodeOwner(
  database: RecoveryDatabase,
  presentedCode: string,
  keyRing: RecoveryCodeKeyRing,
): Promise<{ accountId: string; keyVersion: number; codeHash: string } | null> {
  validateKeyRing(keyRing);
  const code = normalizeCode(presentedCode);
  if (!code) return null;
  const versions = Object.keys(keyRing.keys).map(Number).sort((a, b) => b - a);
  for (const version of versions) {
    const codeHash = await verifier(code, keyRing.keys[version]);
    const row = await database.prepare(
      "SELECT account_id FROM recovery_codes WHERE code_hash=? AND verifier_key_version=? " +
      "AND used_at IS NULL AND invalidated_at IS NULL " +
      "AND EXISTS (SELECT 1 FROM accounts WHERE id=recovery_codes.account_id AND status='ACTIVE')"
    ).bind(codeHash, version).first<{ account_id: string }>();
    if (row) return { accountId: row.account_id, keyVersion: version, codeHash };
  }
  return null;
}

export async function consumeRecoveryCode(
  database: RecoveryDatabase,
  presentedCode: string,
  keyRing: RecoveryCodeKeyRing,
  nowSeconds = Math.floor(Date.now() / 1000),
): Promise<{ accountId: string; keyVersion: number } | null> {
  validateNow(nowSeconds);
  validateKeyRing(keyRing);
  const code = normalizeCode(presentedCode);
  if (!code) return null;

  const versions = Object.keys(keyRing.keys).map(Number).sort((a, b) => b - a);
  for (const version of versions) {
    const hash = await verifier(code, keyRing.keys[version]);
    const row = await database.prepare(
      `UPDATE recovery_codes SET used_at = ?
        WHERE code_hash = ? AND verifier_key_version = ?
          AND used_at IS NULL AND invalidated_at IS NULL
          AND EXISTS (SELECT 1 FROM accounts WHERE id = recovery_codes.account_id AND status = 'ACTIVE')
        RETURNING account_id`,
    ).bind(nowSeconds, hash, version).first<{ account_id: string }>();
    if (row) return { accountId: row.account_id, keyVersion: version };
  }
  return null;
}
