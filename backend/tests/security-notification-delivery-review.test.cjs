const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { DatabaseSync } = require("node:sqlite");

const {
  listSecurityDeliveryReview,
  SecurityDeliveryReviewAccessError,
} = require("../.test-build/security/security-notification-delivery-review.js");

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
      };
    },
  };
  return { sqlite, database };
}

function seedAccount(sqlite, id, role, revokedAt = null) {
  sqlite.prepare(
    "INSERT INTO accounts (id,ttr_id,public_alias,created_at,updated_at) VALUES (?, ?, ?, 1, 1)",
  ).run(id, "TTR-"+id, "Admin");
  sqlite.prepare(
    "INSERT INTO admin_role_assignments (id,account_id,role,assigned_at,revoked_at,reason_code) VALUES (?, ?, ?, 1, ?, 'TEST')",
  ).run("role-"+id, id, role, revokedAt);
}

function seedOutbox(sqlite, id, status, createdAt) {
  sqlite.prepare(
    "INSERT INTO security_event_outbox (id,event_type,aggregate_id,payload_digest,created_at,published_at,attempts) VALUES (?, 'ACCOUNT_RECOVERY_STARTED', 'opaque', 'digest', ?, NULL, 3)",
  ).run(id, createdAt);
  if (status === "PROCESSING") {
    sqlite.prepare(
      "UPDATE security_event_outbox SET delivery_status=?, lock_token='review-worker', locked_until=300 WHERE id=?",
    ).run(status, id);
  } else if (status !== "PENDING") {
    sqlite.prepare(
      "UPDATE security_event_outbox SET delivery_status=?, last_error_code='PROVIDER_REJECTED' WHERE id=?",
    ).run(status, id);
  }
}

test("only active OWNER and SECURITY_ADMIN can read unresolved delivery metadata", async () => {
  const { sqlite, database } = createDatabase();
  seedAccount(sqlite, "owner-1", "OWNER");
  seedAccount(sqlite, "security-1", "SECURITY_ADMIN");
  seedAccount(sqlite, "support-1", "SUPPORT");
  seedAccount(sqlite, "revoked-1", "SECURITY_ADMIN", 10);

  for (const actor of ["missing", "support-1", "revoked-1", ""]) {
    await assert.rejects(
      listSecurityDeliveryReview(database, actor),
      error => error instanceof SecurityDeliveryReviewAccessError,
    );
  }

  const ownerRows = await listSecurityDeliveryReview(database, "owner-1");
  assert.deepEqual(ownerRows, []);
  const securityRows = await listSecurityDeliveryReview(database, "security-1");
  assert.deepEqual(securityRows, []);
});

test("review lists UNKNOWN and DEAD_LETTER without exposing aggregate or provider payload", async () => {
  const { sqlite, database } = createDatabase();
  seedAccount(sqlite, "security-2", "SECURITY_ADMIN");
  seedOutbox(sqlite, "dead-1", "DEAD_LETTER", 100);
  seedOutbox(sqlite, "unknown-1", "PROCESSING", 200);
  sqlite.prepare(
    "INSERT INTO security_notification_delivery_attempts (outbox_id,status,nonce,created_at,updated_at,channel_id,send_started_at,error_code) VALUES ('unknown-1','UNKNOWN','nonce-unknown',200,210,'234567890123456789',200,'DELIVERY_OUTCOME_UNKNOWN')",
  ).run();

  const rows = await listSecurityDeliveryReview(database, "security-2");
  assert.equal(rows.length, 2);
  assert.deepEqual(rows.map(row => row.outboxId).sort(), ["dead-1", "unknown-1"]);
  const unknown = rows.find(row => row.outboxId === "unknown-1");
  assert.equal(unknown.outboxStatus, "PROCESSING");
  assert.equal(unknown.ledgerStatus, "UNKNOWN");
  assert.equal(unknown.ledgerErrorCode, "DELIVERY_OUTCOME_UNKNOWN");
  assert.equal(unknown.ledgerUpdatedAt, 210);
  assert.equal(Object.hasOwn(unknown, "aggregateId"), false);
  assert.equal(Object.hasOwn(unknown, "providerReference"), false);
});

test("review limit is bounded and does not mutate terminal delivery states", async () => {
  const { sqlite, database } = createDatabase();
  seedAccount(sqlite, "owner-2", "OWNER");
  for (let i = 0; i < 3; i++) seedOutbox(sqlite, "dead-"+i, "DEAD_LETTER", 100+i);

  const rows = await listSecurityDeliveryReview(database, "owner-2", 0);
  assert.equal(rows.length, 1);
  assert.equal(sqlite.prepare("SELECT COUNT(*) AS count FROM security_event_outbox WHERE delivery_status='DEAD_LETTER'").get().count, 3);
  assert.throws(
    () => sqlite.prepare("UPDATE security_event_outbox SET delivery_status='PENDING' WHERE id='dead-0'").run(),
    /security_outbox_terminal_state/,
  );
});
