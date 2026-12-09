import {
  completeRegistration, createRegistrationChallenge, RegistrationError,
  type RegistrationInput, type PublicP256Jwk,
} from "./device-registration-service";

interface HttpStatement {
  bind(...values: unknown[]): HttpStatement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  run(): Promise<{ success?: boolean }>;
}
type HttpDatabase = {
  prepare(query: string): HttpStatement;
  batch<T = { success?: boolean }>(statements: HttpStatement[]): Promise<T[]>;
};
export interface DeviceRegistrationEnvironment {
  APP_ENV?: string;
  DEVICE_REGISTRATION_ENDPOINT_ENABLED?: string;
  DEVICE_RATE_LIMIT_PEPPER?: string;
  SESSION_IDEMPOTENCY_ENCRYPTION_KEY?: string;
  DB?: HttpDatabase;
}
const HOST = "tik-tok-reader-membership-staging.rxxsk8.workers.dev";
const MAX_BODY = 8192;
const TOKEN = /^[A-Za-z0-9_-]{43}$/;
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

function json(body: unknown, status: number, requestId: string): Response {
  return new Response(JSON.stringify(body), { status, headers: {
    "content-type": "application/json; charset=utf-8", "cache-control": "no-store",
    "x-content-type-options": "nosniff", "referrer-policy": "no-referrer",
    "cross-origin-resource-policy": "same-origin", "x-request-id": requestId,
  }});
}
function fail(code: string, message: string, status: number, requestId: string, retry?: number): Response {
  const response = json({ error: { code, message }, requestId }, status, requestId);
  if (retry !== undefined) response.headers.set("retry-after", String(retry));
  return response;
}
async function readBody(request: Request): Promise<string | null> {
  if ((request.headers.get("content-type") ?? "").split(";")[0].trim().toLowerCase() !== "application/json") return null;
  const declared = request.headers.get("content-length");
  if (declared !== null && (!/^\d{1,8}$/.test(declared) || Number(declared) > MAX_BODY)) return null;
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
function keyCount(source: string, key: string): number {
  return (source.match(new RegExp('"' + key + '"\\s*:', "g")) ?? []).length;
}
async function parseObject(request: Request, expected: string[], nestedKeys: string[] = []): Promise<Record<string, unknown> | null> {
  const source = await readBody(request);
  if (!source || source.includes("\\") || [...expected, ...nestedKeys].some(key => keyCount(source, key) !== 1)) return null;
  try {
    const parsed: unknown = JSON.parse(source);
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) return null;
    const object = parsed as Record<string, unknown>;
    if (Object.keys(object).length !== expected.length || expected.some(key => !(key in object))) return null;
    return object;
  } catch { return null; }
}
async function hash(value: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value));
  let binary = "";
  for (const byte of new Uint8Array(digest)) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}
async function allow(request: Request, env: DeviceRegistrationEnvironment, route: string): Promise<boolean> {
  if (!env.DB || !env.DEVICE_RATE_LIMIT_PEPPER) return false;
  const now = Math.floor(Date.now() / 1000);
  const windowStart = Math.floor(now / 60) * 60;
  const ip = request.headers.get("CF-Connecting-IP") ?? "unknown";
  const bucket = await hash(env.DEVICE_RATE_LIMIT_PEPPER + ":device-register:" + route + ":" + ip);
  const cleanup = await env.DB.prepare("DELETE FROM oauth_rate_limits WHERE window_start < ?").bind(now - 120).run();
  if (cleanup.success === false) return false;
  const row = await env.DB.prepare(
    "INSERT INTO oauth_rate_limits (bucket_key,window_start,request_count) VALUES (?,?,1) " +
    "ON CONFLICT(bucket_key) DO UPDATE SET request_count=CASE WHEN oauth_rate_limits.window_start=excluded.window_start " +
    "THEN oauth_rate_limits.request_count+1 ELSE 1 END,window_start=excluded.window_start RETURNING request_count"
  ).bind(bucket, windowStart).first<{ request_count: number }>();
  return Boolean(row && row.request_count <= 5);
}
function errorResponse(error: unknown, requestId: string): Response {
  if (error instanceof RegistrationError) {
    const status = error.code === "INVALID_INPUT" ? 400 :
      error.code === "INVALID_PROOF" ? 401 :
      error.code === "DEVICE_LIMIT_REACHED" || error.code === "IDEMPOTENCY_CONFLICT" ? 409 :
      error.code === "REGISTRATION_RATE_LIMITED" ? 429 :
      error.code === "BOOTSTRAP_NOT_AVAILABLE" || error.code === "CHALLENGE_NOT_AVAILABLE" ? 409 : 503;
    return fail(error.code, "No fue posible completar el registro del dispositivo.", status, requestId,
      error.code === "REGISTRATION_RATE_LIMITED" ? 3600 : undefined);
  }
  return fail("SERVICE_UNAVAILABLE", "El registro no está disponible temporalmente.", 503, requestId);
}

export async function handleDeviceRegistrationRoute(
  request: Request, env: DeviceRegistrationEnvironment, requestId: string,
): Promise<Response> {
  const url = new URL(request.url);
  if (env.APP_ENV !== "staging" || env.DEVICE_REGISTRATION_ENDPOINT_ENABLED !== "true" ||
      url.hostname !== HOST || !env.DB ||
      !env.DEVICE_RATE_LIMIT_PEPPER || !env.SESSION_IDEMPOTENCY_ENCRYPTION_KEY) {
    return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);
  }
  if (url.search !== "") return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);
  const challengePath = "/v1/devices/register/challenge";
  const completePath = "/v1/devices/register/complete";
  if (request.method !== "POST" || (url.pathname !== challengePath && url.pathname !== completePath)) {
    return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);
  }
  if (!await allow(request, env, url.pathname)) {
    return fail("RATE_LIMITED", "Demasiadas solicitudes. Inténtalo más tarde.", 429, requestId, 60);
  }
  try {
    if (url.pathname === challengePath) {
      const body = await parseObject(request, ["bootstrapCredential"]);
      if (!body || typeof body.bootstrapCredential !== "string" || !TOKEN.test(body.bootstrapCredential)) {
        return fail("INVALID_BODY", "El cuerpo de la solicitud no es válido.", 400, requestId);
      }
      const result = await createRegistrationChallenge(env.DB, body.bootstrapCredential);
      return json({ ...result, requestId }, 201, requestId);
    }
    const keys = ["bootstrapCredential", "challengeId", "challenge", "publicKey", "platform",
      "label", "appVersion", "timestamp", "idempotencyKey", "signature"];
    const body = await parseObject(request, keys, ["crv", "kty", "x", "y"]);
    if (!body || typeof body.bootstrapCredential !== "string" || !TOKEN.test(body.bootstrapCredential) ||
        typeof body.challengeId !== "string" || !UUID.test(body.challengeId) ||
        typeof body.challenge !== "string" || !TOKEN.test(body.challenge) ||
        typeof body.platform !== "string" || typeof body.label !== "string" ||
        typeof body.appVersion !== "string" || typeof body.timestamp !== "number" ||
        typeof body.idempotencyKey !== "string" || typeof body.signature !== "string" ||
        !body.publicKey || typeof body.publicKey !== "object" || Array.isArray(body.publicKey)) {
      return fail("INVALID_BODY", "El cuerpo de la solicitud no es válido.", 400, requestId);
    }
    const publicKey = body.publicKey as Record<string, unknown>;
    if (Object.keys(publicKey).sort().join(",") !== "crv,kty,x,y" ||
        keyCount(JSON.stringify(publicKey), "crv") !== 1 ||
        keyCount(JSON.stringify(publicKey), "kty") !== 1 ||
        keyCount(JSON.stringify(publicKey), "x") !== 1 ||
        keyCount(JSON.stringify(publicKey), "y") !== 1 ||
        typeof publicKey.kty !== "string" || typeof publicKey.crv !== "string" ||
        typeof publicKey.x !== "string" || typeof publicKey.y !== "string") {
      return fail("INVALID_BODY", "La clave pública no es válida.", 400, requestId);
    }
    const input: RegistrationInput = {
      bootstrapCredential: body.bootstrapCredential,
      challengeId: body.challengeId,
      challenge: body.challenge,
      publicKey: publicKey as unknown as PublicP256Jwk,
      platform: body.platform as "ANDROID",
      label: body.label,
      appVersion: body.appVersion,
      timestamp: body.timestamp,
      idempotencyKey: body.idempotencyKey,
      signature: body.signature,
    };
    const result = await completeRegistration(env.DB, env.SESSION_IDEMPOTENCY_ENCRYPTION_KEY, input);
    return json({ ...result, requestId }, 201, requestId);
  } catch (error) { return errorResponse(error, requestId); }
}
