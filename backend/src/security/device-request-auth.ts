/**
 * Server-trusted device request authentication.
 *
 * The public key is loaded from the active key record in D1. Callers cannot
 * supply or override the verification key. A valid signature is followed by
 * an atomic nonce/request-id reservation before any protected action.
 */
import {
  verifyDeviceRequestSignature,
  type DeviceRequestVerificationResult,
  type SignedDeviceRequest,
  type VerifiedDeviceRequest,
} from "./device-request-signature";
import {
  reserveDeviceRequestNonce,
  type NonceReservationResult,
} from "./nonce-store";

interface D1Statement {
  bind(...values: unknown[]): D1Statement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  run(): Promise<{ success?: boolean }>;
}
export interface DeviceRequestAuthDatabase {
  prepare(query: string): D1Statement;
}

export type DeviceRequestAuthResult =
  | { ok: true; value: VerifiedDeviceRequest; keyThumbprint: string; nonceExpiresAt: number }
  | {
      ok: false;
      reason:
        | "INVALID_DEVICE"
        | "DEVICE_INACTIVE"
        | "INVALID_REGISTERED_KEY"
        | "SIGNATURE_INVALID"
        | "NONCE_REPLAY"
        | "INVALID_REQUEST";
    };

interface ActiveDeviceKeyRow {
  device_id: string;
  public_key_jwk: string;
  key_thumbprint: string;
}

function isPlainPublicP256Jwk(value: unknown): value is JsonWebKey {
  if (!value || typeof value !== "object" || Array.isArray(value)) return false;
  const jwk = value as Record<string, unknown>;
  return jwk.kty === "EC" &&
    jwk.crv === "P-256" &&
    typeof jwk.x === "string" && /^[A-Za-z0-9_-]{43}$/.test(jwk.x) &&
    typeof jwk.y === "string" && /^[A-Za-z0-9_-]{43}$/.test(jwk.y) &&
    !("d" in jwk);
}

/**
 * Verifies the request using the active public key stored for the device,
 * then reserves nonce + request ID in D1. The caller must pass the exact
 * raw request body and origin-form path/query used by the HTTP request.
 */
export async function authenticateSignedDeviceRequest(
  database: DeviceRequestAuthDatabase,
  input: Omit<SignedDeviceRequest, "publicKeyJwk">,
  nowSeconds = Math.floor(Date.now() / 1000),
): Promise<DeviceRequestAuthResult> {
  if (!/^[A-Za-z0-9_-]{1,128}$/.test(input.deviceId)) {
    return { ok: false, reason: "INVALID_DEVICE" };
  }

  const row = await database.prepare(
    `SELECT d.id AS device_id, k.public_key_jwk, k.key_thumbprint
       FROM devices d
       JOIN accounts a ON a.id = d.account_id
       JOIN device_key_history k ON k.device_id = d.id
      WHERE d.id = ? AND d.status = 'ACTIVE' AND d.revoked_at IS NULL
        AND a.status = 'ACTIVE' AND k.status = 'ACTIVE'
      LIMIT 1`,
  ).bind(input.deviceId).first<ActiveDeviceKeyRow>();

  if (!row) return { ok: false, reason: "DEVICE_INACTIVE" };

  let publicKeyJwk: JsonWebKey;
  try {
    const parsed: unknown = JSON.parse(row.public_key_jwk);
    if (!isPlainPublicP256Jwk(parsed)) {
      return { ok: false, reason: "INVALID_REGISTERED_KEY" };
    }
    publicKeyJwk = parsed;
  } catch {
    return { ok: false, reason: "INVALID_REGISTERED_KEY" };
  }

  const verified: DeviceRequestVerificationResult =
    await verifyDeviceRequestSignature({ ...input, publicKeyJwk }, nowSeconds);
  if (!verified.ok) {
    return { ok: false, reason: "SIGNATURE_INVALID" };
  }

  const reserved: NonceReservationResult = await reserveDeviceRequestNonce(
    database,
    verified.value,
    row.key_thumbprint,
    nowSeconds,
  );
  if (reserved.reserved === false) {
    return {
      ok: false,
      reason: reserved.reason === "REPLAY" ? "NONCE_REPLAY" :
        reserved.reason === "DEVICE_INACTIVE" ? "DEVICE_INACTIVE" : "INVALID_REQUEST",
    };
  }

  return {
    ok: true,
    value: verified.value,
    keyThumbprint: row.key_thumbprint,
    nonceExpiresAt: reserved.expiresAt,
  };
}
