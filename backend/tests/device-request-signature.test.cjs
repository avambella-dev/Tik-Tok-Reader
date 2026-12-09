const test = require("node:test");
const assert = require("node:assert/strict");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const {
  createDeviceRequestCanonicalPayload,
  verifyDeviceRequestSignature,
} = require("../.test-build/security/device-request-signature.js");

const encoder = new TextEncoder();
const toBase64Url = (bytes) =>
  Buffer.from(bytes).toString("base64url");

async function signedRequest(overrides = {}) {
  const pair = await crypto.subtle.generateKey(
    { name: "ECDSA", namedCurve: "P-256" },
    true,
    ["sign", "verify"],
  );
  const publicKeyJwk = await crypto.subtle.exportKey("jwk", pair.publicKey);
  const base = {
    method: "POST",
    pathAndQuery: "/v1/device/action?mode=1",
    body: encoder.encode('{"action":"test"}'),
    timestamp: 1_800_000_000,
    nonce: toBase64Url(crypto.getRandomValues(new Uint8Array(16))),
    requestId: "123e4567-e89b-42d3-a456-426614174000",
    deviceId: "device_test_01",
    publicKeyJwk,
  };
  const unsigned = { ...base, ...overrides };
  const payload = await createDeviceRequestCanonicalPayload(unsigned);
  const signature = await crypto.subtle.sign(
    { name: "ECDSA", hash: "SHA-256" },
    pair.privateKey,
    encoder.encode(payload),
  );
  return { ...unsigned, signature: toBase64Url(signature) };
}

test("accepts a valid P-256 signed request within clock skew", async () => {
  const request = await signedRequest();
  const result = await verifyDeviceRequestSignature(request, 1_800_000_060);
  assert.equal(result.ok, true);
  if (result.ok) {
    assert.equal(result.value.deviceId, request.deviceId);
    assert.equal(result.value.requestId, request.requestId);
    assert.equal(result.value.bodyDigest.length, 43);
  }
});

test("rejects a body changed after signing", async () => {
  const request = await signedRequest();
  request.body = encoder.encode('{"action":"admin"}');
  const result = await verifyDeviceRequestSignature(request, 1_800_000_060);
  assert.deepEqual(result, { ok: false, reason: "SIGNATURE_INVALID" });
});

test("rejects a path changed after signing", async () => {
  const request = await signedRequest();
  request.pathAndQuery = "/v1/device/other?mode=1";
  const result = await verifyDeviceRequestSignature(request, 1_800_000_060);
  assert.deepEqual(result, { ok: false, reason: "SIGNATURE_INVALID" });
});

test("rejects timestamps outside the approved two-minute window", async () => {
  const request = await signedRequest();
  const result = await verifyDeviceRequestSignature(request, 1_800_000_121);
  assert.deepEqual(result, { ok: false, reason: "TIMESTAMP_OUT_OF_RANGE" });
});

test("rejects nonce values with less than 128 bits of entropy", async () => {
  const request = await signedRequest({ nonce: "YWJjZGVmZ2hpamts" });
  const result = await verifyDeviceRequestSignature(request, 1_800_000_060);
  assert.deepEqual(result, { ok: false, reason: "INVALID_NONCE" });
});

test("rejects malformed and private JWK material", async () => {
  const request = await signedRequest();
  request.publicKeyJwk = { ...request.publicKeyJwk, d: "private-material" };
  const result = await verifyDeviceRequestSignature(request, 1_800_000_060);
  assert.deepEqual(result, { ok: false, reason: "INVALID_PUBLIC_KEY" });
});

test("rejects malformed P1363 signature encoding", async () => {
  const request = await signedRequest();
  request.signature = "abc";
  const result = await verifyDeviceRequestSignature(request, 1_800_000_060);
  assert.deepEqual(result, { ok: false, reason: "INVALID_SIGNATURE_ENCODING" });
});
