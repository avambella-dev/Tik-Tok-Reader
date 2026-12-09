import {
  authenticateAndRateLimitDeviceRequest,
  type AuthenticatedDeviceDatabase,
} from "./authenticated-device-request";
import { authenticateAccessToken, type SessionDatabase } from "./session-service";

interface Result { success?: boolean; meta?: { changes?: number } }
interface Statement {
  bind(...values: unknown[]): Statement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  all<T = Record<string, unknown>>(): Promise<{ results?: T[] }>;
  run(): Promise<Result>;
}
type Database = AuthenticatedDeviceDatabase & SessionDatabase & {
  prepare(query: string): Statement;
  batch<T = Result>(statements: Statement[]): Promise<T[]>;
};
export interface DeviceManagementEnvironment {
  APP_ENV?: string;
  DEVICE_MANAGEMENT_ENDPOINT_ENABLED?: string;
  DEVICE_RATE_LIMIT_PEPPER?: string;
  DB?: Database;
}
interface DeviceRow {
  id: string; platform: string; label: string | null; app_version: string | null;
  linked_at: number; last_seen_at: number; status: string; revoked_at: number | null;
}
export class DeviceManagementError extends Error {
  constructor(readonly code: "INVALID_INPUT" | "DEVICE_NOT_FOUND" | "DEVICE_REVOKE_FAILED") {
    super(code); this.name = "DeviceManagementError";
  }
}
const HOST = "tik-tok-reader-membership-staging.rxxsk8.workers.dev";
const LIST_PATH = "/v1/devices";
const DEVICE_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const NONCE = /^[A-Za-z0-9_-]{22,128}$/;
const SIGNATURE = /^[A-Za-z0-9_-]{86}$/;
const DEVICE_HEADER = /^[A-Za-z0-9_-]{1,128}$/;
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
async function readBody(request: Request, list: boolean): Promise<Uint8Array | null> {
  if (list) return request.body === null ? new Uint8Array() : null;
  const declaredLength = request.headers.get("content-length");
  if ((request.headers.get("content-type") ?? "").split(";")[0].trim().toLowerCase() !== "application/json" ||
      (declaredLength !== null && declaredLength !== "2") || request.body === null) return null;
  const bytes = new Uint8Array(await request.arrayBuffer());
  return bytes.byteLength === 2 && new TextDecoder().decode(bytes) === "{}" ? bytes : null;
}
function mapAuthFailure(reason: string, requestId: string, retry?: number): Response {
  if (reason === "RATE_LIMITED") return fail("RATE_LIMITED", "Demasiadas solicitudes.", 429, requestId, retry ?? 60);
  if (reason === "DEVICE_INACTIVE" || reason === "INVALID_DEVICE") return fail("DEVICE_INACTIVE", "El dispositivo no está autorizado.", 403, requestId);
  if (reason === "NONCE_REPLAY") return fail("REQUEST_REPLAYED", "La solicitud ya fue utilizada.", 409, requestId);
  return fail("DEVICE_AUTHENTICATION_FAILED", "No fue posible autenticar el dispositivo.", 401, requestId);
}
async function listDevices(db: Database, accountId: string): Promise<DeviceRow[]> {
  const result = await db.prepare(
    "SELECT id,platform,label,app_version,linked_at,last_seen_at,status,revoked_at FROM devices " +
    "WHERE account_id=? ORDER BY CASE WHEN status='ACTIVE' AND revoked_at IS NULL THEN 0 ELSE 1 END,linked_at DESC LIMIT 20"
  ).bind(accountId).all<DeviceRow>();
  return result.results ?? [];
}
async function revokeDevice(
  db: Database, accountId: string, targetId: string, now: number, correlationId: string,
): Promise<{ revoked: boolean; deviceId: string }> {
  if (!DEVICE_ID.test(targetId) || !Number.isSafeInteger(now) || now <= 0) throw new DeviceManagementError("INVALID_INPUT");
  const target = await db.prepare("SELECT id,status,revoked_at FROM devices WHERE id=? AND account_id=?")
    .bind(targetId, accountId).first<{ id: string; status: string; revoked_at: number | null }>();
  if (!target) throw new DeviceManagementError("DEVICE_NOT_FOUND");
  if (target.status === "REVOKED" || target.revoked_at !== null) return { revoked: false, deviceId: targetId };

  const statements = [
    db.prepare("UPDATE devices SET status='REVOKED',revoked_at=? WHERE id=? AND account_id=? AND status='ACTIVE' AND revoked_at IS NULL")
      .bind(now, targetId, accountId),
    db.prepare("UPDATE device_key_history SET status='REVOKED',revoked_at=? WHERE device_id=? AND status<>'REVOKED' " +
      "AND EXISTS (SELECT 1 FROM devices WHERE id=? AND account_id=? AND status='REVOKED' AND revoked_at=?)")
      .bind(now, targetId, targetId, accountId, now),
    db.prepare("UPDATE session_families SET revoked_at=?,revocation_reason='DEVICE_REVOKED' WHERE device_id=? AND account_id=? AND revoked_at IS NULL " +
      "AND EXISTS (SELECT 1 FROM devices WHERE id=? AND account_id=? AND status='REVOKED' AND revoked_at=?)")
      .bind(now, targetId, accountId, targetId, accountId, now),
    db.prepare("UPDATE auth_sessions SET revoked_at=?,revocation_reason='DEVICE_REVOKED' WHERE device_id=? AND account_id=? AND revoked_at IS NULL " +
      "AND EXISTS (SELECT 1 FROM devices WHERE id=? AND account_id=? AND status='REVOKED' AND revoked_at=?)")
      .bind(now, targetId, accountId, targetId, accountId, now),
    db.prepare("UPDATE lease_issuance_records SET revoked_at=?,revocation_reason='DEVICE_REVOKED' WHERE device_id=? AND revoked_at IS NULL " +
      "AND EXISTS (SELECT 1 FROM devices WHERE id=? AND account_id=? AND status='REVOKED' AND revoked_at=?)")
      .bind(now, targetId, targetId, accountId, now),
    db.prepare("INSERT INTO audit_events (id,actor_type,actor_id,target_account_id,action,result,reason_code,correlation_id,created_at,metadata_json) " +
      "SELECT ?,'USER',?,?,'DEVICE_REVOKED','SUCCESS','USER_REQUEST',?,?,? WHERE EXISTS " +
      "(SELECT 1 FROM devices WHERE id=? AND account_id=? AND status='REVOKED' AND revoked_at=?)")
      .bind(crypto.randomUUID(), accountId, accountId, correlationId, now,
        JSON.stringify({ device_id: targetId }), targetId, accountId, now),
  ];
  try {
    const results = await db.batch(statements);
    if (!Array.isArray(results) || results.length !== statements.length || results.some(x => x?.success === false)) {
      throw new Error("D1 batch incomplete");
    }
  } catch { throw new DeviceManagementError("DEVICE_REVOKE_FAILED"); }
  const state = await db.prepare("SELECT status,revoked_at FROM devices WHERE id=? AND account_id=?")
    .bind(targetId, accountId).first<{ status: string; revoked_at: number | null }>();
  if (!state || state.status !== "REVOKED" || state.revoked_at === null) throw new DeviceManagementError("DEVICE_REVOKE_FAILED");
  return { revoked: true, deviceId: targetId };
}
export async function handleDeviceManagementRoute(
  request: Request, env: DeviceManagementEnvironment, requestId: string,
): Promise<Response> {
  const url = new URL(request.url);
  if (env.APP_ENV !== "staging" || env.DEVICE_MANAGEMENT_ENDPOINT_ENABLED !== "true" ||
      url.hostname !== HOST || !env.DB || !env.DEVICE_RATE_LIMIT_PEPPER ||
      env.DEVICE_RATE_LIMIT_PEPPER.length < 32) return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);
  if (url.search !== "") return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);

  const match = /^\/v1\/devices\/([0-9a-f-]{36})\/revoke$/.exec(url.pathname);
  const isList = url.pathname === LIST_PATH && request.method === "GET";
  const isRevoke = Boolean(match) && request.method === "POST";
  if (!isList && !isRevoke) return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);
  const body = await readBody(request, isList);
  if (!body) return fail("INVALID_BODY", "El cuerpo de la solicitud no es válido.", 400, requestId);

  const deviceId = request.headers.get("x-ttr-device-id") ?? "";
  const timestamp = request.headers.get("x-ttr-timestamp") ?? "";
  const nonce = request.headers.get("x-ttr-nonce") ?? "";
  const signedId = request.headers.get("x-ttr-request-id") ?? "";
  const signature = request.headers.get("x-ttr-signature") ?? "";
  if (!DEVICE_HEADER.test(deviceId) || !/^[1-9]\d{0,11}$/.test(timestamp) ||
      !NONCE.test(nonce) || !/^[0-9a-f-]{36}$/i.test(signedId) || !SIGNATURE.test(signature)) {
    return fail("INVALID_DEVICE_REQUEST", "Faltan encabezados de autenticación válidos.", 400, requestId);
  }
  try {
    const auth = await authenticateAndRateLimitDeviceRequest(env.DB, {
      method: request.method, pathAndQuery: url.pathname, body, timestamp: Number(timestamp),
      nonce, requestId: signedId, deviceId, signature,
    }, env.DEVICE_RATE_LIMIT_PEPPER, "device-management");
    if (!auth.ok) return mapAuthFailure(auth.reason, requestId, auth.retryAfterSeconds);

    const bearer = /^Bearer ([A-Za-z0-9_-]{43})$/.exec(request.headers.get("authorization") ?? "");
    if (!bearer) return fail("INVALID_SESSION", "La sesión no es válida.", 401, requestId);
    const session = await authenticateAccessToken(env.DB, bearer[1]);
    if (!session.authenticated || session.deviceId !== auth.value.deviceId) {
      return fail("INVALID_SESSION", "La sesión no corresponde a este dispositivo.", 401, requestId);
    }
    if (isList) return json({ devices: await listDevices(env.DB, session.accountId), requestId }, 200, requestId);

    try {
      const result = await revokeDevice(env.DB, session.accountId, match![1], Math.floor(Date.now() / 1000), signedId);
      return json({ ...result, requestId }, 200, requestId);
    } catch (error) {
      if (error instanceof DeviceManagementError && error.code === "DEVICE_NOT_FOUND") {
        return fail("DEVICE_NOT_FOUND", "El dispositivo no existe en esta cuenta.", 404, requestId);
      }
      if (error instanceof DeviceManagementError && error.code === "INVALID_INPUT") {
        return fail("INVALID_DEVICE_ID", "El identificador no es válido.", 400, requestId);
      }
      throw error;
    }
  } catch (error) {
    if (error instanceof DeviceManagementError) return fail(error.code, "No fue posible completar la operación.", 503, requestId);
    return fail("SERVICE_UNAVAILABLE", "El servicio de dispositivos no está disponible temporalmente.", 503, requestId);
  }
}
