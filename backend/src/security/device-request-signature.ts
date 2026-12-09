/**
 * Canonical device-request signature verification.
 *
 * This module verifies cryptographic authenticity and freshness only. The
 * caller MUST atomically reserve (deviceId, nonce) in D1 before executing the
 * protected operation. A valid signature is not proof that a nonce is unused.
 *
 * Signature wire format: base64url(IEEE-P1363 r || s), exactly 64 bytes for
 * ECDSA P-256. Android clients must normalize provider DER signatures to this
 * representation before sending them.
 */

export const DEVICE_REQUEST_CLOCK_SKEW_SECONDS = 120;
export const DEVICE_REQUEST_NONCE_TTL_SECONDS = 5 * 60;
const BASE64URL_PATTERN = /^[A-Za-z0-9_-]+$/;
const DEVICE_ID_PATTERN = /^[A-Za-z0-9_-]{1,128}$/;
const REQUEST_ID_PATTERN =
  /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;

export interface SignedDeviceRequest {
  method: string;
  pathAndQuery: string;
  body: Uint8Array;
  timestamp: number;
  nonce: string;
  requestId: string;
  deviceId: string;
  signature: string;
  publicKeyJwk: JsonWebKey;
}

export interface VerifiedDeviceRequest {
  deviceId: string;
  requestId: string;
  nonce: string;
  timestamp: number;
  bodyDigest: string;
  canonicalPayload: string;
}

export type DeviceRequestVerificationResult =
  | { ok: true; value: VerifiedDeviceRequest }
  | {
      ok: false;
      reason:
        | "INVALID_METHOD"
        | "INVALID_PATH"
        | "INVALID_BODY"
        | "INVALID_TIMESTAMP"
        | "TIMESTAMP_OUT_OF_RANGE"
        | "INVALID_NONCE"
        | "INVALID_REQUEST_ID"
        | "INVALID_DEVICE_ID"
        | "INVALID_SIGNATURE_ENCODING"
        | "INVALID_PUBLIC_KEY"
        | "SIGNATURE_INVALID";
    };

function toArrayBuffer(bytes: Uint8Array): ArrayBuffer {
  return bytes.buffer.slice(
    bytes.byteOffset,
    bytes.byteOffset + bytes.byteLength,
  ) as ArrayBuffer;
}

function encodeBase64Url(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary)
    .replace(/\+/g, "-")
    .replace(/\//g, "_")
    .replace(/=+$/g, "");
}

function decodeBase64Url(value: string): Uint8Array | null {
  if (!BASE64URL_PATTERN.test(value) || value.length % 4 === 1) return null;
  try {
    const normalized = value.replace(/-/g, "+").replace(/_/g, "/");
    const binary = atob(
      normalized + "=".repeat((4 - (normalized.length % 4)) % 4),
    );
    const bytes = Uint8Array.from(binary, (character) =>
      character.charCodeAt(0),
    );
    return encodeBase64Url(bytes) === value ? bytes : null;
  } catch {
    return null;
  }
}

export async function sha256Base64Url(bytes: Uint8Array): Promise<string> {
  const digest = new Uint8Array(
    await crypto.subtle.digest("SHA-256", toArrayBuffer(bytes)),
  );
  return encodeBase64Url(digest);
}

/**
 * Canonical signed message, UTF-8 encoded:
 * METHOD\nPATH_AND_QUERY\nBASE64URL(SHA256(BODY))\nTIMESTAMP\nNONCE\nREQUEST_ID\nDEVICE_ID
 *
 * The HTTP adapter must pass the exact origin-form path and query received by
 * the Worker. Do not decode/re-encode query parameters before verification.
 */
export async function createDeviceRequestCanonicalPayload(
  request: Pick<
    SignedDeviceRequest,
    | "method"
    | "pathAndQuery"
    | "body"
    | "timestamp"
    | "nonce"
    | "requestId"
    | "deviceId"
  >,
): Promise<string> {
  const bodyDigest = await sha256Base64Url(request.body);
  return [
    request.method,
    request.pathAndQuery,
    bodyDigest,
    String(request.timestamp),
    request.nonce,
    request.requestId,
    request.deviceId,
  ].join("\n");
}

function isValidPublicJwk(jwk: JsonWebKey): boolean {
  return jwk.kty === "EC" &&
    jwk.crv === "P-256" &&
    typeof jwk.x === "string" &&
    /^[A-Za-z0-9_-]{43}$/.test(jwk.x) &&
    typeof jwk.y === "string" &&
    /^[A-Za-z0-9_-]{43}$/.test(jwk.y) &&
    !("d" in jwk);
}

export async function verifyDeviceRequestSignature(
  request: SignedDeviceRequest,
  nowSeconds = Math.floor(Date.now() / 1000),
): Promise<DeviceRequestVerificationResult> {
  if (
    typeof request.method !== "string" ||
    !/^[A-Z]{3,10}$/.test(request.method)
  ) return { ok: false, reason: "INVALID_METHOD" };

  if (
    typeof request.pathAndQuery !== "string" ||
    !request.pathAndQuery.startsWith("/") ||
    request.pathAndQuery.startsWith("//") ||
    request.pathAndQuery.includes("#") ||
    /[\r\n]/.test(request.pathAndQuery) ||
    request.pathAndQuery.length > 4096
  ) return { ok: false, reason: "INVALID_PATH" };

  if (!(request.body instanceof Uint8Array) || request.body.byteLength > 1_048_576) {
    return { ok: false, reason: "INVALID_BODY" };
  }

  if (!Number.isSafeInteger(request.timestamp) ||
      !Number.isSafeInteger(nowSeconds) ||
      request.timestamp <= 0) {
    return { ok: false, reason: "INVALID_TIMESTAMP" };
  }
  if (Math.abs(nowSeconds - request.timestamp) >
      DEVICE_REQUEST_CLOCK_SKEW_SECONDS) {
    return { ok: false, reason: "TIMESTAMP_OUT_OF_RANGE" };
  }

  if (!BASE64URL_PATTERN.test(request.nonce) ||
      request.nonce.length < 22 ||
      request.nonce.length > 128 ||
      !decodeBase64Url(request.nonce) ||
      (decodeBase64Url(request.nonce)?.byteLength ?? 0) < 16) {
    return { ok: false, reason: "INVALID_NONCE" };
  }

  if (!REQUEST_ID_PATTERN.test(request.requestId)) {
    return { ok: false, reason: "INVALID_REQUEST_ID" };
  }
  if (!DEVICE_ID_PATTERN.test(request.deviceId)) {
    return { ok: false, reason: "INVALID_DEVICE_ID" };
  }

  if (!decodeBase64Url(request.signature)) {
    return { ok: false, reason: "INVALID_SIGNATURE_ENCODING" };
  }
  const signatureBytes = decodeBase64Url(request.signature);
  if (!signatureBytes || signatureBytes.byteLength !== 64) {
    return { ok: false, reason: "INVALID_SIGNATURE_ENCODING" };
  }
  if (!isValidPublicJwk(request.publicKeyJwk)) {
    return { ok: false, reason: "INVALID_PUBLIC_KEY" };
  }

  try {
    const publicKey = await crypto.subtle.importKey(
      "jwk",
      request.publicKeyJwk,
      { name: "ECDSA", namedCurve: "P-256" },
      false,
      ["verify"],
    );
    const canonicalPayload = await createDeviceRequestCanonicalPayload(request);
    const valid = await crypto.subtle.verify(
      { name: "ECDSA", hash: "SHA-256" },
      publicKey,
      toArrayBuffer(signatureBytes),
      toArrayBuffer(new TextEncoder().encode(canonicalPayload)),
    );
    if (!valid) return { ok: false, reason: "SIGNATURE_INVALID" };

    return {
      ok: true,
      value: {
        deviceId: request.deviceId,
        requestId: request.requestId,
        nonce: request.nonce,
        timestamp: request.timestamp,
        bodyDigest: await sha256Base64Url(request.body),
        canonicalPayload,
      },
    };
  } catch {
    return { ok: false, reason: "INVALID_PUBLIC_KEY" };
  }
}
