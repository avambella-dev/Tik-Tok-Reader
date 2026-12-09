const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const { DatabaseSync } = require("node:sqlite");
const { webcrypto } = require("node:crypto");
globalThis.crypto = webcrypto;

const {
  listSecurityNotifications,
  markSecurityNotificationRead,
} = require("../.test-build/security/security-notification-inbox-service.js");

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

function seedAccount(sqlite, accountId, ttrId) {
  sqlite.prepare(
    `INSERT INTO accounts (id,ttr_id,public_alias,created_at,updated_at)
     VALUES (?,?,?,100,100)`,
  ).run(accountId, ttrId, "Usuario");
}
function seedNotification(sqlite, { accountId, recoveryId, notificationId, createdAt }) {
  sqlite.prepare(
    `INSERT INTO account_recoveries
      (recovery_id,account_id,requested_at,status,reason_code,risk_level)
     VALUES (?,?,?,'REQUESTED','TEST_RECOVERY','LOW')`,
  ).run(recoveryId, accountId, createdAt);
  sqlite.prepare(
    `INSERT INTO recovery_notifications
      (id,recovery_id,channel,notification_type,status,created_at,sent_at,provider_reference)
     VALUES (?,?,'SECURITY_INBOX','ACCOUNT_RECOVERY_STARTED','PENDING',?,NULL,NULL)`,
  ).run(notificationId, recoveryId, createdAt);
}

test("inbox lists only the authenticated account's notifications", async () => {
  const { sqlite, database } = createDatabase();
  seedAccount(sqlite, "account-inbox-a", "TTRINBOXA001");
  seedAccount(sqlite, "account-inbox-b", "TTRINBOXB001");
  seedNotification(sqlite, {
    accountId: "account-inbox-a", recoveryId: "recovery-inbox-a",
    notificationId: "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa", createdAt: 100,
  });
  seedNotification(sqlite, {
    accountId: "account-inbox-b", recoveryId: "recovery-inbox-b",
    notificationId: "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb", createdAt: 101,
  });
  const inbox = await listSecurityNotifications(database, "account-inbox-a");
  assert.equal(inbox.notifications.length, 1);
  assert.equal(inbox.notifications[0].id, "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
  assert.equal(inbox.notifications[0].readAt, null);
  assert.equal(inbox.unreadCount, 1);
});

test("mark read is account-scoped and idempotent", async () => {
  const { sqlite, database } = createDatabase();
  seedAccount(sqlite, "account-inbox-owner", "TTRINBOXO001");
  seedAccount(sqlite, "account-inbox-other", "TTRINBOXX001");
  const notificationId = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";
  seedNotification(sqlite, {
    accountId: "account-inbox-owner", recoveryId: "recovery-inbox-owner",
    notificationId, createdAt: 100,
  });
  const denied = await markSecurityNotificationRead(database, "account-inbox-other", notificationId, 200);
  assert.deepEqual(denied, { found: false, alreadyRead: false });
  const first = await markSecurityNotificationRead(database, "account-inbox-owner", notificationId, 200);
  assert.deepEqual(first, { found: true, alreadyRead: false });
  const second = await markSecurityNotificationRead(database, "account-inbox-owner", notificationId, 201);
  assert.deepEqual(second, { found: true, alreadyRead: true });
  const row = sqlite.prepare("SELECT read_at FROM recovery_notifications WHERE id=?").get(notificationId);
  assert.equal(row.read_at, 200);
  const inbox = await listSecurityNotifications(database, "account-inbox-owner");
  assert.equal(inbox.unreadCount, 0);
});

test("read marker cannot be reset or moved before notification creation", () => {
  const { sqlite } = createDatabase();
  seedAccount(sqlite, "account-inbox-guard", "TTRINBOXG001");
  const notificationId = "dddddddd-dddd-4ddd-8ddd-dddddddddddd";
  seedNotification(sqlite, {
    accountId: "account-inbox-guard", recoveryId: "recovery-inbox-guard",
    notificationId, createdAt: 100,
  });
  assert.throws(() => sqlite.prepare(
    "UPDATE recovery_notifications SET read_at=99 WHERE id=?",
  ).run(notificationId), /security_notification_invalid_read_time/);
  sqlite.prepare("UPDATE recovery_notifications SET read_at=101 WHERE id=?").run(notificationId);
  assert.throws(() => sqlite.prepare(
    "UPDATE recovery_notifications SET read_at=NULL WHERE id=?",
  ).run(notificationId), /security_notification_read_once/);
});
