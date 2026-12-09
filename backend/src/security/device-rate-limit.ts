/**
 * Per-device fixed-window rate limiting for authenticated device operations.
 *
 * Call only after device signature verification and nonce reservation. The
 * bucket identifier is an HMAC so raw device identifiers never enter the
 * shared rate-limit table.
 */
interface D1Result { success?: boolean; meta?: { changes?: number } }
interface D1Statement {
  bind(...values: unknown[]): D1Statement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  run(): Promise<D1Result>;
}
export interface DeviceRateLimitDatabase { prepare(query: string): D1Statement }

export type DeviceRateLimitResult =
  | { allowed: true; remaining: number; resetAt: number }
  | { allowed: false; retryAfterSeconds: number; resetAt: number };

const WINDOW_SECONDS = 60;
const DEFAULT_LIMIT_PER_MINUTE = 10;
const OPERATION_LIMITS: Readonly<Record<string, number>> = { 'membership-lease': 6, 'recovery-code-issue': 3 };

async function bucketFor(deviceId: string, pepper: string, operation: string): Promise<string> {
  const key = await crypto.subtle.importKey(
    "raw", new TextEncoder().encode(pepper), { name: "HMAC", hash: "SHA-256" }, false, ["sign"],
  );
  const digest = new Uint8Array(await crypto.subtle.sign(
    "HMAC", key, new TextEncoder().encode(`ttr-device-rate:v1:${operation}:${deviceId}`),
  ));
  let binary = "";
  for (const byte of digest) binary += String.fromCharCode(byte);
  return btoa(binary).replaceAll("+", "-").replaceAll("/", "_").replace(/=+$/g, "");
}

export async function consumeDeviceRateLimit(
  database: DeviceRateLimitDatabase,
  deviceId: string,
  pepper: string,
  operation = "session-refresh",
  nowSeconds = Math.floor(Date.now() / 1000),
): Promise<DeviceRateLimitResult> {
  if (!/^[A-Za-z0-9_-]{1,128}$/.test(deviceId) ||
      typeof pepper !== "string" || pepper.length < 32 ||
      !/^[a-z0-9-]{1,48}$/.test(operation) ||
      !Number.isSafeInteger(nowSeconds) || nowSeconds <= 0) {
    throw new Error("Invalid device rate-limit input");
  }

  const limit = OPERATION_LIMITS[operation] ?? DEFAULT_LIMIT_PER_MINUTE;
  const windowStart = Math.floor(nowSeconds / WINDOW_SECONDS) * WINDOW_SECONDS;
  const resetAt = windowStart + WINDOW_SECONDS;
  const bucketKey = await bucketFor(deviceId, pepper, operation);

  await database.prepare("DELETE FROM oauth_rate_limits WHERE window_start < ?")
    .bind(nowSeconds - 120).run();

  const row = await database.prepare(
    `INSERT INTO oauth_rate_limits (bucket_key, window_start, request_count)
     VALUES (?, ?, 1)
     ON CONFLICT(bucket_key) DO UPDATE SET
       request_count = CASE
         WHEN oauth_rate_limits.window_start = excluded.window_start
         THEN oauth_rate_limits.request_count + 1 ELSE 1 END,
       window_start = excluded.window_start
     RETURNING request_count`,
  ).bind(bucketKey, windowStart).first<{ request_count: number }>();

  if (!row || !Number.isSafeInteger(row.request_count) || row.request_count < 1) {
    throw new Error("Device rate-limit storage failed");
  }
  if (row.request_count > limit) {
    return { allowed: false, retryAfterSeconds: Math.max(1, resetAt - nowSeconds), resetAt };
  }
  return { allowed: true, remaining: limit - row.request_count, resetAt };
}
