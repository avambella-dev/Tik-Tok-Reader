/**
 * HTTP adapter for the approved-recovery replacement-device registration.
 * The Discord OAuth CHALLENGE action is the only public way to obtain a
 * challenge; completion requires proof of possession of the new P-256 key.
 */
import {
  completeRecoveryDeviceRegistration,
  RecoveryDeviceError,
  type RecoveryDeviceDatabase,
  type RecoveryDeviceInput,
} from "./recovery-device-registration-service";

interface Statement {
  bind(...values: unknown[]): Statement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  run(): Promise<{ success?: boolean; meta?: { changes?: number } }>;
}
type Database = Omit<RecoveryDeviceDatabase, "prepare"> & { prepare(query: string): Statement };
export interface RecoveryDeviceRouteEnvironment {
  APP_ENV?: string;
  ACCOUNT_RECOVERY_DEVICE_ENDPOINT_ENABLED?: string;
  DEVICE_RATE_LIMIT_PEPPER?: string;
  SESSION_IDEMPOTENCY_ENCRYPTION_KEY?: string;
  DB?: Database;
}
const HOST = "tik-tok-reader-membership-staging.rxxsk8.workers.dev";
const PATH = "/v1/account-recovery/device/complete";
const MAX_BODY = 4096;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const TOKEN = /^[A-Za-z0-9_-]{43}$/;
const B64_SIGNATURE = /^[A-Za-z0-9_-]{86}$/;
const IDEMPOTENCY = /^[A-Za-z0-9_-]{22,86}$/;
const FIELDS = ["recoveryId","challengeId","challenge","publicKey","platform","label","appVersion","timestamp","idempotencyKey","signature"];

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
async function readBody(request: Request): Promise<string | null> {
  if ((request.headers.get("content-type") ?? "").split(";")[0].trim().toLowerCase() !== "application/json") return null;
  const length = request.headers.get("content-length");
  if (length !== null && (!/^\d{1,5}$/.test(length) || Number(length) > MAX_BODY)) return null;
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
function parseInput(source: string | null): RecoveryDeviceInput | null {
  if (!source || source.includes("\\") ||
      FIELDS.some(field => (source.match(new RegExp('"'+field+'"\\s*:', "g")) ?? []).length !== 1)) return null;
  try {
    const value: unknown = JSON.parse(source);
    if (!value || typeof value !== "object" || Array.isArray(value)) return null;
    const body = value as Record<string, unknown>;
    if (Object.keys(body).length !== FIELDS.length || FIELDS.some(field => !(field in body))) return null;
    const key = body.publicKey;
    if (!key || typeof key !== "object" || Array.isArray(key)) return null;
    const jwk = key as Record<string, unknown>;
    if (["crv", "kty", "x", "y"].some(field =>
          (source.match(new RegExp('"'+field+'"\\\\s*:', "g")) ?? []).length !== 1) ||
        Object.keys(jwk).sort().join(",") !== "crv,kty,x,y" ||
        jwk.kty !== "EC" || jwk.crv !== "P-256" ||
        typeof jwk.x !== "string" || !/^[A-Za-z0-9_-]{43}$/.test(jwk.x) ||
        typeof jwk.y !== "string" || !/^[A-Za-z0-9_-]{43}$/.test(jwk.y)) return null;
    if (typeof body.recoveryId !== "string" || !UUID.test(body.recoveryId) ||
        typeof body.challengeId !== "string" || !UUID.test(body.challengeId) ||
        typeof body.challenge !== "string" || !TOKEN.test(body.challenge) ||
        body.platform !== "ANDROID" ||
        typeof body.label !== "string" || body.label.length < 1 || body.label.length > 48 ||
        /[\u0000-\u001f\u007f]/.test(body.label) ||
        typeof body.appVersion !== "string" || body.appVersion.length < 1 || body.appVersion.length > 32 ||
        !/^[A-Za-z0-9][A-Za-z0-9.+_-]*$/.test(body.appVersion) ||
        typeof body.timestamp !== "number" || !Number.isSafeInteger(body.timestamp) ||
        typeof body.idempotencyKey !== "string" || !IDEMPOTENCY.test(body.idempotencyKey) ||
        typeof body.signature !== "string" || !B64_SIGNATURE.test(body.signature)) return null;
    return {
      recoveryId: body.recoveryId, challengeId: body.challengeId, challenge: body.challenge,
      publicKey: { kty: "EC", crv: "P-256", x: jwk.x, y: jwk.y },
      platform: "ANDROID", label: body.label, appVersion: body.appVersion,
      timestamp: body.timestamp, idempotencyKey: body.idempotencyKey, signature: body.signature,
    };
  } catch { return null; }
}
function encode(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}
async function bucket(pepper: string, scope: string, subject: string): Promise<string> {
  const key = await crypto.subtle.importKey("raw", new TextEncoder().encode(pepper),
    { name: "HMAC", hash: "SHA-256" }, false, ["sign"]);
  return encode(new Uint8Array(await crypto.subtle.sign("HMAC", key,
    new TextEncoder().encode("ttr-recovery-device-complete:v1:"+scope+":"+subject))));
}
async function allow(db: Database, pepper: string, scope: string, subject: string, limit: number, now: number): Promise<boolean> {
  const windowStart = Math.floor(now / 60) * 60;
  const key = await bucket(pepper, scope, subject);
  const cleanup = await db.prepare("DELETE FROM oauth_rate_limits WHERE window_start < ?").bind(now - 120).run();
  if (cleanup.success === false) return false;
  const row = await db.prepare(
    "INSERT INTO oauth_rate_limits (bucket_key,window_start,request_count) VALUES (?,?,1) " +
    "ON CONFLICT(bucket_key) DO UPDATE SET request_count=CASE " +
    "WHEN oauth_rate_limits.window_start=excluded.window_start THEN oauth_rate_limits.request_count+1 ELSE 1 END, " +
    "window_start=excluded.window_start RETURNING request_count",
  ).bind(key, windowStart).first<{ request_count: number }>();
  return Boolean(row && Number.isSafeInteger(row.request_count) && row.request_count <= limit);
}
export async function handleRecoveryDeviceCompletionRoute(
  request: Request, env: RecoveryDeviceRouteEnvironment, requestId: string,
): Promise<Response> {
  const url = new URL(request.url);
  if (env.APP_ENV !== "staging" || env.ACCOUNT_RECOVERY_DEVICE_ENDPOINT_ENABLED !== "true" ||
      url.hostname !== HOST || url.pathname !== PATH || url.search !== "" ||
      request.method !== "POST" || !env.DB ||
      !env.DEVICE_RATE_LIMIT_PEPPER || env.DEVICE_RATE_LIMIT_PEPPER.length < 32 ||
      !env.SESSION_IDEMPOTENCY_ENCRYPTION_KEY ||
      !/^[A-Za-z0-9_-]{43}$/.test(env.SESSION_IDEMPOTENCY_ENCRYPTION_KEY)) {
    return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);
  }
  try {
    const now = Math.floor(Date.now() / 1000);
    const ip = request.headers.get("CF-Connecting-IP") ?? "unknown";
    if (!await allow(env.DB, env.DEVICE_RATE_LIMIT_PEPPER, "ip", ip, 5, now)) {
      return fail("RATE_LIMITED", "Demasiadas solicitudes.", 429, requestId, 60);
    }
    const input = parseInput(await readBody(request));
    if (!input) return fail("INVALID_BODY", "El cuerpo de la solicitud no es válido.", 400, requestId);
    if (!await allow(env.DB, env.DEVICE_RATE_LIMIT_PEPPER, "recovery", input.recoveryId, 3, now)) {
      return fail("RATE_LIMITED", "Demasiados intentos para esta recuperación.", 429, requestId, 60);
    }
    const result = await completeRecoveryDeviceRegistration(
      env.DB, env.SESSION_IDEMPOTENCY_ENCRYPTION_KEY, input, now,
    );
    return respond({ result: "completed", ...result, requestId }, 200, requestId);
  } catch (error) {
    if (error instanceof RecoveryDeviceError) {
      const status = error.code === "INVALID_INPUT" ? 400 :
        error.code === "RECOVERY_NOT_APPROVED" || error.code === "CHALLENGE_NOT_AVAILABLE" ? 409 :
        error.code === "INVALID_PROOF" ? 401 :
        error.code === "IDEMPOTENCY_CONFLICT" ? 409 : 503;
      return fail(error.code, "No se pudo completar el registro del dispositivo sustituto.", status, requestId);
    }
    return fail("SERVICE_UNAVAILABLE", "El registro del dispositivo no está disponible temporalmente.", 503, requestId, 5);
  }
}
