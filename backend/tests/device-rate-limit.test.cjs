const test = require("node:test");
const assert = require("node:assert/strict");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const { consumeDeviceRateLimit } = require("../.test-build/security/device-rate-limit.js");

function mockDb() {
  const buckets = new Map();
  return {
    buckets,
    prepare(sql) {
      let values = [];
      return {
        bind(...args) { values = args; return this; },
        async run() {
          if (sql.startsWith("DELETE FROM oauth_rate_limits")) {
            for (const [key, value] of buckets) if (value.windowStart < values[0]) buckets.delete(key);
          }
          return { success: true };
        },
        async first() {
          if (!sql.includes("INSERT INTO oauth_rate_limits")) return null;
          const [key, windowStart] = values;
          const current = buckets.get(key);
          const count = current && current.windowStart === windowStart ? current.count + 1 : 1;
          buckets.set(key, { windowStart, count });
          return { request_count: count };
        },
      };
    },
  };
}

const pepper = "test-only-device-rate-limit-pepper-32-bytes";

test("allows ten refreshes per device and blocks the eleventh with Retry-After", async () => {
  const db = mockDb();
  for (let i = 0; i < 10; i++) {
    const result = await consumeDeviceRateLimit(db, "device_1", pepper, "session-refresh", 1_800_000_001);
    assert.equal(result.allowed, true);
  }
  const blocked = await consumeDeviceRateLimit(db, "device_1", pepper, "session-refresh", 1_800_000_002);
  assert.deepEqual(blocked, { allowed: false, retryAfterSeconds: 58, resetAt: 1_800_000_060 });
});

test("isolates devices and resets the fixed window", async () => {
  const db = mockDb();
  for (let i = 0; i < 10; i++) await consumeDeviceRateLimit(db, "device_1", pepper, "session-refresh", 1_800_000_001);
  assert.equal((await consumeDeviceRateLimit(db, "device_2", pepper, "session-refresh", 1_800_000_001)).allowed, true);
  assert.deepEqual(
    await consumeDeviceRateLimit(db, "device_1", pepper, "session-refresh", 1_800_000_060),
    { allowed: true, remaining: 9, resetAt: 1_800_000_120 },
  );
});

test("rejects invalid input and fails closed on D1 errors", async () => {
  await assert.rejects(consumeDeviceRateLimit(mockDb(), "device_1", "short"), /Invalid device rate-limit input/);
  const broken = { prepare() { return { bind() { return { run: async () => { throw new Error("D1 unavailable"); } }; } }; } };
  await assert.rejects(consumeDeviceRateLimit(broken, "device_1", pepper), /D1 unavailable/);
});

test("membership lease is limited to six requests per device per minute", async () => {
  const db = mockDb();
  for (let i = 0; i < 6; i++) {
    const result = await consumeDeviceRateLimit(db, "device_lease", pepper, "membership-lease", 1_800_000_001);
    assert.equal(result.allowed, true);
  }
  const blocked = await consumeDeviceRateLimit(db, "device_lease", pepper, "membership-lease", 1_800_000_002);
  assert.deepEqual(blocked, { allowed: false, retryAfterSeconds: 58, resetAt: 1_800_000_060 });
});
