import type { PublicP256Jwk } from "./device-registration-service";

interface Result { success?: boolean; meta?: { changes?: number } }
interface Statement {
  bind(...values: unknown[]): Statement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  run(): Promise<Result>;
}
export interface DeviceKeyRotationDatabase {
  prepare(query: string): Statement;
  batch<T = Result>(statements: Statement[]): Promise<T[]>;
}
export interface KeyRotationChallenge {
  challengeId: string;
  challenge: string;
  expiresAt: number;
}
export interface KeyRotationInput {
  challengeId: string;
  challenge: string;
  publicKey: PublicP256Jwk;
  timestamp: number;
  idempotencyKey: string;
  proof: string;
}
export interface KeyRotationResult {
  deviceId: string;
  keyThumbprint: string;
  status: "ROTATED";
  rotatedAt: number;
}
export type KeyRotationErrorCode =
  | "INVALID_INPUT" | "DEVICE_NOT_ACTIVE" | "CHALLENGE_NOT_AVAILABLE"
  | "INVALID_PROOF" | "IDEMPOTENCY_CONFLICT" | "KEY_ALREADY_REGISTERED"
  | "ROTATION_FAILED";
export class KeyRotationError extends Error {
  constructor(readonly code: KeyRotationErrorCode) {
    super(code); this.name = "KeyRotationError";
  }
}
const TOKEN = /^[A-Za-z0-9_-]{43}$/;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const B64 = /^[A-Za-z0-9_-]+$/;
const TTL = 120;

function encode(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}
function decode(value: string): Uint8Array {
  if (typeof value !== "string" || !B64.test(value) || value.length % 4 === 1) {
    throw new KeyRotationError("INVALID_INPUT");
  }
  const normalized = value.replace(/-/g, "+").replace(/_/g, "/");
  const bytes = Uint8Array.from(atob(normalized + "=".repeat((4 - normalized.length % 4) % 4)),
    c => c.charCodeAt(0));
  if (encode(bytes) !== value) throw new KeyRotationError("INVALID_INPUT");
  return bytes;
}
function ab(bytes: Uint8Array): ArrayBuffer {
  return bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength) as ArrayBuffer;
}
async function sha(value: string): Promise<string> {
  return encode(new Uint8Array(await crypto.subtle.digest("SHA-256", ab(new TextEncoder().encode(value)))));
}
function validateJwk(value: PublicP256Jwk): PublicP256Jwk {
  if (!value || typeof value !== "object" ||
      Object.keys(value).sort().join(",") !== "crv,kty,x,y" ||
      value.kty !== "EC" || value.crv !== "P-256" ||
      decode(value.x).byteLength !== 32 || decode(value.y).byteLength !== 32) {
    throw new KeyRotationError("INVALID_INPUT");
  }
  return { kty: "EC", crv: "P-256", x: value.x, y: value.y };
}
async function thumbprint(jwk: PublicP256Jwk): Promise<string> {
  return sha(JSON.stringify({ crv: "P-256", kty: "EC", x: jwk.x, y: jwk.y }));
}
async function verifyProof(jwk: PublicP256Jwk, proof: string, payload: string): Promise<boolean> {
  try {
    const signature = decode(proof);
    if (signature.byteLength !== 64) return false;
    const key = await crypto.subtle.importKey("jwk",
      { ...jwk, ext: true, key_ops: ["verify"] },
      { name: "ECDSA", namedCurve: "P-256" }, false, ["verify"]);
    return crypto.subtle.verify({ name: "ECDSA", hash: "SHA-256" }, key, ab(signature),
      ab(new TextEncoder().encode(payload)));
  } catch { return false; }
}
function validateNow(now: number): void {
  if (!Number.isSafeInteger(now) || now <= 0) throw new KeyRotationError("INVALID_INPUT");
}

export async function createKeyRotationChallenge(
  db: DeviceKeyRotationDatabase, accountId: string, deviceId: string, now = Math.floor(Date.now() / 1000),
): Promise<KeyRotationChallenge> {
  validateNow(now);
  const active = await db.prepare(
    "SELECT d.id FROM devices d JOIN accounts a ON a.id=d.account_id " +
    "JOIN device_key_history k ON k.device_id=d.id " +
    "WHERE d.id=? AND d.account_id=? AND d.status='ACTIVE' AND d.revoked_at IS NULL " +
    "AND a.status='ACTIVE' AND k.status='ACTIVE' LIMIT 1"
  ).bind(deviceId, accountId).first<{ id: string }>();
  if (!active) throw new KeyRotationError("DEVICE_NOT_ACTIVE");
  const challenge = encode(crypto.getRandomValues(new Uint8Array(32)));
  const challengeHash = await sha(challenge);
  const challengeId = crypto.randomUUID();
  const expiresAt = now + TTL;
  const inserted = await db.prepare(
    "INSERT INTO device_challenges (id,account_id,device_id,challenge_hash,purpose,created_at,expires_at,consumed_at) " +
    "SELECT ?,?,?,?,'KEY_ROTATION',?,?,NULL WHERE EXISTS (" +
    "SELECT 1 FROM devices d JOIN accounts a ON a.id=d.account_id " +
    "JOIN device_key_history k ON k.device_id=d.id WHERE d.id=? AND d.account_id=? " +
    "AND d.status='ACTIVE' AND d.revoked_at IS NULL AND a.status='ACTIVE' AND k.status='ACTIVE') " +
    "RETURNING id"
  ).bind(challengeId, accountId, deviceId, challengeHash, now, expiresAt, deviceId, accountId)
    .first<{ id: string }>();
  if (!inserted) throw new KeyRotationError("CHALLENGE_NOT_AVAILABLE");
  return { challengeId, challenge, expiresAt };
}

export async function rotateDeviceKey(
  db: DeviceKeyRotationDatabase, accountId: string, deviceId: string, authenticatedThumbprint: string,
  input: KeyRotationInput, now = Math.floor(Date.now() / 1000),
): Promise<KeyRotationResult> {
  validateNow(now);
  if (!UUID.test(input.challengeId) || !TOKEN.test(input.challenge) ||
      !Number.isSafeInteger(input.timestamp) || Math.abs(now - input.timestamp) > 120 ||
      typeof input.idempotencyKey !== "string" || !/^[A-Za-z0-9_-]{22,86}$/.test(input.idempotencyKey) ||
      typeof input.proof !== "string") throw new KeyRotationError("INVALID_INPUT");

  const jwk = validateJwk(input.publicKey);
  const nextThumbprint = await thumbprint(jwk);
  const proofPayload = JSON.stringify([
    "TikTokReader device key rotation v1", deviceId, input.challengeId, input.challenge,
    nextThumbprint, input.timestamp, input.idempotencyKey,
  ]);
  if (!await verifyProof(jwk, input.proof, proofPayload)) throw new KeyRotationError("INVALID_PROOF");

  const challengeHash = await sha(input.challenge);
  const idempotencyHash = await sha(input.idempotencyKey);
  const requestDigest = await sha(JSON.stringify([proofPayload, JSON.stringify(jwk)]));
  const prior = await db.prepare(
    "SELECT request_digest,new_key_thumbprint,status,completed_at FROM device_key_rotation_requests " +
    "WHERE account_id=? AND device_id=? AND idempotency_key_hash=?"
  ).bind(accountId, deviceId, idempotencyHash).first<{
    request_digest: string; new_key_thumbprint: string; status: string; completed_at: number | null;
  }>();
  if (prior) {
    if (prior.request_digest !== requestDigest) throw new KeyRotationError("IDEMPOTENCY_CONFLICT");
    if (prior.status === "COMPLETED" && prior.new_key_thumbprint === authenticatedThumbprint &&
        prior.completed_at !== null) {
      return { deviceId, keyThumbprint: prior.new_key_thumbprint, status: "ROTATED", rotatedAt: prior.completed_at };
    }
    throw new KeyRotationError("CHALLENGE_NOT_AVAILABLE");
  }
  if (nextThumbprint === authenticatedThumbprint) throw new KeyRotationError("KEY_ALREADY_REGISTERED");

  const binding = await db.prepare(
    "SELECT c.account_id,c.device_id,c.consumed_at,c.expires_at,k.key_thumbprint " +
    "FROM device_challenges c JOIN devices d ON d.id=c.device_id " +
    "JOIN device_key_history k ON k.device_id=d.id AND k.status='ACTIVE' " +
    "JOIN accounts a ON a.id=d.account_id " +
    "WHERE c.id=? AND c.challenge_hash=? AND c.purpose='KEY_ROTATION' " +
    "AND c.account_id=? AND c.device_id=? AND d.status='ACTIVE' AND d.revoked_at IS NULL AND a.status='ACTIVE'"
  ).bind(input.challengeId, challengeHash, accountId, deviceId).first<{
    account_id: string; device_id: string; consumed_at: number | null; expires_at: number; key_thumbprint: string;
  }>();
  if (!binding || binding.consumed_at !== null || binding.expires_at <= now ||
      binding.key_thumbprint !== authenticatedThumbprint) {
    throw new KeyRotationError("CHALLENGE_NOT_AVAILABLE");
  }

  const requestId = crypto.randomUUID();
  const newKeyId = crypto.randomUUID();
  const jwkJson = JSON.stringify(jwk);
  const statements = [
    db.prepare(
      "INSERT INTO device_key_rotation_requests (id,account_id,device_id,challenge_id,idempotency_key_hash," +
      "request_digest,old_key_thumbprint,new_key_thumbprint,status,created_at,completed_at,expires_at) " +
      "SELECT ?,?,?,?,?,?,?,?,'PROCESSING',?,NULL,? WHERE EXISTS (" +
      "SELECT 1 FROM device_challenges c JOIN devices d ON d.id=c.device_id " +
      "JOIN device_key_history k ON k.device_id=d.id AND k.status='ACTIVE' " +
      "WHERE c.id=? AND c.account_id=? AND c.device_id=? AND c.purpose='KEY_ROTATION' " +
      "AND c.challenge_hash=? AND c.consumed_at IS NULL AND c.expires_at>? " +
      "AND k.key_thumbprint=? AND d.status='ACTIVE' AND d.revoked_at IS NULL)"
    ).bind(requestId, accountId, deviceId, input.challengeId, idempotencyHash, requestDigest,
      authenticatedThumbprint, nextThumbprint, now, now + 600, input.challengeId, accountId,
      deviceId, challengeHash, now, authenticatedThumbprint),
    db.prepare("UPDATE device_challenges SET consumed_at=? WHERE id=? AND account_id=? AND device_id=? " +
      "AND purpose='KEY_ROTATION' AND challenge_hash=? AND consumed_at IS NULL AND expires_at>? " +
      "AND EXISTS (SELECT 1 FROM device_key_rotation_requests WHERE id=? AND status='PROCESSING')")
      .bind(now, input.challengeId, accountId, deviceId, challengeHash, now, requestId),
    db.prepare("UPDATE device_key_history SET status='REPLACED',replaced_at=? WHERE device_id=? " +
      "AND key_thumbprint=? AND status='ACTIVE' AND EXISTS (" +
      "SELECT 1 FROM device_key_rotation_requests WHERE id=? AND status='PROCESSING')")
      .bind(now, deviceId, authenticatedThumbprint, requestId),
    db.prepare("INSERT INTO device_key_history (id,device_id,key_thumbprint,public_key_jwk,status,created_at,activated_at,replaced_at,revoked_at) " +
      "SELECT ?,?,?,?,?,?,?,NULL,NULL WHERE EXISTS (SELECT 1 FROM device_key_rotation_requests " +
      "WHERE id=? AND status='PROCESSING') AND EXISTS (SELECT 1 FROM device_key_history " +
      "WHERE device_id=? AND key_thumbprint=? AND status='REPLACED' AND replaced_at=?)")
      .bind(newKeyId, deviceId, nextThumbprint, jwkJson, "ACTIVE", now, now, requestId,
        deviceId, authenticatedThumbprint, now),
    db.prepare("UPDATE devices SET public_key_jwk=?,key_thumbprint=? WHERE id=? AND account_id=? " +
      "AND status='ACTIVE' AND revoked_at IS NULL AND EXISTS (" +
      "SELECT 1 FROM device_key_history WHERE device_id=? AND key_thumbprint=? AND status='ACTIVE') " +
      "AND EXISTS (SELECT 1 FROM device_key_rotation_requests WHERE id=? AND status='PROCESSING')")
      .bind(jwkJson, nextThumbprint, deviceId, accountId, deviceId, nextThumbprint, requestId),
    db.prepare("UPDATE lease_issuance_records SET revoked_at=?,revocation_reason='DEVICE_KEY_ROTATED' " +
      "WHERE device_id=? AND revoked_at IS NULL AND EXISTS (" +
      "SELECT 1 FROM device_key_rotation_requests WHERE id=? AND status='PROCESSING')")
      .bind(now, deviceId, requestId),
    db.prepare("UPDATE device_key_rotation_requests SET status='COMPLETED',completed_at=? " +
      "WHERE id=? AND status='PROCESSING' AND expires_at>? AND EXISTS (" +
      "SELECT 1 FROM device_key_history WHERE device_id=? AND key_thumbprint=? AND status='ACTIVE') " +
      "AND EXISTS (SELECT 1 FROM devices WHERE id=? AND key_thumbprint=? AND status='ACTIVE' AND revoked_at IS NULL)")
      .bind(now, requestId, now, deviceId, nextThumbprint, deviceId, nextThumbprint),
    db.prepare("INSERT INTO audit_events (id,actor_type,actor_id,target_account_id,action,result,reason_code,correlation_id,created_at,metadata_json) " +
      "SELECT ?,'USER',?,?,'DEVICE_KEY_ROTATED','SUCCESS','KEY_ROTATION',?,?,? " +
      "WHERE EXISTS (SELECT 1 FROM device_key_rotation_requests WHERE id=? AND status='COMPLETED')")
      .bind(crypto.randomUUID(), accountId, accountId, requestId, now,
        JSON.stringify({ device_id: deviceId, previous_key_thumbprint: authenticatedThumbprint, new_key_thumbprint: nextThumbprint }),
        requestId),
  ];
  try {
    const results = await db.batch(statements);
    if (!Array.isArray(results) || results.length !== statements.length ||
        results.some(result => result?.success === false)) throw new Error("Atomic rotation batch failed");
  } catch {
    const raced = await db.prepare(
      "SELECT request_digest,new_key_thumbprint,status,completed_at FROM device_key_rotation_requests " +
      "WHERE account_id=? AND device_id=? AND idempotency_key_hash=?"
    ).bind(accountId, deviceId, idempotencyHash).first<{
      request_digest: string; new_key_thumbprint: string; status: string; completed_at: number | null;
    }>();
    if (raced?.request_digest === requestDigest && raced.status === "COMPLETED" &&
        raced.new_key_thumbprint === nextThumbprint && raced.completed_at !== null) {
      return { deviceId, keyThumbprint: nextThumbprint, status: "ROTATED", rotatedAt: raced.completed_at };
    }
    throw new KeyRotationError("ROTATION_FAILED");
  }
  const committed = await db.prepare(
    "SELECT completed_at FROM device_key_rotation_requests WHERE id=? AND status='COMPLETED'"
  ).bind(requestId).first<{ completed_at: number }>();
  if (!committed) throw new KeyRotationError("ROTATION_FAILED");
  return { deviceId, keyThumbprint: nextThumbprint, status: "ROTATED", rotatedAt: committed.completed_at };
}
