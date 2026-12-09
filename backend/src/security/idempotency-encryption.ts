/**
 * Short-lived encrypted responses for security-sensitive idempotent operations
 * such as session refresh rotation and initial device registration.
 *
 * The database stores only AES-256-GCM ciphertext. The independent key must
 * be a 32-byte Base64URL secret supplied through Worker Secrets; never reuse
 * Discord OAuth or Lease signing material.
 */
const KEY_PATTERN = /^[A-Za-z0-9_-]{43}$/;
const MAX_PLAINTEXT_BYTES = 16_384;

export interface IdempotentResponseContext {
  familyId: string;
  rotationRequestId: string;
  requestDigest: string;
  expiresAt: number;
}

function decodeBase64Url(value: string): Uint8Array {
  if (!/^[A-Za-z0-9_-]+$/.test(value)) throw new Error("Invalid Base64URL value");
  const normalized = value.replace(/-/g, "+").replace(/_/g, "/");
  const binary = atob(normalized + "=".repeat((4 - (normalized.length % 4)) % 4));
  const bytes = Uint8Array.from(binary, (character) => character.charCodeAt(0));
  if (encodeBase64Url(bytes) !== value) {
    throw new Error("Non-canonical Base64URL value");
  }
  return bytes;
}

function encodeBase64Url(bytes: Uint8Array): string {
  let binary = "";
  for (const byte of bytes) binary += String.fromCharCode(byte);
  return btoa(binary).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/g, "");
}

function toArrayBuffer(bytes: Uint8Array): ArrayBuffer {
  return bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength) as ArrayBuffer;
}

function validateContext(context: IdempotentResponseContext): void {
  for (const [label, value] of [
    ["family id", context.familyId],
    ["rotation request id", context.rotationRequestId],
    ["request digest", context.requestDigest],
  ] as const) {
    if (typeof value !== "string" || value.length < 1 || value.length > 128) {
      throw new Error(`Invalid ${label}`);
    }
  }
  if (!Number.isSafeInteger(context.expiresAt) || context.expiresAt <= 0) {
    throw new Error("Invalid idempotency expiry");
  }
}

async function importResponseKey(secret: string, usage: KeyUsage[]): Promise<CryptoKey> {
  if (typeof secret !== "string" || !KEY_PATTERN.test(secret)) {
    throw new Error("SESSION_IDEMPOTENCY_ENCRYPTION_KEY must be a 32-byte Base64URL secret");
  }
  const raw = decodeBase64Url(secret);
  if (raw.byteLength !== 32) throw new Error("Invalid idempotency encryption key length");
  return crypto.subtle.importKey("raw", toArrayBuffer(raw), { name: "AES-GCM" }, false, usage);
}

function additionalData(context: IdempotentResponseContext): Uint8Array {
  return new TextEncoder().encode(JSON.stringify([
    "TikTokReader idempotent response v1",
    context.familyId,
    context.rotationRequestId,
    context.requestDigest,
    context.expiresAt,
  ]));
}

export async function encryptIdempotentResponse(
  value: unknown,
  secret: string,
  context: IdempotentResponseContext,
): Promise<string> {
  validateContext(context);
  const plaintext = new TextEncoder().encode(JSON.stringify(value));
  if (plaintext.byteLength < 1 || plaintext.byteLength > MAX_PLAINTEXT_BYTES) {
    throw new Error("Idempotent response size is invalid");
  }
  const key = await importResponseKey(secret, ["encrypt"]);
  const iv = crypto.getRandomValues(new Uint8Array(12));
  const ciphertext = new Uint8Array(await crypto.subtle.encrypt(
    { name: "AES-GCM", iv: toArrayBuffer(iv), additionalData: toArrayBuffer(additionalData(context)), tagLength: 128 },
    key,
    toArrayBuffer(plaintext),
  ));
  return `v1.${encodeBase64Url(iv)}.${encodeBase64Url(ciphertext)}`;
}

export async function decryptIdempotentResponse<T>(
  ciphertext: string,
  secret: string,
  context: IdempotentResponseContext,
): Promise<T> {
  validateContext(context);
  if (typeof ciphertext !== "string" || ciphertext.length > 24_000) {
    throw new Error("Invalid idempotent response ciphertext");
  }
  const parts = ciphertext.split(".");
  if (parts.length !== 3 || parts[0] !== "v1") {
    throw new Error("Unsupported idempotent response ciphertext");
  }
  const iv = decodeBase64Url(parts[1]);
  const encrypted = decodeBase64Url(parts[2]);
  if (iv.byteLength !== 12 || encrypted.byteLength < 17 ||
      encrypted.byteLength > MAX_PLAINTEXT_BYTES + 16) {
    throw new Error("Invalid idempotent response ciphertext size");
  }
  const key = await importResponseKey(secret, ["decrypt"]);
  const plaintext = await crypto.subtle.decrypt(
    { name: "AES-GCM", iv: toArrayBuffer(iv), additionalData: toArrayBuffer(additionalData(context)), tagLength: 128 },
    key,
    toArrayBuffer(encrypted),
  );
  return JSON.parse(new TextDecoder("utf-8", { fatal: true }).decode(plaintext)) as T;
}
