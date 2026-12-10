import {
  authenticateAndRateLimitDeviceRequest,
  type AuthenticatedDeviceDatabase,
} from "./authenticated-device-request";
import { authenticateAccessToken, type SessionDatabase } from "./session-service";
import {
  listSecurityDeliveryReview,
  SecurityDeliveryReviewAccessError,
  type SecurityDeliveryReviewDatabase,
} from "./security-notification-delivery-review";

interface AuditStatement {
  bind(...values: unknown[]): AuditStatement;
  run(): Promise<{ success?: boolean; meta?: { changes?: number } }>;
}
interface AuditDatabase {
  prepare(query: string): AuditStatement;
}
type Database = AuthenticatedDeviceDatabase & SessionDatabase &
  SecurityDeliveryReviewDatabase & AuditDatabase;

export interface SecurityDeliveryReviewEnvironment {
  APP_ENV?: string;
  SECURITY_DELIVERY_REVIEW_ENDPOINT_ENABLED?: string;
  DEVICE_RATE_LIMIT_PEPPER?: string;
  DB?: Database;
}

const HOST = "tik-tok-reader-membership-staging.rxxsk8.workers.dev";
const PATH = "/v1/admin/security-delivery-review";
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

function response(body: unknown, status: number, requestId: string): Response {
  return new Response(JSON.stringify({ ...body as object, requestId }), {
    status,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "cache-control": "no-store",
      pragma: "no-cache",
      "x-content-type-options": "nosniff",
      "referrer-policy": "no-referrer",
      "cross-origin-resource-policy": "same-origin",
      "x-request-id": requestId,
    },
  });
}

async function writeAudit(
  database: AuditDatabase,
  actorAccountId: string,
  requestId: string,
  result: "SUCCESS" | "DENIED",
  reasonCode: string | null,
  count: number | null,
): Promise<void> {
  const write = await database.prepare(
    `INSERT INTO audit_events
      (id, actor_type, actor_id, target_account_id, action, result,
       reason_code, correlation_id, created_at, metadata_json)
     VALUES (?, 'ADMIN', ?, NULL, 'SECURITY_DELIVERY_REVIEW_LIST', ?, ?, ?, ?, ?)`,
  ).bind(
    crypto.randomUUID(),
    actorAccountId,
    result,
    reasonCode,
    requestId,
    Math.floor(Date.now() / 1000),
    count === null ? null : JSON.stringify({ resultCount: count }),
  ).run();
  if (write.success === false) throw new Error("ADMIN_REVIEW_AUDIT_WRITE_FAILED");
}

function authFailure(reason: string, requestId: string, retry?: number): Response {
  if (reason === "RATE_LIMITED") {
    const result = response({ error: { code: "RATE_LIMITED", message: "Demasiadas solicitudes." } }, 429, requestId);
    result.headers.set("retry-after", String(retry ?? 60));
    return result;
  }
  if (reason === "DEVICE_INACTIVE" || reason === "INVALID_DEVICE") {
    return response({ error: { code: "DEVICE_INACTIVE", message: "El dispositivo no está autorizado." } }, 403, requestId);
  }
  if (reason === "NONCE_REPLAY") {
    return response({ error: { code: "REQUEST_REPLAYED", message: "La solicitud ya fue utilizada." } }, 409, requestId);
  }
  return response({ error: { code: "DEVICE_AUTHENTICATION_FAILED", message: "No fue posible autenticar el dispositivo." } }, 401, requestId);
}

export async function handleSecurityDeliveryReviewRoute(
  request: Request,
  env: SecurityDeliveryReviewEnvironment,
  requestId: string,
): Promise<Response> {
  const url = new URL(request.url);
  if (env.APP_ENV !== "staging" ||
      env.SECURITY_DELIVERY_REVIEW_ENDPOINT_ENABLED !== "true" ||
      url.hostname !== HOST || url.pathname !== PATH || url.search !== "" ||
      request.method !== "GET" || request.body !== null ||
      !env.DB || !env.DEVICE_RATE_LIMIT_PEPPER ||
      env.DEVICE_RATE_LIMIT_PEPPER.length < 32) {
    return response({ error: { code: "NOT_FOUND", message: "Ruta no encontrada." } }, 404, requestId);
  }

  const deviceId = request.headers.get("x-ttr-device-id") ?? "";
  const timestampText = request.headers.get("x-ttr-timestamp") ?? "";
  const nonce = request.headers.get("x-ttr-nonce") ?? "";
  const signedRequestId = request.headers.get("x-ttr-request-id") ?? "";
  const signature = request.headers.get("x-ttr-signature") ?? "";
  if (!/^[A-Za-z0-9_-]{1,128}$/.test(deviceId) ||
      !/^[1-9]\d{0,11}$/.test(timestampText) ||
      !/^[A-Za-z0-9_-]{22,128}$/.test(nonce) ||
      !UUID.test(signedRequestId) || !/^[A-Za-z0-9_-]{86}$/.test(signature)) {
    return response({ error: { code: "INVALID_DEVICE_REQUEST", message: "Faltan encabezados de autenticación válidos." } }, 400, requestId);
  }

  try {
    const device = await authenticateAndRateLimitDeviceRequest(env.DB, {
      method: request.method,
      pathAndQuery: url.pathname,
      body: new Uint8Array(),
      timestamp: Number(timestampText),
      nonce,
      requestId: signedRequestId,
      deviceId,
      signature,
    }, env.DEVICE_RATE_LIMIT_PEPPER, "security-delivery-review");
    if (!device.ok) return authFailure(device.reason, requestId, device.retryAfterSeconds);

    const bearer = /^Bearer ([A-Za-z0-9_-]{43})$/.exec(request.headers.get("authorization") ?? "");
    if (!bearer) {
      return response({ error: { code: "INVALID_SESSION", message: "La sesión no es válida." } }, 401, requestId);
    }
    const session = await authenticateAccessToken(env.DB, bearer[1]);
    if (!session.authenticated || session.deviceId !== device.value.deviceId) {
      return response({ error: { code: "INVALID_SESSION", message: "La sesión no corresponde a este dispositivo." } }, 401, requestId);
    }

    let items;
    try {
      items = await listSecurityDeliveryReview(env.DB, session.accountId);
    } catch (error) {
      if (!(error instanceof SecurityDeliveryReviewAccessError)) throw error;
      await writeAudit(env.DB, session.accountId, requestId, "DENIED", "ADMIN_ROLE_REQUIRED", null);
      return response({ error: { code: "ADMIN_ROLE_REQUIRED", message: "No tienes permisos para esta operación." } }, 403, requestId);
    }
    await writeAudit(env.DB, session.accountId, requestId, "SUCCESS", null, items.length);
    return response({ items, count: items.length }, 200, requestId);
  } catch {
    return response({ error: { code: "SERVICE_UNAVAILABLE", message: "La revisión administrativa no está disponible temporalmente." } }, 503, requestId);
  }
}
