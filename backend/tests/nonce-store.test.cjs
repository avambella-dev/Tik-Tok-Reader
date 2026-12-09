const test = require("node:test");
const assert = require("node:assert/strict");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const { reserveDeviceRequestNonce } = require("../.test-build/security/nonce-store.js");

function mockDatabase() {
  const seenNonces = new Set();
  const seenRequests = new Set();
  return {
    prepare(sql) {
      assert.match(sql, /INSERT INTO used_nonces/);
      assert.match(sql, /ON CONFLICT DO NOTHING/);
      return {
        bind(id, deviceId, nonceHash, requestId, createdAt, expiresAt) {
          return {
            async first() {
              const nonceKey = deviceId + ":" + nonceHash;
              const requestKey = deviceId + ":" + requestId;
              if (seenNonces.has(nonceKey) || seenRequests.has(requestKey)) return null;
              seenNonces.add(nonceKey);
              seenRequests.add(requestKey);
              return { id };
            },
          };
        },
      };
    },
  };
}

const verified = {
  deviceId: "device_1",
  requestId: "123e4567-e89b-42d3-a456-426614174000",
  nonce: "AAECAwQFBgcICQoLDA0ODw",
  timestamp: 1_800_000_000,
  bodyDigest: "digest",
  canonicalPayload: "canonical",
};

test("reserves a nonce once with a five-minute expiry", async () => {
  const result = await reserveDeviceRequestNonce(mockDatabase(), verified, 1_800_000_000);
  assert.deepEqual(result, { reserved: true, expiresAt: 1_800_000_300 });
});

test("rejects replay of the same device nonce", async () => {
  const database = mockDatabase();
  const first = await reserveDeviceRequestNonce(database, verified, 1_800_000_000);
  const second = await reserveDeviceRequestNonce(database, {
    ...verified,
    requestId: "123e4567-e89b-42d3-a456-426614174001",
  }, 1_800_000_001);
  assert.equal(first.reserved, true);
  assert.deepEqual(second, { reserved: false, reason: "REPLAY" });
});

test("rejects reuse of a request ID with a different nonce", async () => {
  const database = mockDatabase();
  await reserveDeviceRequestNonce(database, verified, 1_800_000_000);
  const second = await reserveDeviceRequestNonce(database, {
    ...verified,
    nonce: "AQECAwQFBgcICQoLDA0ODw",
  }, 1_800_000_001);
  assert.deepEqual(second, { reserved: false, reason: "REPLAY" });
});

test("propagates D1 errors so callers fail closed", async () => {
  const database = {
    prepare() {
      return { bind() { return { async first() { throw new Error("D1 unavailable"); } }; } };
    },
  };
  await assert.rejects(
    reserveDeviceRequestNonce(database, verified, 1_800_000_000),
    /D1 unavailable/,
  );
});
