/**
 * HTTP adapter for first-party session refresh.
 *
 * Disabled unless explicitly enabled in the Staging Worker environment.
 * The signed raw body includes both refreshToken and idempotencyKey.
 */
import {
  authenticateAndRateLimitDeviceRequest,
  type AuthenticatedDeviceDatabase,
} from "./authenticated-device-request";
import {
  rotateRefreshToken,
  type RefreshDatabase,
  type RefreshRotationResult,
} from "./refresh-rotation-service";

interface HttpStatement {
  bind(...values: unknown[]): HttpStatement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  run(): Promise<{ success?: boolean; meta?: { changes?: number } }>;
}
type HttpDatabase = RefreshDatabase & AuthenticatedDeviceDatabase & {
  prepare(query: string): HttpStatement;
};

export interface SessionRefreshEnvironment {
  APP_ENV?: string;
  SESSION_REFRESH_ENDPOINT_ENABLED?: string;
  SESSION_IDEMPOTENCY_ENCRYPTION_KEY?: string;
  DEVICE_RATE_LIMIT_PEPPER?: string;
  DB?: HttpDatabase;
}

interface RefreshBody {
  refreshToken: string;
  idempotencyKey: string;
}

const ROUTE_PATH = "/v1/sessions/refresh";
const STAGING_HOST = "tik-tok-reader-membership-staging.rxxsk8.workers.dev";
const MAX_BODY_BYTES = 4096;

function response(
  body: unknown,
  status: number,
  requestId: string,
  retryAfterSeconds?: number,
): Response {
  const headers = new Headers({
    "content-type": "application/json; charset=utf-8",
    "cache-control": "no-store",
    "x-content-type-options": "nosniff",
    "referrer-policy": "no-referrer",
    "cross-origin-resource-policy": "same-origin",
    "x-request-id": requestId,
  });
  if (retryAfterSeconds !== undefined) {
    headers.set("retry-after", String(Math.max(1, Math.floor(retryAfterSeconds))));
  }
  return new Response(JSON.stringify(body), { status, headers });
}

function fail(
  code: string,
  message: string,
  status: number,
  requestId: string,
  retryAfterSeconds?: number,
): Response {
  return response({ error: { code, message } }, status, requestId, retryAfterSeconds);
}

async function readBoundedBody(request: Request): Promise<Uint8Array | null> {
  const declared = request.headers.get("content-length");
  if (declared !== null) {
    if (!/^\d{1,8}$/.test(declared) || Number(declared) > MAX_BODY_BYTES) return null;
  }
  if (!request.body) return new Uint8Array();
  const reader = request.body.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  try {
    while (true) {
      const part = await reader.read();
      if (part.done) break;
      total += part.value.byteLength;
      if (total > MAX_BODY_BYTES) {
        await reader.cancel();
        return null;
      }
      chunks.push(part.value);
    }
  } finally {
    reader.releaseLock();
  }
  const bytes = new Uint8Array(total);
  let offset = 0;
  for (const chunk of chunks) {
    bytes.set(chunk, offset);
    offset += chunk.byteLength;
  }
  return bytes;
}

function parseRefreshBody(bytes: Uint8Array): RefreshBody | null {
  try {
    const source = new TextDecoder("utf-8", { fatal: true }).decode(bytes);
    if (source.includes("\\") ||
        (source.match(/"refreshToken"\s*:/g) ?? []).length !== 1 ||
        (source.match(/"idempotencyKey"\s*:/g) ?? []).length !== 1) return null;
    const parsed: unknown = JSON.parse(source);
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) return null;
    const value = parsed as Record<string, unknown>;
    if (Object.keys(value).length !== 2 ||
        !Object.prototype.hasOwnProperty.call(value, "refreshToken") ||
        !Object.prototype.hasOwnProperty.call(value, "idempotencyKey") ||
        typeof value.refreshToken !== "string" ||
        !/^[A-Za-z0-9_-]{43}$/.test(value.refreshToken) ||
        typeof value.idempotencyKey !== "string" ||
        !/^[A-Za-z0-9_-]{22,128}$/.test(value.idempotencyKey)) {
      return null;
    }
    return { refreshToken: value.refreshToken, idempotencyKey: value.idempotencyKey };
  } catch {
    return null;
  }
}

function mapRotationResult(
  result: RefreshRotationResult,
  requestId: string,
): Response {
  if (result.ok === true) {
    return response({
      session: {
        sessionId: result.session.sessionId,
        accessToken: result.session.accessToken,
        refreshToken: result.session.refreshToken,
        tokenType: "Bearer",
        accessExpiresAt: result.session.accessExpiresAt,
        refreshIdleExpiresAt: result.session.refreshIdleExpiresAt,
        absoluteExpiresAt: result.session.absoluteExpiresAt,
      },
      replayed: result.replayed,
      requestId,
    }, 200, requestId);
  }

  switch (result.reason) {
    case "INVALID":
      return fail("INVALID_CREDENTIALS", "La sesión no es válida.", 401, requestId);
    case "EXPIRED":
      return fail("SESSION_EXPIRED", "La sesión ha expirado.", 401, requestId);
    case "REVOKED":
      return fail("SESSION_REVOKED", "La sesión ya no está activa.", 401, requestId);
    case "IDEMPOTENCY_CONFLICT":
      return fail("IDEMPOTENCY_CONFLICT", "La clave de idempotencia ya se utilizó con otra solicitud.", 409, requestId);
    case "IN_PROGRESS":
      return fail("REQUEST_IN_PROGRESS", "La renovación sigue procesándose.", 409, requestId, 1);
    case "REPLAY_DETECTED":
      return fail("REFRESH_REPLAY_DETECTED", "Se detectó reutilización de una credencial de sesión.", 401, requestId);
  }
}

function mapDeviceAuthFailure(
  reason: string,
  requestId: string,
  retryAfterSeconds?: number,
): Response {
  if (reason === "RATE_LIMITED") {
    return fail("RATE_LIMITED", "Demasiadas solicitudes. Inténtalo más tarde.", 429, requestId, retryAfterSeconds ?? 60);
  }
  if (reason === "DEVICE_INACTIVE" || reason === "INVALID_DEVICE") {
    return fail("DEVICE_INACTIVE", "El dispositivo no está autorizado.", 403, requestId);
  }
  if (reason === "NONCE_REPLAY") {
    return fail("REQUEST_REPLAYED", "La solicitud ya fue utilizada.", 409, requestId);
  }
  return fail("DEVICE_AUTHENTICATION_FAILED", "No fue posible autenticar el dispositivo.", 401, requestId);
}

/**
 * This handler is deliberately gated. The Worker route must not become
 * callable until staging configuration and the full integration test pass.
 */
export async function handleSessionRefresh(
  request: Request,
  env: SessionRefreshEnvironment,
  requestId: string,
): Promise<Response> {
  const url = new URL(request.url);
  if (env.APP_ENV !== "staging" ||
      env.SESSION_REFRESH_ENDPOINT_ENABLED !== "true" ||
      url.hostname !== STAGING_HOST) {
    return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);
  }
  if (request.method !== "POST" || url.pathname !== ROUTE_PATH || url.search !== "") {
    return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);
  }
  if (!env.DB || !env.SESSION_IDEMPOTENCY_ENCRYPTION_KEY ||
      !env.DEVICE_RATE_LIMIT_PEPPER ||
      env.SESSION_IDEMPOTENCY_ENCRYPTION_KEY.length < 40 ||
      env.DEVICE_RATE_LIMIT_PEPPER.length < 32) {
    return fail("SERVICE_UNAVAILABLE", "La renovación no está configurada.", 503, requestId, 5);
  }
  if ((request.headers.get("content-type") ?? "").split(";")[0].trim().toLowerCase() !== "application/json") {
    return fail("UNSUPPORTED_MEDIA_TYPE", "Se requiere application/json.", 400, requestId);
  }

  const bodyBytes = await readBoundedBody(request);
  if (!bodyBytes) return fail("INVALID_BODY", "El cuerpo de la solicitud no es válido.", 400, requestId);
  const body = parseRefreshBody(bodyBytes);
  if (!body) return fail("INVALID_BODY", "El cuerpo de la solicitud no es válido.", 400, requestId);

  const deviceId = request.headers.get("x-ttr-device-id") ?? "";
  const timestampText = request.headers.get("x-ttr-timestamp") ?? "";
  const nonce = request.headers.get("x-ttr-nonce") ?? "";
  const signedRequestId = request.headers.get("x-ttr-request-id") ?? "";
  const signature = request.headers.get("x-ttr-signature") ?? "";
  if (!/^[1-9]\d{0,11}$/.test(timestampText) ||
      !/^[A-Za-z0-9_-]{1,128}$/.test(deviceId) ||
      !/^[A-Za-z0-9_-]{22,128}$/.test(nonce) ||
      !/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(signedRequestId) ||
      !/^[A-Za-z0-9_-]{86}$/.test(signature)) {
    return fail("INVALID_DEVICE_REQUEST", "Faltan encabezados de autenticación válidos.", 400, requestId);
  }

  try {
    const authenticated = await authenticateAndRateLimitDeviceRequest(
      env.DB,
      {
        method: "POST",
        pathAndQuery: url.pathname + url.search,
        body: bodyBytes,
        timestamp: Number(timestampText),
        nonce,
        requestId: signedRequestId,
        deviceId,
        signature,
      },
      env.DEVICE_RATE_LIMIT_PEPPER,
      "session-refresh",
    );
    if (authenticated.ok === false) {
      return mapDeviceAuthFailure(authenticated.reason, requestId, authenticated.retryAfterSeconds);
    }

    const rotated = await rotateRefreshToken(
      env.DB,
      body.refreshToken,
      body.idempotencyKey,
      authenticated.value.deviceId,
      authenticated.keyThumbprint,
      env.SESSION_IDEMPOTENCY_ENCRYPTION_KEY,
    );
    return mapRotationResult(rotated, requestId);
  } catch {
    // Database and cryptographic failures fail closed. Never log request data.
    return fail("SERVICE_UNAVAILABLE", "La renovación no está disponible temporalmente.", 503, requestId, 5);
  }
}
