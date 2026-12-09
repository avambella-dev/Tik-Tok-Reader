/**
 * Central device authentication sequence for protected device operations.
 *
 * Order is security-critical: registered-key signature verification, atomic
 * nonce/request-id reservation, then per-device rate limiting. Callers must
 * not execute the protected operation unless this helper returns ok:true.
 */
import {
  authenticateSignedDeviceRequest,
  type DeviceRequestAuthResult,
} from "./device-request-auth";
import {
  consumeDeviceRateLimit,
  type DeviceRateLimitDatabase,
} from "./device-rate-limit";
import type { SignedDeviceRequest } from "./device-request-signature";

export interface AuthenticatedDeviceDatabase extends DeviceRateLimitDatabase {
  prepare(query: string): {
    bind(...values: unknown[]): {
      first<T = Record<string, unknown>>(): Promise<T | null>;
      run(): Promise<{ success?: boolean; meta?: { changes?: number } }>;
    };
  };
}

export type AuthenticatedDeviceRequestResult =
  | { ok: true; value: DeviceRequestAuthResult extends { ok: true; value: infer T } ? T : never;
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
  if (!authenticated.ok) return authenticated;

  const limit = await consumeDeviceRateLimit(
    database, authenticated.value.deviceId, rateLimitPepper, operation, nowSeconds,
  );
  if (!limit.allowed) {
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
