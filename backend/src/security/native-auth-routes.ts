/**
 * HTTP boundary for native Discord OAuth handoff.
 * No endpoint is enabled outside the exact Staging Worker hostname/environment.
 */
import {
  cancelNativeLoginAttempt,
  createNativeLoginAttempt,
  finalizeNativeLoginAttempt,
  getNativeLoginAttemptStatus,
  type NativeLoginDatabase,
} from "./native-login-service";

interface NativeHttpStatement {
  bind(...values: unknown[]): NativeHttpStatement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  run(): Promise<{ success?: boolean; meta?: { changes?: number } }>;
}
type NativeHttpDatabase = NativeLoginDatabase & {
  prepare(query: string): NativeHttpStatement;
};

export interface NativeAuthEnvironment {
  APP_ENV?: string;
  DISCORD_CLIENT_SECRET?: string;
  DB?: NativeHttpDatabase;
}

const STAGING_HOST = "tik-tok-reader-membership-staging.rxxsk8.workers.dev";
const MAX_BODY_BYTES = 4096;
const ATTEMPT_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const TOKEN = /^[A-Za-z0-9_-]{43}$/;
const VERIFIER = /^[A-Za-z0-9._~-]{43,128}$/;
const CHALLENGE = /^[A-Za-z0-9_-]{43}$/;

type NativeBody = Record<string, string>;

function json(body: unknown, status: number, requestId: string): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: {
      "content-type": "application/json; charset=utf-8",
      "cache-control": "no-store",
      "x-content-type-options": "nosniff",
      "referrer-policy": "no-referrer",
      "cross-origin-resource-policy": "same-origin",
      "x-request-id": requestId,
    },
  });
}

function fail(
  code: string,
  message: string,
  status: number,
  requestId: string,
  retryAfterSeconds?: number,
): Response {
  const result = json({ error: { code, message }, requestId }, status, requestId);
  if (retryAfterSeconds !== undefined) {
    result.headers.set("retry-after", String(Math.max(1, Math.floor(retryAfterSeconds))));
  }
  return result;
}

async function readBody(request: Request): Promise<Uint8Array | null> {
  const declared = request.headers.get("content-length");
  if (declared !== null && (!/^\d{1,8}$/.test(declared) || Number(declared) > MAX_BODY_BYTES)) {
    return null;
  }
  if (!request.body) return null;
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

async function parseBody(request: Request, expectedKeys: string[]): Promise<NativeBody | null> {
  if ((request.headers.get("content-type") ?? "").split(";")[0].trim().toLowerCase() !== "application/json") {
    return null;
  }
  const bytes = await readBody(request);
  if (!bytes) return null;
  try {
    const source = new TextDecoder("utf-8", { fatal: true }).decode(bytes);
    if (source.includes("\\") ||
        expectedKeys.some(key => (source.match(new RegExp('"'+key+'"\\s*:', "g")) ?? []).length !== 1)) {
      return null;
    }
    const parsed: unknown = JSON.parse(source);
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) return null;
    const value = parsed as Record<string, unknown>;
    if (Object.keys(value).length !== expectedKeys.length ||
        expectedKeys.some(key => typeof value[key] !== "string")) return null;
    return value as NativeBody;
  } catch {
    return null;
  }
}

async function hashText(value: string): Promise<string> {
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value));
  let binary = "";
  for (const byte of new Uint8Array(digest)) binary += String.fromCharCode(byte);
  return btoa(binary).replaceAll("+", "-").replaceAll("/", "_").replace(/=+$/g, "");
}

async function allowNativeRequest(
  request: Request,
  env: NativeAuthEnvironment,
  route: string,
  limit: number,
): Promise<boolean> {
  if (!env.DB || !env.DISCORD_CLIENT_SECRET) return false;
  const now = Math.floor(Date.now() / 1000);
  const windowStart = Math.floor(now / 60) * 60;
  const ip = request.headers.get("CF-Connecting-IP") ?? "unknown";
  const bucket = await hashText(`${env.DISCORD_CLIENT_SECRET}:native:${route}:${ip}`);
  const cleanup = await env.DB.prepare(
    "DELETE FROM oauth_rate_limits WHERE window_start < ?",
  ).bind(now - 120).run();
  if (cleanup.success === false) return false;
  const row = await env.DB.prepare(
    `INSERT INTO oauth_rate_limits (bucket_key, window_start, request_count)
     VALUES (?, ?, 1)
     ON CONFLICT(bucket_key) DO UPDATE SET
       request_count = CASE WHEN oauth_rate_limits.window_start = excluded.window_start
         THEN oauth_rate_limits.request_count + 1 ELSE 1 END,
       window_start = excluded.window_start
     RETURNING request_count`,
  ).bind(bucket, windowStart).first<{ request_count: number }>();
  return Boolean(row && row.request_count <= limit);
}

export async function handleNativeAuthRoute(
  request: Request,
  env: NativeAuthEnvironment,
  requestId: string,
): Promise<Response> {
  const url = new URL(request.url);
  if (env.APP_ENV !== "staging" || url.hostname !== STAGING_HOST || !env.DB ||
      !env.DISCORD_CLIENT_SECRET) {
    return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);
  }
  if (!url.pathname.startsWith("/v1/auth/native/") || url.search !== "") {
    return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);
  }

  const route = url.pathname;
  const definitions: Record<string, { method: string; keys: string[]; limit: number }> = {
    "/v1/auth/native/start": { method: "POST", keys: ["pollingSecret", "pkceChallenge"], limit: 5 },
    "/v1/auth/native/status": { method: "POST", keys: ["attemptId", "pollingSecret"], limit: 30 },
    "/v1/auth/native/finalize": { method: "POST", keys: ["attemptId", "pollingSecret", "pkceVerifier"], limit: 5 },
    "/v1/auth/native/cancel": { method: "POST", keys: ["attemptId", "pollingSecret"], limit: 10 },
  };
  const definition = definitions[route];
  if (!definition || request.method !== definition.method) {
    return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);
  }
  if (!await allowNativeRequest(request, env, route, definition.limit)) {
    return fail("RATE_LIMITED", "Demasiadas solicitudes. Inténtalo más tarde.", 429, requestId, 60);
  }

  const body = await parseBody(request, definition.keys);
  if (!body) return fail("INVALID_BODY", "El cuerpo de la solicitud no es válido.", 400, requestId);

  try {
    if (route.endsWith("/start")) {
      if (!TOKEN.test(body.pollingSecret) || !CHALLENGE.test(body.pkceChallenge)) {
        return fail("INVALID_BODY", "Los parámetros de inicio no son válidos.", 400, requestId);
      }
      const attempt = await createNativeLoginAttempt(env.DB, body.pollingSecret, body.pkceChallenge);
      const authorizationUrl = new URL("/v1/auth/discord/start", url.origin);
      authorizationUrl.searchParams.set("native_attempt", attempt.attemptId);
      return json({
        attemptId: attempt.attemptId,
        expiresAt: attempt.expiresAt,
        authorizationUrl: authorizationUrl.toString(),
        requestId,
      }, 201, requestId);
    }

    if (!ATTEMPT_ID.test(body.attemptId) || !TOKEN.test(body.pollingSecret)) {
      return fail("INVALID_BODY", "Los parámetros de autenticación no son válidos.", 400, requestId);
    }

    if (route.endsWith("/status")) {
      const status = await getNativeLoginAttemptStatus(env.DB, body.attemptId, body.pollingSecret);
      if (!status) return fail("ATTEMPT_NOT_FOUND", "El intento no existe o no está autorizado.", 404, requestId);
      return json({ status, requestId }, 200, requestId);
    }

    if (route.endsWith("/cancel")) {
      const cancelled = await cancelNativeLoginAttempt(env.DB, body.attemptId, body.pollingSecret);
      if (!cancelled) return fail("ATTEMPT_NOT_CANCELLABLE", "El intento ya no puede cancelarse.", 409, requestId);
      return json({ status: "CANCELLED", requestId }, 200, requestId);
    }

    if (route.endsWith("/finalize")) {
      if (!VERIFIER.test(body.pkceVerifier)) {
        return fail("INVALID_BODY", "El verificador PKCE no es válido.", 400, requestId);
      }
      const result = await finalizeNativeLoginAttempt(
        env.DB, body.attemptId, body.pollingSecret, body.pkceVerifier,
      );
      return json({
        bootstrapCredential: result.bootstrapCredential,
        expiresAt: result.expiresAt,
        requestId,
      }, 200, requestId);
    }
  } catch {
    return fail("SERVICE_UNAVAILABLE", "La autenticación nativa no está disponible temporalmente.", 503, requestId);
  }

  return fail("NOT_FOUND", "Ruta no encontrada.", 404, requestId);
}
