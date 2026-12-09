/**
 * Internal-only cryptographic replacement-device registration for an approved
 * account recovery. The caller must establish the account identity first
 * (consumed recovery code or Discord reauthentication); this module does not
 * expose a public route or accept an untrusted account identity.
 */
import { encryptIdempotentResponse, decryptIdempotentResponse } from "./idempotency-encryption";
import { calculateSessionExpiry, issueOpaqueSessionToken } from "./session-tokens";

interface Result { success?: boolean; meta?: { changes?: number } }
interface Statement {
  bind(...values: unknown[]): Statement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
}
export interface RecoveryDeviceDatabase {
  prepare(query: string): Statement;
  batch<T = Result>(statements: Statement[]): Promise<T[]>;
}
export interface RecoveryDevicePublicKey {
  kty: "EC"; crv: "P-256"; x: string; y: string;
}
export interface RecoveryDeviceChallenge {
  recoveryId: string; challengeId: string; challenge: string; expiresAt: number;
}
export interface RecoveryDeviceInput {
  recoveryId: string; challengeId: string; challenge: string;
  publicKey: RecoveryDevicePublicKey; platform: "ANDROID";
  label: string; appVersion: string; timestamp: number;
  idempotencyKey: string; signature: string;
}
export interface RecoveryDeviceResult {
  deviceId: string; familyId: string; sessionId: string;
  accessToken: string; refreshToken: string;
  accessExpiresAt: number; refreshIdleExpiresAt: number; absoluteExpiresAt: number;
}
export type RecoveryDeviceErrorCode =
  | "INVALID_INPUT" | "RECOVERY_NOT_APPROVED" | "CHALLENGE_NOT_AVAILABLE"
  | "INVALID_PROOF" | "IDEMPOTENCY_CONFLICT" | "RECOVERY_REGISTRATION_FAILED";
export class RecoveryDeviceError extends Error {
  constructor(readonly code: RecoveryDeviceErrorCode) {
    super(code); this.name = "RecoveryDeviceError";
  }
}
const TOKEN = /^[A-Za-z0-9_-]{43}$/;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const B64 = /^[A-Za-z0-9_-]+$/;
const CHALLENGE_TTL = 120;
const RESPONSE_TTL = 120;

function encode(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}
function decode(value: string): Uint8Array {
  if (typeof value !== "string" || !B64.test(value)) throw new RecoveryDeviceError("INVALID_INPUT");
  const normalized = value.replace(/-/g, "+").replace(/_/g, "/");
  const bytes = Uint8Array.from(atob(normalized + "=".repeat((4 - normalized.length % 4) % 4)), c => c.charCodeAt(0));
  if (encode(bytes) !== value) throw new RecoveryDeviceError("INVALID_INPUT");
  return bytes;
}
function ab(bytes: Uint8Array): ArrayBuffer {
  return bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength) as ArrayBuffer;
}
async function digest(value: string): Promise<string> {
  return encode(new Uint8Array(await crypto.subtle.digest("SHA-256", ab(new TextEncoder().encode(value)))));
}
function validateNow(now: number): void {
  if (!Number.isSafeInteger(now) || now <= 0) throw new RecoveryDeviceError("INVALID_INPUT");
}
function validateId(value: string): void {
  if (typeof value !== "string" || !UUID.test(value)) throw new RecoveryDeviceError("INVALID_INPUT");
}
function validateJwk(value: RecoveryDevicePublicKey): RecoveryDevicePublicKey {
  if (!value || typeof value !== "object" || Object.keys(value).sort().join(",") !== "crv,kty,x,y" ||
      value.kty !== "EC" || value.crv !== "P-256" ||
      decode(value.x).byteLength !== 32 || decode(value.y).byteLength !== 32) {
    throw new RecoveryDeviceError("INVALID_INPUT");
  }
  return { kty: "EC", crv: "P-256", x: value.x, y: value.y };
}
async function thumbprint(jwk: RecoveryDevicePublicKey): Promise<string> {
  return digest(JSON.stringify({ crv: "P-256", kty: "EC", x: jwk.x, y: jwk.y }));
}
function validateInput(input: RecoveryDeviceInput): void {
  validateId(input.recoveryId);
  validateId(input.challengeId);
  if (!TOKEN.test(input.challenge) || input.platform !== "ANDROID" ||
      typeof input.label !== "string" || input.label.length < 1 || input.label.length > 48 ||
      /[\u0000-\u001f\u007f]/.test(input.label) ||
      typeof input.appVersion !== "string" || input.appVersion.length < 1 || input.appVersion.length > 32 ||
      !/^[A-Za-z0-9][A-Za-z0-9.+_-]*$/.test(input.appVersion) ||
      !Number.isSafeInteger(input.timestamp) ||
      typeof input.idempotencyKey !== "string" || !/^[A-Za-z0-9_-]{22,86}$/.test(input.idempotencyKey) ||
      typeof input.signature !== "string") throw new RecoveryDeviceError("INVALID_INPUT");
}
function signedPayload(input: RecoveryDeviceInput, keyThumbprint: string): string {
  return JSON.stringify([
    "TikTokReader recovery device registration v1", input.recoveryId,
    input.challengeId, input.challenge, keyThumbprint, input.platform,
    input.label, input.appVersion, input.timestamp, input.idempotencyKey,
  ]);
}
async function verify(jwk: RecoveryDevicePublicKey, signature: string, message: string): Promise<boolean> {
  try {
    const raw = decode(signature);
    if (raw.byteLength !== 64) return false;
    const key = await crypto.subtle.importKey("jwk",
      { ...jwk, ext: true, key_ops: ["verify"] },
      { name: "ECDSA", namedCurve: "P-256" }, false, ["verify"]);
    return crypto.subtle.verify({ name: "ECDSA", hash: "SHA-256" }, key, ab(raw),
      ab(new TextEncoder().encode(message)));
  } catch { return false; }
}
function decryptContext<T>(row: {
  id: string; family_id: string; request_digest: string;
  response_ciphertext: string; expires_at: number;
}, encryptionKey: string): Promise<T> {
  return decryptIdempotentResponse<T>(row.response_ciphertext, encryptionKey, {
    familyId: row.family_id, rotationRequestId: row.id,
    requestDigest: row.request_digest, expiresAt: row.expires_at,
  });
}

/** The caller must pass an account ID established by a trusted identity verifier. */
export async function createRecoveryDeviceChallenge(
  db: RecoveryDeviceDatabase, recoveryId: string, verifiedAccountId: string,
  now = Math.floor(Date.now() / 1000),
): Promise<RecoveryDeviceChallenge> {
  validateNow(now); validateId(recoveryId);
  if (typeof verifiedAccountId !== "string" || verifiedAccountId.length < 1 || verifiedAccountId.length > 128) {
    throw new RecoveryDeviceError("INVALID_INPUT");
  }
  const recovery = await db.prepare(
    "SELECT r.account_id,r.wait_until FROM account_recoveries r JOIN accounts a ON a.id=r.account_id " +
    "WHERE r.recovery_id=? AND r.account_id=? AND r.status='APPROVED' AND r.wait_until<=? AND a.status='ACTIVE'"
  ).bind(recoveryId, verifiedAccountId, now).first<{ account_id: string; wait_until: number }>();
  if (!recovery) throw new RecoveryDeviceError("RECOVERY_NOT_APPROVED");

  await db.prepare(
    "UPDATE device_challenges SET consumed_at=? WHERE recovery_id=? AND purpose='RECOVERY' " +
    "AND consumed_at IS NULL AND expires_at<=? RETURNING id"
  ).bind(now, recoveryId, now).first();
  const existing = await db.prepare(
    "SELECT id FROM device_challenges WHERE recovery_id=? AND purpose='RECOVERY' " +
    "AND consumed_at IS NULL AND expires_at>?"
  ).bind(recoveryId, now).first<{ id: string }>();
  if (existing) throw new RecoveryDeviceError("CHALLENGE_NOT_AVAILABLE");

  const challenge = encode(crypto.getRandomValues(new Uint8Array(32)));
  const challengeHash = await digest(challenge);
  const challengeId = crypto.randomUUID();
  const expiresAt = now + CHALLENGE_TTL;
  let inserted: { id: string } | null;
  try {
    inserted = await db.prepare(
    "INSERT INTO device_challenges (id,account_id,device_id,challenge_hash,purpose,created_at,expires_at,consumed_at,bootstrap_credential_id,recovery_id) " +
    "SELECT ?,?,NULL,?,'RECOVERY',?,?,NULL,NULL,? WHERE EXISTS (" +
    "SELECT 1 FROM account_recoveries r JOIN accounts a ON a.id=r.account_id " +
    "WHERE r.recovery_id=? AND r.account_id=? AND r.status='APPROVED' AND r.wait_until<=? AND a.status='ACTIVE') RETURNING id"
  ).bind(challengeId, verifiedAccountId, challengeHash, now, expiresAt,
    recoveryId, recoveryId, verifiedAccountId, now).first<{ id: string }>();
  } catch { throw new RecoveryDeviceError("CHALLENGE_NOT_AVAILABLE"); }
  if (!inserted) throw new RecoveryDeviceError("CHALLENGE_NOT_AVAILABLE");
  return { recoveryId, challengeId, challenge, expiresAt };
}

/**
 * Completes recovery and replacement-device enrollment atomically. All prior
 * devices, keys, sessions and leases are revoked before the new device is
 * activated. The old/lost device can never be reactivated by this operation.
 */
export async function completeRecoveryDeviceRegistration(
  db: RecoveryDeviceDatabase, encryptionKey: string, input: RecoveryDeviceInput,
  now = Math.floor(Date.now() / 1000),
): Promise<RecoveryDeviceResult> {
  validateNow(now); validateInput(input);
  const jwk = validateJwk(input.publicKey);
  if (Math.abs(now - input.timestamp) > 120) throw new RecoveryDeviceError("INVALID_PROOF");
  const keyThumbprint = await thumbprint(jwk);
  const signed = signedPayload(input, keyThumbprint);
  if (!await verify(jwk, input.signature, signed)) throw new RecoveryDeviceError("INVALID_PROOF");

  const challengeHash = await digest(input.challenge);
  const idempotencyHash = await digest(input.idempotencyKey);
  const requestDigest = await digest(JSON.stringify([signed, JSON.stringify(jwk), input.signature]));
  const prior = await db.prepare(
    "SELECT id,family_id,request_digest,response_ciphertext,status,expires_at " +
    "FROM recovery_device_registration_requests WHERE recovery_id=? AND idempotency_key_hash=?"
  ).bind(input.recoveryId, idempotencyHash).first<{
    id: string; family_id: string | null; request_digest: string;
    response_ciphertext: string | null; status: string; expires_at: number;
  }>();
  if (prior) {
    if (prior.request_digest !== requestDigest) throw new RecoveryDeviceError("IDEMPOTENCY_CONFLICT");
    if (prior.status !== "COMPLETED" || !prior.family_id || !prior.response_ciphertext || prior.expires_at <= now) {
      throw new RecoveryDeviceError("CHALLENGE_NOT_AVAILABLE");
    }
    try { return await decryptContext<RecoveryDeviceResult>({
      id: prior.id, family_id: prior.family_id, request_digest: prior.request_digest,
      response_ciphertext: prior.response_ciphertext, expires_at: prior.expires_at,
    }, encryptionKey); }
    catch { throw new RecoveryDeviceError("RECOVERY_REGISTRATION_FAILED"); }
  }

  const binding = await db.prepare(
    "SELECT c.account_id,r.wait_until,r.status AS recovery_status,a.status AS account_status " +
    "FROM device_challenges c JOIN account_recoveries r ON r.recovery_id=c.recovery_id " +
    "JOIN accounts a ON a.id=r.account_id WHERE c.id=? AND c.recovery_id=? AND c.purpose='RECOVERY' " +
    "AND c.challenge_hash=? AND c.consumed_at IS NULL AND c.expires_at>? AND r.status='APPROVED' " +
    "AND r.wait_until<=? AND a.status='ACTIVE'"
  ).bind(input.challengeId, input.recoveryId, challengeHash, now, now).first<{
    account_id: string; wait_until: number; recovery_status: string; account_status: string;
  }>();
  if (!binding) throw new RecoveryDeviceError("CHALLENGE_NOT_AVAILABLE");

  const deviceId = crypto.randomUUID();
  const keyId = crypto.randomUUID();
  const familyId = crypto.randomUUID();
  const sessionId = crypto.randomUUID();
  const requestId = crypto.randomUUID();
  const access = await issueOpaqueSessionToken();
  const refresh = await issueOpaqueSessionToken();
  const expiry = calculateSessionExpiry(now);
  const responseExpiresAt = now + RESPONSE_TTL;
  const response: RecoveryDeviceResult = {
    deviceId, familyId, sessionId, accessToken: access.token, refreshToken: refresh.token,
    accessExpiresAt: expiry.accessExpiresAt, refreshIdleExpiresAt: expiry.idleExpiresAt,
    absoluteExpiresAt: expiry.absoluteExpiresAt,
  };
  const ciphertext = await encryptIdempotentResponse(response, encryptionKey, {
    familyId, rotationRequestId: requestId, requestDigest, expiresAt: responseExpiresAt,
  });
  const jwkJson = JSON.stringify(jwk);
  const statements = [
    db.prepare(
      "INSERT INTO recovery_device_registration_requests (id,recovery_id,account_id,challenge_id,idempotency_key_hash,request_digest,device_id,family_id,response_ciphertext,status,created_at,expires_at) " +
      "SELECT ?,?,?,?,?,?,NULL,NULL,NULL,'PROCESSING',?,? WHERE EXISTS (" +
      "SELECT 1 FROM device_challenges c JOIN account_recoveries r ON r.recovery_id=c.recovery_id " +
      "JOIN accounts a ON a.id=r.account_id WHERE c.id=? AND c.recovery_id=? AND c.account_id=? " +
      "AND c.purpose='RECOVERY' AND c.challenge_hash=? AND c.consumed_at IS NULL AND c.expires_at>? " +
      "AND r.status='APPROVED' AND r.wait_until<=? AND a.status='ACTIVE')"
    ).bind(requestId,input.recoveryId,binding.account_id,input.challengeId,idempotencyHash,requestDigest,
      now,responseExpiresAt,input.challengeId,input.recoveryId,binding.account_id,challengeHash,now,now),
    db.prepare(
      "UPDATE device_challenges SET consumed_at=? WHERE id=? AND recovery_id=? AND account_id=? " +
      "AND purpose='RECOVERY' AND challenge_hash=? AND consumed_at IS NULL AND expires_at>? " +
      "AND EXISTS (SELECT 1 FROM recovery_device_registration_requests WHERE id=? AND status='PROCESSING')"
    ).bind(now,input.challengeId,input.recoveryId,binding.account_id,challengeHash,now,requestId),
    db.prepare(
      "UPDATE devices SET status='REVOKED',revoked_at=? WHERE account_id=? AND status<>'REVOKED' AND revoked_at IS NULL " +
      "AND EXISTS (SELECT 1 FROM recovery_device_registration_requests WHERE id=? AND status='PROCESSING')"
    ).bind(now,binding.account_id,requestId),
    db.prepare(
      "UPDATE device_key_history SET status='REVOKED',revoked_at=? WHERE status='ACTIVE' AND device_id IN " +
      "(SELECT id FROM devices WHERE account_id=?) AND EXISTS " +
      "(SELECT 1 FROM recovery_device_registration_requests WHERE id=? AND status='PROCESSING')"
    ).bind(now,binding.account_id,requestId),
    db.prepare(
      "UPDATE auth_sessions SET revoked_at=?,revocation_reason='ACCOUNT_RECOVERY' WHERE account_id=? AND revoked_at IS NULL " +
      "AND EXISTS (SELECT 1 FROM recovery_device_registration_requests WHERE id=? AND status='PROCESSING')"
    ).bind(now,binding.account_id,requestId),
    db.prepare(
      "UPDATE session_families SET revoked_at=?,revocation_reason='ACCOUNT_RECOVERY' WHERE account_id=? AND revoked_at IS NULL " +
      "AND EXISTS (SELECT 1 FROM recovery_device_registration_requests WHERE id=? AND status='PROCESSING')"
    ).bind(now,binding.account_id,requestId),
    db.prepare(
      "UPDATE lease_issuance_records SET revoked_at=?,revocation_reason='ACCOUNT_RECOVERY' WHERE account_id=? AND revoked_at IS NULL " +
      "AND EXISTS (SELECT 1 FROM recovery_device_registration_requests WHERE id=? AND status='PROCESSING')"
    ).bind(now,binding.account_id,requestId),
    db.prepare(
      "INSERT INTO devices (id,account_id,public_key_jwk,key_thumbprint,platform,label,app_version,linked_at,last_seen_at,revoked_at,status) " +
      "SELECT ?,?,?,?,?,?,?,?, ?,NULL,'ACTIVE' WHERE EXISTS (" +
      "SELECT 1 FROM recovery_device_registration_requests WHERE id=? AND status='PROCESSING' AND account_id=?) " +
      "AND EXISTS (SELECT 1 FROM device_challenges WHERE id=? AND consumed_at=? AND recovery_id=?) " +
      "AND EXISTS (SELECT 1 FROM account_recoveries WHERE recovery_id=? AND status='APPROVED' AND wait_until<=?) " +
      "AND EXISTS (SELECT 1 FROM accounts WHERE id=? AND status='ACTIVE') " +
      "AND (SELECT COUNT(*) FROM devices WHERE account_id=? AND status='ACTIVE' AND revoked_at IS NULL)<2 " +
      "AND NOT EXISTS (SELECT 1 FROM devices WHERE account_id=? AND key_thumbprint=?)"
    ).bind(deviceId,binding.account_id,jwkJson,keyThumbprint,input.platform,input.label,input.appVersion,
      now,now,requestId,binding.account_id,input.challengeId,now,input.recoveryId,input.recoveryId,now,
      binding.account_id,binding.account_id,binding.account_id,keyThumbprint),
    db.prepare(
      "INSERT INTO device_key_history (id,device_id,key_thumbprint,public_key_jwk,status,created_at,activated_at,replaced_at,revoked_at) " +
      "SELECT ?,id,?,?, 'ACTIVE',?,?,NULL,NULL FROM devices WHERE id=? AND account_id=? AND status='ACTIVE' " +
      "AND EXISTS (SELECT 1 FROM recovery_device_registration_requests WHERE id=? AND status='PROCESSING')"
    ).bind(keyId,keyThumbprint,jwkJson,now,now,deviceId,binding.account_id,requestId),
    db.prepare(
      "INSERT INTO session_families (id,account_id,device_id,created_at,last_activity_at,idle_expires_at,absolute_expires_at,revoked_at,revocation_reason) " +
      "SELECT ?,?,?,?,?,?,?,NULL,NULL WHERE EXISTS (SELECT 1 FROM devices WHERE id=? AND account_id=? AND status='ACTIVE' AND revoked_at IS NULL) " +
      "AND EXISTS (SELECT 1 FROM device_key_history WHERE device_id=? AND status='ACTIVE' AND key_thumbprint=?)"
    ).bind(familyId,binding.account_id,deviceId,now,now,expiry.idleExpiresAt,expiry.absoluteExpiresAt,
      deviceId,binding.account_id,deviceId,keyThumbprint),
    db.prepare(
      "INSERT INTO auth_sessions (id,account_id,device_id,refresh_token_hash,created_at,expires_at,last_rotated_at,revoked_at,replaced_by_session_id,family_id,generation,parent_session_id,consumed_at,rotation_id,revocation_reason,absolute_expires_at,access_token_hash,access_expires_at) " +
      "SELECT ?,?,?,?,?,?,?,NULL,NULL,?,0,NULL,NULL,NULL,NULL,?,?,? WHERE EXISTS " +
      "(SELECT 1 FROM session_families WHERE id=? AND account_id=? AND device_id=? AND revoked_at IS NULL) " +
      "AND EXISTS (SELECT 1 FROM device_key_history WHERE device_id=? AND status='ACTIVE')"
    ).bind(sessionId,binding.account_id,deviceId,refresh.tokenHash,now,expiry.idleExpiresAt,now,
      familyId,expiry.absoluteExpiresAt,access.tokenHash,expiry.accessExpiresAt,
      familyId,binding.account_id,deviceId,deviceId),
    db.prepare(
      "UPDATE account_recoveries SET status='COMPLETED',new_device_id=?,completed_at=? " +
      "WHERE recovery_id=? AND account_id=? AND status='APPROVED' AND wait_until<=? " +
      "AND EXISTS (SELECT 1 FROM device_challenges WHERE id=? AND recovery_id=? AND consumed_at=?) " +
      "AND EXISTS (SELECT 1 FROM auth_sessions WHERE id=? AND family_id=?)"
    ).bind(deviceId,now,input.recoveryId,binding.account_id,now,input.challengeId,input.recoveryId,now,sessionId,familyId),
    db.prepare(
      "INSERT INTO audit_events (id,actor_type,actor_id,target_account_id,action,result,reason_code,correlation_id,created_at,metadata_json) " +
      "SELECT ?,'SYSTEM',NULL,account_id,'ACCOUNT_RECOVERY_COMPLETED','SUCCESS','RECOVERY_DEVICE_REPLACED',recovery_id,?,? " +
      "FROM account_recoveries WHERE recovery_id=? AND status='COMPLETED' AND new_device_id=? AND completed_at=?"
    ).bind(crypto.randomUUID(),now,JSON.stringify({newDeviceId:deviceId,deviceKeyThumbprint:keyThumbprint}),input.recoveryId,deviceId,now),
    db.prepare(
      "INSERT INTO security_event_outbox (id,event_type,aggregate_id,payload_digest,created_at,published_at,attempts) " +
      "SELECT ?,'ACCOUNT_RECOVERY_COMPLETED',recovery_id,?,?,NULL,0 FROM account_recoveries " +
      "WHERE recovery_id=? AND status='COMPLETED' AND new_device_id=? AND completed_at=?"
    ).bind(crypto.randomUUID(),await digest(JSON.stringify({event:"ACCOUNT_RECOVERY_COMPLETED",recoveryId:input.recoveryId,newDeviceId:deviceId,completedAt:now})),now,input.recoveryId,deviceId,now),
    db.prepare(
      "INSERT INTO recovery_notifications (id,recovery_id,channel,notification_type,status,created_at,sent_at,provider_reference) " +
      "SELECT ?,recovery_id,'SECURITY_INBOX','ACCOUNT_RECOVERY_COMPLETED','PENDING',?,NULL,NULL " +
      "FROM account_recoveries WHERE recovery_id=? AND status='COMPLETED' AND new_device_id=? AND completed_at=?"
    ).bind(crypto.randomUUID(),now,input.recoveryId,deviceId,now),
    db.prepare(
      "UPDATE recovery_device_registration_requests SET device_id=?,family_id=?,response_ciphertext=?,status='COMPLETED' " +
      "WHERE id=? AND recovery_id=? AND status='PROCESSING' AND expires_at=?"
    ).bind(deviceId,familyId,ciphertext,requestId,input.recoveryId,responseExpiresAt),
  ];
  try {
    const results = await db.batch(statements);
    if (!Array.isArray(results) || results.length !== statements.length ||
        results.some(result => result?.success === false) ||
        [0,1,2,7,8,9,10,11,12,13,14,15].some(index => results[index]?.meta?.changes !== 1)) {
      throw new RecoveryDeviceError("RECOVERY_REGISTRATION_FAILED");
    }
  } catch {
    const raced = await db.prepare(
      "SELECT id,family_id,request_digest,response_ciphertext,status,expires_at " +
      "FROM recovery_device_registration_requests WHERE recovery_id=? AND idempotency_key_hash=?"
    ).bind(input.recoveryId,idempotencyHash).first<{
      id: string; family_id: string | null; request_digest: string;
      response_ciphertext: string | null; status: string; expires_at: number;
    }>();
    if (raced && raced.request_digest !== requestDigest) throw new RecoveryDeviceError("IDEMPOTENCY_CONFLICT");
    if (raced?.status === "COMPLETED" && raced.family_id && raced.response_ciphertext && raced.expires_at > now) {
      try { return await decryptContext<RecoveryDeviceResult>({
        id: raced.id, family_id: raced.family_id, request_digest: raced.request_digest,
        response_ciphertext: raced.response_ciphertext, expires_at: raced.expires_at,
      }, encryptionKey); }
      catch { throw new RecoveryDeviceError("RECOVERY_REGISTRATION_FAILED"); }
    }
    throw new RecoveryDeviceError("RECOVERY_REGISTRATION_FAILED");
  }
  const committed = await db.prepare(
    "SELECT id FROM recovery_device_registration_requests WHERE id=? AND status='COMPLETED' " +
    "AND device_id=? AND family_id=? AND response_ciphertext IS NOT NULL"
  ).bind(requestId,deviceId,familyId).first<{ id: string }>();
  if (!committed) throw new RecoveryDeviceError("RECOVERY_REGISTRATION_FAILED");
  return response;
}
