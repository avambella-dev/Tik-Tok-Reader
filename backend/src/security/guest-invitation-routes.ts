import { authenticateAndRateLimitDeviceRequest, type AuthenticatedDeviceDatabase } from "./authenticated-device-request";
import { authenticateAccessToken, type SessionDatabase } from "./session-service";
import {
  acceptGuestInvitation, cancelGuestInvitation, createGuestInvitation,
  getGuestRelationship, listIncomingGuestInvitations, rejectGuestInvitation,
  revokeGuestRelationship, GuestInvitationError, type GuestInvitationDatabase,
} from "./guest-invitation-service";

interface Statement {
  bind(...values: unknown[]): Statement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  all<T = Record<string, unknown>>(): Promise<{ results?: T[] }>;
  run(): Promise<{ success?: boolean; meta?: { changes?: number } }>;
}
type Database = GuestInvitationDatabase & SessionDatabase & AuthenticatedDeviceDatabase;
export interface GuestInvitationEnvironment {
  APP_ENV?: string;
  GUEST_INVITATION_ENDPOINT_ENABLED?: string;
  DEVICE_RATE_LIMIT_PEPPER?: string;
  DB?: Database;
}
const HOST = "tik-tok-reader-membership-staging.rxxsk8.workers.dev";
const PREFIX = "/v1/guest";
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const DEVICE_ID = /^[A-Za-z0-9_-]{1,128}$/;
const NONCE = /^[A-Za-z0-9_-]{22,128}$/;
const SIGNATURE = /^[A-Za-z0-9_-]{86}$/;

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
async function readBytes(request: Request, maximum = 1024): Promise<Uint8Array | null> {
  const length = request.headers.get("content-length");
  if (length !== null && (!/^\d{1,8}$/.test(length) || Number(length) > maximum)) return null;
  if (!request.body) return new Uint8Array();
  const reader = request.body.getReader();
  const chunks: Uint8Array[] = [];
  let size = 0;
  try {
    while (true) {
      const part = await reader.read();
      if (part.done) break;
      size += part.value.byteLength;
      if (size > maximum) { await reader.cancel(); return null; }
      chunks.push(part.value);
    }
  } finally { reader.releaseLock(); }
  const bytes = new Uint8Array(size);
  let offset = 0;
  for (const chunk of chunks) { bytes.set(chunk, offset); offset += chunk.byteLength; }
  return bytes;
}
async function parseBody(request: Request, expectedKeys: string[]): Promise<{ raw: Uint8Array; value: Record<string, unknown> } | null> {
  if ((request.headers.get("content-type") ?? "").split(";")[0].trim().toLowerCase() !== "application/json") return null;
  const raw = await readBytes(request);
  if (!raw || raw.byteLength === 0) return null;
  try {
    const source = new TextDecoder("utf-8", { fatal: true }).decode(raw);
    if (source.includes("\\") ||
        expectedKeys.some(key => (source.match(new RegExp('"'+key+'"\\s*:', "g")) ?? []).length !== 1)) return null;
    const parsed: unknown = JSON.parse(source);
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) return null;
    const value = parsed as Record<string, unknown>;
    if (Object.keys(value).length !== expectedKeys.length ||
        expectedKeys.some(key => !(key in value))) return null;
    return { raw, value };
  } catch { return null; }
}
function authFailure(reason: string, requestId: string, retry?: number): Response {
  if (reason === "RATE_LIMITED") return fail("RATE_LIMITED", "Demasiadas solicitudes.", 429, requestId, retry ?? 60);
  if (reason === "DEVICE_INACTIVE" || reason === "INVALID_DEVICE") return fail("DEVICE_INACTIVE", "El dispositivo no está autorizado.", 403, requestId);
  if (reason === "NONCE_REPLAY") return fail("REQUEST_REPLAYED", "La solicitud ya fue utilizada.", 409, requestId);
  return fail("DEVICE_AUTHENTICATION_FAILED", "No fue posible autenticar el dispositivo.", 401, requestId);
}
function mapError(error: unknown, requestId: string): Response {
  if (error instanceof GuestInvitationError) {
    const status = error.code === "INVALID_INPUT" ? 400 :
      error.code === "ACCOUNT_UNAVAILABLE" || error.code === "INVITATION_NOT_FOUND" ? 404 :
      error.code === "HOST_NOT_FULL" ? 403 :
      error.code === "INVITATION_EXPIRED" || error.code === "INVITATION_NOT_PENDING" ||
      error.code === "INVITEE_MISMATCH" || error.code === "ACTIVE_GUEST_EXISTS" ||
      error.code === "REPLACEMENT_LIMIT_REACHED" || error.code === "REPLACEMENT_PERIOD_UNAVAILABLE" ||
      error.code === "GUEST_ALREADY_LINKED" ? 409 : 503;
    return fail(error.code, "No fue posible completar la operación de invitación.", status, requestId);
  }
  return fail("SERVICE_UNAVAILABLE", "El servicio de invitados no está disponible temporalmente.", 503, requestId, 5);
}

export async function handleGuestInvitationRoute(
  request: Request, env: GuestInvitationEnvironment, requestId: string,
): Promise<Response> {
  const url = new URL(request.url);
  if (env.APP_ENV !== "staging" || env.GUEST_INVITATION_ENDPOINT_ENABLED !== "true" ||
      url.hostname !== HOST || !env.DB || !env.DEVICE_RATE_LIMIT_PEPPER ||
      env.DEVICE_RATE_LIMIT_PEPPER.length < 32) {
    return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);
  }
  if (url.search !== "" || !url.pathname.startsWith(PREFIX + "/")) {
    return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);
  }

  const invitationMatch = /^\/v1\/guest\/invitations\/([0-9a-f-]{36})\/(accept|reject|cancel)$/.exec(url.pathname);
  const create = url.pathname === "/v1/guest/invitations" && request.method === "POST";
  const incoming = url.pathname === "/v1/guest/invitations" && request.method === "GET";
  const relationship = url.pathname === "/v1/guest/relationship" &&
    (request.method === "GET" || request.method === "DELETE");
  const action = Boolean(invitationMatch) && request.method === "POST";
  if (!create && !incoming && !relationship && !action) return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);
  if (invitationMatch && !UUID.test(invitationMatch[1])) return fail("INVALID_INPUT", "El identificador no es válido.", 400, requestId);

  let rawBody: Uint8Array;
  let body: Record<string, unknown> = {};
  if (create) {
    const parsed = await parseBody(request, ["inviteeTtrId"]);
    if (!parsed || typeof parsed.value.inviteeTtrId !== "string") return fail("INVALID_BODY", "El cuerpo no es válido.", 400, requestId);
    rawBody = parsed.raw; body = parsed.value;
  } else if (action || request.method === "DELETE") {
    const parsed = await parseBody(request, []);
    if (!parsed) return fail("INVALID_BODY", "Se requiere un objeto JSON vacío.", 400, requestId);
    rawBody = parsed.raw;
  } else {
    if (request.body !== null) return fail("INVALID_BODY", "La solicitud no debe incluir un cuerpo.", 400, requestId);
    rawBody = new Uint8Array();
  }

  const deviceId = request.headers.get("x-ttr-device-id") ?? "";
  const timestamp = request.headers.get("x-ttr-timestamp") ?? "";
  const nonce = request.headers.get("x-ttr-nonce") ?? "";
  const signedId = request.headers.get("x-ttr-request-id") ?? "";
  const signature = request.headers.get("x-ttr-signature") ?? "";
  if (!DEVICE_ID.test(deviceId) || !/^[1-9]\d{0,11}$/.test(timestamp) ||
      !NONCE.test(nonce) || !UUID.test(signedId) || !SIGNATURE.test(signature)) {
    return fail("INVALID_DEVICE_REQUEST", "Faltan encabezados de autenticación válidos.", 400, requestId);
  }

  try {
    const auth = await authenticateAndRateLimitDeviceRequest(env.DB, {
      method: request.method, pathAndQuery: url.pathname, body: rawBody,
      timestamp: Number(timestamp), nonce, requestId: signedId, deviceId, signature,
    }, env.DEVICE_RATE_LIMIT_PEPPER, "guest-invitations");
    if (auth.ok === false) return authFailure(auth.reason, requestId, auth.retryAfterSeconds);

    const bearer = /^Bearer ([A-Za-z0-9_-]{43})$/.exec(request.headers.get("authorization") ?? "");
    if (!bearer) return fail("INVALID_SESSION", "La sesión no es válida.", 401, requestId);
    const session = await authenticateAccessToken(env.DB, bearer[1]);
    if (!session.authenticated || session.deviceId !== auth.value.deviceId) {
      return fail("INVALID_SESSION", "La sesión no corresponde a este dispositivo.", 401, requestId);
    }

    if (create) {
      const result = await createGuestInvitation(env.DB, session.accountId, body.inviteeTtrId as string);
      return json({ ...result, requestId }, 201, requestId);
    }
    if (incoming) {
      const invitations = await listIncomingGuestInvitations(env.DB, session.accountId);
      return json({ invitations, requestId }, 200, requestId);
    }
    if (url.pathname === "/v1/guest/relationship" && request.method === "GET") {
      const result = await getGuestRelationship(env.DB, session.accountId);
      return json({ relationship: result, requestId }, 200, requestId);
    }
    if (url.pathname === "/v1/guest/relationship" && request.method === "DELETE") {
      const revoked = await revokeGuestRelationship(env.DB, session.accountId);
      return json({ revoked, requestId }, 200, requestId);
    }
    const id = invitationMatch![1];
    const operation = invitationMatch![2];
    if (operation === "accept") {
      const result = await acceptGuestInvitation(env.DB, session.accountId, id);
      return json({ ...result, requestId }, 200, requestId);
    }
    if (operation === "reject") {
      const changed = await rejectGuestInvitation(env.DB, session.accountId, id);
      return json({ changed, requestId }, 200, requestId);
    }
    const changed = await cancelGuestInvitation(env.DB, session.accountId, id);
    return json({ changed, requestId }, 200, requestId);
  } catch (error) { return mapError(error, requestId); }
}
