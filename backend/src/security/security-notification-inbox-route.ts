import {
  authenticateAndRateLimitDeviceRequest,
  type AuthenticatedDeviceDatabase,
} from "./authenticated-device-request";
import { authenticateAccessToken, type SessionDatabase } from "./session-service";
import {
  listSecurityNotifications,
  markSecurityNotificationRead,
  type SecurityInboxDatabase,
} from "./security-notification-inbox-service";

type Database = AuthenticatedDeviceDatabase & SessionDatabase & SecurityInboxDatabase;
export interface SecurityNotificationInboxEnvironment {
  APP_ENV?: string;
  SECURITY_NOTIFICATION_INBOX_ENDPOINT_ENABLED?: string;
  DEVICE_RATE_LIMIT_PEPPER?: string;
  DB?: Database;
}
const HOST = "tik-tok-reader-membership-staging.rxxsk8.workers.dev";
const LIST_PATH = "/v1/security/notifications";
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

function json(body: unknown, status: number, requestId: string): Response {
  return new Response(JSON.stringify(body), { status, headers: {
    "content-type": "application/json; charset=utf-8",
    "cache-control": "no-store",
    "pragma": "no-cache",
    "x-content-type-options": "nosniff",
    "referrer-policy": "no-referrer",
    "cross-origin-resource-policy": "same-origin",
    "x-request-id": requestId,
  }});
}
function fail(code: string, message: string, status: number, requestId: string, retry?: number): Response {
  const response = json({ error: { code, message }, requestId }, status, requestId);
  if (retry !== undefined) response.headers.set("retry-after", String(retry));
  return response;
}
function mapAuthFailure(reason: string, requestId: string, retry?: number): Response {
  if (reason === "RATE_LIMITED") return fail("RATE_LIMITED", "Demasiadas solicitudes.", 429, requestId, retry ?? 60);
  if (reason === "DEVICE_INACTIVE" || reason === "INVALID_DEVICE") {
    return fail("DEVICE_INACTIVE", "El dispositivo no está autorizado.", 403, requestId);
  }
  if (reason === "NONCE_REPLAY") return fail("REQUEST_REPLAYED", "La solicitud ya fue utilizada.", 409, requestId);
  return fail("DEVICE_AUTHENTICATION_FAILED", "No fue posible autenticar el dispositivo.", 401, requestId);
}
async function bodyBytes(request: Request, isList: boolean): Promise<Uint8Array | null> {
  if (isList) return request.body === null ? new Uint8Array() : null;
  if ((request.headers.get("content-type") ?? "").split(";")[0].trim().toLowerCase() !== "application/json") return null;
  const declared = request.headers.get("content-length");
  if (declared !== null && declared !== "2") return null;
  if (request.body === null) return null;
  const bytes = new Uint8Array(await request.arrayBuffer());
  return bytes.length === 2 && new TextDecoder().decode(bytes) === "{}" ? bytes : null;
}

export async function handleSecurityNotificationInboxRoute(
  request: Request,
  env: SecurityNotificationInboxEnvironment,
  requestId: string,
): Promise<Response> {
  const url = new URL(request.url);
  if (env.APP_ENV !== "staging" ||
      env.SECURITY_NOTIFICATION_INBOX_ENDPOINT_ENABLED !== "true" ||
      url.hostname !== HOST || !env.DB || !env.DEVICE_RATE_LIMIT_PEPPER ||
      env.DEVICE_RATE_LIMIT_PEPPER.length < 32) {
    return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);
  }
  if (url.search !== "") return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);

  const readMatch = /^\/v1\/security\/notifications\/([0-9a-f-]{36})\/read$/.exec(url.pathname);
  const isList = request.method === "GET" && url.pathname === LIST_PATH;
  const isRead = request.method === "POST" && Boolean(readMatch) && UUID.test(readMatch![1]);
  if (!isList && !isRead) return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);
  const body = await bodyBytes(request, isList);
  if (!body) return fail("INVALID_BODY", "El cuerpo de la solicitud no es válido.", 400, requestId);

  const deviceId = request.headers.get("x-ttr-device-id") ?? "";
  const timestampText = request.headers.get("x-ttr-timestamp") ?? "";
  const nonce = request.headers.get("x-ttr-nonce") ?? "";
  const signedRequestId = request.headers.get("x-ttr-request-id") ?? "";
  const signature = request.headers.get("x-ttr-signature") ?? "";
  if (!/^[A-Za-z0-9_-]{1,128}$/.test(deviceId) ||
      !/^[1-9]\d{0,11}$/.test(timestampText) ||
      !/^[A-Za-z0-9_-]{22,128}$/.test(nonce) ||
      !UUID.test(signedRequestId) || !/^[A-Za-z0-9_-]{86}$/.test(signature)) {
    return fail("INVALID_DEVICE_REQUEST", "Faltan encabezados de autenticación válidos.", 400, requestId);
  }

  try {
    const auth = await authenticateAndRateLimitDeviceRequest(env.DB, {
      method: request.method,
      pathAndQuery: url.pathname,
      body,
      timestamp: Number(timestampText),
      nonce,
      requestId: signedRequestId,
      deviceId,
      signature,
    }, env.DEVICE_RATE_LIMIT_PEPPER, "security-notifications");
    if (auth.ok === false) return mapAuthFailure(auth.reason, requestId, auth.retryAfterSeconds);

    const bearer = /^Bearer ([A-Za-z0-9_-]{43})$/.exec(request.headers.get("authorization") ?? "");
    if (!bearer) return fail("INVALID_SESSION", "La sesión no es válida.", 401, requestId);
    const session = await authenticateAccessToken(env.DB, bearer[1]);
    if (!session.authenticated || session.deviceId !== auth.value.deviceId) {
      return fail("INVALID_SESSION", "La sesión no corresponde a este dispositivo.", 401, requestId);
    }

    if (isList) {
      const inbox = await listSecurityNotifications(env.DB, session.accountId);
      return json({ ...inbox, requestId }, 200, requestId);
    }
    const result = await markSecurityNotificationRead(
      env.DB, session.accountId, readMatch![1], Math.floor(Date.now() / 1000),
    );
    if (!result.found) return fail("NOTIFICATION_NOT_FOUND", "La notificación no existe.", 404, requestId);
    return json({ read: true, alreadyRead: result.alreadyRead, requestId }, 200, requestId);
  } catch {
    return fail("SERVICE_UNAVAILABLE", "La bandeja de seguridad no está disponible temporalmente.", 503, requestId, 5);
  }
}
