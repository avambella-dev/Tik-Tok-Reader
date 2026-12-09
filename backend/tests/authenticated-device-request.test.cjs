const test = require("node:test");
const assert = require("node:assert/strict");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const { authenticateAndRateLimitDeviceRequest } = require("../.test-build/security/authenticated-device-request.js");
const { createDeviceRequestCanonicalPayload } = require("../.test-build/security/device-request-signature.js");

const now = 1_800_000_001;
const pepper = "test-only-device-rate-limit-pepper-32-bytes";
const b64 = value => Buffer.from(value).toString("base64url");

function makeDb(jwk) {
  const nonces = new Set();
  const requests = new Set();
  const buckets = new Map();
  let rateLimitWrites = 0;
  return {
    get rateLimitWrites() { return rateLimitWrites; },
    prepare(sql) {
      let v = [];
      return {
        bind(...args) { v = args; return this; },
        async run() {
          if (sql.startsWith("DELETE FROM oauth_rate_limits")) {
            for (const [k, x] of buckets) if (x.start < v[0]) buckets.delete(k);
          }
          return { success: true };
        },
        async first() {
          if (sql.includes("SELECT d.id AS device_id")) {
            return { device_id: "device-registered", public_key_jwk: JSON.stringify(jwk),
              key_thumbprint: "registered-key-thumbprint-0001" };
          }
          if (sql.includes("INSERT INTO used_nonces")) {
            const nk = v[5] + ":" + v[1], rk = v[5] + ":" + v[2];
            if (nonces.has(nk) || requests.has(rk)) return null;
            nonces.add(nk); requests.add(rk); return { id: v[0] };
          }
          if (sql.includes("SELECT d.id") && sql.includes("device_key_history")) return { id: v[0] };
          if (sql.includes("INSERT INTO oauth_rate_limits")) {
            rateLimitWrites++;
            const [key, start] = v;
            const old = buckets.get(key);
            const count = old && old.start === start ? old.count + 1 : 1;
            buckets.set(key, { start, count });
            return { request_count: count };
          }
          return null;
        },
      };
    },
  };
}

async function signed(pair, requestNumber, signaturePair = pair) {
  const input = {
    method: "POST", pathAndQuery: "/v1/sessions/refresh",
    body: new TextEncoder().encode('{"refreshToken":"opaque","idempotencyKey":"AAAAAAAAAAAAAAAAAAAAAA"}'),
    timestamp: now,
    nonce: b64(webcrypto.getRandomValues(new Uint8Array(16))),
    requestId: `6ba7b810-9dad-41d1-80b4-00c04fd4${String(requestNumber).padStart(4,"0")}`,
    deviceId: "device-registered",
  };
  const canonical = await createDeviceRequestCanonicalPayload(input);
  const sig = await crypto.subtle.sign({ name: "ECDSA", hash: "SHA-256" }, signaturePair.privateKey, new TextEncoder().encode(canonical));
  return { ...input, signature: b64(sig) };
}

test("rate limits only after signature and nonce authentication", async () => {
  const pair = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const jwk = await crypto.subtle.exportKey("jwk", pair.publicKey);
  const db = makeDb(jwk);
  const result = await authenticateAndRateLimitDeviceRequest(db, await signed(pair, 1), pepper, "session-refresh", now);
  assert.equal(result.ok, true);
  assert.equal(db.rateLimitWrites, 1);
});

test("invalid signatures never consume a device rate-limit slot", async () => {
  const registered = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const attacker = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const db = makeDb(await crypto.subtle.exportKey("jwk", registered.publicKey));
  const result = await authenticateAndRateLimitDeviceRequest(db, await signed(attacker, 2), pepper, "session-refresh", now);
  assert.deepEqual(result, { ok: false, reason: "SIGNATURE_INVALID" });
  assert.equal(db.rateLimitWrites, 0);
});

test("returns RATE_LIMITED and retry-after after ten authenticated requests", async () => {
  const pair = await crypto.subtle.generateKey({ name: "ECDSA", namedCurve: "P-256" }, true, ["sign", "verify"]);
  const db = makeDb(await crypto.subtle.exportKey("jwk", pair.publicKey));
  let last;
  for (let i = 1; i <= 11; i++) {
    last = await authenticateAndRateLimitDeviceRequest(db, await signed(pair, i), pepper, "session-refresh", now);
  }
  assert.deepEqual(last, { ok: false, reason: "RATE_LIMITED", retryAfterSeconds: 59 });
});
