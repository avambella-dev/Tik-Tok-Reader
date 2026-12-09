const test = require("node:test");
const assert = require("node:assert/strict");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const { reserveDeviceRequestNonce } = require("../.test-build/security/nonce-store.js");

function mockDatabase() {
  const seenNonces = new Set();
  const seenRequests = new Set();
  let cleanupCalls = 0;
  return {
    get cleanupCalls() { return cleanupCalls; },
    prepare(sql) {
      return {
        bind(...values) {
          return {
            async run() {
              if (sql.startsWith("DELETE FROM used_nonces")) { cleanupCalls++; return { success: true }; }
              return { success: true };
            },
            async first() {
              if (sql.includes("INSERT INTO used_nonces")) {
                const [id, nonceHash, requestId, createdAt, expiresAt, deviceId, thumbprint] = values;
                if (thumbprint !== "registered-key-thumbprint-0001") return null;
                const nonceKey = deviceId + ":" + nonceHash;
                const requestKey = deviceId + ":" + requestId;
                if (seenNonces.has(nonceKey) || seenRequests.has(requestKey)) return null;
                seenNonces.add(nonceKey);
                seenRequests.add(requestKey);
                return { id };
              }
              if (sql.includes("SELECT d.id") && sql.includes("device_key_history")) {
                return values[1] === "registered-key-thumbprint-0001"
                  ? { id: values[0] } : null;
              }
              return null;
            },
          };
        },
      };
    },
  };
}

const KEY_THUMBPRINT = "registered-key-thumbprint-0001";

const verified = {
  deviceId: "device_1",
  requestId: "123e4567-e89b-42d3-a456-426614174000",
  nonce: "AAECAwQFBgcICQoLDA0ODw",
  timestamp: 1_800_000_000,
  bodyDigest: "digest",
  canonicalPayload: "canonical",
};

test("reserves a nonce once with a five-minute expiry", async () => {
  const database = mockDatabase();
  const result = await reserveDeviceRequestNonce(database, verified, KEY_THUMBPRINT, 1_800_000_000);
  assert.deepEqual(result, { reserved: true, expiresAt: 1_800_000_300 });
  assert.equal(database.cleanupCalls, 1);
});

test("rejects replay of the same device nonce", async () => {
  const database = mockDatabase();
  const first = await reserveDeviceRequestNonce(database, verified, KEY_THUMBPRINT, 1_800_000_000);
  const second = await reserveDeviceRequestNonce(database, {
    ...verified,
    requestId: "123e4567-e89b-42d3-a456-426614174001",
  }, KEY_THUMBPRINT, 1_800_000_001);
  assert.equal(first.reserved, true);
  assert.deepEqual(second, { reserved: false, reason: "REPLAY" });
});

test("rejects reuse of a request ID with a different nonce", async () => {
  const database = mockDatabase();
  await reserveDeviceRequestNonce(database, verified, KEY_THUMBPRINT, 1_800_000_000);
  const second = await reserveDeviceRequestNonce(database, {
    ...verified,
    nonce: "AQECAwQFBgcICQoLDA0ODw",
  }, KEY_THUMBPRINT, 1_800_000_001);
  assert.deepEqual(second, { reserved: false, reason: "REPLAY" });
});

test("propagates D1 errors so callers fail closed", async () => {
  const database = {
    prepare() {
      return { bind() { return { async run() { throw new Error("D1 unavailable"); }, async first() { throw new Error("D1 unavailable"); } }; } };
    },
  };
  await assert.rejects(
    reserveDeviceRequestNonce(database, verified, KEY_THUMBPRINT, 1_800_000_000),
    /D1 unavailable/,
  );
});
