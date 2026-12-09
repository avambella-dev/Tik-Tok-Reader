/**
 * Durable anti-replay nonce reservation for Cloudflare D1.
 *
 * The unique constraints in 0003 make reservation race-safe across Worker
 * isolates. A conflict on either (device_id, nonce_hash) or
 * (device_id, request_id) is rejected. Database errors are intentionally
 * propagated so the HTTP layer can fail closed with 503.
 */
import { sha256Base64Url, type VerifiedDeviceRequest } from "./device-request-signature";

interface D1BoundStatement {
  first<R = Record<string, unknown>>(): Promise<R | null>;
  run(): Promise<{ success?: boolean }>;
}

interface D1PreparedStatement {
  bind(...values: unknown[]): D1BoundStatement;
}

export interface D1NonceDatabase {
  prepare(query: string): D1PreparedStatement;
}

export type NonceReservationResult =
  | { reserved: true; expiresAt: number }
  | { reserved: false; reason: "REPLAY" | "DEVICE_INACTIVE" | "INVALID_VERIFIED_REQUEST" };

export async function reserveDeviceRequestNonce(
  database: D1NonceDatabase,
  verified: VerifiedDeviceRequest,
  expectedKeyThumbprint: string,
  nowSeconds = Math.floor(Date.now() / 1000),
): Promise<NonceReservationResult> {
  if (
    !verified.deviceId ||
    !verified.nonce ||
    !verified.requestId ||
    typeof expectedKeyThumbprint !== "string" ||
    expectedKeyThumbprint.length < 16 || expectedKeyThumbprint.length > 128 ||
    !Number.isSafeInteger(nowSeconds) ||
    nowSeconds <= 0
  ) {
    return { reserved: false, reason: "INVALID_VERIFIED_REQUEST" };
  }

  const nonceHash = await sha256Base64Url(new TextEncoder().encode(verified.nonce));
  const expiresAt = nowSeconds + 300;
  // Bound nonce storage per active device. Expired entries cannot validate
  // again because signature timestamps have a much shorter acceptance window.
  const cleanup = await database.prepare(
    "DELETE FROM used_nonces WHERE device_id = ? AND expires_at <= ?",
  ).bind(verified.deviceId, nowSeconds).run();
  if (cleanup.success === false) throw new Error("Nonce cleanup failed");
  const inserted = await database.prepare(
    `INSERT INTO used_nonces
      (id, device_id, nonce_hash, request_id, created_at, expires_at)
     SELECT ?, d.id, ?, ?, ?, ?
       FROM devices d
       JOIN accounts a ON a.id = d.account_id
       JOIN device_key_history k ON k.device_id = d.id
      WHERE d.id = ? AND d.status = 'ACTIVE' AND d.revoked_at IS NULL
        AND a.status = 'ACTIVE'
        AND k.status = 'ACTIVE' AND k.key_thumbprint = ?
     ON CONFLICT DO NOTHING
     RETURNING id`,
  ).bind(
    crypto.randomUUID(),
    nonceHash,
    verified.requestId,
    nowSeconds,
    expiresAt,
    verified.deviceId,
    expectedKeyThumbprint,
  ).first<{ id: string }>();

  if (inserted) return { reserved: true, expiresAt };

  const stillActive = await database.prepare(
    `SELECT d.id
       FROM devices d
       JOIN accounts a ON a.id = d.account_id
       JOIN device_key_history k ON k.device_id = d.id
      WHERE d.id = ? AND d.status = 'ACTIVE' AND d.revoked_at IS NULL
        AND a.status = 'ACTIVE'
        AND k.status = 'ACTIVE' AND k.key_thumbprint = ?
      LIMIT 1`,
  ).bind(verified.deviceId, expectedKeyThumbprint).first<{ id: string }>();

  return stillActive
    ? { reserved: false, reason: "REPLAY" }
    : { reserved: false, reason: "DEVICE_INACTIVE" };
}
