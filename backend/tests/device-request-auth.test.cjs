const test = require("node:test");
const assert = require("node:assert/strict");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const {
  authenticateSignedDeviceRequest,
} = require("../.test-build/security/device-request-auth.js");
const {
  createDeviceRequestCanonicalPayload,
} = require("../.test-build/security/device-request-signature.js");

function encodeBase64Url(bytes) {
  return Buffer.from(bytes).toString("base64url");
}

function makeDb(publicJwk, active = true) {
  const nonces = new Set();
  const state = { nonces, requestIds: new Set(), keyActive: active };
  return {
    state,
    prepare(query) {
      let values = [];
      return {
        bind(...args) { values = args; return this; },
        async run() { return { success: true }; },
        async first() {
          if (query.includes("SELECT d.id AS device_id")) {
            return state.keyActive ? {
              device_id: "device-registered",
              public_key_jwk: JSON.stringify(publicJwk),
              key_thumbprint: "registered-key-thumbprint-0001",
            } : null;
          }
          if (query.includes("INSERT INTO used_nonces")) {
            const deviceId = values[5];
            const nonceKey = deviceId + ":" + values[1];
            const requestKey = deviceId + ":" + values[2];
            if (!state.keyActive || values[6] !== "registered-key-thumbprint-0001") return null;
            if (nonces.has(nonceKey) || state.requestIds.has(requestKey)) return null;
            nonces.add(nonceKey);
            state.requestIds.add(requestKey);
            return { id: values[0] };
          }
          if (query.includes("SELECT d.id") && query.includes("device_key_history")) {
            return state.keyActive && values[1] === "registered-key-thumbprint-0001"
              ? { id: "device-registered" } : null;
          }
          return null;
        },
      };
    },
  };
}

async function signedInput(keyPair, overrides = {}) {
  const base = {
    method: "POST",
    pathAndQuery: "/v1/sessions/refresh",
    body: new TextEncoder().encode('{"refreshToken":"opaque-refresh"}'),
    timestamp: 1_800_000_000,
    nonce: encodeBase64Url(webcrypto.getRandomValues(new Uint8Array(16))),
    requestId: "6ba7b810-9dad-41d1-80b4-00c04fd430c8",
    deviceId: "device-registered",
  };
  const input = { ...base, ...overrides };
  const canonical = await createDeviceRequestCanonicalPayload(input);
  const signature = await crypto.subtle.sign(
    { name: "ECDSA", hash: "SHA-256" },
    keyPair.privateKey,
    new TextEncoder().encode(canonical),
  );
  return { ...input, signature: encodeBase64Url(signature) };
}

test("verifies using the active public key stored in D1 and reserves nonce", async () => {
  const pair = await crypto.subtle.generateKey(
    { name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"],
  );
  const publicJwk = await crypto.subtle.exportKey("jwk", pair.publicKey);
  const db = makeDb(publicJwk);
  const input = await signedInput(pair);
  const result = await authenticateSignedDeviceRequest(db, input, 1_800_000_000);
  assert.equal(result.ok, true);
  assert.equal(db.state.nonces.size, 1);
});

test("rejects a signature from a key that is not registered to the device", async () => {
  const registered = await crypto.subtle.generateKey(
    { name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"],
  );
  const attacker = await crypto.subtle.generateKey(
    { name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"],
  );
  const registeredJwk = await crypto.subtle.exportKey("jwk", registered.publicKey);
  const db = makeDb(registeredJwk);
  const forged = await signedInput(attacker);
  const result = await authenticateSignedDeviceRequest(db, forged, 1_800_000_000);
  assert.deepEqual(result, { ok: false, reason: "SIGNATURE_INVALID" });
  assert.equal(db.state.nonces.size, 0);
});

test("rejects inactive devices before signature verification", async () => {
  const pair = await crypto.subtle.generateKey(
    { name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"],
  );
  const jwk = await crypto.subtle.exportKey("jwk", pair.publicKey);
  const db = makeDb(jwk, false);
  const input = await signedInput(pair);
  const result = await authenticateSignedDeviceRequest(db, input, 1_800_000_000);
  assert.deepEqual(result, { ok: false, reason: "DEVICE_INACTIVE" });
});

test("rejects replayed nonce and request ID", async () => {
  const pair = await crypto.subtle.generateKey(
    { name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"],
  );
  const jwk = await crypto.subtle.exportKey("jwk", pair.publicKey);
  const db = makeDb(jwk);
  const input = await signedInput(pair);
  const first = await authenticateSignedDeviceRequest(db, input, 1_800_000_000);
  const second = await authenticateSignedDeviceRequest(db, input, 1_800_000_000);
  assert.equal(first.ok, true);
  assert.deepEqual(second, { ok: false, reason: "NONCE_REPLAY" });
  assert.equal(db.state.nonces.size, 1);
});


test("fails closed if the registered key is revoked between signature verification and nonce reservation", async () => {
  const pair = await crypto.subtle.generateKey(
    { name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"],
  );
  const jwk = await crypto.subtle.exportKey("jwk", pair.publicKey);
  const db = makeDb(jwk);
  const input = await signedInput(pair);
  const originalPrepare = db.prepare.bind(db);
  db.prepare = (query) => {
    const statement = originalPrepare(query);
    if (query.includes("INSERT INTO used_nonces")) {
      const originalFirst = statement.first.bind(statement);
      statement.first = async () => {
        db.state.keyActive = false;
        return originalFirst();
      };
    }
    return statement;
  };
  const result = await authenticateSignedDeviceRequest(db, input, 1_800_000_000);
  assert.deepEqual(result, { ok: false, reason: "DEVICE_INACTIVE" });
  assert.equal(db.state.nonces.size, 0);
});
