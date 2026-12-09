/**
 * Public recovery initiation adapter. A one-time recovery code is verified
 * without consumption, then consumed inside the same D1 batch that starts the
 * recovery. The public caller cannot choose risk level or account identity.
 */
import { findRecoveryCodeOwner, type RecoveryCodeKeyRing } from "./recovery-code-service";
import {
  startAccountRecovery,
  RecoveryLifecycleError,
} from "./account-recovery-service";

interface Statement {
  bind(...values: unknown[]): Statement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  run(): Promise<{ success?: boolean; meta?: { changes?: number } }>;
}
type Database = {
  prepare(query: string): Statement;
  batch(statements: Statement[]): Promise<{ success?: boolean; meta?: { changes?: number } }[]>;
};
export interface AccountRecoveryEnvironment {
  APP_ENV?: string;
  ACCOUNT_RECOVERY_ENDPOINT_ENABLED?: string;
  DEVICE_RATE_LIMIT_PEPPER?: string;
  RECOVERY_CODE_HMAC_CURRENT_VERSION?: string;
  RECOVERY_CODE_HMAC_KEY_V1?: string;
  RECOVERY_CODE_HMAC_KEY_V2?: string;
  RECOVERY_CODE_HMAC_KEY_V3?: string;
  RECOVERY_CODE_HMAC_KEY_V4?: string;
  DB?: Database;
}
const HOST = "tik-tok-reader-membership-staging.rxxsk8.workers.dev";
const PATH = "/v1/account-recovery/start";
const MAX_BODY = 1024;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const CODE = /^TTR(?:-[0-9A-HJKMNP-TV-Z]{5}){5}-[0-9A-HJKMNP-TV-Z]$/;

function json(body: unknown, status: number, requestId: string, retry?: number): Response {
  const headers = new Headers({
    "content-type": "application/json; charset=utf-8", "cache-control": "no-store",
    "x-content-type-options": "nosniff", "referrer-policy": "no-referrer",
    "cross-origin-resource-policy": "same-origin", "x-request-id": requestId,
  });
  if (retry !== undefined) headers.set("retry-after", String(retry));
  return new Response(JSON.stringify(body), { status, headers });
}
function fail(code: string, message: string, status: number, requestId: string, retry?: number): Response {
  return json({ error: { code, message }, requestId }, status, requestId, retry);
}
async function readBody(request: Request): Promise<string | null> {
  if ((request.headers.get("content-type") ?? "").split(";")[0].trim().toLowerCase() !== "application/json") return null;
  const declared = request.headers.get("content-length");
  if (declared !== null && (!/^\d{1,5}$/.test(declared) || Number(declared) > MAX_BODY)) return null;
  if (!request.body) return null;
  const reader = request.body.getReader();
  const chunks: Uint8Array[] = [];
  let size = 0;
  try {
    while (true) {
      const part = await reader.read();
      if (part.done) break;
      size += part.value.byteLength;
      if (size > MAX_BODY) { await reader.cancel(); return null; }
      chunks.push(part.value);
    }
  } finally { reader.releaseLock(); }
  const bytes = new Uint8Array(size);
  let offset = 0;
  for (const chunk of chunks) { bytes.set(chunk, offset); offset += chunk.byteLength; }
  try { return new TextDecoder("utf-8", { fatal: true }).decode(bytes); } catch { return null; }
}
async function parseBody(request: Request): Promise<{ recoveryCode: string; oldDeviceId: string } | null> {
  const source = await readBody(request);
  if (!source || source.includes("\\") ||
      (source.match(/"recoveryCode"\s*:/g) ?? []).length !== 1 ||
      (source.match(/"oldDeviceId"\s*:/g) ?? []).length !== 1) return null;
  try {
    const value: unknown = JSON.parse(source);
    if (!value || typeof value !== "object" || Array.isArray(value)) return null;
    const body = value as Record<string, unknown>;
    if (Object.keys(body).length !== 2 || typeof body.recoveryCode !== "string" ||
        !CODE.test(body.recoveryCode.toUpperCase()) ||
        typeof body.oldDeviceId !== "string" || !UUID.test(body.oldDeviceId)) return null;
    return { recoveryCode: body.recoveryCode, oldDeviceId: body.oldDeviceId };
  } catch { return null; }
}
function decodeKey(value: string): Uint8Array | null {
  if (!/^[A-Za-z0-9_-]{43}$/.test(value)) return null;
  try {
    const normalized = value.replace(/-/g, "+").replace(/_/g, "/");
    const binary = atob(normalized + "=");
    const bytes = Uint8Array.from(binary, char => char.charCodeAt(0));
    return bytes.byteLength === 32 ? bytes : null;
  } catch { return null; }
}
function keyRing(env: AccountRecoveryEnvironment): RecoveryCodeKeyRing | null {
  const currentVersion = Number(env.RECOVERY_CODE_HMAC_CURRENT_VERSION);
  if (!Number.isSafeInteger(currentVersion) || currentVersion < 1 || currentVersion > 4) return null;
  const configured = [env.RECOVERY_CODE_HMAC_KEY_V1, env.RECOVERY_CODE_HMAC_KEY_V2,
    env.RECOVERY_CODE_HMAC_KEY_V3, env.RECOVERY_CODE_HMAC_KEY_V4];
  const keys: Record<number, Uint8Array> = {};
  for (let i = 0; i < configured.length; i++) {
    const value = configured[i];
    if (value !== undefined) {
      const key = decodeKey(value);
      if (!key) return null;
      keys[i + 1] = key;
    }
  }
  return keys[currentVersion] ? { currentVersion, keys } : null;
}
async function hash(value: string): Promise<string> {
  const bytes = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value));
  let binary = "";
  for (const byte of new Uint8Array(bytes)) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}
async function allow(request: Request, env: AccountRecoveryEnvironment): Promise<boolean> {
  const db = env.DB!;
  const now = Math.floor(Date.now() / 1000);
  const windowStart = Math.floor(now / 60) * 60;
  const ip = request.headers.get("CF-Connecting-IP") ?? "unknown";
  const bucket = await hash(env.DEVICE_RATE_LIMIT_PEPPER + ":account-recovery-start:" + ip);
  const cleanup = await db.prepare("DELETE FROM oauth_rate_limits WHERE window_start < ?").bind(now - 120).run();
  if (cleanup.success === false) return false;
  const row = await db.prepare(
    "INSERT INTO oauth_rate_limits (bucket_key,window_start,request_count) VALUES (?,?,1) " +
    "ON CONFLICT(bucket_key) DO UPDATE SET request_count=CASE " +
    "WHEN oauth_rate_limits.window_start=excluded.window_start THEN oauth_rate_limits.request_count+1 ELSE 1 END, " +
    "window_start=excluded.window_start RETURNING request_count"
  ).bind(bucket, windowStart).first<{ request_count: number }>();
  return Boolean(row && Number.isSafeInteger(row.request_count) && row.request_count <= 5);
}

export async function handleAccountRecoveryRoute(
  request: Request, env: AccountRecoveryEnvironment, requestId: string,
): Promise<Response> {
  const url = new URL(request.url);
  if (env.APP_ENV !== "staging" || env.ACCOUNT_RECOVERY_ENDPOINT_ENABLED !== "true" ||
      url.hostname !== HOST || !env.DB || !env.DEVICE_RATE_LIMIT_PEPPER ||
      env.DEVICE_RATE_LIMIT_PEPPER.length < 32 || !keyRing(env)) {
    return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);
  }
  if (request.method !== "POST" || url.pathname !== PATH || url.search !== "") {
    return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);
  }
  try {
    if (!await allow(request, env)) {
      return fail("RATE_LIMITED", "Demasiados intentos. Inténtalo más tarde.", 429, requestId, 60);
    }
    const body = await parseBody(request);
    if (!body) return fail("INVALID_BODY", "El cuerpo de la solicitud no es válido.", 400, requestId);
    const proof = await findRecoveryCodeOwner(env.DB, body.recoveryCode, keyRing(env)!);
    if (!proof) return fail("RECOVERY_NOT_AVAILABLE", "No se pudo iniciar la recuperación con esos datos.", 409, requestId);
    const started = await startAccountRecovery(env.DB, {
      accountId: proof.accountId, oldDeviceId: body.oldDeviceId,
      verificationMethod: "RECOVERY_CODE", riskLevel: "HIGH",
      reasonCode: "RECOVERY_CODE_VERIFIED",
      recoveryCodeProof: { codeHash: proof.codeHash, keyVersion: proof.keyVersion },
    });
    return json({
      recoveryId: started.recoveryId, status: started.status,
      requestedAt: started.requestedAt, waitUntil: started.waitUntil, requestId,
    }, 202, requestId);
  } catch (error) {
    if (error instanceof RecoveryLifecycleError) {
      const status = error.code === "INVALID_INPUT" ? 400 :
        error.code === "RECOVERY_ALREADY_ACTIVE" || error.code === "RECOVERY_NOT_AVAILABLE" ? 409 : 503;
      return fail(error.code, "No se pudo iniciar la recuperación con esos datos.", status, requestId);
    }
    return fail("SERVICE_UNAVAILABLE", "La recuperación no está disponible temporalmente.", 503, requestId, 5);
  }
}
