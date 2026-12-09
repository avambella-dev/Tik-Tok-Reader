import {
  ACCESS_POLICY_DIGEST,
  PERMISSIONS,
  resolvePermissions,
  type AccessPlan,
  type Permission,
  type PermissionSet,
} from "../domain/access-policy";
import {
  isLeaseLifetimeWithinPolicy,
  MAX_OFFLINE_LEASE_SECONDS,
  type MembershipLeaseClaims,
} from "../domain/lease";

interface DbResult { success?: boolean; meta?: { changes?: number } }
interface DbStatement {
  bind(...values: unknown[]): DbStatement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  all<T = Record<string, unknown>>(): Promise<{ results?: T[] }>;
  run(): Promise<DbResult>;
}
export interface MembershipLeaseDatabase { prepare(query: string): DbStatement }
export interface LeaseSigningEnvironment {
  APP_ENV?: string;
  LEASE_SIGNING_PRIVATE_KEY_PEM?: string;
  LEASE_SIGNING_KEY_ID?: string;
  LEASE_ROOT_PUBLIC_KEY_JWK?: string;
}
export interface LeaseSessionBinding {
  sessionId: string;
  accountId: string;
  deviceId: string;
  absoluteSessionExpiresAt: number;
  idleSessionExpiresAt: number;
  accessExpiresAt: number;
  keyThumbprint: string;
}
export interface IssuedMembershipLease {
  token: string;
  claims: MembershipLeaseClaims;
}
export type MembershipLeaseErrorCode =
  | "INVALID_INPUT" | "SIGNING_NOT_CONFIGURED" | "SIGNING_KEY_UNAVAILABLE"
  | "SIGNING_KEY_INVALID" | "POLICY_UNAVAILABLE" | "MEMBERSHIP_UNAVAILABLE"
  | "SESSION_EXPIRED" | "LEASE_ISSUANCE_FAILED";
export class MembershipLeaseError extends Error {
  constructor(readonly code: MembershipLeaseErrorCode) {
    super(code);
    this.name = "MembershipLeaseError";
  }
}

interface SigningKeyRow {
  kid: string;
  environment: string;
  algorithm: string;
  public_jwk: string;
  status: string;
  valid_from: number;
  valid_until: number | null;
  revoked_at: number | null;
  root_signature: string;
}
interface MembershipRow {
  id: string;
  plan: AccessPlan;
  valid_until: number | null;
  guest_host_valid_until: number | null;
}
interface PolicyRow { policy_version: number; policy_digest: string }
interface PermissionRow { permission_key: string; enabled: number }

const TOKEN = /^[A-Za-z0-9_-]+$/;
const KID = /^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$/;

function encode(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}
function decode(value: string): Uint8Array {
  if (typeof value !== "string" || !TOKEN.test(value)) throw new MembershipLeaseError("SIGNING_KEY_INVALID");
  const normalized = value.replace(/-/g, "+").replace(/_/g, "/");
  const bytes = Uint8Array.from(atob(normalized + "=".repeat((4 - normalized.length % 4) % 4)),
    char => char.charCodeAt(0));
  if (encode(bytes) !== value) throw new MembershipLeaseError("SIGNING_KEY_INVALID");
  return bytes;
}
function toBuffer(bytes: Uint8Array): ArrayBuffer {
  return bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength) as ArrayBuffer;
}
async function sha256(value: string): Promise<string> {
  return encode(new Uint8Array(await crypto.subtle.digest("SHA-256", toBuffer(new TextEncoder().encode(value)))));
}
function canonicalJwk(value: unknown): JsonWebKey {
  if (!value || typeof value !== "object" || Array.isArray(value)) {
    throw new MembershipLeaseError("SIGNING_KEY_INVALID");
  }
  const jwk = value as Record<string, unknown>;
  if (Object.keys(jwk).sort().join(",") !== "crv,kty,x,y" ||
      jwk.kty !== "EC" || jwk.crv !== "P-256" ||
      typeof jwk.x !== "string" || typeof jwk.y !== "string" ||
      decode(jwk.x).byteLength !== 32 || decode(jwk.y).byteLength !== 32) {
    throw new MembershipLeaseError("SIGNING_KEY_INVALID");
  }
  return { kty: "EC", crv: "P-256", x: jwk.x, y: jwk.y };
}
function canonicalJwkJson(jwk: JsonWebKey): string {
  return JSON.stringify({ crv: "P-256", kty: "EC", x: jwk.x, y: jwk.y });
}
async function verifyP256(
  jwk: JsonWebKey,
  signature: string,
  message: string,
): Promise<boolean> {
  try {
    const raw = decode(signature);
    if (raw.byteLength !== 64) return false;
    const key = await crypto.subtle.importKey(
      "jwk", jwk, { name: "ECDSA", namedCurve: "P-256" }, false, ["verify"],
    );
    return crypto.subtle.verify(
      { name: "ECDSA", hash: "SHA-256" }, key, toBuffer(raw),
      toBuffer(new TextEncoder().encode(message)),
    );
  } catch { return false; }
}
function pemPkcs8(value: string): ArrayBuffer {
  if (typeof value !== "string" || !value.includes("-----BEGIN PRIVATE KEY-----") ||
      !value.includes("-----END PRIVATE KEY-----")) {
    throw new MembershipLeaseError("SIGNING_NOT_CONFIGURED");
  }
  const encoded = value.replace("-----BEGIN PRIVATE KEY-----", "")
    .replace("-----END PRIVATE KEY-----", "").replace(/\s/g, "");
  if (!/^[A-Za-z0-9+/]+={0,2}$/.test(encoded)) throw new MembershipLeaseError("SIGNING_KEY_INVALID");
  const binary = atob(encoded);
  return toBuffer(Uint8Array.from(binary, char => char.charCodeAt(0)));
}
async function loadVerifiedSigningKey(
  db: MembershipLeaseDatabase,
  env: LeaseSigningEnvironment,
  now: number,
): Promise<{ kid: string; publicJwk: JsonWebKey; privateKey: CryptoKey; validUntil: number | null }> {
  if (!env.LEASE_SIGNING_PRIVATE_KEY_PEM || !env.LEASE_SIGNING_KEY_ID ||
      !env.LEASE_ROOT_PUBLIC_KEY_JWK || !KID.test(env.LEASE_SIGNING_KEY_ID) ||
      (env.APP_ENV !== "staging" && env.APP_ENV !== "production")) {
    throw new MembershipLeaseError("SIGNING_NOT_CONFIGURED");
  }
  let rootJwk: JsonWebKey;
  try { rootJwk = canonicalJwk(JSON.parse(env.LEASE_ROOT_PUBLIC_KEY_JWK)); }
  catch { throw new MembershipLeaseError("SIGNING_KEY_INVALID"); }

  const row = await db.prepare(
    "SELECT kid,environment,algorithm,public_jwk,status,valid_from,valid_until,revoked_at,root_signature " +
    "FROM signing_key_registry WHERE kid=? AND environment=? AND status='ACTIVE' AND revoked_at IS NULL " +
    "AND valid_from<=? AND (valid_until IS NULL OR valid_until>?)"
  ).bind(env.LEASE_SIGNING_KEY_ID, env.APP_ENV, now, now).first<SigningKeyRow>();
  if (!row || row.algorithm !== "ES256") throw new MembershipLeaseError("SIGNING_KEY_UNAVAILABLE");

  let publicJwk: JsonWebKey;
  try { publicJwk = canonicalJwk(JSON.parse(row.public_jwk)); }
  catch { throw new MembershipLeaseError("SIGNING_KEY_INVALID"); }
  const publicJson = canonicalJwkJson(publicJwk);
  if (publicJson !== row.public_jwk) throw new MembershipLeaseError("SIGNING_KEY_INVALID");
  const registryPayload = JSON.stringify([
    "TikTokReader signing key registry v1",
    row.environment,
    row.kid,
    row.algorithm,
    publicJson,
    row.valid_from,
    row.valid_until,
  ]);
  if (!await verifyP256(rootJwk, row.root_signature, registryPayload)) {
    throw new MembershipLeaseError("SIGNING_KEY_INVALID");
  }

  let privateKey: CryptoKey;
  try {
    privateKey = await crypto.subtle.importKey(
      "pkcs8", pemPkcs8(env.LEASE_SIGNING_PRIVATE_KEY_PEM),
      { name: "ECDSA", namedCurve: "P-256" }, false, ["sign"],
    );
  } catch { throw new MembershipLeaseError("SIGNING_KEY_INVALID"); }
  return { kid: row.kid, publicJwk, privateKey, validUntil: row.valid_until };
}

async function readMembership(
  db: MembershipLeaseDatabase,
  accountId: string,
  now: number,
  policyVersion: number,
): Promise<{ membership: MembershipRow; permissions: PermissionSet }> {
  const membership = await db.prepare(
    "SELECT m.id,m.plan,m.valid_until," +
    "(SELECT hm.valid_until FROM guest_relationships g " +
    "JOIN accounts ha ON ha.id=g.principal_account_id " +
    "JOIN memberships hm ON hm.account_id=g.principal_account_id " +
    "WHERE g.guest_account_id=m.account_id AND g.status='ACTIVE' AND ha.status='ACTIVE' " +
    "AND hm.plan='FULL' AND hm.status='ACTIVE' AND hm.valid_from<=? " +
    "AND (hm.valid_until IS NULL OR hm.valid_until>?) ORDER BY hm.created_at DESC LIMIT 1) AS guest_host_valid_until " +
    "FROM memberships m WHERE m.account_id=? AND m.status='ACTIVE' AND m.valid_from<=? " +
    "AND (m.valid_until IS NULL OR m.valid_until>?) " +
    "AND (m.plan<>'GUEST' OR EXISTS (" +
    "SELECT 1 FROM guest_relationships g JOIN accounts ha ON ha.id=g.principal_account_id " +
    "JOIN memberships hm ON hm.account_id=g.principal_account_id " +
    "WHERE g.guest_account_id=m.account_id AND g.status='ACTIVE' AND ha.status='ACTIVE' " +
    "AND hm.plan='FULL' AND hm.status='ACTIVE' AND hm.valid_from<=? " +
    "AND (hm.valid_until IS NULL OR hm.valid_until>?))) " +
    "ORDER BY CASE m.plan WHEN 'FULL' THEN 4 WHEN 'GUEST' THEN 3 WHEN 'CUSTOM' THEN 2 WHEN 'FREE' THEN 1 ELSE 0 END DESC, " +
    "m.created_at DESC LIMIT 1"
  ).bind(now, now, accountId, now, now, now, now)
    .first<MembershipRow>();
  if (!membership) throw new MembershipLeaseError("MEMBERSHIP_UNAVAILABLE");

  if (membership.plan !== "CUSTOM") {
    return { membership, permissions: resolvePermissions(membership.plan) };
  }
  const rows = await db.prepare(
    "SELECT permission_key,enabled FROM membership_permissions WHERE membership_id=? AND policy_version=?"
  ).bind(membership.id, policyVersion).all<PermissionRow>();
  const custom: Partial<Record<Permission, boolean>> = {};
  for (const row of rows.results ?? []) {
    if ((PERMISSIONS as readonly string[]).includes(row.permission_key)) {
      custom[row.permission_key as Permission] = row.enabled === 1;
    }
  }
  return { membership, permissions: resolvePermissions("CUSTOM", custom) };
}

function makeJwtHeader(kid: string): string {
  return encode(new TextEncoder().encode(JSON.stringify({ alg: "ES256", kid, typ: "JWT" })));
}

export async function issueMembershipLease(
  db: MembershipLeaseDatabase,
  env: LeaseSigningEnvironment,
  session: LeaseSessionBinding,
  now = Math.floor(Date.now() / 1000),
): Promise<IssuedMembershipLease> {
  if (!Number.isSafeInteger(now) || now <= 0 ||
      !session.accountId || !session.deviceId || !session.sessionId ||
      !/^[A-Za-z0-9_-]{43}$/.test(session.keyThumbprint) ||
      !Number.isSafeInteger(session.absoluteSessionExpiresAt) ||
      session.absoluteSessionExpiresAt <= now ||
      !Number.isSafeInteger(session.idleSessionExpiresAt) ||
      session.idleSessionExpiresAt <= now) {
    throw new MembershipLeaseError("INVALID_INPUT");
  }

  const policy = await db.prepare(
    "SELECT policy_version,policy_digest FROM membership_policy_versions WHERE status='ACTIVE' LIMIT 2"
  ).all<PolicyRow>();
  if (!policy.results || policy.results.length !== 1 ||
      policy.results[0].policy_digest !== ACCESS_POLICY_DIGEST) {
    throw new MembershipLeaseError("POLICY_UNAVAILABLE");
  }
  const policyVersion = policy.results[0].policy_version;
  const [membershipData, signing] = await Promise.all([
    readMembership(db, session.accountId, now, policyVersion),
    loadVerifiedSigningKey(db, env, now),
  ]);
  const membership = membershipData.membership;
  let expiresAt = Math.min(now + MAX_OFFLINE_LEASE_SECONDS,
    session.absoluteSessionExpiresAt, session.idleSessionExpiresAt);
  if (membership.valid_until !== null) expiresAt = Math.min(expiresAt, membership.valid_until);
  if (membership.plan === "GUEST" && membership.guest_host_valid_until !== null) {
    expiresAt = Math.min(expiresAt, membership.guest_host_valid_until);
  }
  if (signing.validUntil !== null) expiresAt = Math.min(expiresAt, signing.validUntil);
  if (!isLeaseLifetimeWithinPolicy(now, expiresAt) || expiresAt <= now) {
    throw new MembershipLeaseError("SESSION_EXPIRED");
  }

  const leaseId = crypto.randomUUID();
  const claims: MembershipLeaseClaims = {
    issuer: "tik-tok-reader-membership-api",
    subject: session.accountId,
    deviceId: session.deviceId,
    deviceKeyThumbprint: session.keyThumbprint,
    plan: membership.plan,
    permissions: membershipData.permissions,
    issuedAt: now,
    expiresAt,
    absoluteSessionExpiresAt: session.absoluteSessionExpiresAt,
    policyVersion,
    leaseId,
    signingKeyId: signing.kid,
  };
  const header = makeJwtHeader(signing.kid);
  const payload = encode(new TextEncoder().encode(JSON.stringify(claims)));
  const signingInput = header + "." + payload;
  let signature: Uint8Array;
  try {
    signature = new Uint8Array(await crypto.subtle.sign(
      { name: "ECDSA", hash: "SHA-256" }, signing.privateKey,
      toBuffer(new TextEncoder().encode(signingInput)),
    ));
  } catch { throw new MembershipLeaseError("SIGNING_KEY_INVALID"); }
  if (signature.byteLength !== 64) throw new MembershipLeaseError("SIGNING_KEY_INVALID");
  const token = signingInput + "." + encode(signature);
  if (!await verifyP256(signing.publicJwk, encode(signature), signingInput)) {
    throw new MembershipLeaseError("SIGNING_KEY_INVALID");
  }
  const leaseDigest = await sha256(token);

  let inserted: DbResult;
  try {
    inserted = await db.prepare(
      "INSERT INTO lease_issuance_records " +
      "(lease_id,account_id,device_id,policy_version,signing_key_id,lease_digest,issued_at,expires_at,revoked_at," +
      "environment,session_id,membership_id,membership_type,device_key_thumbprint,revocation_reason) " +
      "VALUES (?,?,?,?,?,?,?,?,NULL,?,?,?,?,?,NULL)"
    ).bind(
      leaseId, session.accountId, session.deviceId, policyVersion, signing.kid,
      leaseDigest, now, expiresAt, env.APP_ENV, session.sessionId, membership.id,
      membership.plan, session.keyThumbprint,
    ).run();
  } catch { throw new MembershipLeaseError("LEASE_ISSUANCE_FAILED"); }
  if (inserted.success === false || inserted.meta?.changes !== 1) {
    throw new MembershipLeaseError("LEASE_ISSUANCE_FAILED");
  }
  return { token, claims };
}
