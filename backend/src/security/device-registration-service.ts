import { encryptIdempotentResponse, decryptIdempotentResponse } from "./idempotency-encryption";
import { calculateSessionExpiry, issueOpaqueSessionToken } from "./session-tokens";

interface Result { success?: boolean; meta?: { changes?: number } }
interface Statement {
  bind(...values: unknown[]): Statement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  run(): Promise<Result>;
}
export interface DeviceRegistrationDatabase {
  prepare(query: string): Statement;
  batch<T = Result>(statements: Statement[]): Promise<T[]>;
}
export interface PublicP256Jwk { kty: "EC"; crv: "P-256"; x: string; y: string }
export interface RegistrationChallenge { challengeId: string; challenge: string; expiresAt: number }
export interface RegistrationInput {
  bootstrapCredential: string; challengeId: string; challenge: string;
  publicKey: PublicP256Jwk; platform: "ANDROID"; label: string; appVersion: string;
  timestamp: number; idempotencyKey: string; signature: string;
}
export interface RegistrationResult {
  deviceId: string; familyId: string; sessionId: string; accessToken: string;
  refreshToken: string; accessExpiresAt: number; refreshIdleExpiresAt: number;
  absoluteExpiresAt: number;
}
export type RegistrationErrorCode = "INVALID_INPUT" | "BOOTSTRAP_NOT_AVAILABLE" |
  "CHALLENGE_NOT_AVAILABLE" | "INVALID_PROOF" | "IDEMPOTENCY_CONFLICT" |
  "DEVICE_LIMIT_REACHED" | "REGISTRATION_RATE_LIMITED" | "REGISTRATION_FAILED";
export class RegistrationError extends Error {
  constructor(readonly code: RegistrationErrorCode) { super(code); this.name = "RegistrationError"; }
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
  if (typeof value !== "string" || !B64.test(value)) throw new RegistrationError("INVALID_INPUT");
  const normalized = value.replace(/-/g, "+").replace(/_/g, "/");
  const bytes = Uint8Array.from(atob(normalized + "=".repeat((4 - normalized.length % 4) % 4)), c => c.charCodeAt(0));
  if (encode(bytes) !== value) throw new RegistrationError("INVALID_INPUT");
  return bytes;
}
function ab(bytes: Uint8Array): ArrayBuffer {
  return bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength) as ArrayBuffer;
}
async function digest(value: string): Promise<string> {
  return encode(new Uint8Array(await crypto.subtle.digest("SHA-256", ab(new TextEncoder().encode(value)))));
}
function validateNow(now: number): void {
  if (!Number.isSafeInteger(now) || now <= 0) throw new RegistrationError("INVALID_INPUT");
}
function validateJwk(value: PublicP256Jwk): PublicP256Jwk {
  if (!value || typeof value !== "object" || Object.keys(value).sort().join(",") !== "crv,kty,x,y" ||
      value.kty !== "EC" || value.crv !== "P-256" ||
      decode(value.x).byteLength !== 32 || decode(value.y).byteLength !== 32) {
    throw new RegistrationError("INVALID_INPUT");
  }
  return { kty: "EC", crv: "P-256", x: value.x, y: value.y };
}
async function getThumbprint(jwk: PublicP256Jwk): Promise<string> {
  return digest(JSON.stringify({ crv: "P-256", kty: "EC", x: jwk.x, y: jwk.y }));
}
function validateInput(input: RegistrationInput): void {
  if (!TOKEN.test(input.bootstrapCredential) || !UUID.test(input.challengeId) ||
      !TOKEN.test(input.challenge) || input.platform !== "ANDROID" ||
      typeof input.label !== "string" || input.label.length < 1 || input.label.length > 48 ||
      /[\u0000-\u001f\u007f]/.test(input.label) ||
      typeof input.appVersion !== "string" || input.appVersion.length < 1 || input.appVersion.length > 32 ||
      !/^[A-Za-z0-9][A-Za-z0-9.+_-]*$/.test(input.appVersion) ||
      !Number.isSafeInteger(input.timestamp) ||
      typeof input.idempotencyKey !== "string" || !/^[A-Za-z0-9_-]{22,86}$/.test(input.idempotencyKey) ||
      typeof input.signature !== "string") throw new RegistrationError("INVALID_INPUT");
}
function payload(input: RegistrationInput, thumbprint: string): string {
  return JSON.stringify([
    "TikTokReader device registration v1", input.challengeId, input.challenge, thumbprint,
    input.platform, input.label, input.appVersion, input.timestamp, input.idempotencyKey,
  ]);
}
async function verify(jwk: PublicP256Jwk, signature: string, message: string): Promise<boolean> {
  try {
    const raw = decode(signature);
    if (raw.byteLength !== 64) return false;
    const key = await crypto.subtle.importKey("jwk", { ...jwk, ext: true, key_ops: ["verify"] },
      { name: "ECDSA", namedCurve: "P-256" }, false, ["verify"]);
    return crypto.subtle.verify({ name: "ECDSA", hash: "SHA-256" }, key, ab(raw),
      ab(new TextEncoder().encode(message)));
  } catch { return false; }
}
function assertBatch(results: Result[]): void {
  // Every statement is a required part of the enrollment transaction.
  // D1 can report success for a conditional statement that changed zero rows;
  // accepting that would risk returning tokens without all linked records.
  if (!Array.isArray(results) || results.length !== 8 ||
      results.some(r => r?.success === false || r?.meta?.changes !== 1)) {
    throw new RegistrationError("REGISTRATION_FAILED");
  }
}

async function hasCompleteRegistration(
  db: DeviceRegistrationDatabase,
  ids: {
    requestId: string; accountId: string; deviceId: string; keyThumbprint: string;
    familyId: string; sessionId: string; challengeId: string; bootstrapId: string;
  },
): Promise<boolean> {
  const state = await db.prepare(
    "SELECT " +
    "(SELECT COUNT(*) FROM device_registration_requests r WHERE r.id=? AND r.account_id=? " +
      "AND r.status='COMPLETED' AND r.device_id=? AND r.family_id=? AND r.response_ciphertext IS NOT NULL) AS request_count," +
    "(SELECT COUNT(*) FROM devices d WHERE d.id=? AND d.account_id=? AND d.status='ACTIVE' " +
      "AND d.revoked_at IS NULL AND d.key_thumbprint=?) AS device_count," +
    "(SELECT COUNT(*) FROM device_key_history k JOIN devices d ON d.id=k.device_id " +
      "WHERE d.id=? AND d.account_id=? AND k.status='ACTIVE' AND k.key_thumbprint=?) AS key_count," +
    "(SELECT COUNT(*) FROM session_families f WHERE f.id=? AND f.account_id=? AND f.device_id=? " +
      "AND f.revoked_at IS NULL) AS family_count," +
    "(SELECT COUNT(*) FROM auth_sessions s WHERE s.id=? AND s.account_id=? AND s.device_id=? " +
      "AND s.family_id=? AND s.revoked_at IS NULL) AS session_count," +
    "(SELECT COUNT(*) FROM device_challenges c WHERE c.id=? AND c.account_id=? AND c.purpose='REGISTER' " +
      "AND c.consumed_at IS NOT NULL AND c.bootstrap_credential_id=?) AS challenge_count," +
    "(SELECT COUNT(*) FROM native_bootstrap_credentials b WHERE b.id=? AND b.account_id=? AND b.consumed_at IS NOT NULL) AS bootstrap_count"
  ).bind(
    ids.requestId, ids.accountId, ids.deviceId, ids.familyId,
    ids.deviceId, ids.accountId, ids.keyThumbprint,
    ids.deviceId, ids.accountId, ids.keyThumbprint,
    ids.familyId, ids.accountId, ids.deviceId,
    ids.sessionId, ids.accountId, ids.deviceId, ids.familyId,
    ids.challengeId, ids.accountId, ids.bootstrapId,
    ids.bootstrapId, ids.accountId,
  ).first<{
    request_count: number; device_count: number; key_count: number; family_count: number;
    session_count: number; challenge_count: number; bootstrap_count: number;
  }>();
  return !!state && state.request_count === 1 && state.device_count === 1 &&
    state.key_count === 1 && state.family_count === 1 && state.session_count === 1 &&
    state.challenge_count === 1 && state.bootstrap_count === 1;
}

export async function createRegistrationChallenge(
  db: DeviceRegistrationDatabase, bootstrap: string, now = Math.floor(Date.now() / 1000),
): Promise<RegistrationChallenge> {
  validateNow(now);
  if (typeof bootstrap !== "string" || !TOKEN.test(bootstrap)) throw new RegistrationError("INVALID_INPUT");
  const bootstrapHash = await digest(bootstrap);
  const credential = await db.prepare(
    "SELECT b.id, b.account_id FROM native_bootstrap_credentials b JOIN accounts a ON a.id=b.account_id " +
    "WHERE b.credential_hash=? AND b.consumed_at IS NULL AND b.expires_at>? AND a.status='ACTIVE' " +
    "AND (SELECT COUNT(*) FROM devices d WHERE d.account_id=b.account_id AND d.status='ACTIVE' AND d.revoked_at IS NULL)<2"
  ).bind(bootstrapHash, now).first<{ id: string; account_id: string }>();
  if (!credential) {
    const state = await db.prepare(
      "SELECT a.status AS account_status,(SELECT COUNT(*) FROM devices d WHERE d.account_id=b.account_id " +
      "AND d.status='ACTIVE' AND d.revoked_at IS NULL) AS active_devices FROM native_bootstrap_credentials b " +
      "JOIN accounts a ON a.id=b.account_id WHERE b.credential_hash=?"
    ).bind(bootstrapHash).first<{ account_status: string; active_devices: number }>();
    if (state?.account_status === "ACTIVE" && state.active_devices >= 2) throw new RegistrationError("DEVICE_LIMIT_REACHED");
    throw new RegistrationError("BOOTSTRAP_NOT_AVAILABLE");
  }
  const challenge = encode(crypto.getRandomValues(new Uint8Array(32)));
  const challengeHash = await digest(challenge);
  const challengeId = crypto.randomUUID();
  const expiresAt = now + CHALLENGE_TTL;
  const inserted = await db.prepare(
    "INSERT INTO device_challenges (id,account_id,device_id,challenge_hash,purpose,created_at,expires_at,consumed_at,bootstrap_credential_id) " +
    "SELECT ?,?,?,?,'REGISTER',?,?,NULL,? WHERE EXISTS (SELECT 1 FROM native_bootstrap_credentials b " +
    "JOIN accounts a ON a.id=b.account_id WHERE b.id=? AND b.account_id=? AND b.consumed_at IS NULL " +
    "AND b.expires_at>? AND a.status='ACTIVE' AND (SELECT COUNT(*) FROM devices d WHERE d.account_id=b.account_id " +
    "AND d.status='ACTIVE' AND d.revoked_at IS NULL)<2) RETURNING id"
  ).bind(challengeId, credential.account_id, null, challengeHash, now, expiresAt,
    credential.id, credential.id, credential.account_id, now).first<{ id: string }>();
  if (!inserted) throw new RegistrationError("CHALLENGE_NOT_AVAILABLE");
  return { challengeId, challenge, expiresAt };
}

export async function completeRegistration(
  db: DeviceRegistrationDatabase, encryptionKey: string, input: RegistrationInput,
  now = Math.floor(Date.now() / 1000),
): Promise<RegistrationResult> {
  validateNow(now);
  validateInput(input);
  const jwk = validateJwk(input.publicKey);
  if (Math.abs(now - input.timestamp) > 120) throw new RegistrationError("INVALID_PROOF");
  const keyThumbprint = await getThumbprint(jwk);
  const signed = payload(input, keyThumbprint);
  if (!await verify(jwk, input.signature, signed)) throw new RegistrationError("INVALID_PROOF");

  const bootstrapHash = await digest(input.bootstrapCredential);
  const challengeHash = await digest(input.challenge);
  const idempotencyHash = await digest(input.idempotencyKey);
  const requestDigest = await digest(JSON.stringify([signed, JSON.stringify(jwk), input.signature]));
  const binding = await db.prepare(
    "SELECT c.account_id,c.bootstrap_credential_id,b.consumed_at AS bootstrap_consumed_at," +
    "b.expires_at AS bootstrap_expires_at,a.status AS account_status FROM device_challenges c " +
    "JOIN native_bootstrap_credentials b ON b.id=c.bootstrap_credential_id JOIN accounts a ON a.id=c.account_id " +
    "WHERE c.id=? AND c.purpose='REGISTER' AND c.challenge_hash=? AND b.credential_hash=? AND b.account_id=c.account_id"
  ).bind(input.challengeId, challengeHash, bootstrapHash).first<{
    account_id: string; bootstrap_credential_id: string; bootstrap_consumed_at: number | null;
    bootstrap_expires_at: number; account_status: string;
  }>();
  if (!binding || binding.account_status !== "ACTIVE") throw new RegistrationError("CHALLENGE_NOT_AVAILABLE");

  const prior = await db.prepare(
    "SELECT id,request_digest,response_ciphertext,status,expires_at,family_id FROM device_registration_requests " +
    "WHERE account_id=? AND idempotency_key_hash=?"
  ).bind(binding.account_id, idempotencyHash).first<{
    id: string; request_digest: string; response_ciphertext: string | null; status: string;
    expires_at: number; family_id: string | null;
  }>();
  if (prior) {
    if (prior.request_digest !== requestDigest) throw new RegistrationError("IDEMPOTENCY_CONFLICT");
    if (prior.status !== "COMPLETED" || !prior.response_ciphertext || !prior.family_id || prior.expires_at <= now) {
      throw new RegistrationError("CHALLENGE_NOT_AVAILABLE");
    }
    try {
      const recovered = await decryptIdempotentResponse<RegistrationResult>(prior.response_ciphertext, encryptionKey, {
        familyId: prior.family_id, rotationRequestId: prior.id, requestDigest, expiresAt: prior.expires_at,
      });
      const complete = await hasCompleteRegistration(db, {
        requestId: prior.id, accountId: binding.account_id, deviceId: recovered.deviceId,
        keyThumbprint, familyId: recovered.familyId, sessionId: recovered.sessionId,
        challengeId: input.challengeId, bootstrapId: binding.bootstrap_credential_id,
      });
      if (!complete) throw new RegistrationError("REGISTRATION_FAILED");
      return recovered;
    } catch { throw new RegistrationError("REGISTRATION_FAILED"); }
  }
  if (binding.bootstrap_consumed_at !== null || binding.bootstrap_expires_at <= now) {
    throw new RegistrationError("BOOTSTRAP_NOT_AVAILABLE");
  }
  const recentRegistrations = await db.prepare(
    "SELECT COUNT(*) AS total FROM device_registration_requests WHERE account_id=? AND created_at>?"
  ).bind(binding.account_id, now - 3600).first<{ total: number }>();
  if ((recentRegistrations?.total ?? 0) >= 5) throw new RegistrationError("REGISTRATION_RATE_LIMITED");

  const deviceId = crypto.randomUUID();
  const keyId = crypto.randomUUID();
  const familyId = crypto.randomUUID();
  const sessionId = crypto.randomUUID();
  const requestId = crypto.randomUUID();
  const access = await issueOpaqueSessionToken();
  const refresh = await issueOpaqueSessionToken();
  const expiry = calculateSessionExpiry(now);
  const responseExpiresAt = now + RESPONSE_TTL;
  const response: RegistrationResult = {
    deviceId, familyId, sessionId, accessToken: access.token, refreshToken: refresh.token,
    accessExpiresAt: expiry.accessExpiresAt, refreshIdleExpiresAt: expiry.idleExpiresAt,
    absoluteExpiresAt: expiry.absoluteExpiresAt,
  };
  const ciphertext = await encryptIdempotentResponse(response, encryptionKey, {
    familyId, rotationRequestId: requestId, requestDigest, expiresAt: responseExpiresAt,
  });
  const jwkJson = JSON.stringify(jwk);

  const statements = [
    db.prepare("INSERT INTO device_registration_requests (id,account_id,challenge_id,idempotency_key_hash,request_digest," +
      "device_id,family_id,response_ciphertext,status,created_at,expires_at) SELECT ?,?,?,?,?,NULL,NULL,NULL,'PROCESSING',?,? " +
      "WHERE EXISTS (SELECT 1 FROM accounts WHERE id=? AND status='ACTIVE') AND EXISTS (" +
      "SELECT 1 FROM device_challenges c JOIN native_bootstrap_credentials b ON b.id=c.bootstrap_credential_id " +
      "WHERE c.id=? AND c.account_id=? AND c.purpose='REGISTER' AND c.challenge_hash=? AND c.consumed_at IS NULL " +
      "AND c.expires_at>? AND b.credential_hash=? AND b.consumed_at IS NULL AND b.expires_at>?)"
    ).bind(requestId, binding.account_id, input.challengeId, idempotencyHash, requestDigest, now,
      responseExpiresAt, binding.account_id, input.challengeId, binding.account_id, challengeHash, now, bootstrapHash, now),
    db.prepare("UPDATE native_bootstrap_credentials SET consumed_at=? WHERE id=? AND account_id=? AND credential_hash=? " +
      "AND consumed_at IS NULL AND expires_at>? AND EXISTS (SELECT 1 FROM accounts WHERE id=? AND status='ACTIVE') " +
      "AND EXISTS (SELECT 1 FROM device_registration_requests WHERE id=? AND status='PROCESSING')"
    ).bind(now, binding.bootstrap_credential_id, binding.account_id, bootstrapHash, now, binding.account_id, requestId),
    db.prepare("UPDATE device_challenges SET consumed_at=? WHERE id=? AND account_id=? AND challenge_hash=? " +
      "AND purpose='REGISTER' AND consumed_at IS NULL AND expires_at>? AND EXISTS (" +
      "SELECT 1 FROM native_bootstrap_credentials b WHERE b.id=device_challenges.bootstrap_credential_id " +
      "AND b.account_id=device_challenges.account_id AND b.consumed_at=? AND b.credential_hash=?) " +
      "AND EXISTS (SELECT 1 FROM device_registration_requests WHERE id=? AND status='PROCESSING')"
    ).bind(now, input.challengeId, binding.account_id, challengeHash, now, now, bootstrapHash, requestId),
    db.prepare("INSERT INTO devices (id,account_id,public_key_jwk,key_thumbprint,platform,label,app_version,linked_at,last_seen_at,revoked_at,status) " +
      "SELECT ?,?,?,?,?,?,?,?, ?,NULL,'ACTIVE' WHERE EXISTS (SELECT 1 FROM device_registration_requests " +
      "WHERE id=? AND status='PROCESSING' AND account_id=?) AND EXISTS (" +
      "SELECT 1 FROM device_challenges c JOIN native_bootstrap_credentials b ON b.id=c.bootstrap_credential_id " +
      "WHERE c.id=? AND c.consumed_at=? AND c.account_id=? AND b.consumed_at=? AND b.account_id=c.account_id) " +
      "AND EXISTS (SELECT 1 FROM accounts WHERE id=? AND status='ACTIVE') AND " +
      "(SELECT COUNT(*) FROM devices WHERE account_id=? AND status='ACTIVE' AND revoked_at IS NULL)<2 " +
      "AND NOT EXISTS (SELECT 1 FROM devices WHERE account_id=? AND key_thumbprint=?)"
    ).bind(deviceId, binding.account_id, jwkJson, keyThumbprint, input.platform, input.label, input.appVersion,
      now, now, requestId, binding.account_id, input.challengeId, now, binding.account_id, now,
      binding.account_id, binding.account_id, binding.account_id, keyThumbprint),
    db.prepare("INSERT INTO device_key_history (id,device_id,key_thumbprint,public_key_jwk,status,created_at,activated_at,replaced_at,revoked_at) " +
      "SELECT ?,id,?,?, 'ACTIVE',?,?,NULL,NULL FROM devices WHERE id=? AND account_id=? AND status='ACTIVE' " +
      "AND EXISTS (SELECT 1 FROM device_registration_requests WHERE id=? AND status='PROCESSING')"
    ).bind(keyId, keyThumbprint, jwkJson, now, now, deviceId, binding.account_id, requestId),
    db.prepare("INSERT INTO session_families (id,account_id,device_id,created_at,last_activity_at,idle_expires_at,absolute_expires_at,revoked_at,revocation_reason) " +
      "SELECT ?,?,?,?,?,?,?,NULL,NULL WHERE EXISTS (SELECT 1 FROM devices WHERE id=? AND account_id=? AND status='ACTIVE' AND revoked_at IS NULL) " +
      "AND EXISTS (SELECT 1 FROM device_key_history WHERE device_id=? AND status='ACTIVE' AND key_thumbprint=?)"
    ).bind(familyId, binding.account_id, deviceId, now, now, expiry.idleExpiresAt, expiry.absoluteExpiresAt,
      deviceId, binding.account_id, deviceId, keyThumbprint),
    db.prepare("INSERT INTO auth_sessions (id,account_id,device_id,refresh_token_hash,created_at,expires_at,last_rotated_at," +
      "revoked_at,replaced_by_session_id,family_id,generation,parent_session_id,consumed_at,rotation_id,revocation_reason," +
      "absolute_expires_at,access_token_hash,access_expires_at) SELECT ?,?,?,?,?,?,?,NULL,NULL,?,0,NULL,NULL,NULL,NULL,?,?,? " +
      "WHERE EXISTS (SELECT 1 FROM session_families WHERE id=? AND account_id=? AND device_id=? AND revoked_at IS NULL) " +
      "AND EXISTS (SELECT 1 FROM device_key_history WHERE device_id=? AND status='ACTIVE')"
    ).bind(sessionId, binding.account_id, deviceId, refresh.tokenHash, now, expiry.idleExpiresAt, now,
      familyId, expiry.absoluteExpiresAt, access.tokenHash, expiry.accessExpiresAt, familyId,
      binding.account_id, deviceId, deviceId),
    db.prepare("UPDATE device_registration_requests SET device_id=?,family_id=?,response_ciphertext=?,status='COMPLETED' " +
      "WHERE id=? AND account_id=? AND status='PROCESSING' AND expires_at=?"
    ).bind(deviceId, familyId, ciphertext, requestId, binding.account_id, responseExpiresAt),
  ];

  try { assertBatch(await db.batch(statements)); }
  catch {
    const raced = await db.prepare("SELECT id,request_digest,response_ciphertext,status,expires_at,family_id " +
      "FROM device_registration_requests WHERE account_id=? AND idempotency_key_hash=?")
      .bind(binding.account_id, idempotencyHash).first<{
        id: string; request_digest: string; response_ciphertext: string | null; status: string;
        expires_at: number; family_id: string | null;
      }>();
    if (raced && raced.request_digest !== requestDigest) throw new RegistrationError("IDEMPOTENCY_CONFLICT");
    if (raced?.status === "COMPLETED" && raced.response_ciphertext && raced.family_id && raced.expires_at > now) {
      try {
        const recovered = await decryptIdempotentResponse<RegistrationResult>(raced.response_ciphertext, encryptionKey, {
          familyId: raced.family_id, rotationRequestId: raced.id, requestDigest, expiresAt: raced.expires_at,
        });
        const complete = await hasCompleteRegistration(db, {
          requestId: raced.id, accountId: binding.account_id, deviceId: recovered.deviceId,
          keyThumbprint, familyId: recovered.familyId, sessionId: recovered.sessionId,
          challengeId: input.challengeId, bootstrapId: binding.bootstrap_credential_id,
        });
        if (!complete) throw new RegistrationError("REGISTRATION_FAILED");
        return recovered;
      } catch { throw new RegistrationError("REGISTRATION_FAILED"); }
    }
    const count = await db.prepare("SELECT COUNT(*) AS n FROM devices WHERE account_id=? AND status='ACTIVE' AND revoked_at IS NULL")
      .bind(binding.account_id).first<{ n: number }>();
    if ((count?.n ?? 0) >= 2) throw new RegistrationError("DEVICE_LIMIT_REACHED");
    throw new RegistrationError("REGISTRATION_FAILED");
  }
  const committed = await hasCompleteRegistration(db, {
    requestId, accountId: binding.account_id, deviceId, keyThumbprint, familyId, sessionId,
    challengeId: input.challengeId, bootstrapId: binding.bootstrap_credential_id, now,
  });
  if (!committed) throw new RegistrationError("REGISTRATION_FAILED");
  return response;
}
