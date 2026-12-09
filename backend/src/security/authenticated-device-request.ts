/**
 * Central device authentication sequence for protected device operations.
 *
 * Order is security-critical: registered-key signature verification, atomic
 * nonce/request-id reservation, then per-device rate limiting. Callers must
 * not execute the protected operation unless this helper returns ok:true.
 */
import {
  authenticateSignedDeviceRequest,
} from "./device-request-auth";
import {
  consumeDeviceRateLimit,
  type DeviceRateLimitDatabase,
} from "./device-rate-limit";
import type { SignedDeviceRequest, VerifiedDeviceRequest } from "./device-request-signature";

interface AuthenticatedDeviceStatement {
  bind(...values: unknown[]): AuthenticatedDeviceStatement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  run(): Promise<{ success?: boolean; meta?: { changes?: number } }>;
}
export interface AuthenticatedDeviceDatabase {
  prepare(query: string): AuthenticatedDeviceStatement;
}

export type AuthenticatedDeviceRequestResult =
  | { ok: true; value: VerifiedDeviceRequest;
      keyThumbprint: string; nonceExpiresAt: number; remaining: number; resetAt: number }
  | { ok: false; reason: string; retryAfterSeconds?: number };

export async function authenticateAndRateLimitDeviceRequest(
  database: AuthenticatedDeviceDatabase,
  input: Omit<SignedDeviceRequest, "publicKeyJwk">,
  rateLimitPepper: string,
  operation = "session-refresh",
  nowSeconds = Math.floor(Date.now() / 1000),
): Promise<AuthenticatedDeviceRequestResult> {
  const authenticated = await authenticateSignedDeviceRequest(database, input, nowSeconds);
  if (authenticated.ok === false) return { ok: false, reason: authenticated.reason };

  const limit = await consumeDeviceRateLimit(
    database, authenticated.value.deviceId, rateLimitPepper, operation, nowSeconds,
  );
  if (limit.allowed === false) {
    return {
      ok: false,
      reason: "RATE_LIMITED",
      retryAfterSeconds: limit.retryAfterSeconds,
    };
  }

  return {
    ok: true,
    value: authenticated.value,
    keyThumbprint: authenticated.keyThumbprint,
    nonceExpiresAt: authenticated.nonceExpiresAt,
    remaining: limit.remaining,
    resetAt: limit.resetAt,
  };
}
