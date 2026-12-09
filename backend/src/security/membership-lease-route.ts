import { authenticateAccessToken, type SessionDatabase } from "./session-service";
import {
  authenticateAndRateLimitDeviceRequest,
  type AuthenticatedDeviceDatabase,
} from "./authenticated-device-request";
import {
  issueMembershipLease,
  MembershipLeaseError,
  type LeaseSigningEnvironment,
  type MembershipLeaseDatabase,
} from "./membership-lease-service";

type LeaseRouteDatabase = SessionDatabase & AuthenticatedDeviceDatabase & MembershipLeaseDatabase;
export interface MembershipLeaseEnvironment extends LeaseSigningEnvironment {
  MEMBERSHIP_LEASE_ENDPOINT_ENABLED?: string;
  DEVICE_RATE_LIMIT_PEPPER?: string;
  DB?: LeaseRouteDatabase;
}
const HOST = "tik-tok-reader-membership-staging.rxxsk8.workers.dev";
const PATH = "/v1/membership/lease";
const MAX_BODY = 512;

function response(body: unknown, status: number, requestId: string, retryAfter?: number): Response {
  const headers = new Headers({
    "content-type": "application/json; charset=utf-8",
    "cache-control": "no-store",
    "x-content-type-options": "nosniff",
    "referrer-policy": "no-referrer",
    "cross-origin-resource-policy": "same-origin",
    "x-request-id": requestId,
  });
  if (retryAfter !== undefined) headers.set("retry-after", String(Math.max(1, Math.floor(retryAfter))));
  return new Response(JSON.stringify(body), { status, headers });
}
function fail(code: string, message: string, status: number, requestId: string, retryAfter?: number): Response {
  return response({ error: { code, message }, requestId }, status, requestId, retryAfter);
}
async function readBody(request: Request): Promise<Uint8Array | null> {
  const declared = request.headers.get("content-length");
  if (declared !== null && (!/^\d{1,4}$/.test(declared) || Number(declared) > MAX_BODY)) return null;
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
  return bytes;
}
function parseEmptyObject(bytes: Uint8Array): boolean {
  try {
    const source = new TextDecoder("utf-8", { fatal: true }).decode(bytes);
    if (source !== "{}") return false;
    const parsed: unknown = JSON.parse(source);
    return Boolean(parsed && typeof parsed === "object" && !Array.isArray(parsed) &&
      Object.keys(parsed as object).length === 0);
  } catch { return false; }
}
function mapDeviceFailure(reason: string, requestId: string, retryAfter?: number): Response {
  if (reason === "RATE_LIMITED") return fail("RATE_LIMITED", "Demasiadas solicitudes.", 429, requestId, retryAfter ?? 60);
  if (reason === "DEVICE_INACTIVE" || reason === "INVALID_DEVICE") {
    return fail("DEVICE_INACTIVE", "El dispositivo no está autorizado.", 403, requestId);
  }
  if (reason === "NONCE_REPLAY") return fail("REQUEST_REPLAYED", "La solicitud ya fue utilizada.", 409, requestId);
  return fail("DEVICE_AUTHENTICATION_FAILED", "No fue posible autenticar el dispositivo.", 401, requestId);
}
function mapLeaseError(error: unknown, requestId: string): Response {
  if (error instanceof MembershipLeaseError) {
    if (error.code === "SESSION_EXPIRED") return fail(error.code, "La sesión ha expirado.", 401, requestId);
    if (error.code === "MEMBERSHIP_UNAVAILABLE") return fail(error.code, "La membresía no está activa.", 403, requestId);
    return fail(error.code, "El servicio de membresía no está disponible temporalmente.", 503, requestId, 5);
  }
  return fail("SERVICE_UNAVAILABLE", "No fue posible emitir la autorización temporal.", 503, requestId, 5);
}

export async function handleMembershipLeaseRoute(
  request: Request,
  env: MembershipLeaseEnvironment,
  requestId: string,
): Promise<Response> {
  const url = new URL(request.url);
  if (env.APP_ENV !== "staging" || env.MEMBERSHIP_LEASE_ENDPOINT_ENABLED !== "true" ||
      url.hostname !== HOST || !env.DB ||
      !env.DEVICE_RATE_LIMIT_PEPPER || env.DEVICE_RATE_LIMIT_PEPPER.length < 32 ||
      !env.LEASE_SIGNING_PRIVATE_KEY_PEM || !env.LEASE_SIGNING_KEY_ID ||
      !env.LEASE_ROOT_PUBLIC_KEY_JWK) {
    return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);
  }
  if (request.method !== "POST" || url.pathname !== PATH || url.search !== "") {
    return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);
  }
  if ((request.headers.get("content-type") ?? "").split(";")[0].trim().toLowerCase() !== "application/json") {
    return fail("UNSUPPORTED_MEDIA_TYPE", "Se requiere application/json.", 400, requestId);
  }
  const body = await readBody(request);
  if (!body || !parseEmptyObject(body)) {
    return fail("INVALID_BODY", "El cuerpo de la solicitud no es válido.", 400, requestId);
  }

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
    const deviceAuth = await authenticateAndRateLimitDeviceRequest(
      env.DB,
      {
        method: "POST",
        pathAndQuery: PATH,
        body,
        timestamp: Number(timestampText),
        nonce,
        requestId: signedRequestId,
        deviceId,
        signature,
      },
      env.DEVICE_RATE_LIMIT_PEPPER,
      "membership-lease",
    );
    if (deviceAuth.ok === false) {
      return mapDeviceFailure(deviceAuth.reason, requestId, deviceAuth.retryAfterSeconds);
    }

    const authorization = request.headers.get("authorization") ?? "";
    const bearer = /^Bearer ([A-Za-z0-9_-]{43})$/.exec(authorization);
    if (!bearer) return fail("INVALID_SESSION", "La sesión no es válida.", 401, requestId);
    const authenticated = await authenticateAccessToken(env.DB, bearer[1]);
    if (authenticated.authenticated === false ||
        authenticated.deviceId !== deviceAuth.value.deviceId) {
      return fail("INVALID_SESSION", "La sesión no corresponde a este dispositivo.", 401, requestId);
    }

    const lease = await issueMembershipLease(env.DB, env, {
      sessionId: authenticated.sessionId,
      accountId: authenticated.accountId,
      deviceId: authenticated.deviceId,
      absoluteSessionExpiresAt: authenticated.absoluteSessionExpiresAt,
      idleSessionExpiresAt: authenticated.idleSessionExpiresAt,
      accessExpiresAt: authenticated.accessExpiresAt,
      keyThumbprint: deviceAuth.keyThumbprint,
    });
    return response({ lease: lease.token, claims: lease.claims, requestId }, 200, requestId);
  } catch (error) { return mapLeaseError(error, requestId); }
}
