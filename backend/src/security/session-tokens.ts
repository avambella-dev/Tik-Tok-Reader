/**
 * Opaque first-party session token primitives and lifetime policy.
 *
 * Raw token values are returned only to the caller for one-time delivery.
 * Persist only the SHA-256 hashes. Never log these values or put them in URLs.
 */
export const ACCESS_TOKEN_TTL_SECONDS = 10 * 60;
export const REFRESH_IDLE_TTL_SECONDS = 30 * 24 * 60 * 60;
export const SESSION_ABSOLUTE_TTL_SECONDS = 90 * 24 * 60 * 60;
const TOKEN_BYTES = 32;
const BASE64URL = /^[A-Za-z0-9_-]{43}$/;

function toArrayBuffer(bytes: Uint8Array): ArrayBuffer {
  return bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength) as ArrayBuffer;
}

function base64Url(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

export interface IssuedOpaqueToken {
  /** Deliver once to the authenticated client; do not persist this value. */
  token: string;
  /** Persist this hash only. */
  tokenHash: string;
}

export interface SessionExpiry {
  accessExpiresAt: number;
  idleExpiresAt: number;
  absoluteExpiresAt: number;
}

export function calculateSessionExpiry(
  nowSeconds: number,
  absoluteExpiresAt?: number,
): SessionExpiry {
  if (!Number.isSafeInteger(nowSeconds) || nowSeconds <= 0) {
    throw new Error("Invalid server timestamp");
  }
  const maximumAbsolute = nowSeconds + SESSION_ABSOLUTE_TTL_SECONDS;
  const absolute = absoluteExpiresAt ?? maximumAbsolute;
  if (!Number.isSafeInteger(absolute) ||
      absolute <= nowSeconds ||
      absolute > maximumAbsolute) {
    throw new Error("Absolute session expiry must be within the 90-day policy");
  }
  const accessExpiresAt = Math.min(nowSeconds + ACCESS_TOKEN_TTL_SECONDS, absolute);
  const idleExpiresAt = Math.min(nowSeconds + REFRESH_IDLE_TTL_SECONDS, absolute);
  return { accessExpiresAt, idleExpiresAt, absoluteExpiresAt: absolute };
}

export async function issueOpaqueSessionToken(): Promise<IssuedOpaqueToken> {
  const bytes = crypto.getRandomValues(new Uint8Array(TOKEN_BYTES));
  const token = base64Url(bytes);
  const digest = new Uint8Array(
    await crypto.subtle.digest("SHA-256", toArrayBuffer(new TextEncoder().encode(token))),
  );
  return { token, tokenHash: base64Url(digest) };
}

export async function hashPresentedSessionToken(token: string): Promise<string> {
  if (typeof token !== "string" || !BASE64URL.test(token)) {
    throw new Error("Invalid opaque session token format");
  }
  const decoded = Uint8Array.from(
    atob(token.replace(/-/g, "+").replace(/_/g, "/") + "="),
    (character) => character.charCodeAt(0),
  );
  if (decoded.byteLength !== TOKEN_BYTES) {
    throw new Error("Invalid opaque session token length");
  }
  const digest = new Uint8Array(
    await crypto.subtle.digest("SHA-256", toArrayBuffer(new TextEncoder().encode(token))),
  );
  return base64Url(digest);
}

export function isSessionWithinLifetime(
  nowSeconds: number,
  idleExpiresAt: number,
  absoluteExpiresAt: number,
): boolean {
  return Number.isSafeInteger(nowSeconds) &&
    Number.isSafeInteger(idleExpiresAt) &&
    Number.isSafeInteger(absoluteExpiresAt) &&
    nowSeconds > 0 &&
    idleExpiresAt > nowSeconds &&
    absoluteExpiresAt > nowSeconds &&
    idleExpiresAt <= absoluteExpiresAt;
}
