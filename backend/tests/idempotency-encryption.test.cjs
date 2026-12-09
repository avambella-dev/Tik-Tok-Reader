const test = require("node:test");
const assert = require("node:assert/strict");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const {
  encryptIdempotentResponse,
  decryptIdempotentResponse,
} = require("../.test-build/security/idempotency-encryption.js");

const secret = Buffer.alloc(32, 7).toString("base64url");
const context = {
  familyId: "family-123",
  rotationRequestId: "rotation-123",
  requestDigest: "a".repeat(43),
  expiresAt: 1_800_000_120,
};

test("encrypts and decrypts a response only with the same context and key", async () => {
  const response = { accessToken: "opaque-access", refreshToken: "opaque-refresh", accessExpiresAt: 1_800_000_600 };
  const ciphertext = await encryptIdempotentResponse(response, secret, context);
  assert.match(ciphertext, /^v1\./);
  assert.equal(ciphertext.includes("opaque-access"), false);
  assert.deepEqual(await decryptIdempotentResponse(ciphertext, secret, context), response);
});

test("rejects ciphertext tampering, changed context and a different key", async () => {
  const ciphertext = await encryptIdempotentResponse({ refreshToken: "secret" }, secret, context);
  const changedLastCharacter = ciphertext.endsWith("A") ? "B" : "A";
  await assert.rejects(
    decryptIdempotentResponse(ciphertext.slice(0, -1) + changedLastCharacter, secret, context),
  );
  await assert.rejects(decryptIdempotentResponse(ciphertext, secret, { ...context, familyId: "other-family" }));
  await assert.rejects(decryptIdempotentResponse(ciphertext, Buffer.alloc(32, 8).toString("base64url"), context));
});

test("rejects weak keys and malformed ciphertext", async () => {
  await assert.rejects(encryptIdempotentResponse({ ok: true }, "short", context));
  await assert.rejects(decryptIdempotentResponse("v2.invalid.invalid", secret, context));
  await assert.rejects(encryptIdempotentResponse("x".repeat(20_000), secret, context));
});
