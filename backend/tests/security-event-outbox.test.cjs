const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { DatabaseSync } = require("node:sqlite");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const {
  processSecurityEventOutbox,
  SecurityNotificationDeliveryError,
} = require("../.test-build/security/security-event-outbox.js");

function createDatabase() {
  const sqlite = new DatabaseSync(":memory:");
  sqlite.exec("PRAGMA foreign_keys = ON");
  const migrations = path.join(__dirname, "..", "migrations");
  for (const name of fs.readdirSync(migrations)
    .filter(name => /^\d+_.*\.sql$/.test(name)).sort()) {
    sqlite.exec(fs.readFileSync(path.join(migrations, name), "utf8"));
  }
  const database = {
    prepare(sql) {
      let values = [];
      return {
        bind(...args) { values = args; return this; },
        async first() { return sqlite.prepare(sql).get(...values) ?? null; },
        async all() { return { results: sqlite.prepare(sql).all(...values) }; },
        async run() {
          const result = sqlite.prepare(sql).run(...values);
          return { success: true, meta: { changes: Number(result.changes) } };
        },
      };
    },
  };
  return { sqlite, database };
}

function seed(sqlite, id, createdAt = 100) {
  sqlite.prepare(
    `INSERT INTO security_event_outbox
      (id, event_type, aggregate_id, payload_digest, created_at, published_at, attempts)
     VALUES (?, 'ACCOUNT_RECOVERY_STARTED', 'recovery-opaque-id', 'digest-only', ?, NULL, 0)`,
  ).run(id, createdAt);
}

test("outbox claims and confirms delivery using stable provider idempotency key", async () => {
  const { sqlite, database } = createDatabase();
  seed(sqlite, "outbox-success");
  const calls = [];
  const result = await processSecurityEventOutbox({
    database, nowSeconds: 200, random: () => 0.5,
    provider: { async deliver(event, key) {
      calls.push({ event, key });
      return { providerReference: "discord-message:123" };
    } },
  });
  assert.deepEqual(result, { claimed: 1, delivered: 1, retried: 0, deadLettered: 0 });
  assert.equal(calls.length, 1);
  assert.equal(calls[0].key, "outbox-success");
  assert.equal(calls[0].event.payloadDigest, "digest-only");
  const row = sqlite.prepare("SELECT * FROM security_event_outbox WHERE id = ?").get("outbox-success");
  assert.equal(row.delivery_status, "DELIVERED");
  assert.equal(row.attempts, 1);
  assert.equal(row.delivered_at, 200);
  assert.equal(row.published_at, 200);
  assert.equal(row.provider_reference, "discord-message:123");
  assert.equal(row.lock_token, null);
});

test("transient provider failure schedules bounded exponential retry without leaking error text", async () => {
  const { sqlite, database } = createDatabase();
  seed(sqlite, "outbox-retry");
  const result = await processSecurityEventOutbox({
    database, nowSeconds: 200, random: () => 0,
    provider: { async deliver() {
      throw new SecurityNotificationDeliveryError("PROVIDER_RATE_LIMITED", true);
    } },
  });
  assert.deepEqual(result, { claimed: 1, delivered: 0, retried: 1, deadLettered: 0 });
  const row = sqlite.prepare("SELECT * FROM security_event_outbox WHERE id = ?").get("outbox-retry");
  assert.equal(row.delivery_status, "PENDING");
  assert.equal(row.next_attempt_at, 222);
  assert.equal(row.last_error_code, "PROVIDER_RATE_LIMITED");
  assert.equal(row.lock_token, null);
  assert.equal(row.locked_until, null);
  assert.equal(row.published_at, null);
});

test("expired processing lease is reclaimed after a worker crash", async () => {
  const { sqlite, database } = createDatabase();
  seed(sqlite, "outbox-crash");
  sqlite.prepare(
    `UPDATE security_event_outbox SET delivery_status = 'PROCESSING',
       lock_token = 'abandoned-worker', locked_until = 150, attempts = 1
     WHERE id = 'outbox-crash'`,
  ).run();
  let idempotencyKey = "";
  const result = await processSecurityEventOutbox({
    database, nowSeconds: 151,
    provider: { async deliver(_event, key) { idempotencyKey = key; return {}; } },
  });
  assert.equal(result.delivered, 1);
  assert.equal(idempotencyKey, "outbox-crash");
  const row = sqlite.prepare("SELECT * FROM security_event_outbox WHERE id = ?").get("outbox-crash");
  assert.equal(row.attempts, 2);
  assert.equal(row.delivery_status, "DELIVERED");
});

test("permanent provider rejection goes directly to terminal dead letter", async () => {
  const { sqlite, database } = createDatabase();
  seed(sqlite, "outbox-rejected");
  const result = await processSecurityEventOutbox({
    database, nowSeconds: 200,
    provider: { async deliver() {
      throw new SecurityNotificationDeliveryError("PROVIDER_REJECTED", false);
    } },
  });
  assert.equal(result.deadLettered, 1);
  const row = sqlite.prepare("SELECT * FROM security_event_outbox WHERE id = ?").get("outbox-rejected");
  assert.equal(row.delivery_status, "DEAD_LETTER");
  assert.equal(row.last_error_code, "PROVIDER_REJECTED");
  assert.equal(row.lock_token, null);
  assert.equal(row.locked_until, null);
});

test("concurrent workers cannot claim the same live lease", async () => {
  const { sqlite, database } = createDatabase();
  seed(sqlite, "outbox-concurrent");
  let release;
  const gate = new Promise(resolve => { release = resolve; });
  let providerCalls = 0;
  const first = processSecurityEventOutbox({
    database, nowSeconds: 200,
    provider: { async deliver() { providerCalls += 1; await gate; return {}; } },
  });
  // The first worker claims synchronously before it awaits the provider.
  await Promise.resolve();
  const second = await processSecurityEventOutbox({
    database, nowSeconds: 200,
    provider: { async deliver() { providerCalls += 1; return {}; } },
  });
  assert.equal(second.claimed, 0);
  release();
  const firstResult = await first;
  assert.equal(firstResult.delivered, 1);
  assert.equal(providerCalls, 1);
});

test("outbox payload identity cannot be mutated and terminal rows cannot reopen", () => {
  const { sqlite } = createDatabase();
  seed(sqlite, "outbox-immutable");
  assert.throws(() => sqlite.prepare(
    "UPDATE security_event_outbox SET payload_digest = 'changed' WHERE id = 'outbox-immutable'",
  ).run(), /security_outbox_payload_immutable/);
  sqlite.prepare(
    `UPDATE security_event_outbox SET delivery_status = 'PROCESSING',
       lock_token = 'worker', locked_until = 300, attempts = 1
     WHERE id = 'outbox-immutable'`,
  ).run();
  sqlite.prepare(
    `UPDATE security_event_outbox SET delivery_status = 'DELIVERED',
       lock_token = NULL, locked_until = NULL, delivered_at = 250, published_at = 250
     WHERE id = 'outbox-immutable'`,
  ).run();
  assert.throws(() => sqlite.prepare(
    "UPDATE security_event_outbox SET delivery_status = 'PENDING' WHERE id = 'outbox-immutable'",
  ).run(), /security_outbox_terminal_state/);
});

test("provider Retry-After overrides exponential backoff within the six-hour cap", async () => {
  const { sqlite, database } = createDatabase();
  seed(sqlite, "outbox-retry-after");
  const result = await processSecurityEventOutbox({
    database, nowSeconds: 200, random: () => 0.5,
    provider: { async deliver() {
      throw new SecurityNotificationDeliveryError("PROVIDER_RATE_LIMITED", true, 47);
    } },
  });
  assert.equal(result.retried, 1);
  const row = sqlite.prepare("SELECT * FROM security_event_outbox WHERE id = ?")
    .get("outbox-retry-after");
  assert.equal(row.next_attempt_at, 247);
  assert.equal(row.last_error_code, "PROVIDER_RATE_LIMITED");
});
