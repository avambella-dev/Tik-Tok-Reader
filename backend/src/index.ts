import { handleAccountRecoveryRoute } from "./security/account-recovery-routes";
import { handleRecoveryCodeIssuanceRoute } from "./security/recovery-code-issuance-route";
import { handleSessionRefresh } from "./security/session-refresh-route";
import { handleNativeAuthRoute } from "./security/native-auth-routes";
import { resolveOrCreateDiscordAccount } from "./identity/discord-account-service";
import { syncDiscordMembership } from "./identity/discord-membership-sync";
import { verifyNativeLoginAttemptFromOAuth } from "./security/native-login-service";
import { handleDeviceRegistrationRoute } from "./security/device-registration-routes";
import { handleMembershipLeaseRoute } from "./security/membership-lease-route";
import { handleDeviceManagementRoute } from "./security/device-management-route";
import { handleDeviceKeyRotationRoute } from "./security/device-key-rotation-route";
import { performDiscordRecoveryAction } from "./security/discord-recovery-action";
import { handleRecoveryDeviceCompletionRoute } from "./security/recovery-device-routes";
import { handleSecurityNotificationInboxRoute } from "./security/security-notification-inbox-route";
import { handleSecurityDeliveryReviewRoute } from "./security/security-notification-delivery-review-route";
import { processSecurityEventOutbox } from "./security/security-event-outbox";
import { DiscordDmNotificationProvider } from "./security/discord-dm-notification-provider";
import { handleGuestInvitationRoute } from "./security/guest-invitation-routes";

/**
 * Tik Tok Reader Membership API.
 *
 * Discord OAuth can resolve a first-party FREE account only when completing
 * a server-created native login attempt. It never exposes provider tokens.
 * Keep this Worker isolated from the TikTok LIVE event pipeline.
 */

interface ApiErrorBody {
  error: { code: string; message: string };
}

interface D1RunResult {
  success: boolean;
  meta?: { changes?: number };
}

interface D1Statement {
  bind(...values: unknown[]): D1Statement;
  first<T = Record<string, unknown>>(): Promise<T | null>;
  all<T = Record<string, unknown>>(): Promise<{ results?: T[] }>;
  run(): Promise<D1RunResult>;
}

interface D1DatabaseBatch {
  batch<T = D1RunResult>(statements: D1Statement[]): Promise<T[]>;
}

interface D1Database extends D1DatabaseBatch {
  prepare(query: string): D1Statement;
}

interface Env {
  APP_ENV?: string;
  SESSION_REFRESH_ENDPOINT_ENABLED?: string;
  SESSION_IDEMPOTENCY_ENCRYPTION_KEY?: string;
  DEVICE_RATE_LIMIT_PEPPER?: string;
  DEVICE_REGISTRATION_ENDPOINT_ENABLED?: string;
  DEVICE_MANAGEMENT_ENDPOINT_ENABLED?: string;
  DEVICE_KEY_ROTATION_ENDPOINT_ENABLED?: string;
  ACCOUNT_RECOVERY_ENDPOINT_ENABLED?: string;
  RECOVERY_CODE_ISSUANCE_ENDPOINT_ENABLED?: string;
  ACCOUNT_RECOVERY_DISCORD_ENDPOINT_ENABLED?: string;
  ACCOUNT_RECOVERY_DEVICE_ENDPOINT_ENABLED?: string;
  SECURITY_NOTIFICATION_INBOX_ENDPOINT_ENABLED?: string;
  SECURITY_DELIVERY_REVIEW_ENDPOINT_ENABLED?: string;
  SECURITY_OUTBOX_SCHEDULED_ENABLED?: string;
  SECURITY_DISCORD_DM_DELIVERY_ENABLED?: string;
  DISCORD_BOT_TOKEN?: string;
  RECOVERY_CODE_HMAC_CURRENT_VERSION?: string;
  RECOVERY_CODE_HMAC_KEY_V1?: string;
  RECOVERY_CODE_HMAC_KEY_V2?: string;
  RECOVERY_CODE_HMAC_KEY_V3?: string;
  RECOVERY_CODE_HMAC_KEY_V4?: string;
  MEMBERSHIP_LEASE_ENDPOINT_ENABLED?: string;
  GUEST_INVITATION_ENDPOINT_ENABLED?: string;
  LEASE_SIGNING_PRIVATE_KEY_PEM?: string;
  LEASE_SIGNING_KEY_ID?: string;
  LEASE_ROOT_PUBLIC_KEY_JWK?: string;
  DISCORD_CLIENT_ID?: string;
  DISCORD_CLIENT_SECRET?: string;
  DISCORD_GUILD_ID?: string;
  DISCORD_REQUIRED_ROLE_ID?: string;
  DB?: D1Database;
}

interface OAuthTransaction {
  code_verifier_ciphertext: string;
  login_attempt_id: string | null;
  recovery_id: string | null;
  recovery_action: "STATUS" | "CANCEL" | "CHALLENGE" | null;
}

interface DiscordTokenResponse {
  access_token?: string;
  token_type?: string;
  expires_in?: number;
  scope?: string;
}

interface DiscordUser {
  id?: string;
}

interface DiscordGuildMember {
  roles?: string[];
}

const DISCORD_REDIRECT_URI =
  "https://tik-tok-reader-membership-staging.rxxsk8.workers.dev/v1/auth/discord/callback";
const DISCORD_AUTHORIZE_URL = "https://discord.com/oauth2/authorize";
const DISCORD_TOKEN_URL = "https://discord.com/api/v10/oauth2/token";
const DISCORD_API = "https://discord.com/api/v10";
const OAUTH_COOKIE = "__Host-ttr_oauth_bind";
const OAUTH_TTL_SECONDS = 600;

function jsonResponse(body: unknown, status: number, requestId: string): Response {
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

function textResponse(message: string, status: number, clearCookie = false): Response {
  const headers = new Headers({
    "content-type": "text/plain; charset=utf-8",
    "cache-control": "no-store",
    "x-content-type-options": "nosniff",
    "referrer-policy": "no-referrer",
    "content-security-policy": "default-src 'none'; frame-ancestors 'none'",
    "cross-origin-resource-policy": "same-origin",
  });
  if (clearCookie) {
    headers.append(
      "set-cookie",
      `${OAUTH_COOKIE}=; Path=/; Secure; HttpOnly; SameSite=Lax; Max-Age=0`,
    );
  }
  return new Response(message, { status, headers });
}

function createRequestId(): string {
  return crypto.randomUUID();
}

function errorBody(code: string, message: string): ApiErrorBody {
  return { error: { code, message } };
}

function randomBytes(length: number): Uint8Array {
  return crypto.getRandomValues(new Uint8Array(length));
}

function base64Url(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

function asArrayBuffer(bytes: Uint8Array): ArrayBuffer {
  return bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength) as ArrayBuffer;
}

async function sha256(value: string): Promise<Uint8Array> {
  const encoded = new TextEncoder().encode(value);
  return new Uint8Array(await crypto.subtle.digest("SHA-256", asArrayBuffer(encoded)));
}

async function hashText(value: string): Promise<string> {
  return base64Url(await sha256(value));
}

async function encryptVerifier(verifier: string, secret: string): Promise<string> {
  const keyMaterial = await sha256(`TikTokReader Discord OAuth transaction v1:${secret}`);
  const key = await crypto.subtle.importKey("raw", asArrayBuffer(keyMaterial), "AES-GCM", false, ["encrypt"]);
  const iv = randomBytes(12);
  const ciphertext = new Uint8Array(
    await crypto.subtle.encrypt({ name: "AES-GCM", iv: asArrayBuffer(iv) }, key, asArrayBuffer(new TextEncoder().encode(verifier))),
  );
  return `${base64Url(iv)}.${base64Url(ciphertext)}`;
}

async function decryptVerifier(value: string, secret: string): Promise<string> {
  const [ivPart, cipherPart] = value.split(".");
  if (!ivPart || !cipherPart) throw new Error("Invalid OAuth transaction");
  const decode = (part: string): Uint8Array => {
    const normalized = part.replace(/-/g, "+").replace(/_/g, "/");
    const binary = atob(normalized + "=".repeat((4 - (normalized.length % 4)) % 4));
    return Uint8Array.from(binary, (char) => char.charCodeAt(0));
  };
  const keyMaterial = await sha256(`TikTokReader Discord OAuth transaction v1:${secret}`);
  const key = await crypto.subtle.importKey("raw", asArrayBuffer(keyMaterial), "AES-GCM", false, ["decrypt"]);
  const plaintext = await crypto.subtle.decrypt(
    { name: "AES-GCM", iv: asArrayBuffer(decode(ivPart)) },
    key,
    asArrayBuffer(decode(cipherPart)),
  );
  return new TextDecoder().decode(plaintext);
}

function getCookie(request: Request, name: string): string | null {
  const cookieHeader = request.headers.get("cookie") ?? "";
  for (const part of cookieHeader.split(";")) {
    const separator = part.indexOf("=");
    if (separator < 0) continue;
    if (part.slice(0, separator).trim() === name) {
      return part.slice(separator + 1).trim() || null;
    }
  }
  return null;
}

function oauthConfigured(env: Env): boolean {
  return env.APP_ENV === "staging" &&
    Boolean(env.DB && env.DISCORD_CLIENT_ID && env.DISCORD_CLIENT_SECRET);
}

export function hasRequiredDiscordRole(roles: unknown, requiredRoleId: string): boolean {
  return Array.isArray(roles) &&
    roles.every((role) => typeof role === "string") &&
    roles.includes(requiredRoleId);
}

export function isValidDiscordIssuer(issuer: string | null): boolean {
  return issuer === "https://discord.com";
}

function getOrCreateBrowserBinding(request: Request): string {
  const existing = getCookie(request, OAUTH_COOKIE);
  return existing && /^[A-Za-z0-9_-]{43}$/.test(existing)
    ? existing
    : base64Url(randomBytes(32));
}

async function readLimitedJson<T>(response: Response, maxBytes = 16_384): Promise<T> {
  const declaredLength = Number(response.headers.get("content-length") ?? "0");
  if (Number.isFinite(declaredLength) && declaredLength > maxBytes) {
    throw new Error("Discord response too large");
  }
  if (!response.body) throw new Error("Discord response body missing");
  const reader = response.body.getReader();
  const chunks: Uint8Array[] = [];
  let total = 0;
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      total += value.byteLength;
      if (total > maxBytes) {
        await reader.cancel();
        throw new Error("Discord response too large");
      }
      chunks.push(value);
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
  return JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(bytes)) as T;
}

async function allowOAuthRequest(env: Env, request: Request, route: string, limit: number): Promise<boolean> {
  if (!oauthConfigured(env)) return false;
  const now = Math.floor(Date.now() / 1000);
  const windowStart = Math.floor(now / 60) * 60;
  const ip = request.headers.get("CF-Connecting-IP") ?? "unknown";
  const bucketKey = await hashText(`${env.DISCORD_CLIENT_SECRET}:${route}:${ip}`);
  await env.DB!.prepare("DELETE FROM oauth_rate_limits WHERE window_start < ?")
    .bind(now - 120).run();
  const row = await env.DB!.prepare(
    `INSERT INTO oauth_rate_limits (bucket_key, window_start, request_count)
     VALUES (?, ?, 1)
     ON CONFLICT(bucket_key) DO UPDATE SET
       request_count = CASE
         WHEN oauth_rate_limits.window_start = excluded.window_start
         THEN oauth_rate_limits.request_count + 1 ELSE 1 END,
       window_start = excluded.window_start
     RETURNING request_count`,
  ).bind(bucketKey, windowStart).first<{ request_count: number }>();
  return Boolean(row && row.request_count <= limit);
}

async function startDiscordOAuth(request: Request, env: Env): Promise<Response> {
  if (!oauthConfigured(env)) return textResponse("La autenticación no está disponible en este entorno.", 503);
  if (!await allowOAuthRequest(env, request, "discord-start", 8)) {
    return textResponse("Demasiados intentos. Espera un minuto e inténtalo de nuevo.", 429);
  }

  const now = Math.floor(Date.now() / 1000);
  const requestUrl = new URL(request.url);
  const nativeAttemptId = requestUrl.searchParams.get("native_attempt");
  if (requestUrl.searchParams.size > (nativeAttemptId ? 1 : 0) ||
      (nativeAttemptId !== null &&
       !/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(nativeAttemptId))) {
    return textResponse("El intento de inicio de sesión no es válido.", 400);
  }
  if (nativeAttemptId) {
    const attempt = await env.DB!.prepare(
      "SELECT id FROM native_login_attempts WHERE id = ? AND status = 'PENDING' AND expires_at > ?",
    ).bind(nativeAttemptId, now).first<{ id: string }>();
    if (!attempt) return textResponse("El intento de inicio de sesión expiró o ya no está disponible.", 409);
  }

  await env.DB!.prepare(
    "DELETE FROM oauth_transactions WHERE expires_at < ? OR (consumed_at IS NOT NULL AND consumed_at < ?)",
  ).bind(now, now - 86400).run();

  const state = base64Url(randomBytes(32));
  const browserBinding = getOrCreateBrowserBinding(request);
  const verifier = base64Url(randomBytes(32));
  const challenge = base64Url(await sha256(verifier));
  const stateHash = await hashText(state);
  const bindingHash = await hashText(browserBinding);
  const encryptedVerifier = await encryptVerifier(verifier, env.DISCORD_CLIENT_SECRET!);

  await env.DB!.prepare(
    `INSERT INTO oauth_transactions
      (id, provider, state_hash, browser_binding_hash, code_verifier_ciphertext,
       created_at, expires_at, consumed_at, login_attempt_id)
     VALUES (?, 'DISCORD', ?, ?, ?, ?, ?, NULL, ?)`,
  ).bind(crypto.randomUUID(), stateHash, bindingHash, encryptedVerifier, now, now + OAUTH_TTL_SECONDS, nativeAttemptId).run();

  const authorize = new URL(DISCORD_AUTHORIZE_URL);
  authorize.searchParams.set("response_type", "code");
  authorize.searchParams.set("client_id", env.DISCORD_CLIENT_ID!);
  authorize.searchParams.set("scope", env.DISCORD_GUILD_ID && env.DISCORD_REQUIRED_ROLE_ID
    ? "identify guilds.members.read"
    : "identify");
  authorize.searchParams.set("redirect_uri", DISCORD_REDIRECT_URI);
  authorize.searchParams.set("state", state);
  authorize.searchParams.set("code_challenge", challenge);
  authorize.searchParams.set("code_challenge_method", "S256");

  return new Response(null, {
    status: 302,
    headers: {
      location: authorize.toString(),
      "cache-control": "no-store",
      "referrer-policy": "no-referrer",
      "set-cookie": `${OAUTH_COOKIE}=${browserBinding}; Path=/; Secure; HttpOnly; SameSite=Lax; Max-Age=${OAUTH_TTL_SECONDS}`,
    },
  });
}

async function startDiscordRecoveryOAuth(request: Request, env: Env): Promise<Response> {
  if (!oauthConfigured(env) || env.ACCOUNT_RECOVERY_DISCORD_ENDPOINT_ENABLED !== "true") {
    return textResponse("La recuperación no está disponible en este entorno.", 404);
  }
  if (!await allowOAuthRequest(env, request, "discord-recovery-start", 5)) {
    return textResponse("Demasiados intentos. Espera un minuto e inténtalo de nuevo.", 429);
  }
  const url = new URL(request.url);
  const recoveryId = url.searchParams.get("recovery_id") ?? "";
  const action = url.searchParams.get("action") ?? "";
  if (url.searchParams.size !== 2 ||
      !/^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(recoveryId) ||
      !["status", "cancel", "challenge"].includes(action)) {
    return textResponse("La solicitud de recuperación no es válida.", 400);
  }
  const now = Math.floor(Date.now() / 1000);
  const recovery = await env.DB!.prepare(
    "SELECT recovery_id FROM account_recoveries WHERE recovery_id=?",
  ).bind(recoveryId).first<{ recovery_id: string }>();
  if (!recovery) return textResponse("La recuperación no está disponible.", 404);

  await env.DB!.prepare(
    "DELETE FROM oauth_transactions WHERE expires_at < ? OR (consumed_at IS NOT NULL AND consumed_at < ?)",
  ).bind(now, now - 86400).run();
  const state = base64Url(randomBytes(32));
  const browserBinding = getOrCreateBrowserBinding(request);
  const verifier = base64Url(randomBytes(32));
  const challenge = base64Url(await sha256(verifier));
  const encryptedVerifier = await encryptVerifier(verifier, env.DISCORD_CLIENT_SECRET!);
  await env.DB!.prepare(
    "INSERT INTO oauth_transactions (id,provider,state_hash,browser_binding_hash,code_verifier_ciphertext," +
    "created_at,expires_at,consumed_at,login_attempt_id,recovery_id,recovery_action) " +
    "VALUES (?,'DISCORD',?,?,?,?,?,NULL,NULL,?,?)",
  ).bind(crypto.randomUUID(), await hashText(state), await hashText(browserBinding),
    encryptedVerifier, now, now + OAUTH_TTL_SECONDS, recoveryId,
    action.toUpperCase()).run();

  const authorize = new URL(DISCORD_AUTHORIZE_URL);
  authorize.searchParams.set("response_type", "code");
  authorize.searchParams.set("client_id", env.DISCORD_CLIENT_ID!);
  authorize.searchParams.set("scope", "identify");
  authorize.searchParams.set("redirect_uri", DISCORD_REDIRECT_URI);
  authorize.searchParams.set("state", state);
  authorize.searchParams.set("code_challenge", challenge);
  authorize.searchParams.set("code_challenge_method", "S256");
  return new Response(null, {
    status: 302,
    headers: {
      location: authorize.toString(),
      "cache-control": "no-store",
      "referrer-policy": "no-referrer",
      "set-cookie": `${OAUTH_COOKIE}=${browserBinding}; Path=/; Secure; HttpOnly; SameSite=Lax; Max-Age=${OAUTH_TTL_SECONDS}`,
    },
  });
}

async function exchangeDiscordCode(
  code: string,
  verifier: string,
  env: Env,
): Promise<DiscordTokenResponse> {
  const body = new URLSearchParams({
    grant_type: "authorization_code",
    code,
    redirect_uri: DISCORD_REDIRECT_URI,
    code_verifier: verifier,
  });
  const credentials = btoa(`${env.DISCORD_CLIENT_ID}:${env.DISCORD_CLIENT_SECRET}`);
  const response = await fetch(DISCORD_TOKEN_URL, {
    method: "POST",
    headers: {
      authorization: `Basic ${credentials}`,
      "content-type": "application/x-www-form-urlencoded",
      accept: "application/json",
    },
    body,
  });
  if (!response.ok) throw new Error("Discord token exchange failed");
  const token = await readLimitedJson<DiscordTokenResponse>(response, 16_384);
  if (typeof token.access_token !== "string" || token.access_token.length < 1 ||
      token.access_token.length > 8_192 ||
      typeof token.token_type !== "string" ||
      !Number.isSafeInteger(token.expires_in) || token.expires_in! <= 0 ||
      token.expires_in! > 86_400 ||
      typeof token.scope !== "string" || token.scope.length > 2_048) {
    throw new Error("Invalid Discord token response");
  }
  return token;
}

async function fetchDiscordJson<T>(path: string, accessToken: string): Promise<T> {
  const response = await fetch(`${DISCORD_API}${path}`, {
    headers: { authorization: `Bearer ${accessToken}`, accept: "application/json" },
  });
  if (!response.ok) throw new Error("Discord identity verification failed");
  return await readLimitedJson<T>(response, 16_384);
}

async function hasVerifiedDiscordRole(
  accessToken: string,
  guildId: string | undefined,
  requiredRoleId: string | undefined,
): Promise<boolean> {
  if (!guildId || !requiredRoleId) return false;

  // A confirmed 404 means the authenticated Discord identity is not a member
  // of this guild. Every other API/network failure is indeterminate: do not
  // convert it into FREE, because that would revoke a legitimate FULL tier.
  const response = await fetch(
    `${DISCORD_API}/users/@me/guilds/${encodeURIComponent(guildId)}/member`,
    { headers: { authorization: `Bearer ${accessToken}`, accept: "application/json" } },
  );
  if (response.status === 404) return false;
  if (!response.ok) throw new Error("Discord membership role could not be verified");

  const member = await readLimitedJson<DiscordGuildMember>(response, 16_384);
  if (!Array.isArray(member.roles) || !member.roles.every(role => typeof role === "string")) {
    throw new Error("Invalid Discord guild member response");
  }
  return hasRequiredDiscordRole(member.roles, requiredRoleId);
}

async function revokeDiscordToken(accessToken: string, env: Env): Promise<void> {
  const body = new URLSearchParams({ token: accessToken, token_type_hint: "access_token" });
  const credentials = btoa(`${env.DISCORD_CLIENT_ID}:${env.DISCORD_CLIENT_SECRET}`);
  try {
    await fetch("https://discord.com/api/v10/oauth2/token/revoke", {
      method: "POST",
      headers: {
        authorization: `Basic ${credentials}`,
        "content-type": "application/x-www-form-urlencoded",
      },
      body,
    });
  } catch {
    // Never log or return provider credentials. The token is short-lived if revocation fails.
  }
}

async function discordOAuthCallback(request: Request, env: Env): Promise<Response> {
  if (!oauthConfigured(env)) return textResponse("La autenticación no está disponible en este entorno.", 503, true);
  if (!await allowOAuthRequest(env, request, "discord-callback", 12)) {
    return textResponse("Demasiados intentos. Espera un minuto e inténtalo de nuevo.", 429, true);
  }

  const url = new URL(request.url);
  const state = url.searchParams.get("state");
  const code = url.searchParams.get("code");
  const browserBinding = getCookie(request, OAUTH_COOKIE);
  const issuer = url.searchParams.get("iss");

  if (url.searchParams.has("error")) {
    return textResponse("No se completó la autorización de Discord.", 400, true);
  }
  if (!code || !state || !browserBinding || !isValidDiscordIssuer(issuer)) {
    return textResponse("Respuesta OAuth inválida.", 400, true);
  }

  const now = Math.floor(Date.now() / 1000);
  const stateHash = await hashText(state);
  const bindingHash = await hashText(browserBinding);
  const transaction = await env.DB!.prepare(
    `SELECT code_verifier_ciphertext, login_attempt_id, recovery_id, recovery_action FROM oauth_transactions
     WHERE provider = 'DISCORD' AND state_hash = ? AND browser_binding_hash = ?
       AND expires_at > ? AND consumed_at IS NULL`,
  ).bind(stateHash, bindingHash, now).first<OAuthTransaction>();

  if (!transaction) return textResponse("La sesión de autorización expiró o no es válida.", 400, true);

  const consume = await env.DB!.prepare(
    `UPDATE oauth_transactions SET consumed_at = ?
     WHERE provider = 'DISCORD' AND state_hash = ? AND browser_binding_hash = ?
       AND expires_at > ? AND consumed_at IS NULL`,
  ).bind(now, stateHash, bindingHash, now).run();

  if (!consume.success || consume.meta?.changes !== 1) {
    return textResponse("La sesión de autorización ya fue utilizada o expiró.", 400, true);
  }

  let accessToken: string | null = null;
  try {
    const verifier = await decryptVerifier(
      transaction.code_verifier_ciphertext,
      env.DISCORD_CLIENT_SECRET!,
    );
    const token = await exchangeDiscordCode(code, verifier, env);
    if (token.token_type!.toLowerCase() !== "bearer") {
      throw new Error("Invalid Discord token response");
    }
    accessToken = token.access_token!;

    const grantedScopes = new Set((token.scope ?? "").split(" "));
    const roleVerificationConfigured = Boolean(env.DISCORD_GUILD_ID && env.DISCORD_REQUIRED_ROLE_ID);
    if (!grantedScopes.has("identify") ||
        (transaction.login_attempt_id && roleVerificationConfigured &&
         !grantedScopes.has("guilds.members.read"))) {
      throw new Error("Required Discord scopes were not granted");
    }

    const user = await fetchDiscordJson<DiscordUser>("/users/@me", accessToken);
    if (!user.id || !/^\d{17,20}$/.test(user.id)) {
      throw new Error("Invalid Discord user identity");
    }

    if (transaction.recovery_id && transaction.recovery_action) {
      const result = await performDiscordRecoveryAction(
        env.DB!, transaction.recovery_id, transaction.recovery_action, user.id, now,
      );
      const headers = new Headers({
        "content-type": "application/json; charset=utf-8",
        "cache-control": "no-store",
        "x-content-type-options": "nosniff",
        "referrer-policy": "no-referrer",
        "set-cookie": `${OAUTH_COOKIE}=; Path=/; Secure; HttpOnly; SameSite=Lax; Max-Age=0`,
      });
      return new Response(JSON.stringify({ result: "verified", recovery: result }), { status: 200, headers });
    }

    if (transaction.login_attempt_id) {
      // Identity login is independent of paid-role possession. Only a role
      // returned by Discord's server API can produce a FULL membership.
      const account = await resolveOrCreateDiscordAccount(env.DB!, user.id);
      const hasPaidRole = await hasVerifiedDiscordRole(
        accessToken, env.DISCORD_GUILD_ID, env.DISCORD_REQUIRED_ROLE_ID,
      );
      await syncDiscordMembership(env.DB!, account.accountId, user.id, hasPaidRole, now);
      const verified = await verifyNativeLoginAttemptFromOAuth(
        env.DB!,
        transaction.login_attempt_id,
        account.accountId,
      );
      if (!verified) {
        return textResponse("El intento de inicio de sesión ya no está disponible.", 409, true);
      }
      return textResponse(
        "Discord verificado. Vuelve a Tik Tok Reader para completar el inicio de sesión.",
        200,
        true,
      );
    }

    return textResponse(
      "Discord verificado correctamente. Inicia sesión desde la aplicación para continuar.",
      200,
      true,
    );
  } catch {
    return textResponse("No fue posible verificar la autorización de Discord.", 502, true);
  } finally {
    if (accessToken) await revokeDiscordToken(accessToken, env);
  }
}

export default {
  async fetch(request: Request, env: Env): Promise<Response> {
    const requestId = createRequestId();
    const url = new URL(request.url);

    if (request.method === "GET" && url.pathname === "/health") {
      return jsonResponse(
        { service: "tik-tok-reader-membership-api", status: "ok", requestId },
        200,
        requestId,
      );
    }

    if (url.pathname.startsWith("/v1/auth/native/")) {
      try {
        return await handleNativeAuthRoute(request, env, requestId);
      } catch {
        return jsonResponse(
          errorBody("SERVICE_UNAVAILABLE", "La autenticación nativa no está disponible temporalmente."),
          503,
          requestId,
        );
      }
    }

    if (url.pathname === "/v1/sessions/refresh") {
      try {
        return await handleSessionRefresh(request, env, requestId);
      } catch {
        return jsonResponse(errorBody("SERVICE_UNAVAILABLE", "La renovación no está disponible temporalmente."), 503, requestId);
      }
    }

    if (url.hostname === "tik-tok-reader-membership-staging.rxxsk8.workers.dev" &&
        request.method === "GET" && url.pathname === "/v1/auth/discord/recovery/start") {
      try {
        return await startDiscordRecoveryOAuth(request, env);
      } catch {
        return textResponse("La recuperación no está disponible temporalmente.", 503);
      }
    }

    if (url.hostname === "tik-tok-reader-membership-staging.rxxsk8.workers.dev" &&
        request.method === "GET" && url.pathname === "/v1/auth/discord/start") {
      try {
        return await startDiscordOAuth(request, env);
      } catch {
        return textResponse("El servicio de autenticación no está disponible temporalmente.", 503);
      }
    }

    if (url.hostname === "tik-tok-reader-membership-staging.rxxsk8.workers.dev" &&
        request.method === "GET" && url.pathname === "/v1/auth/discord/callback") {
      try {
        return await discordOAuthCallback(request, env);
      } catch {
        return textResponse("No fue posible completar la verificación temporalmente.", 503, true);
      }
    }

    if (url.pathname === "/v1/security/notifications" ||
        /^\/v1\/security\/notifications\/[0-9a-f-]{36}\/read$/i.test(url.pathname)) {
      try {
        return await handleSecurityNotificationInboxRoute(request, env, requestId);
      } catch {
        return jsonResponse(errorBody("SERVICE_UNAVAILABLE", "La bandeja de seguridad no está disponible temporalmente."), 503, requestId);
      }
    }

    if (url.pathname === "/v1/admin/security-delivery-review") {
      try {
        return await handleSecurityDeliveryReviewRoute(request, env, requestId);
      } catch {
        return jsonResponse(errorBody("SERVICE_UNAVAILABLE", "La revisión administrativa no está disponible temporalmente."), 503, requestId);
      }
    }

    if (url.pathname === "/v1/account-recovery/device/complete") {
      try {
        return await handleRecoveryDeviceCompletionRoute(request, env, requestId);
      } catch {
        return jsonResponse(errorBody("SERVICE_UNAVAILABLE", "El registro del dispositivo sustituto no está disponible temporalmente."), 503, requestId);
      }
    }

    if (url.pathname === "/v1/recovery-codes/issue") {
      try {
        return await handleRecoveryCodeIssuanceRoute(request, env, requestId);
      } catch {
        return jsonResponse(errorBody("SERVICE_UNAVAILABLE", "La emisión de códigos no está disponible temporalmente."), 503, requestId);
      }
    }

    if (url.pathname.startsWith("/v1/account-recovery/")) {
      try {
        return await handleAccountRecoveryRoute(request, env, requestId);
      } catch {
        return jsonResponse(errorBody("SERVICE_UNAVAILABLE", "La recuperación no está disponible temporalmente."), 503, requestId);
      }
    }

    if (url.pathname.startsWith("/v1/devices/register/")) {
      try {
        return await handleDeviceRegistrationRoute(request, env, requestId);
      } catch {
        return jsonResponse(errorBody("SERVICE_UNAVAILABLE", "El registro del dispositivo no está disponible temporalmente."), 503, requestId);
      }
    }

    if (url.pathname.startsWith("/v1/devices/key-rotation/")) {
      try {
        return await handleDeviceKeyRotationRoute(request, env, requestId);
      } catch {
        return jsonResponse(errorBody("SERVICE_UNAVAILABLE", "La rotación de clave no está disponible temporalmente."), 503, requestId);
      }
    }

    if (url.pathname === "/v1/devices" || /^\/v1\/devices\/[0-9a-f-]{36}\/revoke$/i.test(url.pathname)) {
      try {
        return await handleDeviceManagementRoute(request, env, requestId);
      } catch {
        return jsonResponse(errorBody("SERVICE_UNAVAILABLE", "El servicio de dispositivos no está disponible temporalmente."), 503, requestId);
      }
    }


    if (url.pathname.startsWith("/v1/guest/")) {
      try {
        return await handleGuestInvitationRoute(request, env, requestId);
      } catch {
        return jsonResponse(errorBody("SERVICE_UNAVAILABLE", "El servicio de invitados no está disponible temporalmente."), 503, requestId);
      }
    }

    if (url.pathname === "/v1/membership/lease") {
      try {
        return await handleMembershipLeaseRoute(request, env, requestId);
      } catch {
        return jsonResponse(errorBody("SERVICE_UNAVAILABLE", "La autorización temporal no está disponible."), 503, requestId);
      }
    }

    if (url.pathname.startsWith("/v1/")) {
      return jsonResponse(errorBody("NOT_IMPLEMENTED", "Este endpoint aún no está habilitado."), 501, requestId);
    }

    return jsonResponse(errorBody("NOT_FOUND", "Ruta no encontrada."), 404, requestId);
  },

  async scheduled(
    _controller: { cron: string },
    env: Env,
    context: { waitUntil(promise: Promise<unknown>): void },
  ): Promise<void> {
    // No cron is configured in wrangler.jsonc yet. Even if a scheduler invokes
    // this handler, delivery requires two independent explicit staging flags.
    if (env.APP_ENV !== "staging" ||
        env.SECURITY_OUTBOX_SCHEDULED_ENABLED !== "true" ||
        env.SECURITY_DISCORD_DM_DELIVERY_ENABLED !== "true" ||
        !env.DISCORD_BOT_TOKEN ||
        !env.DB) {
      return;
    }

    const task = processSecurityEventOutbox({
      database: env.DB,
      batchSize: 10,
      provider: new DiscordDmNotificationProvider(env.DB, {
        enabled: env.SECURITY_DISCORD_DM_DELIVERY_ENABLED,
        botToken: env.DISCORD_BOT_TOKEN,
      }),
    }).then(() => undefined).catch(() => undefined);

    context.waitUntil(task);
  },
};
