import {
  authenticateAndRateLimitDeviceRequest,
  type AuthenticatedDeviceDatabase,
} from "./authenticated-device-request";
import { authenticateAccessToken, type SessionDatabase } from "./session-service";
import {
  createKeyRotationChallenge, rotateDeviceKey, KeyRotationError,
  type KeyRotationInput, type DeviceKeyRotationDatabase,
} from "./device-key-rotation-service";
import type { PublicP256Jwk } from "./device-registration-service";

interface Statement {
  bind(...values: unknown[]): Statement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  run(): Promise<{ success?: boolean }>;
}
type Database = AuthenticatedDeviceDatabase & SessionDatabase & DeviceKeyRotationDatabase & {
  prepare(query: string): Statement;
};
export interface DeviceKeyRotationEnvironment {
  APP_ENV?: string;
  DEVICE_KEY_ROTATION_ENDPOINT_ENABLED?: string;
  DEVICE_RATE_LIMIT_PEPPER?: string;
  DB?: Database;
}
const HOST = "tik-tok-reader-membership-staging.rxxsk8.workers.dev";
const CHALLENGE_PATH = "/v1/devices/key-rotation/challenge";
const COMPLETE_PATH = "/v1/devices/key-rotation/complete";
const MAX_BODY = 8192;
const NONCE = /^[A-Za-z0-9_-]{22,128}$/;
const SIGNATURE = /^[A-Za-z0-9_-]{86}$/;
const DEVICE_HEADER = /^[A-Za-z0-9_-]{1,128}$/;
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
async function readBody(request: Request): Promise<Uint8Array | null> {
  if ((request.headers.get("content-type") ?? "").split(";")[0].trim().toLowerCase() !== "application/json" ||
      request.body === null) return null;
  const declared = request.headers.get("content-length");
  if (declared !== null && (!/^\d+$/.test(declared) || Number(declared) > MAX_BODY)) return null;
  const reader = request.body.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  try {
    while (true) {
      const part = await reader.read();
      if (part.done) break;
      total += part.value.byteLength;
      if (total > MAX_BODY) { await reader.cancel(); return null; }
      chunks.push(part.value);
    }
  } catch { return null; }
  const body = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) { body.set(chunk, offset); offset += chunk.byteLength; }
  return body;
}
function parseObject(bytes: Uint8Array): Record<string, unknown> | null {
  try {
    const text = new TextDecoder("utf-8", { fatal: true }).decode(bytes);
    const parsed: unknown = JSON.parse(text);
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) return null;
    return parsed as Record<string, unknown>;
  } catch { return null; }
}
function authFailure(reason: string, requestId: string, retry?: number): Response {
  if (reason === "RATE_LIMITED") return fail("RATE_LIMITED", "Demasiadas solicitudes.", 429, requestId, retry ?? 60);
  if (reason === "DEVICE_INACTIVE" || reason === "INVALID_DEVICE") return fail("DEVICE_INACTIVE", "El dispositivo no está autorizado.", 403, requestId);
  if (reason === "NONCE_REPLAY") return fail("REQUEST_REPLAYED", "La solicitud ya fue utilizada.", 409, requestId);
  return fail("DEVICE_AUTHENTICATION_FAILED", "No fue posible autenticar el dispositivo.", 401, requestId);
}
function mapRotationError(error: unknown, requestId: string): Response {
  if (!(error instanceof KeyRotationError)) return fail("SERVICE_UNAVAILABLE", "La rotación de clave no está disponible temporalmente.", 503, requestId);
  switch (error.code) {
    case "INVALID_INPUT": return fail("INVALID_INPUT", "La solicitud no es válida.", 400, requestId);
    case "DEVICE_NOT_ACTIVE": return fail("DEVICE_INACTIVE", "El dispositivo no está activo.", 403, requestId);
    case "INVALID_PROOF": return fail("INVALID_KEY_PROOF", "La nueva clave no demostró su posesión.", 401, requestId);
    case "IDEMPOTENCY_CONFLICT": return fail("IDEMPOTENCY_CONFLICT", "La clave de idempotencia ya se utilizó con otros datos.", 409, requestId);
    case "KEY_ALREADY_REGISTERED": return fail("KEY_ALREADY_REGISTERED", "La nueva clave debe ser distinta de la actual.", 409, requestId);
    case "CHALLENGE_NOT_AVAILABLE": return fail("CHALLENGE_NOT_AVAILABLE", "El reto expiró o ya fue utilizado.", 409, requestId);
    default: return fail("ROTATION_FAILED", "No fue posible completar la rotación.", 503, requestId);
  }
}
export async function handleDeviceKeyRotationRoute(
  request: Request, env: DeviceKeyRotationEnvironment, requestId: string,
): Promise<Response> {
  const url = new URL(request.url);
  if (env.APP_ENV !== "staging" || env.DEVICE_KEY_ROTATION_ENDPOINT_ENABLED !== "true" ||
      url.hostname !== HOST || !env.DB || !env.DEVICE_RATE_LIMIT_PEPPER ||
      env.DEVICE_RATE_LIMIT_PEPPER.length < 32) return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);
  if (url.search !== "" || request.method !== "POST" ||
      (url.pathname !== CHALLENGE_PATH && url.pathname !== COMPLETE_PATH)) {
    return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);
  }
  const bytes = await readBody(request);
  if (!bytes) return fail("INVALID_BODY", "El cuerpo de la solicitud no es válido.", 400, requestId);
  const bodyText = new TextDecoder().decode(bytes);
  const isChallenge = url.pathname === CHALLENGE_PATH;
  const parsed = parseObject(bytes);
  if (!parsed || (isChallenge ? (bodyText !== "{}" || Object.keys(parsed).length !== 0) :
      Object.keys(parsed).sort().join(",") !== "challenge,challengeId,idempotencyKey,proof,publicKey,timestamp")) {
    return fail("INVALID_BODY", "El cuerpo de la solicitud no es válido.", 400, requestId);
  }

  const deviceId = request.headers.get("x-ttr-device-id") ?? "";
  const timestamp = request.headers.get("x-ttr-timestamp") ?? "";
  const nonce = request.headers.get("x-ttr-nonce") ?? "";
  const signedId = request.headers.get("x-ttr-request-id") ?? "";
  const signature = request.headers.get("x-ttr-signature") ?? "";
  if (!DEVICE_HEADER.test(deviceId) || !/^[1-9]\d{0,11}$/.test(timestamp) ||
      !NONCE.test(nonce) || !UUID.test(signedId) || !SIGNATURE.test(signature)) {
    return fail("INVALID_DEVICE_REQUEST", "Faltan encabezados de autenticación válidos.", 400, requestId);
  }
  try {
    const auth = await authenticateAndRateLimitDeviceRequest(env.DB, {
      method: request.method, pathAndQuery: url.pathname, body: bytes, timestamp: Number(timestamp),
      nonce, requestId: signedId, deviceId, signature,
    }, env.DEVICE_RATE_LIMIT_PEPPER, "device-key-rotation");
    if (auth.ok === false) return authFailure(auth.reason, requestId, auth.retryAfterSeconds);

    const bearer = /^Bearer ([A-Za-z0-9_-]{43})$/.exec(request.headers.get("authorization") ?? "");
    if (!bearer) return fail("INVALID_SESSION", "La sesión no es válida.", 401, requestId);
    const session = await authenticateAccessToken(env.DB, bearer[1]);
    if (!session.authenticated || session.deviceId !== auth.value.deviceId) {
      return fail("INVALID_SESSION", "La sesión no corresponde a este dispositivo.", 401, requestId);
    }

    if (isChallenge) {
      const challenge = await createKeyRotationChallenge(env.DB, session.accountId, session.deviceId);
      return json(challenge, 201, requestId);
    }

    const input = parsed as unknown as KeyRotationInput;
    if (!UUID.test(String(input.challengeId)) || typeof input.challenge !== "string" ||
        !input.publicKey || typeof input.publicKey !== "object" ||
        !Number.isSafeInteger(input.timestamp) || typeof input.idempotencyKey !== "string" ||
        typeof input.proof !== "string" || Object.keys(input.publicKey as object).sort().join(",") !== "crv,kty,x,y") {
      return fail("INVALID_BODY", "El cuerpo de la solicitud no es válido.", 400, requestId);
    }
    const result = await rotateDeviceKey(env.DB, session.accountId, session.deviceId,
      auth.keyThumbprint, input, Math.floor(Date.now() / 1000));
    return json(result, 200, requestId);
  } catch (error) {
    return mapRotationError(error, requestId);
  }
}
