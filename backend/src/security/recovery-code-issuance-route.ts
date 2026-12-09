/**
 * One-time recovery-code issuance for an authenticated account owner.
 *
 * Requires a fresh registered-device signature and a live access session
 * belonging to that same device. Plaintext codes are returned only here.
 */
import { authenticateAndRateLimitDeviceRequest, type AuthenticatedDeviceDatabase } from "./authenticated-device-request";
import { authenticateAccessToken, type SessionDatabase } from "./session-service";
import { issueRecoveryCodes, RecoveryCodeError, type RecoveryCodeKeyRing } from "./recovery-code-service";

interface Statement {
  bind(...values: unknown[]): Statement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  run(): Promise<{ success?: boolean; meta?: { changes?: number } }>;
}
type Database = SessionDatabase & AuthenticatedDeviceDatabase & {
  prepare(query: string): Statement;
};
export interface RecoveryCodeIssuanceEnvironment {
  APP_ENV?: string;
  RECOVERY_CODE_ISSUANCE_ENDPOINT_ENABLED?: string;
  DEVICE_RATE_LIMIT_PEPPER?: string;
  RECOVERY_CODE_HMAC_CURRENT_VERSION?: string;
  RECOVERY_CODE_HMAC_KEY_V1?: string;
  RECOVERY_CODE_HMAC_KEY_V2?: string;
  RECOVERY_CODE_HMAC_KEY_V3?: string;
  RECOVERY_CODE_HMAC_KEY_V4?: string;
  DB?: Database;
}
const HOST = "tik-tok-reader-membership-staging.rxxsk8.workers.dev";
const PATH = "/v1/recovery-codes/issue";
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

function respond(body: unknown, status: number, requestId: string, retry?: number): Response {
  const headers = new Headers({
    "content-type": "application/json; charset=utf-8", "cache-control": "no-store",
    "pragma": "no-cache", "x-content-type-options": "nosniff", "referrer-policy": "no-referrer",
    "cross-origin-resource-policy": "same-origin", "x-request-id": requestId,
  });
  if (retry !== undefined) headers.set("retry-after", String(Math.max(1, retry)));
  return new Response(JSON.stringify(body), { status, headers });
}
function fail(code: string, message: string, status: number, requestId: string, retry?: number): Response {
  return respond({ error: { code, message }, requestId }, status, requestId, retry);
}
function decodeKey(value: string): Uint8Array | null {
  if (!/^[A-Za-z0-9_-]{43}$/.test(value)) return null;
  try {
    const binary = atob(value.replace(/-/g, "+").replace(/_/g, "/") + "=");
    const bytes = Uint8Array.from(binary, char => char.charCodeAt(0));
    return bytes.byteLength === 32 ? bytes : null;
  } catch { return null; }
}
function readKeyRing(env: RecoveryCodeIssuanceEnvironment): RecoveryCodeKeyRing | null {
  const currentVersion = Number(env.RECOVERY_CODE_HMAC_CURRENT_VERSION);
  if (!Number.isSafeInteger(currentVersion) || currentVersion < 1 || currentVersion > 4) return null;
  const configured = [env.RECOVERY_CODE_HMAC_KEY_V1, env.RECOVERY_CODE_HMAC_KEY_V2,
    env.RECOVERY_CODE_HMAC_KEY_V3, env.RECOVERY_CODE_HMAC_KEY_V4];
  const keys: Record<number, Uint8Array> = {};
  for (let index = 0; index < configured.length; index++) {
    const value = configured[index];
    if (value !== undefined) {
      const key = decodeKey(value);
      if (!key) return null;
      keys[index + 1] = key;
    }
  }
  return keys[currentVersion] ? { currentVersion, keys } : null;
}
async function bucketKey(pepper: string, scope: string, subject: string): Promise<string> {
  const key = await crypto.subtle.importKey("raw", new TextEncoder().encode(pepper),
    { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  const digest = new Uint8Array(await crypto.subtle.sign("HMAC", key,
    new TextEncoder().encode(`ttr-recovery-code-issuance:v1:${scope}:${subject}`)));
  let binary = "";
  for (const byte of digest) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}
async function consumeBucket(
  db: Database, pepper: string, scope: string, subject: string,
  limit: number, windowSeconds: number, now: number,
): Promise<boolean> {
  const start = Math.floor(now / windowSeconds) * windowSeconds;
  const key = await bucketKey(pepper, scope, subject);
  const cleanup = await db.prepare("DELETE FROM oauth_rate_limits WHERE window_start < ?")
    .bind(now - 86_400).run();
  if (cleanup.success === false) return false;
  const row = await db.prepare(
    `INSERT INTO oauth_rate_limits (bucket_key, window_start, request_count) VALUES (?, ?, 1)
     ON CONFLICT(bucket_key) DO UPDATE SET
       request_count = CASE WHEN oauth_rate_limits.window_start = excluded.window_start
         THEN oauth_rate_limits.request_count + 1 ELSE 1 END,
       window_start = excluded.window_start RETURNING request_count`,
  ).bind(key, start).first<{ request_count: number }>();
  return Boolean(row && Number.isSafeInteger(row.request_count) && row.request_count <= limit);
}
function deviceFailure(reason: string, requestId: string, retry?: number): Response {
  if (reason === "RATE_LIMITED") return fail("RATE_LIMITED", "Demasiadas solicitudes.", 429, requestId, retry ?? 60);
  if (reason === "DEVICE_INACTIVE" || reason === "INVALID_DEVICE") {
    return fail("DEVICE_INACTIVE", "El dispositivo no está autorizado.", 403, requestId);
  }
  if (reason === "NONCE_REPLAY") return fail("REQUEST_REPLAYED", "La solicitud ya fue utilizada.", 409, requestId);
  return fail("DEVICE_AUTHENTICATION_FAILED", "No fue posible autenticar el dispositivo.", 401, requestId);
}

export async function handleRecoveryCodeIssuanceRoute(
  request: Request, env: RecoveryCodeIssuanceEnvironment, requestId: string,
): Promise<Response> {
  const url = new URL(request.url);
  const keyRing = readKeyRing(env);
  if (env.APP_ENV !== "staging" || env.RECOVERY_CODE_ISSUANCE_ENDPOINT_ENABLED !== "true" ||
      url.hostname !== HOST || !env.DB || !env.DEVICE_RATE_LIMIT_PEPPER ||
      env.DEVICE_RATE_LIMIT_PEPPER.length < 32 || !keyRing) {
    return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);
  }
  if (request.method !== "POST" || url.pathname !== PATH || url.search !== "") {
    return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);
  }
  if ((request.headers.get("content-type") ?? "").split(";")[0].trim().toLowerCase() !== "application/json" ||
      (request.headers.get("content-length") !== null && request.headers.get("content-length") !== "0")) {
    return fail("INVALID_BODY", "La solicitud debe tener un cuerpo JSON vacío.", 400, requestId);
  }
  const body = new Uint8Array(await request.arrayBuffer());
  if (body.byteLength !== 0) return fail("INVALID_BODY", "La solicitud debe tener un cuerpo vacío.", 400, requestId);

  const authorization = request.headers.get("authorization") ?? "";
  const bearer = /^Bearer ([A-Za-z0-9_-]{43})$/.exec(authorization);
  const deviceId = request.headers.get("x-ttr-device-id") ?? "";
  const timestampText = request.headers.get("x-ttr-timestamp") ?? "";
  const nonce = request.headers.get("x-ttr-nonce") ?? "";
  const signedRequestId = request.headers.get("x-ttr-request-id") ?? "";
  const signature = request.headers.get("x-ttr-signature") ?? "";
  if (!bearer || !/^[1-9]\d{0,11}$/.test(timestampText) ||
      !/^[A-Za-z0-9_-]{1,128}$/.test(deviceId) ||
      !/^[A-Za-z0-9_-]{22,128}$/.test(nonce) || !UUID.test(signedRequestId) ||
      !/^[A-Za-z0-9_-]{86}$/.test(signature)) {
    return fail("INVALID_DEVICE_REQUEST", "Faltan credenciales de sesión o firma del dispositivo.", 400, requestId);
  }

  try {
    const authenticated = await authenticateAndRateLimitDeviceRequest(env.DB, {
      method: "POST", pathAndQuery: url.pathname + url.search, body,
      timestamp: Number(timestampText), nonce, requestId: signedRequestId, deviceId, signature,
    }, env.DEVICE_RATE_LIMIT_PEPPER, "recovery-code-issue");
    if (authenticated.ok === false) return deviceFailure(authenticated.reason, requestId, authenticated.retryAfterSeconds);

    const session = await authenticateAccessToken(env.DB, bearer[1]);
    if (!session.authenticated || session.deviceId !== authenticated.value.deviceId) {
      return fail("SESSION_NOT_AUTHORIZED", "La sesión no pertenece al dispositivo activo.", 401, requestId);
    }
    const now = Math.floor(Date.now() / 1000);
    const recentAuthentication = await env.DB.prepare(
      "SELECT created_at FROM auth_sessions WHERE id = ? AND revoked_at IS NULL",
    ).bind(session.sessionId).first<{ created_at: number }>();
    if (!recentAuthentication || !Number.isSafeInteger(recentAuthentication.created_at) ||
        recentAuthentication.created_at < now - 300 || recentAuthentication.created_at > now) {
      return fail("REAUTHENTICATION_REQUIRED", "Vuelve a iniciar sesión para confirmar la emisión de códigos.", 403, requestId);
    }
    const ip = request.headers.get("CF-Connecting-IP") ?? "unknown";
    if (!await consumeBucket(env.DB, env.DEVICE_RATE_LIMIT_PEPPER, "account", session.accountId, 2, 86_400, now) ||
        !await consumeBucket(env.DB, env.DEVICE_RATE_LIMIT_PEPPER, "ip", ip, 5, 60, now)) {
      return fail("RATE_LIMITED", "Se alcanzó el límite de emisión. Inténtalo más tarde.", 429, requestId, 60);
    }

    const issued = await issueRecoveryCodes(env.DB, session.accountId, keyRing, now);
    return respond({
      codes: issued.codes, count: issued.codes.length, keyVersion: issued.keyVersion,
      issuedAt: issued.issuedAt, requestId,
    }, 200, requestId);
  } catch (error) {
    if (error instanceof RecoveryCodeError) {
      const status = error.code === "ACCOUNT_NOT_ACTIVE" ? 403 :
        error.code === "INVALID_INPUT" ? 400 : 503;
      return fail(error.code, "No fue posible emitir los códigos de recuperación.", status, requestId);
    }
    return fail("SERVICE_UNAVAILABLE", "La emisión no está disponible temporalmente.", 503, requestId, 5);
  }
}
